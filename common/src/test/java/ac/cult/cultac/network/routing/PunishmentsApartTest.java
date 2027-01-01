package ac.cult.cultac.network.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.routing.NetSettings.Baseline;
import ac.cult.cultac.network.routing.NetSettings.Record;
import ac.cult.cultac.network.routing.TestNetworks.Players;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Observe-only and the punishments as two settings, on a network where the first one withheld the second. */
class PunishmentsApartTest {
    private static final String OBSERVE = NetSettings.OBSERVE;
    private static final String PUNISH = NetSettings.PUNISH;
    private static final String ON = NetSettings.ON;
    private static final String OFF = NetSettings.OFF;

    private final AtomicLong clock = new AtomicLong(1_793_140_000_000L);
    private final TestNetworks networks = new TestNetworks(new FakeBroker(), clock);

    @TempDir
    Path folder;

    @BeforeAll
    static void config() {
        OfflineCultTestBootstrap.installConfig();
    }

    /** An instance with these values in config.yml. */
    private static final class Net implements NetCommands.Local {
        private final @Nullable Path state;
        private volatile Baseline baseline;
        private volatile boolean raised;
        private @Nullable Path config;
        private NetCommands.Options options = NetCommands.Options.DEFAULT;
        private final Map<String, Long> since = new HashMap<>();

        Net(@Nullable Path state, boolean observeOnly, boolean paused) {
            this.state = state;
            baseline = new Baseline(false, observeOnly, paused, List.of());
        }

        Net justRaised() {
            raised = true;
            return this;
        }

        @Override
        public String build() {
            return "b1";
        }

        @Override
        public RosterCache.State state(NetworkPlatform platform) {
            return new RosterCache.State(true, false, List.of(), 0, 0, 0);
        }

        @Override
        public Map<String, String> details() {
            return Map.of();
        }

        @Override
        public NetCommands.Options options() {
            return options;
        }

        @Override
        public Baseline baseline() {
            return baseline;
        }

        @Override
        public Map<String, Long> since() {
            return since;
        }

        @Override
        public boolean raised() {
            boolean now = raised;
            raised = false;
            return now;
        }

        @Override
        public @Nullable Path configFile() {
            return config;
        }

        @Override
        public @Nullable Path stateFile() {
            return state;
        }

        @Override
        public CompletableFuture<Boolean> observeOnly(NetSettings.Value observe) {
            return CompletableFuture.completedFuture(true);
        }
    }

    private static Record record(String key, String value, String target, long at) {
        return Record.of(key, value, target, at, "Mod", UUID.randomUUID().toString());
    }

    private NetworkService proxy(String id, Net net) {
        return networks.service(id)
                .platform(new Players().proxy(null).backends("BRG_1", "lobby"))
                .net(net)
                .start();
    }

    /** {@code service}'s settings once it loaded its config and no peer had answered it for long enough. */
    private NetSettings caughtUp(NetworkService service) {
        NetSettings settings = service.netSettings();
        settings.configLoaded();
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        networks.tick(service);
        return settings;
    }

    private static List<Record> of(NetSettings settings, String key) {
        return settings.records().stream()
                .filter(record -> record.k().equals(key))
                .toList();
    }

    @Test
    void whoPunishesGoesOnAndWhoPausedStaysOff() {
        for (boolean paused : new boolean[] {false, true}) {
            NetSettings settings = caughtUp(proxy("p" + paused, new Net(null, false, paused)));
            assertEquals(!paused, settings.value(PUNISH).on());
            assertEquals(List.of(), of(settings, PUNISH), "nothing to keep");
            assertEquals(1, of(settings, NetSettings.APART).size());
        }
    }

    @Test
    void aProxyThatWasObserveOnlyByItsFileStartsWithPunishmentsOffUntilSomebodyTurnsThemOn() {
        NetSettings settings = caughtUp(proxy("p1", new Net(null, true, true).justRaised()));
        assertTrue(settings.value(OBSERVE).on());
        assertFalse(settings.value(PUNISH).on());

        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        assertTrue(settings.value(OBSERVE).on());
        assertTrue(settings.value(PUNISH).on(), "observe-only withholds no punishment");
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(OBSERVE, false), "all", "Mod", id())));
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, false), "all", "Mod", id())));
        assertFalse(settings.value(OBSERVE).on());
        assertFalse(settings.value(PUNISH).on());
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(OBSERVE, true), "all", "Mod", id())));
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        settings.configLoaded();
        networks.advance(NetSettings.SYNC_INTERVAL_MILLIS);
        settings.setApart();
        assertTrue(settings.value(PUNISH).on(), "only once");
    }

    @Test
    void untilTheSettingsAreApartObserveOnlyWithholdsThePunishments() {
        NetSettings settings = proxy("p1", new Net(null, false, false)).netSettings();
        settings.merge(List.of(record(OBSERVE, ON, "BRG_1", clock.get())));
        assertEquals(List.of(), of(settings, NetSettings.APART));
        assertTrue(settings.value(PUNISH).on());
        assertFalse(settings.value(PUNISH, "BRG_1").on());
        assertEquals(null, settings.playerValue(PUNISH, null), "not known before their backend server is");
    }

    @Test
    void aBackendThatAnOlderProxyObservedStillDecidesWhileCatchingUp() {
        NetSettings peer = caughtUp(proxy("p1", new Net(null, false, false)));
        networks.advance(1_000);
        peer.merge(List.of(peer.stamp(new NetSettings.Setting(OBSERVE, true), "lobby", "Mod", id())));
        NetSettings settings = proxy("p2", new Net(null, false, false).justRaised()).netSettings();
        settings.merge(peer.records());
        settings.configLoaded();
        assertFalse(settings.playerValue(PUNISH, "lobby").on());
        assertTrue(settings.playerValue(PUNISH, "BRG_1").on());
        assertEquals(null, settings.playerValue(PUNISH, null));
    }

    @Test
    void aBackendPauseFromObserveStillCountsWhereOnlyObserveCommandsAreAccepted() {
        Net net = new Net(null, false, false);
        net.options = accepting(OBSERVE);
        NetSettings settings = proxy("p1", net).netSettings();
        settings.merge(List.of(record(OBSERVE, ON, "lobby", clock.get())));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
        assertFalse(settings.playerValue(PUNISH, "lobby").on());
        assertTrue(settings.playerValue(PUNISH, "BRG_1").on());
        assertEquals(null, settings.playerValue(PUNISH, null));
    }

    @Test
    void anIgnoredNetworkCommandCannotHideAnOlderBackendPause() {
        Net net = new Net(null, false, false);
        net.options = accepting(OBSERVE);
        NetSettings settings = proxy("p1", net).netSettings();
        settings.merge(List.of(record(OBSERVE, ON, "lobby", clock.get())));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
        settings.merge(List.of(record(PUNISH, ON, "all", clock.get())));
        assertFalse(settings.playerValue(PUNISH, "lobby").on());
        assertEquals(null, settings.playerValue(PUNISH, null));
    }

    @Test
    void everyTargetOfTheOldCommandsKeepsWhatItHad() {
        NetSettings settings = proxy("p1", new Net(null, false, false)).netSettings();
        long at = clock.get() - 100;
        settings.merge(List.of(
                record(OBSERVE, ON, "all", at),
                record(OBSERVE, OFF, "BRG_1", at + 1),
                record(PUNISH, OFF, "all", at - 5),
                record(PUNISH, ON, "BRG_*", at - 4)));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
        for (int round = 0; round < 2; round++) {
            assertTrue(settings.value(OBSERVE).on());
            assertFalse(settings.value(PUNISH).on());
            assertFalse(settings.value(PUNISH, "lobby").on());
            assertFalse(settings.value(OBSERVE, "BRG_1").on());
            assertTrue(settings.value(PUNISH, "BRG_1").on());
            assertFalse(settings.value(PUNISH, "BRG_2").on(), "observed by the record for all");
            settings.setApart();
        }

        settings.merge(List.of(settings.stamp(new NetSettings.Setting(OBSERVE, false), "all", "Mod", id())));
        assertFalse(settings.value(PUNISH, "lobby").on(), "leaving observe-only starts no punishment");
    }

    @Test
    void theFirstProxyOfTheNetworkDecidesForAllAndALaterOneTakesNothingBack() {
        NetworkService first = proxy("p1", new Net(null, true, true).justRaised());
        NetSettings one = caughtUp(first);
        networks.advance(1_000);
        one.merge(List.of(one.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        TestNetworks.sendDelta(first);

        NetworkService second = proxy("p2", new Net(null, true, true).justRaised());
        NetSettings two = caughtUp(second);
        assertTrue(two.value(OBSERVE).on());
        assertTrue(two.value(PUNISH).on(), "turned on for all after the update");
        assertEquals(of(one, NetSettings.APART), of(two, NetSettings.APART));
        networks.tick(second);
        assertTrue(one.value(PUNISH).on());
    }

    @Test
    void aLaterProxyWhoseFileWasObserveOnlyStaysOffWhereNobodyTurnedItOn() {
        NetworkService first = proxy("p1", new Net(null, false, false));
        NetSettings one = caughtUp(first);
        TestNetworks.sendDelta(first);
        NetSettings two = caughtUp(proxy("p2", new Net(null, true, false).justRaised()));
        assertFalse(two.value(PUNISH).on());
        assertTrue(one.value(PUNISH).on());
    }

    @Test
    void proxiesThatSetThemApartAtTheSameTimeAgree() {
        List<Record> before = List.of(
                record(OBSERVE, ON, "all", clock.get() - 9), record(OBSERVE, OFF, "BRG_1", clock.get() - 8));
        NetSettings one = proxy("p1", new Net(null, false, false)).netSettings();
        NetSettings two = new TestNetworks(new FakeBroker(), clock)
                .service("p2")
                .platform(new Players().proxy(null).backends("BRG_1", "lobby"))
                .net(new Net(null, false, false))
                .start()
                .netSettings();
        one.merge(before);
        two.merge(before);
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        one.setApart();
        networks.advance(3);
        two.setApart();
        List<Record> together = NetSettings.merged(one.records(), two.records(), new HashSet<>());
        assertEquals(together, NetSettings.merged(two.records(), one.records(), new HashSet<>()));
        one.merge(together);
        assertFalse(one.value(PUNISH, "lobby").on());
        assertTrue(one.value(PUNISH, "BRG_1").on());
    }

    @Test
    void aServerWhoseOwnFilePausesPunishmentsKeepsThemOffWhereNoRecordTurnedThemOn() {
        List<Record> before = List.of(
                record(OBSERVE, ON, "all", clock.get() - 9), record(OBSERVE, OFF, "BRG_1", clock.get() - 8));
        NetSettings one = proxy("p1", new Net(null, false, false)).netSettings();
        one.merge(before);
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        one.setApart();
        assertTrue(one.value(PUNISH, "BRG_1").on());

        NetSettings two = caughtUp(proxy("p2", new Net(null, false, true).justRaised()));
        two.merge(one.records());
        assertFalse(two.value(PUNISH, "BRG_1").on());
        assertFalse(two.value(PUNISH, "lobby").on());
        two.merge(List.of(two.stamp(new NetSettings.Setting(PUNISH, true), "BRG_1", "Mod", id())));
        assertTrue(two.value(PUNISH, "BRG_1").on());
    }

    @Test
    void aRecordThatPunishesStartsNothingOnAServerItsOwnFileMadeObserveOnly() {
        Net net = new Net(null, true, true).justRaised();
        NetSettings settings = proxy("p1", net).netSettings();
        settings.merge(List.of(
                record(PUNISH, ON, "BRG_*", clock.get() - 9), record(OBSERVE, ON, "lobby", clock.get() - 8)));
        apartNow(settings);
        assertFalse(settings.value(PUNISH, "BRG_1").on());
        assertFalse(settings.value(PUNISH, "lobby").on());
        assertFalse(settings.value(PUNISH).on());
    }

    /** What a proxy that was not updated yet commanded after the first one was. */
    @Test
    void observeOnlySetWhileTheNetworkIsUpdatedWithholdsOnThoseUpdatedLater() {
        NetworkService first = proxy("p1", new Net(null, false, false));
        NetSettings one = caughtUp(first);
        networks.advance(1_000);
        one.merge(List.of(one.stamp(new NetSettings.Setting(OBSERVE, true), "all", "Mod", id())));
        TestNetworks.sendDelta(first);
        assertTrue(one.value(PUNISH).on(), "updated: observe-only says nothing of punishments");

        NetSettings two = caughtUp(proxy("p2", new Net(null, true, true).justRaised()));
        assertFalse(two.value(PUNISH).on());
        networks.advance(1_000);
        two.merge(List.of(two.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        assertTrue(two.value(PUNISH).on());

        two.merge(List.of(two.stamp(new NetSettings.Setting(OBSERVE, true), "lobby", "Mod", id())));
        NetSettings three = proxy("p3", new Net(null, false, false).justRaised()).netSettings();
        three.merge(two.records());
        apartNow(three);
        assertFalse(three.value(PUNISH, "lobby").on());
    }

    private void apartNow(NetSettings settings) {
        settings.configLoaded();
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
    }

    @Test
    void whatTheWebsiteSetBeforeTheUpdateStaysOffAndWhatItSetsAfterCounts() {
        Net net = new Net(null, true, false).justRaised();
        net.since.put(OBSERVE, clock.get() - 1_000);
        net.since.put(PUNISH, clock.get() - 1_000);
        NetSettings settings = caughtUp(proxy("p1", net));
        assertFalse(settings.value(PUNISH).on());

        networks.advance(60_000);
        net.since.put(PUNISH, clock.get());
        settings.configLoaded();
        assertTrue(settings.value(PUNISH).on());
        assertTrue(settings.value(OBSERVE).on());
    }

    @Test
    void aRestartReadsThemApartFromTheFile() {
        Path state = folder.resolve(NetSettings.FILE);
        NetworkService first = proxy("p1", new Net(state, true, true).justRaised());
        NetSettings settings = caughtUp(first);
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        networks.stop(first);
        NetSettings again = proxy("p1", new Net(state, true, true)).netSettings();
        assertTrue(again.value(PUNISH).on());
        assertTrue(again.value(OBSERVE).on());
    }

    /** A list of accepted commands older than the punish command. */
    @Test
    void aServerThatTakesNoPunishCommandKeepsWhatObserveOnlyMeantThere() {
        for (String accepted : new String[] {OBSERVE, PUNISH}) {
            Net net = new Net(null, false, false);
            net.options = accepting(accepted);
            NetSettings settings = proxy("p" + accepted, net).netSettings();
            settings.merge(List.of(record(OBSERVE, ON, "BRG_1", clock.get() - 9)));
            boolean before = settings.value(PUNISH, "BRG_1").on();
            assertEquals(accepted.equals(PUNISH), before);
            networks.advance(NetSettings.CATCH_UP_MILLIS);
            settings.setApart();
            assertEquals(1, of(settings, NetSettings.APART).size());
            assertEquals(before, settings.value(PUNISH, "BRG_1").on());
            assertTrue(settings.value(PUNISH, "lobby").on());
        }
    }

    /** Records the server took no notice of start nothing and stop nothing once they are apart. */
    @Test
    void whatStaffSetCountsOnlyWhereTheirCommandDoes() {
        Net paused = new Net(null, false, true);
        paused.options = accepting(OBSERVE);
        NetSettings settings = proxy("p1", paused).netSettings();
        settings.merge(List.of(
                record(OBSERVE, ON, "all", clock.get() - 9),
                record(OBSERVE, OFF, "BRG_1", clock.get() - 8),
                record(PUNISH, ON, "BRG_1", clock.get() - 7)));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
        assertFalse(settings.value(PUNISH, "BRG_1").on(), "its own file pauses them");

        Net enforcing = new Net(null, false, false);
        enforcing.options = accepting(OBSERVE);
        NetSettings on = proxy("p2", enforcing).netSettings();
        on.merge(settings.records());
        assertTrue(on.value(PUNISH, "BRG_1").on());
        assertFalse(on.value(PUNISH, "lobby").on());

        Net punish = new Net(null, false, false);
        punish.options = accepting(PUNISH);
        NetSettings staff = new TestNetworks(new FakeBroker(), clock)
                .service("p3")
                .platform(new Players().proxy(null).backends("BRG_1", "lobby"))
                .net(punish)
                .start()
                .netSettings();
        staff.merge(List.of(
                record(PUNISH, OFF, "lobby", clock.get() - 9), record(OBSERVE, ON, "lobby", clock.get() - 8)));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        staff.setApart();
        assertFalse(staff.value(PUNISH, "lobby").on(), "staff turned them off");
    }

    @Test
    void aBackendObservedDuringTheUpdateStopsNoOther() {
        NetworkService first = proxy("p1", new Net(null, false, false));
        NetSettings one = caughtUp(first);
        networks.advance(1_000);
        one.merge(List.of(one.stamp(new NetSettings.Setting(OBSERVE, true), "lobby", "Mod", id())));
        one.merge(List.of(one.stamp(new NetSettings.Setting(OBSERVE, true), "BRG_2", "Mod", id())));
        networks.advance(1_000);
        one.merge(List.of(one.stamp(new NetSettings.Setting(OBSERVE, false), "BRG_*", "Mod", id())));
        NetSettings two = proxy("p2", new Net(null, false, false).justRaised()).netSettings();
        two.merge(one.records());
        apartNow(two);
        assertFalse(two.value(PUNISH, "lobby").on());
        assertTrue(two.value(PUNISH, "BRG_1").on());
        assertTrue(two.value(PUNISH, "BRG_2").on(), "observed no more");
        assertTrue(two.value(PUNISH).on());
    }

    @Test
    void aServerObserveOnlyByItsFileStaysOffWhicheverCommandsItTakes() {
        Net net = new Net(null, true, true).justRaised();
        net.options = accepting(NetSettings.TOGGLE);
        assertFalse(caughtUp(proxy("p1", net)).value(PUNISH).on());
    }

    /** Builds without the own value stop punishing for it. */
    @Test
    void aNetworkThatObservesOneBackendSendsTheOthersNothing() {
        NetSettings settings = proxy("p1", new Net(null, false, false)).netSettings();
        settings.merge(List.of(
                record(OBSERVE, OFF, "all", clock.get() - 9), record(OBSERVE, ON, "lobby", clock.get() - 8)));
        networks.advance(NetSettings.CATCH_UP_MILLIS);
        settings.setApart();
        assertEquals(List.of("lobby"), of(settings, PUNISH).stream().map(Record::t).toList());
        assertTrue(settings.value(PUNISH).on());
        assertTrue(settings.value(PUNISH, "BRG_1").on());
        assertFalse(settings.value(PUNISH, "lobby").on());
    }

    @Test
    void aServerThatStoppedBeforeItSetThemApartStaysOff() {
        Path state = folder.resolve(NetSettings.FILE);
        NetworkService first = proxy("p1", new Net(state, true, true).justRaised());
        NetSettings settings = first.netSettings();
        settings.merge(List.of(record(PUNISH, ON, "all", clock.get() - 9)));
        settings.configLoaded();
        assertEquals(List.of(), of(settings, NetSettings.APART));
        networks.stop(first);
        NetSettings again = caughtUp(proxy("p1", new Net(state, true, true)));
        assertFalse(again.value(PUNISH).on());
    }

    /** The older build keeps the records and writes the file without the field. */
    @Test
    void observeOnlyThatAnOlderBuildTurnedOnInBetweenWithholdsOnTheWayBack() throws IOException {
        Path state = folder.resolve(NetSettings.FILE);
        NetworkService first = proxy("p1", new Net(state, false, false));
        NetSettings settings = caughtUp(first);
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        networks.advance(1_000);
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(OBSERVE, true), "all", "Mod", id())));
        networks.stop(first);

        NetworkService restarted = proxy("p1", new Net(state, true, false));
        assertTrue(caughtUp(restarted).value(PUNISH).on(), "not left by an older build");
        networks.stop(restarted);
        String file = Files.readString(state);
        assertTrue(file.contains(",\"apart\":true"), file);
        Files.writeString(state, file.replace(",\"apart\":true", ""));

        NetworkService crashed = proxy("p1", new Net(state, true, false));
        crashed.netSettings().configLoaded();
        networks.stop(crashed);
        NetworkService updated = proxy("p1", new Net(state, true, false));
        NetSettings again = caughtUp(updated);
        assertFalse(again.value(PUNISH).on());
        networks.advance(1_000);
        again.merge(List.of(again.stamp(new NetSettings.Setting(PUNISH, true), "all", "Mod", id())));
        assertTrue(again.value(PUNISH).on());
        networks.stop(updated);
        assertTrue(caughtUp(proxy("p1", new Net(state, true, false))).value(PUNISH).on(), "only once");
    }

    @Test
    void quotedSettingsAreReadTheSameWayAsTheRunningConfig() throws IOException {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, "observe-only: \"yes\"\ndormant: \"on\"\nconfig-version: 28\n");
        Map<String, Object> settings = NetStateFile.readConfig(config);
        assertEquals(true, settings.get("observe-only"));
        assertEquals(true, settings.get("dormant"));
    }

    @Test
    void aQuotedPauseIsNotAHandEditThatEnablesPunishments() throws IOException {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, "pause-punishments: \"true\"\nconfig-version: 28\n");
        assertEquals(true, NetStateFile.readConfig(config).get("pause-punishments"));
    }

    /** The new version is written over the file only as the start found it. */
    @Test
    void aConfigThatWaitsForItsNewVersionIsLeftAloneUntilItHasIt() throws IOException {
        Path config = folder.resolve("config.yml");
        String before = "observe-only: false\npause-punishments: false\nconfig-version: 27\n";
        Files.writeString(config, before);
        Net net = new Net(folder.resolve(NetSettings.FILE), false, false).justRaised();
        net.config = config;
        NetworkService service = proxy("p1", net);
        NetSettings settings = caughtUp(service);
        settings.merge(List.of(settings.stamp(new NetSettings.Setting(PUNISH, false), "all", "Mod", id())));
        assertEquals(before, Files.readString(config));
        assertFalse(settings.value(PUNISH).on());

        Files.writeString(config, before.replace("27", "28"));
        networks.tick(service);
        assertEquals(before.replace("27", "28").replace("punishments: false", "punishments: true"),
                Files.readString(config));
    }

    private static NetCommands.Options accepting(String command) {
        return new NetCommands.Options(true, Set.of(command), NetCommands.Options.DEFAULT.webhook());
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
