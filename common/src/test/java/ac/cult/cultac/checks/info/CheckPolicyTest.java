package ac.cult.cultac.checks.info;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.info.CheckPolicy.Action;
import ac.cult.cultac.checks.info.CheckPolicy.Handling;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CheckPolicyTest {
    private static final CheckCatalog.Entry SPRINT_B = CheckCatalog.find("SprintB");
    private static final CheckCatalog.Entry SPRINT_D = CheckCatalog.find("SprintD");
    private static final CheckCatalog.Entry KEEP_SPRINT = CheckCatalog.find("KeepSprint");
    private static final CheckCatalog.Entry ANTI_KB = CheckCatalog.find("AntiKB");
    private static final CheckCatalog.Entry BAD_PACKETS_A = CheckCatalog.find("BadPacketsA");
    private static final CheckCatalog.Entry BAD_PACKETS_V = CheckCatalog.find("BadPacketsV");
    private static final CheckCatalog.Entry TIMER = CheckCatalog.find("Timer");

    @Test
    void aSelectorMatchesEveryCheckWhoseNameContainsIt() {
        CheckPolicy policy = policy(group(List.of("Sprint"), "5:5 [alert]"));
        assertEquals(Handling.ALERTS, handling(policy, SPRINT_D));
        assertEquals(Handling.ALERTS, handling(policy, KEEP_SPRINT));
        assertEquals(Handling.NONE, handling(policy, BAD_PACKETS_A));
    }

    @Test
    void aSelectorMatchesTheNamesOfTheVersionPunishmentsYmlIsWrittenIn() {
        CheckCatalog.Entry attack = CheckCatalog.find("AttackEntityVisibility");
        CheckCatalog.Entry players = CheckCatalog.find("InteractPlayerVisibility");
        CheckCatalog.Entry entities = CheckCatalog.find("InteractEntityVisibility");
        List<Object> written =
                List.of(group(List.of("AttackMobVisibility", "InteractEntityVisibility"), "5:5 [alert]"));
        List<Object> rewritten =
                List.of(group(List.of("AttackEntityVisibility", "InteractEntityVisibility"), "5:5 [alert]"));

        CheckPolicy first = CheckPolicy.parse(written, 1);
        assertEquals(Handling.ALERTS, handling(first, attack));
        // One check up to name version 1: its old name still selects both halves.
        assertEquals(Handling.ALERTS, handling(first, players));
        assertEquals(Handling.ALERTS, handling(first, entities));
        assertEquals(Handling.NONE, handling(CheckPolicy.parse(rewritten, 1), attack));

        CheckPolicy second = CheckPolicy.parse(rewritten, 2);
        assertEquals(Handling.ALERTS, handling(second, attack));
        assertEquals(Handling.NONE, handling(second, players));
        assertEquals(Handling.ALERTS, handling(second, entities));
        assertEquals(Handling.NONE, handling(CheckPolicy.parse(written, 2), attack));
    }

    @Test
    void aSelectorMatchesTheAltNameToo() {
        assertEquals(Handling.ALERTS, handling(policy(group(List.of("AntiKnockback"), "5:5 [alert]")), ANTI_KB));
    }

    @Test
    void unknownMatchesCheckDataChecksWithoutAnAltName() {
        // @CheckData reports a missing alt name as "UNKNOWN"; CheckInfo checks like Timer report null.
        CheckPolicy policy = policy(group(List.of("unknown"), "5:5 [alert]"));
        assertEquals(Handling.ALERTS, handling(policy, SPRINT_D));
        assertEquals(Handling.NONE, handling(policy, TIMER));
    }

    @Test
    void anExcludedCheckIsLeftOut() {
        CheckPolicy policy = policy(group(List.of("BadPackets", "!BadPacketsV"), "20:20 [alert]"));
        assertEquals(Handling.ALERTS, handling(policy, BAD_PACKETS_A));
        assertEquals(Handling.NONE, handling(policy, BAD_PACKETS_V));
    }

    @Test
    void anEntryForExactlyOneCheckLeavesTheOthersWithThatNameInTheirsAlone() {
        CheckCatalog.Entry java = CheckCatalog.find("PlayerReach");
        CheckCatalog.Entry bedrock = CheckCatalog.find("bPlayerReach");
        CheckPolicy one = policy(group(List.of("=PlayerReach"), "5:5 [alert]"));
        assertEquals(Handling.ALERTS, handling(one, java));
        assertEquals(Handling.NONE, handling(one, bedrock));
        CheckPolicy others = policy(group(List.of("Reach", "!=PlayerReach"), "5:5 [alert]"));
        assertEquals(Handling.NONE, handling(others, java));
        assertEquals(Handling.ALERTS, handling(others, bedrock));
    }

    @Test
    void everyKindOfCommandIsReadWithItsThreshold() {
        LinkedHashMap<String, Object> group = group(
                List.of("Sprint"),
                "10:5 [alert]",
                "5:5 [alert]",
                "1:1 [log]",
                "20:20 [webhook]",
                "40:0 ban %player% cheating",
                "30:10 /Kick %player%");
        CheckPolicy.Status status = policy(group).status(SPRINT_D);
        assertEquals(Handling.AUTOMATIC, status.handling(true));
        assertEquals(5, status.alertAt());
        assertTrue(status.recorded());
        assertTrue(status.webhook());
        assertEquals(List.of(new Action("/ban", 40, true), new Action("/kick", 30, false)), status.actions());
    }

    @Test
    void aProxyAlertIsAStaffAlert() {
        CheckPolicy.Status status =
                policy(group(List.of("Sprint"), "8:8 [proxy]")).status(SPRINT_D);
        assertEquals(Handling.ALERTS, status.handling(true));
        assertEquals(8, status.alertAt());
    }

    @Test
    void aNamedFormatAlertIsAStaffAlert() {
        CheckPolicy.Status status = policy(
                        group(List.of("Sprint"), "3:0 [alert:alerts-format-suspected]", "6:0 [alert:]"))
                .status(SPRINT_D);
        assertEquals(Handling.ALERTS, status.handling(true));
        assertEquals(3, status.alertAt());
        assertTrue(status.actions().isEmpty());
    }

    @Test
    void logOrWebhookAloneIsRecorded() {
        CheckPolicy.Status logged =
                policy(group(List.of("Sprint"), "1:1 [log]")).status(SPRINT_D);
        assertEquals(Handling.RECORDED, logged.handling(true));
        assertNull(logged.alertAt());
        CheckPolicy.Status webhook =
                policy(group(List.of("Sprint"), "1:1 [webhook]")).status(SPRINT_D);
        assertEquals(Handling.RECORDED, webhook.handling(true));
        assertFalse(webhook.recorded());
    }

    @Test
    void aGroupWithoutCommandsDoesNothing() {
        assertEquals(Handling.NONE, handling(policy(group(List.of("Sprint"))), SPRINT_D));
    }

    @Test
    void aCheckThatIsNotRunningIsOffEvenWithABan() {
        CheckPolicy policy = policy(group(List.of("Sprint"), "1:0 ban %player%"));
        assertEquals(Handling.OFF, policy.status(SPRINT_B).handling(false));
    }

    @ParameterizedTest
    @MethodSource("unloadableGroups")
    void loadingStopsAtTheFirstBadGroup(Object bad) {
        CheckPolicy policy =
                policy(group(List.of("BadPackets"), "5:5 [alert]"), bad, group(List.of("SprintD"), "5:5 [alert]"));
        assertEquals(Handling.ALERTS, handling(policy, BAD_PACKETS_A));
        assertEquals(Handling.NONE, handling(policy, KEEP_SPRINT));
        assertEquals(Handling.NONE, handling(policy, SPRINT_D));
    }

    static List<Object> unloadableGroups() {
        LinkedHashMap<String, Object> quotedWindow = group(List.of("KeepSprint"), "5:5 [alert]");
        quotedWindow.put("remove-violations-after", "300");
        return List.of(
                group(List.of("KeepSprint"), "not a command"),
                quotedWindow,
                "BadPackets",
                group(List.of(7), "5:5 [alert]"));
    }

    @Test
    void formattingInACommandNameIsDropped() {
        CheckPolicy policy = policy(group(List.of("Sprint"), "5:0 &cb<red>an %player%"));
        assertEquals(List.of(new Action("/cbredan", 5, false)), policy.status(SPRINT_D).actions());
    }

    @Test
    void experimentalCloudInfoOnlyShowsBuiltInActions() {
        CheckPolicy policy = policy(group(List.of("Cloud"), "1:1 [alert]", "1:1 [log]", "2:0 ban %player%"));
        for (String category : List.of("Combat", "Automation", "Client", "Exploit")) {
            assertEquals(Handling.AUTOMATIC, handling(policy, CheckCatalog.find("Cloud" + category)));
            CheckPolicy.Status status = policy.status(CheckCatalog.find("Cloud" + category + "Experimental"));
            assertEquals(Handling.ALERTS, status.handling(true));
            assertEquals(1, status.alertAt());
            assertTrue(status.recorded());
            assertTrue(status.actions().isEmpty());
        }
    }

    @Test
    void aBanMarkerIsNotShownAsTheCommand() {
        CheckPolicy policy = policy(group(List.of("Sprint"), "5:0 [ban] moderate remove %player%"));
        assertEquals(List.of(new Action("/moderate", 5, true)), policy.status(SPRINT_D).actions());
    }

    private static CheckPolicy policy(Object... groups) {
        return CheckPolicy.parse(List.of(groups));
    }

    private static Handling handling(CheckPolicy policy, CheckCatalog.Entry check) {
        return policy.status(check).handling(true);
    }

    private static LinkedHashMap<String, Object> group(List<?> checks, String... commands) {
        return new LinkedHashMap<>(Map.of("checks", checks, "commands", List.of(commands)));
    }
}
