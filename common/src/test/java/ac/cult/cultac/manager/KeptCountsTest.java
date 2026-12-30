package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
