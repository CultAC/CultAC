package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import java.util.*;
import org.junit.jupiter.api.Test;

class DiscordButtonsTest {
    private final String role = "123456789012345678";
    private final DiscordButtons bot = new DiscordButtons(null, "guild", "channel");
    private final DiscordButtons.Subject subject = new DiscordButtons.Subject(UUID.randomUUID(), "Steve", "Reach", 7);
    private final List<DiscordButtons.Button> buttons = DiscordButtons.compile(
            List.of(Map.of("label", "Kick", "permission", "staff", "action", "kick")),
            Map.of("staff", Map.of("roles", List.of(role), "actions", List.of("kick"))),
            Map.of("kick", "kick %player%"));

    private String id(JsonArray rows) {
        return rows.get(0)
                .getAsJsonObject()
                .getAsJsonArray("components")
                .get(0)
                .getAsJsonObject()
                .get("custom_id")
                .getAsString();
    }

    private DiscordButtons.Decision click(String id, String actor, long time) {
        return bot.decide(id, "guild", "channel", actor, Set.of(role), time);
    }

    @Test
    void requiresMatchingGuildChannelAndRoleThenSingleUseConfirmationFromSameActor() {
        String id = id(bot.controls(subject, buttons, false, 0));
        assertNull(bot.decide(id, "wrong", "channel", "a", Set.of(role), 1).controls());
        assertNull(bot.decide(id, "guild", "wrong", "a", Set.of(role), 1).controls());
        assertNull(bot.decide(id, "guild", "channel", "a", Set.of(), 1).controls());
        String confirm = id(click(id, "a", 1).controls());
        String other = id(click(id, "b", 1).controls());
        assertNull(click(confirm, "b", 2).button());
        assertNull(bot.decide(confirm, "guild", "channel", "a", Set.of(), 2).button());
        assertEquals(subject, click(confirm, "a", 3).subject());
        assertNull(click(confirm, "a", 4).button());
        assertNull(click(other, "b", 4).button());
        assertNull(click(id, "a", 4).controls());
    }

    @Test
    void testsAndExpiredOrStoppedCardsCannotDispatch() {
        assertNull(click(id(bot.controls(subject, buttons, true, 0)), "a", 1).controls());
        String id = id(bot.controls(subject, buttons, false, 0));
        String confirm = id(click(id, "a", 1).controls());
        assertNull(click(confirm, "a", 30001).button());
        assertNull(click(id, "a", 900000).controls());
        bot.stop();
        assertNull(click(id, "a", 10).controls());
    }

    @Test
    void permissionMustExplicitlyAllowAction() {
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordButtons.compile(
                        List.of(Map.of("label", "Kick", "permission", "staff", "action", "kick")),
                        Map.of("staff", Map.of("roles", List.of(role), "actions", List.of("profile"))),
                        Map.of("kick", "kick %player%")));
    }
}
