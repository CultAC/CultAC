package ac.cult.cultac.checks.info;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.info.CheckPolicy.Handling;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckPolicyTest {
    private static final CheckCatalog.Entry SPRINT_D = CheckCatalog.find("SprintD");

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
