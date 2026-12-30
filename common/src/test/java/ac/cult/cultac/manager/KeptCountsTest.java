package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reloads that keep the counts: a group that is the same before and after goes on for every player, and a new or changed
 * one starts empty.
 */
class KeptCountsTest {
    private static final String SPRINT = "SprintD";
    private static final String TIMER = "Timer";
    private static final String CLOUD = "CloudCombat";

    private final UUID id = UUID.randomUUID();
    private final PunishmentLedger ledger = new PunishmentLedger(10);
    // The punishments.yml a reload reads, and what the other files set.
    private Map<String, Object> groups = new LinkedHashMap<>();
    private final Map<String, Object> settings = new HashMap<>(Map.of(
            "test-mode", true, "alerts-format", "%check_name% x%vl%", CheckNames.PUNISHMENTS_KEY, CheckNames.LATEST));
    private boolean named = true;
    private CommandRecorder platform;
    private long now = 1_000_000L;

    @BeforeEach
    void start() throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        platform = new CommandRecorder();
    }

    @AfterEach
    void stop() throws ReflectiveOperationException {
        platform.close();
    }

    @Test
    void anUnchangedGroupGoesOnAndAChangedOneStartsEmpty() {
        group("Movement", SPRINT, "3:0 ban movement");
        group("Speed", SPRINT, "3:0 kick speed");
        Connection player = new Connection(id);
        player.flag(SPRINT, 2);

        group("Speed", SPRINT, "3:0 kick speeding");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "kick speeding"), platform.ran);
    }

    @Test
    void aUsedCommandStaysUsedAndARecurringOneGoesOnFromItsLastRun() {
        group("Movement", SPRINT, "2:0 ban once", "2:3 kick again");
        Connection player = new Connection(id);
        player.flag(SPRINT, 3);
        assertEquals(List.of("ban once", "kick again"), platform.ran);

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban once", "kick again"), platform.ran);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban once", "kick again", "kick again"), platform.ran);
    }

    @Test
    void aWaitingCommandStillRunsOnceAServerCanRunIt() {
        group("Movement", SPRINT, "2:0 ban movement");
        Connection player = new Connection(id);
        platform.reachable = false;
        player.flag(SPRINT, 2);

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        platform.reachable = true;
        player.punishments.deliverWaiting();
        assertEquals(List.of("ban movement"), platform.ran);
        player.flag(SPRINT, 3);
        player.punishments.deliverWaiting();
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void aCommandOnItsWayDuringTheReloadIsNotSentAgain() {
        group("Movement", SPRINT, "2:0 ban movement");
        Connection player = new Connection(id);
        platform.held = new ArrayList<>();
        player.flag(SPRINT, 2);
        assertEquals(1, platform.held.size());

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(1, platform.held.size());
        platform.release();
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void whatAWithheldCommandDidNotCountStaysUncounted() {
        group("Movement", SPRINT, "2:0 ban movement");
        Connection player = new Connection(id);
        when(player.player.isImmune()).thenReturn(true);
        player.flag(SPRINT, 2);
        when(player.player.isImmune()).thenReturn(false);

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of(), platform.ran);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void playersWhoLeftKeepTheirFlagsAndUsedCommands() {
        group("Movement", SPRINT, "2:0 kick movement", "4:0 ban movement");
        group("Speed", SPRINT, "2:0 kick speed");
        Connection first = new Connection(id);
        first.flag(SPRINT, 3);
        assertEquals(List.of("kick movement", "kick speed"), platform.ran);
        first.punishments.release();
        platform.ran.clear();

        group("Speed", SPRINT, "2:0 kick speeding");
        keepingCounts();
        group("Speed", SPRINT, "2:0 kick speeding", "9:0 ban speeding");
        keepingCounts();
        Connection second = new Connection(id);
        second.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        second.flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "kick speeding"), platform.ran);
    }

    @Test
    void aPlayerWhoLeavesBeforeTheirConnectionReloadedKeepsTheirFlags() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection first = new Connection(id);
        first.flag(SPRINT, 1);

        group("Speed", TIMER, "1:0 kick speed");
        change();
        first.flag(SPRINT, 1);
        first.punishments.release();
        new Connection(id).flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void twoConnectionsCountTogetherWhileEachReloadsInItsOwnTime() {
        group("Movement", SPRINT, "5:0 ban movement");
        Connection first = new Connection(id);
        Connection second = new Connection(id);
        first.flag(SPRINT, 1);

        group("Speed", SPRINT, "3:0 kick speed");
        change();
        second.flag(SPRINT, 1);
        first.reloadKeepingCounts();
        first.flag(SPRINT, 1);
        second.flag(SPRINT, 1);
        second.reloadKeepingCounts();
        assertEquals(List.of(), platform.ran);
        second.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        first.flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "kick speed"), platform.ran);
    }

    @Test
    void aConnectionThatJoinsBeforeTheNewSettingsAreOutCountsWithTheOther() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection first = new Connection(id);
        first.flag(SPRINT, 1);
        ConfigManager before = config();

        group("Speed", TIMER, "1:0 kick speed");
        change();
        first.reloadKeepingCounts();
        Connection second = new Connection(id, before);
        second.flag(SPRINT, 1);
        second.reloadKeepingCounts();
        first.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void theOrderAndNamesOfGroupsAndChangesInOthersDoNotMatter() {
        group("A", SPRINT, "3:0 ban a");
        group("B", SPRINT, "3:0 ban b");
        group("C", SPRINT, "3:0 ban c");
        Connection player = new Connection(id);
        player.flag(SPRINT, 2);

        Map<String, Object> old = groups;
        groups = new LinkedHashMap<>();
        groups.put("C", old.get("C"));
        group("New", SPRINT, "3:0 ban new");
        groups.put("Renamed", old.get("A"));
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban c", "ban a"), platform.ran);
        player.flag(SPRINT, 2);
        assertEquals(List.of("ban c", "ban a", "ban new"), platform.ran);
    }

    @Test
    void ofTwoIdenticalGroupsEachKeepsItsOwnCount() {
        group("Old", SPRINT, "3:0 ban probe");
        Connection player = new Connection(id);
        player.flag(SPRINT, 1);
        Object rule = groups.get("Old");
        groups.put("Young", rule);
        keepingCounts(player);
        player.flag(SPRINT, 1);

        groups = new LinkedHashMap<>();
        groups.put("Young", rule);
        groups.put("Old", rule);
        keepingCounts(player);
        // Three flags in Old, two in Young.
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban probe"), platform.ran);

        groups.remove("Old");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban probe", "ban probe"), platform.ran);
    }

    @Test
    void identicalGroupsWithoutNamesKeepTheirCountsInOrder() {
        named = false;
        group("Old", SPRINT, "3:0 ban probe");
        Connection player = new Connection(id);
        player.flag(SPRINT, 1);
        Object rule = groups.get("Old");
        groups.put("Young", rule);
        keepingCounts(player);
        player.flag(SPRINT, 1);

        // A group above moves both down a place.
        groups = new LinkedHashMap<>();
        group("Speed", TIMER, "1:0 kick speed");
        groups.put("Old", rule);
        groups.put("Young", rule);
        keepingCounts(player);
        groups.remove("Young");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @ParameterizedTest
    @ValueSource(strings = {"checks", "commands", "remove-violations-after", "minimum-checks"})
    void aGroupWithAnyPartChangedStartsEmptyAndDoesNotComeBackByChangingItBack(String part) {
        group("Movement", SPRINT, "3:0 ban movement");
        group("Speed", SPRINT, "9:0 kick speed");
        Connection connected = new Connection(id);
        connected.flag(SPRINT, 2);
        UUID other = UUID.randomUUID();
        Connection leaving = new Connection(other);
        leaving.flag(SPRINT, 2);
        leaving.punishments.release();

        Map<String, Object> before = groups;
        groups = new LinkedHashMap<>(before);
        LinkedHashMap<String, Object> changed = group("Movement", SPRINT, "3:0 ban movement");
        switch (part) {
            case "checks" -> changed.put(part, List.of(SPRINT, TIMER));
            case "commands" -> changed.put(part, List.of("4:0 ban movement"));
            case "remove-violations-after" -> changed.put(part, 301);
            default -> changed.put(part, 2);
        }
        keepingCounts(connected);
        connected.flag(SPRINT, 2);
        assertEquals(List.of(), platform.ran);

        groups = before;
        keepingCounts(connected);
        connected.flag(SPRINT, 2);
        Connection back = new Connection(other);
        back.flag(SPRINT, 2);
        assertEquals(List.of(), platform.ran);
        connected.flag(SPRINT, 1);
        back.flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran);
    }

    @Test
    void anotherNameVersionChangesOnlyGroupsWhoseEntriesMeanOtherChecksInIt() {
        settings.put(CheckNames.PUNISHMENTS_KEY, 4);
        group("Movement", SPRINT, "3:0 ban movement");
        // The swing check is an InventoryD up to version 4.
        group("Inventory", SPRINT + ",InventoryD", "3:0 ban inventory");
        Connection player = new Connection(id);
        player.flag(SPRINT, 2);

        settings.put(CheckNames.PUNISHMENTS_KEY, 5);
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        player.flag(SPRINT, 2);
        assertEquals(List.of("ban movement", "ban inventory"), platform.ran);
    }

    @Test
    void aGroupThatWentAndCameBackIsANewOneForAConnectionThatMissedBoth() {
        group("Movement", SPRINT, "3:0 ban movement");
        group("Speed", SPRINT, "3:0 kick speed");
        Connection slow = new Connection(id);
        slow.flag(SPRINT, 2);

        Object speed = groups.remove("Speed");
        change();
        groups.put("Speed", speed);
        change();
        ConfigManager out = config();
        group("Reach", TIMER, "1:0 kick reach");
        change();
        slow.punishments.reloadKeepingCounts(out);
        slow.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
        slow.reloadKeepingCounts();
        slow.flag(SPRINT, 2);
        assertEquals(List.of("ban movement", "kick speed"), platform.ran);
    }

    @Test
    void aReloadByStaffStartsEveryGroupOver() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection connected = new Connection(id);
        connected.flag(SPRINT, 2);
        UUID other = UUID.randomUUID();
        Connection leaving = new Connection(other);
        leaving.flag(SPRINT, 2);
        leaving.punishments.release();

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(connected);
        clear();
        connected.reload();
        connected.flag(SPRINT, 2);
        new Connection(other).flag(SPRINT, 2);
        assertEquals(List.of(), platform.ran);

        keepingCounts(connected);
        connected.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void aConnectionStillToStartOverStartsOverOnceWhateverReloadComesNext() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection first = new Connection(id);
        Connection second = new Connection(id);
        first.flag(SPRINT, 2);

        // Both reloads come before a connection gets to the first of them.
        clear();
        group("Speed", TIMER, "1:0 kick speed");
        change();
        first.reload();
        first.flag(SPRINT, 1);
        second.reload();
        second.flag(SPRINT, 1);
        first.reloadKeepingCounts();
        second.reloadKeepingCounts();
        assertEquals(List.of(), platform.ran);
        second.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void aConnectionThatStartedOverWithTheSettingsBeforeGoesOnInTheNext() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection first = new Connection(id);
        Connection second = new Connection(id);
        first.flag(SPRINT, 2);
        clear();
        ConfigManager before = config();
        group("Speed", TIMER, "1:0 kick speed");
        change();

        // The first gets to its reload while the settings before are still out.
        first.punishments.reload(before);
        first.flag(SPRINT, 1);
        second.reload();
        second.flag(SPRINT, 1);
        first.reloadKeepingCounts();
        second.reloadKeepingCounts();
        first.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    /** Another plugin may reload one connection with settings of its own. */
    @Test
    void connectionsWithDifferentSettingsCountTogetherOnceBothHaveTheSame() {
        group("Movement", SPRINT, "3:0 ban movement");
        ConfigManager common = config();
        Connection first = new Connection(id);
        Connection second = new Connection(id);
        group("Movement", SPRINT, "9:0 ban movement");

        first.reload();
        first.flag(SPRINT, 1);
        second.punishments.reload(common);
        second.flag(SPRINT, 1);
        first.punishments.reload(common);
        first.flag(SPRINT, 1);
        assertEquals(List.of(), platform.ran);
        second.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void settingsWithoutGroupNamesCountOnInTheSameRules() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection first = new Connection(id);
        named = false;
        first.reload();
        first.flag(SPRINT, 2);
        first.punishments.release();

        named = true;
        new Connection(id).flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void aConnectionWithSettingsOfItsOwnKeepsTheGroupsTheNextSettingsShare() {
        group("Speed", TIMER, "1:0 kick speed");
        Connection player = new Connection(id);
        group("Movement", SPRINT, "3:0 ban movement");
        player.reload();
        player.flag(SPRINT, 2);

        groups.remove("Speed");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void settingsTakenBackPutEveryCountBack() {
        group("Movement", SPRINT, "3:0 ban movement");
        group("Speed", SPRINT, "4:0 kick speed");
        Connection connected = new Connection(id);
        connected.flag(SPRINT, 2);
        UUID left = UUID.randomUUID();
        Connection leaving = new Connection(left);
        leaving.flag(SPRINT, 2);
        leaving.punishments.release();
        ConfigManager before = config();

        group("Movement", SPRINT, "9:0 ban movement");
        keepingCounts(connected);
        connected.flag(SPRINT, 1);
        Connection back = new Connection(left);
        back.flag(SPRINT, 1);
        back.punishments.release();
        assertEquals(List.of(), platform.ran);

        ledger.undo(PunishmentManager.namedGroups(before));
        connected.punishments.reloadKeepingCounts(before);
        connected.flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "kick speed"), platform.ran);
        new Connection(left, before).flag(SPRINT, 1);
        assertEquals(List.of("ban movement", "kick speed", "ban movement", "kick speed"), platform.ran);
    }

    @Test
    void takingBackSettingsThatNeverCameLeavesTheCountsAlone() {
        group("Movement", SPRINT, "3:0 ban movement");
        Connection player = new Connection(id);
        player.flag(SPRINT, 1);
        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        player.flag(SPRINT, 1);

        ledger.undo(PunishmentManager.namedGroups(config()));
        player.reloadKeepingCounts();
        player.flag(SPRINT, 1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void exactCloudChecksStayChecksOfTheirOwn() {
        group("Aim", "=cloud:AimAssist 1,=cloud:KillAura 2", "2:0 ban aim").put("minimum-checks", 2);
        Connection player = new Connection(id);
        player.flag(CLOUD, "AimAssist 1");
        player.flag(CLOUD, "AimAssist 1");

        group("Speed", TIMER, "1:0 kick speed");
        keepingCounts(player);
        player.flag(CLOUD, "aimassist 1");
        assertEquals(List.of(), platform.ran);
        player.flag(CLOUD, "KillAura 2");
        assertEquals(List.of("ban aim"), platform.ran);
    }

    @Test
    void alertsTakeTheirNewTextAtOnce() {
        group("Movement", SPRINT, "1:1 [alert]", "1:1 [alert:short]");
        settings.put("short", "%check_name%");
        Connection player = new Connection(id);
        player.flag(SPRINT, 1);

        settings.put("alerts-format", "%check_name% flagged %vl% times");
        settings.put("short", "%vl%");
        keepingCounts(player);
        player.flag(SPRINT, 1);
        assertEquals(List.of("SprintD x1", "SprintD", "SprintD flagged 2 times", "2"), player.alerts);
    }

    @Test
    void aPlayerWhoLeftIsForgottenOnceNoReloadCanBringTheirGroupsBack() {
        group("Movement", SPRINT, "3:0 ban movement");
        group("Speed", TIMER, "3:0 kick speed");
        Connection sprinting = new Connection(id);
        sprinting.flag(SPRINT, 1);
        sprinting.punishments.release();
        Connection fast = new Connection(UUID.randomUUID());
        fast.flag(TIMER, 1);
        fast.punishments.release();

        groups.remove("Movement");
        keepingCounts();
        assertEquals(2, ledger.kept());
        group("Reach", TIMER, "3:0 kick reach");
        keepingCounts();
        assertEquals(1, ledger.kept());
        clear();
        assertEquals(0, ledger.kept());
    }

    /** Each connection flags on its own thread and reloads there between two flags, as on its event loop. */
    @Test
    void flagsOnTwoThreadsWhileReloadsRunCountOnceEach() throws Exception {
        group("Movement", SPRINT, "1:1 [alert]", "50:0 ban movement");
        group("Speed", TIMER, "1:0 kick speed");
        List<Connection> connections = List.of(new Connection(id), new Connection(id));
        List<BlockingQueue<Runnable>> loops = List.of(new ArrayBlockingQueue<>(2), new ArrayBlockingQueue<>(2));
        AtomicBoolean reloading = new AtomicBoolean(true);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        int flags = 0;
        try {
            List<Future<Integer>> running = new ArrayList<>();
            for (int c = 0; c < 2; c++) {
                Connection connection = connections.get(c);
                BlockingQueue<Runnable> loop = loops.get(c);
                running.add(threads.submit(() -> {
                    int flagged = 0;
                    while (reloading.get() || flagged < 50) {
                        Runnable task = loop.poll();
                        if (task != null) task.run();
                        connection.flag(SPRINT, 1);
                        flagged++;
                    }
                    return flagged;
                }));
            }
            for (int r = 0; r < 500; r++) {
                group("Speed", TIMER, 1 + r % 3 + ":0 kick speed");
                ConfigManager next = config();
                ledger.change(PunishmentManager.namedGroups(next));
                for (int c = 0; c < 2; c++) {
                    Connection connection = connections.get(c);
                    assertTrue(loops.get(c)
                            .offer(() -> connection.punishments.reloadKeepingCounts(next), 1, TimeUnit.MINUTES));
                }
            }
            reloading.set(false);
            for (Future<Integer> each : running) flags += each.get(1, TimeUnit.MINUTES);
        } finally {
            reloading.set(false);
            threads.shutdownNow();
        }
        connections.getFirst().flag(SPRINT, 1);
        assertEquals("SprintD x" + (flags + 1), connections.getFirst().alerts.getLast());
        assertEquals(List.of("ban movement"), platform.ran);
    }

    /** Writes a group into the punishments.yml the next reload reads, in the place of one of that name. */
    private LinkedHashMap<String, Object> group(String name, String checks, String... commands) {
        LinkedHashMap<String, Object> group = new LinkedHashMap<>();
        group.put("checks", Arrays.asList(checks.split(",")));
        group.put("commands", List.of(commands));
        groups.put(name, group);
        return group;
    }

    private ConfigManager config() {
        Map<String, Object> read = new HashMap<>(settings);
        read.put("Punishments", named ? new LinkedHashMap<>(groups) : new ArrayList<>(groups.values()));
        return StampedConfig.of(read);
    }

    private void change() {
        ledger.change(PunishmentManager.namedGroups(config()));
    }

    private void clear() {
        ledger.clear(PunishmentManager.namedGroups(config()));
    }

    /** A whole reload that keeps the counts, for the connected {@code players}. */
    private void keepingCounts(Connection... players) {
        change();
        for (Connection player : players) player.reloadKeepingCounts();
    }

    /** A connection of the player {@code id}, with checks of its own. */
    private final class Connection {
        final CultPlayer player = mock(CultPlayer.class, withSettings().stubOnly());
        final PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        final List<String> alerts = new ArrayList<>();
        private final Map<String, Check> checks = new HashMap<>();

        Connection(UUID id) {
            this(id, config());
        }

        Connection(UUID id, ConfigManager config) {
            for (String name : List.of(SPRINT, TIMER)) {
                CheckInfo info = CheckInfo.builder()
                        .name(name)
                        .stableKey("cult.test." + name)
                        .build();
                checks.put(name, new Check(player, info) {});
            }
            checks.put(CLOUD, new CloudCombat(player));
            when(player.getUniqueId()).thenReturn(id);
            doReturn(List.copyOf(checks.values())).when(player).getChecks();
            doAnswer(sent -> alerts.add(PlainTextComponentSerializer.plainText().serialize(sent.getArgument(0))))
                    .when(player)
                    .sendMessage(any(Component.class));
            punishments.reload(config);
        }

        void reload() {
            punishments.reload(config());
        }

        void reloadKeepingCounts() {
            punishments.reloadKeepingCounts(config());
        }

        void flag(String check, int times) {
            for (int i = 0; i < times; i++) flag(check, null);
        }

        void flag(String check, @Nullable String cloudCheck) {
            Check flagged = checks.get(check);
            CloudCause cause = cloudCheck == null ? null : new CloudCause(cloudCheck, true);
            punishments.handleViolation(flagged, cause);
            punishments.handleAlert(player, () -> "", () -> "", flagged, cause);
        }
    }
}
