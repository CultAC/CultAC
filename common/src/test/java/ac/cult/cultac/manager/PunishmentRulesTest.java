package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PunishmentRulesTest {
    @Test
    void readsEachGroupsSelectorsCommandsAndExpiry() {
        PunishmentRules rules = PunishmentRules.parse(List.of(
                group(List.of("Alpha", "!AlphaB"), List.of("2:3 [alert]", "4:0 say %player%"), 60),
                group(List.of("Beta"), List.of(), null)));

        assertNull(rules.failure());
        assertEquals(List.of(), rules.unreadGroupSelectors());
        PunishmentRules.Group first = rules.groups().getFirst();
        assertEquals(List.of("alpha", "!alphab"), first.selectors());
        assertEquals(
                List.of(
                        new PunishmentRules.Command(2, 3, "[alert]"),
                        new PunishmentRules.Command(4, 0, "say %player%")),
                first.commands());
        assertEquals(60, first.removeViolationsAfter());
        assertEquals(300, rules.groups().get(1).removeViolationsAfter());
    }

    /** A build from before these entries reads the older files as if nobody had written them, and so does this one. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    void entriesForOneCheckMeanSomethingOnlyInAFileThatMayHaveThem(int nameVersion) {
        Map<String, Object> minimum = group(List.of("Alpha"), List.of("1:0 ban %player%"), 60);
        minimum.put("minimum-checks", 2);
        List<Object> groups = List.of(
                group(List.of("=Alpha", "=cloud:AimAssist 1", "!Beta"), List.of("1:0 ban %player%"), null),
                group(List.of("Alpha", "!=AlphaB"), List.of("1:0 ban %player%", "1:1 [alert]"), null),
                group(List.of("Cloud", "!=cloud:AimAssist 1"), List.of("1:0 ban %player%"), null),
                minimum,
                group(List.of("Gamma"), List.of("1:0 kick %player%"), null));
        PunishmentRules rules = PunishmentRules.parse(groups, nameVersion);
        assertNull(rules.failure());
        List<Integer> commands =
                rules.groups().stream().map(group -> group.commands().size()).toList();
        assertEquals(List.of(1, 2, 1, 1, 1), commands);
        PunishmentRules.Group excluding = rules.groups().get(1);
        PunishmentRules.Group cloud = rules.groups().get(2);
        assertEquals(List.of("alpha", "!=alphab"), excluding.selectors());
        boolean exact = nameVersion == 5;
        assertEquals(exact ? 2 : 1, rules.groups().get(3).minimumChecks());
        assertEquals(exact, rules.groups().getFirst().holds("alpha", null));
        assertEquals(!exact, excluding.holds("alphab", null));
        assertTrue(excluding.holds("alphabet", null));
        assertEquals(!exact, cloud.holds("cloudcombat", null, "aimassist 1"));
        assertEquals(exact, rules.groups().getFirst().holdsExactCloudChecks());
        assertEquals(exact, rules.groups().getFirst().holds("cloudcombat", null, "aimassist 1"));
        assertEquals(exact, rules.groups().getFirst().namesCloudCheck("aimassist 1"));
        for (PunishmentRules.Group group : List.of(rules.groups().getFirst(), excluding, cloud))
            assertEquals(exact, group.exact());
        assertFalse(rules.groups().getLast().exact(), "it is the same group in every version");
        minimum.put("minimum-checks", "many");
        assertEquals(!exact, PunishmentRules.parse(groups, nameVersion).failure() == null);
    }

    @Test
    void aNamedFormatAlertIsReadAsWrittenAndNamesItsKey() {
        PunishmentRules rules = PunishmentRules.parse(List.of(group(
                List.of("Alpha"),
                List.of("1:0 [alert:alerts-format-suspected]", "5:5 [alert]", "2:0 [alert:]"),
                null)));

        assertNull(rules.failure());
        assertEquals(
                List.of(
                        new PunishmentRules.Command(1, 0, "[alert:alerts-format-suspected]"),
                        new PunishmentRules.Command(5, 5, "[alert]"),
                        new PunishmentRules.Command(2, 0, "[alert:]")),
                rules.groups().getFirst().commands());
        assertEquals("alerts-format-suspected", PunishmentRules.alertKey("[alert:alerts-format-suspected]"));
        assertEquals("", PunishmentRules.alertKey("[alert:]"));
        assertNull(PunishmentRules.alertKey("[alert]"));
        assertNull(PunishmentRules.alertKey("say [alert:x]"));
        assertTrue(PunishmentRules.isAlert("[alert:x]"));
        assertTrue(PunishmentRules.isAlert("[alert]"));
        assertFalse(PunishmentRules.isAlert("[proxy]"));
    }

    @Test
    void matchesByNameOrAlternativeNameMinusExclusions() {
        List<String> selectors = List.of("alpha", "!alphab");
        assertTrue(PunishmentRules.holds(selectors, "alphaa", null));
        assertFalse(PunishmentRules.holds(selectors, "alphab", null));
        assertTrue(PunishmentRules.holds(List.of("gamma"), "other", "gammaa"));
        assertFalse(PunishmentRules.holds(selectors, null, "alpha"));
    }

    @Test
    void anEntryAfterAnEqualsSignMatchesOnlyThatWholeName() {
        List<String> selectors = PunishmentRules.parse(List.of(group(List.of("=PlayerReach"), List.of(), null)))
                .groups()
                .getFirst()
                .selectors();
        assertTrue(PunishmentRules.holds(selectors, "playerreach", null));
        assertFalse(PunishmentRules.holds(selectors, "bplayerreach", null));
        assertFalse(PunishmentRules.holds(selectors, "playerreachb", null));
        assertFalse(PunishmentRules.holds(selectors, "other", "playerreach"));
        assertFalse(PunishmentRules.holds(List.of("reach", "!=playerreach"), "playerreach", null));
        assertTrue(PunishmentRules.holds(List.of("reach", "!=playerreach"), "bplayerreach", null));
        assertFalse(PunishmentRules.holds(List.of("="), "playerreach", null));
    }

    @Test
    void anExclusionOfExactlyOneCheckRemovesItHoweverOftenItIsSelected() {
        List<String> selectors = List.of("player", "reach", "!=playerreach");
        assertFalse(PunishmentRules.holds(selectors, "playerreach", null));
        assertTrue(PunishmentRules.holds(selectors, "bplayerreach", null));
        assertTrue(PunishmentRules.holds(selectors, "entityreach", "playerreach"));
        assertFalse(PunishmentRules.holds(List.of("!=playerreach", "=playerreach"), "playerreach", null));
    }

    @Test
    void anEntryForExactlyOneCloudCheckMatchesOnlyFlagsOfIt() {
        PunishmentRules.Group group = PunishmentRules.parse(
                        List.of(group(List.of("=cloud:AimAssist 1", "Timer"), List.of(), null)))
                .groups()
                .getFirst();
        assertTrue(group.holdsExactCloudChecks());
        assertTrue(group.holds("cloudcombat", "unknown", "aimassist 1"));
        assertFalse(group.holds("cloudcombat", "unknown", "aimassist 11"));
        assertFalse(group.holds("cloudcombat", "unknown", null));
        assertFalse(group.holds("cloudcombat", "unknown"));
        assertFalse(group.holds("cloud:aimassist 1", null));
        assertTrue(group.holds("timer", null));

        PunishmentRules.Group rest = PunishmentRules.parse(
                        List.of(group(List.of("Cloud", "!=cloud:AimAssist 1"), List.of(), null)))
                .groups()
                .getFirst();
        assertFalse(rest.holdsExactCloudChecks());
        assertTrue(rest.holds("cloudcombat", "unknown"));
        assertTrue(rest.holds("cloudcombat", "unknown", "killaura 2"));
        assertFalse(rest.holds("cloudcombat", "unknown", "aimassist 1"));
    }

    @Test
    void anExclusionRemovesOneMatchAfterEachSelector() {
        assertFalse(PunishmentRules.holds(List.of("!alpha", "alpha"), "alpha", null));
        assertFalse(PunishmentRules.holds(List.of("!alpha", "alpha", "alph"), "alpha", null));
        assertTrue(PunishmentRules.holds(List.of("alpha", "alph", "!alpha"), "alpha", null));
    }

    @Test
    void keepsTheGroupsBeforeAnUnreadableOne() {
        PunishmentRules rules = PunishmentRules.parse(List.of(
                group(List.of("Alpha"), List.of("1:1 [log]"), null),
                group(List.of("Beta"), List.of("not a command"), null),
                group(List.of("Gamma"), List.of("1:1 [log]"), null)));

        assertNotNull(rules.failure());
        assertEquals(1, rules.groups().size());
        assertEquals(List.of("beta"), rules.unreadGroupSelectors());
    }

    private static LinkedHashMap<String, Object> group(List<String> checks, List<String> commands, Integer expiry) {
        LinkedHashMap<String, Object> group = new LinkedHashMap<>(Map.of("checks", checks, "commands", commands));
        if (expiry != null) group.put("remove-violations-after", expiry);
        return group;
    }
}
