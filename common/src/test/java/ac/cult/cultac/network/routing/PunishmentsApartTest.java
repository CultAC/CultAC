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
    void untilTheSettingsAreApartObserveOnlyWithholdsThePunishments() {
        NetSettings settings = proxy("p1", new Net(null, false, false)).netSettings();
        settings.merge(List.of(record(OBSERVE, ON, "BRG_1", clock.get())));
        assertEquals(List.of(), of(settings, NetSettings.APART));
        assertTrue(settings.value(PUNISH).on());
        assertFalse(settings.value(PUNISH, "BRG_1").on());
        assertEquals(null, settings.playerValue(PUNISH, null), "not known before their backend server is");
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
    void aLaterProxyWhoseFileWasObserveOnlyStaysOffWhereNobodyTurnedItOn() {
        NetworkService first = proxy("p1", new Net(null, false, false));
        NetSettings one = caughtUp(first);
        TestNetworks.sendDelta(first);
        NetSettings two = caughtUp(proxy("p2", new Net(null, true, false).justRaised()));
        assertFalse(two.value(PUNISH).on());
        assertTrue(one.value(PUNISH).on());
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

    @Test
    void aServerObserveOnlyByItsFileStaysOffWhicheverCommandsItTakes() {
        Net net = new Net(null, true, true).justRaised();
        net.options = accepting(NetSettings.TOGGLE);
        assertFalse(caughtUp(proxy("p1", net)).value(PUNISH).on());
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
