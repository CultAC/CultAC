package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiscordActionsTest {
    @Test
    void cooldownSeparatesPlayersChecksAndEscalations() {
        DiscordCooldown manager = new DiscordCooldown(5);
        UUID id = UUID.randomUUID();
        assertTrue(manager.allow(id, "Reach", false, 0));
        assertFalse(manager.allow(id, "Reach", false, 4999));
        assertTrue(manager.allow(id, "Reach", true, 4999));
        assertTrue(manager.allow(id, "Timer", false, 4999));
        assertTrue(manager.allow(UUID.randomUUID(), "Reach", false, 4999));
        assertTrue(manager.allow(id, "Reach", false, 5000));
        assertTrue(new DiscordCooldown(0).allow(id, "Reach", false, 5001));
    }

    @Test
    void mentionsOnlyAllowTheConfiguredRole() {
        WebhookMessage message = new WebhookMessage().content("@everyone <@123>");
        var mentions = message.toJson().getAsJsonObject("allowed_mentions");
        assertTrue(mentions.getAsJsonArray("parse").isEmpty());
        assertFalse(mentions.has("roles"));
        assertFalse(message.allowedRole("bad")
                .toJson()
                .getAsJsonObject("allowed_mentions")
                .has("roles"));
        String role = "123456789012345678";
        var allowed = message.allowedRole(role).toJson().getAsJsonObject("allowed_mentions");
        assertEquals(role, allowed.getAsJsonArray("roles").get(0).getAsString());
    }
}
