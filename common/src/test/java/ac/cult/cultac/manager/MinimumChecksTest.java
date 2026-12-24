package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.cloud.CloudAutomation;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsI;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsJ;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.player.CultPlayer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** {@code minimum-checks}: a group's console commands need flags from that many different checks. */
class MinimumChecksTest {
    private final CultPlayer player = mock(CultPlayer.class);
    private final PunishmentLedger ledger = new PunishmentLedger(2);
    private CommandRecorder platform;
    private Check sprint;
    private Check timer;
    private long now = 1_000_000L;

    @BeforeEach
    void start() throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        platform = new CommandRecorder();
        sprint = check("SprintD");
        timer = check("Timer");
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    }

    @AfterEach
    void stop() throws ReflectiveOperationException {
        platform.close();
    }

    @Test
    void aKickAndALaterBanEachRunOnceOverADisconnect() {
        PunishmentManager first = punishments(2, "3:0 kick probe", "6:0 ban probe");
        for (int i = 0; i < 3; i++) flag(first, sprint);
        assertEquals(List.of(), platform.ran);
        flag(first, timer);
        assertEquals(List.of("kick probe"), platform.ran);
        flag(first, sprint);
        first.release();

        now += 60_000;
        PunishmentManager second = punishments(2, "3:0 kick probe", "6:0 ban probe");
        assertEquals(List.of("kick probe"), platform.ran);
        flag(second, sprint);
        assertEquals(List.of("kick probe", "ban probe"), platform.ran);
        flag(second, timer);
        second.release();

        PunishmentManager third = punishments(2, "3:0 kick probe", "6:0 ban probe");
        for (int i = 0; i < 6; i++) flag(third, i % 2 == 0 ? sprint : timer);
        assertEquals(List.of("kick probe", "ban probe"), platform.ran);
    }

    @Test
    void theBanNeedsTheSecondCheckAfterADisconnectToo() {
        PunishmentManager first = punishments(2, "3:0 ban probe");
        for (int i = 0; i < 5; i++) flag(first, sprint);
        first.release();

        PunishmentManager second = punishments(2, "3:0 ban probe");
        flag(second, sprint);
        assertEquals(List.of(), platform.ran);
        flag(second, timer);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void builtInActionsIgnoreIt() {
        PunishmentManager punishments = punishments(2, "2:0 [alert]", "2:0 ban probe");
        flag(punishments, sprint);
        flag(punishments, sprint);
        verify(player, times(1)).sendMessage(any(Component.class));
        assertEquals(List.of(), platform.ran);
    }

    @Test
    void aRecurringCommandRunsOnceEnoughChecksFlaggedAndThenAtItsInterval() {
        PunishmentManager punishments = punishments(2, "2:3 kick %vl%");
        for (int i = 0; i < 6; i++) flag(punishments, sprint);
        assertEquals(List.of(), platform.ran);
        flag(punishments, timer);
        assertEquals(List.of("kick 1"), platform.ran);
        flag(punishments, sprint);
        assertEquals(List.of("kick 1", "kick 7"), platform.ran);
        for (int i = 0; i < 3; i++) flag(punishments, timer);
        assertEquals(List.of("kick 1", "kick 7", "kick 4"), platform.ran);
    }

    @Test
    void aCheckWhoseFlagsLeftTheWindowCountsNoMore() {
        PunishmentManager punishments = punishments(2, "3:0 ban probe");
        flag(punishments, timer);
        now += 200_000;
        flag(punishments, sprint);
        now += 101_000;
        for (int i = 0; i < 3; i++) flag(punishments, sprint);
        assertEquals(List.of(), platform.ran);
        flag(punishments, timer);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void flagsOfAWithheldCommandDoNotCountTowardIt() {
        PunishmentManager punishments = punishments(2, "2:0 ban probe");
        when(player.isImmune()).thenReturn(true);
        flag(punishments, timer);
        flag(punishments, sprint);
        when(player.isImmune()).thenReturn(false);

        for (int i = 0; i < 3; i++) flag(punishments, sprint);
        assertEquals(List.of(), platform.ran);
        flag(punishments, timer);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    /** Why staff's commands do not run for a player. */
    private enum Withheld {
        PAUSED,
        IMMUNE,
        OBSERVED;

        private void set(CultPlayer player, boolean on) {
            switch (this) {
                case PAUSED -> when(player.isPunishmentsPaused()).thenReturn(on);
                case IMMUNE -> when(player.isImmune()).thenReturn(on);
                case OBSERVED -> when(player.isObserveOnly()).thenReturn(on);
            }
        }
    }

    @ParameterizedTest
    @EnumSource
    void flagsOfOneCheckWhileTheCommandIsWithheldDoNotCountTowardItLater(Withheld why) {
        PunishmentManager punishments = punishments(2, "5:0 ban probe", "5:5 kick probe %vl%");
        why.set(player, true);
        for (int i = 0; i < 40; i++) flag(punishments, sprint);
        why.set(player, false);
        flag(punishments, timer);
        assertEquals(List.of(), platform.ran);

        for (int i = 0; i < 3; i++) flag(punishments, sprint);
        assertEquals(List.of(), platform.ran);
        flag(punishments, timer);
        assertEquals(List.of("ban probe", "kick probe 2"), platform.ran);
    }

    @Test
    void aWaitingCommandIsDroppedOnceItsFlagsComeFromTooFewChecks() {
        platform.reachable = false;
        PunishmentManager punishments = punishments(2, "2:0 ban probe");
        flag(punishments, timer);
        now += 200_000;
        flag(punishments, sprint);
        flag(punishments, sprint);

        now += 101_000;
        platform.reachable = true;
        punishments.deliverWaiting();
        assertEquals(List.of(), platform.ran);

        flag(punishments, timer);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void aFlagMayRenderItsVerboseOnlyWhereItMakesTheCommandDue() {
        PunishmentManager punishments = punishments(2, "2:0 ban probe %verbose%");
        flag(punishments, sprint);
        assertFalse(punishments.mayRenderVerbose(sprint, 5));
        assertTrue(punishments.mayRenderVerbose(timer, 1));

        PunishmentManager recurring = punishments(2, "2:1 kick probe %verbose%");
        flag(recurring, timer);
        assertFalse(recurring.mayRenderVerbose(timer, 1));
        assertTrue(recurring.mayRenderVerbose(sprint, 1));
        assertTrue(punishments(2, "2:0 [webhook]").mayRenderVerbose(sprint, 2));
    }

    @Test
    void checksWithOneNameAreOneCheck() {
        Check attack = new MultiActionsI(player);
        Check use = new MultiActionsJ(player);
        Check swing = new MultiActionsS(player);
        doReturn(List.of(attack, use, swing)).when(player).getChecks();

        PunishmentManager punishments = punishments(2, "Inventory", "2:0 ban probe");
        flag(punishments, attack);
        flag(punishments, use);
        assertEquals(List.of(), platform.ran);
        flag(punishments, swing);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void eachExactCloudCheckIsACheckOfItsOwn() {
        Check combat = new CloudCombat(player);
        Check automation = new CloudAutomation(player);
        doReturn(List.of(combat, automation)).when(player).getChecks();

        PunishmentManager punishments = punishments(2, "Cloud", "2:0 ban probe");
        flag(punishments, combat, "AimAssist 1");
        flag(punishments, combat, "aimassist 1");
        // May be AimAssist 1 as well.
        flag(punishments, combat, null);
        assertEquals(List.of(), platform.ran);
        flag(punishments, combat, "KillAura 2");
        assertEquals(List.of("ban probe"), platform.ran);

        PunishmentManager categories = punishments(2, "Cloud", "2:0 kick probe");
        flag(categories, combat, null);
        flag(categories, combat, null);
        assertEquals(List.of("ban probe"), platform.ran);
        flag(categories, automation, null);
        assertEquals(List.of("ban probe", "kick probe"), platform.ran);

        PunishmentManager moved = punishments(2, "Cloud", "2:0 warn probe");
        flag(moved, combat, "AimAssist 1");
        flag(moved, automation, "AimAssist 1");
        assertEquals(List.of("ban probe", "kick probe"), platform.ran);
    }

    static Stream<Object> unusable() {
        return Stream.of(0, -1, "2", 1.5, 5_000_000_000L, List.of(2), true);
    }

    /** As with a command that cannot be read, that group and every later one run nothing, and its checks still run. */
    @ParameterizedTest
    @MethodSource("unusable")
    void anUnusableValueIsAGroupThatCannotBeRead(Object minimum) {
        assertUnread(minimum);
    }

    @Test
    void anEmptyValueIsAGroupThatCannotBeRead() {
        assertUnread(null);
    }

    private void assertUnread(@Nullable Object minimum) {
        LinkedHashMap<String, Object> bad = group("SprintD", "1:0 ban probe");
        bad.put("minimum-checks", minimum);
        List<Object> groups = List.of(group("Timer", "2:0 kick probe"), bad, group("SprintD", "1:0 ban probe"));
        PunishmentRules rules = PunishmentRules.parse(groups);
        assertNotNull(rules.failure());
        assertTrue(
                rules.failure().getMessage().contains("minimum-checks"),
                rules.failure().getMessage());
        assertEquals(1, rules.groups().size());
        assertEquals(List.of("sprintd"), rules.unreadGroupSelectors());

        PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        punishments.reload(
                StampedConfig.of(Map.of("Punishments", groups, CheckNames.PUNISHMENTS_KEY, CheckNames.LATEST)));
        assertTrue(sprint.isEnabled());
        for (int i = 0; i < 2; i++) flag(punishments, sprint);
        assertEquals(List.of(), platform.ran);
        for (int i = 0; i < 2; i++) flag(punishments, timer);
        assertEquals(List.of("kick probe"), platform.ran);
    }

    @Test
    void withoutItOneCheckIsEnough() {
        PunishmentRules rules = PunishmentRules.parse(List.of(group("Timer", "2:0 kick probe")));
        assertEquals(1, rules.groups().getFirst().minimumChecks());
    }

    private Check check(String name) {
        Check check = new Check(
                player,
                CheckInfo.builder().name(name).stableKey("cult.test." + name).build()) {};
        Stream<Check> known = Stream.of(sprint, timer, check).filter(each -> each != null);
        doReturn(known.toList()).when(player).getChecks();
        return check;
    }

    /** A group of {@code checks}, or of the two checks here where a command stands in their place. */
    private PunishmentManager punishments(int minimum, String checks, String... commands) {
        boolean named = checks.indexOf(':') < 0;
        LinkedHashMap<String, Object> group = named
                ? group(checks, commands)
                : group(
                        "SprintD,Timer",
                        Stream.concat(Stream.of(checks), Stream.of(commands)).toArray(String[]::new));
        group.put("minimum-checks", minimum);
        Map<String, Object> config = new HashMap<>();
        config.put(CheckNames.PUNISHMENTS_KEY, CheckNames.LATEST);
        config.put("test-mode", true);
        config.put("alerts-format", "vl %vl%");
        config.put("Punishments", List.of(group));
        PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        punishments.reload(StampedConfig.of(config));
        return punishments;
    }

    private static LinkedHashMap<String, Object> group(String checks, String... commands) {
        return new LinkedHashMap<>(Map.of("checks", Arrays.asList(checks.split(",")), "commands", List.of(commands)));
    }

    private void flag(PunishmentManager punishments, Check check) {
        flag(punishments, check, null);
    }

    private void flag(PunishmentManager punishments, Check check, @Nullable String cloudCheck) {
        CloudCause cause = cloudCheck == null ? null : new CloudCause(cloudCheck, true);
        punishments.handleViolation(check, cause);
        punishments.handleAlert(player, () -> "verbose", () -> "verbose", check, cause);
    }
}
