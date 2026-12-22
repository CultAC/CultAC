package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DiscordButtonsTest {
    private final String role = "123456789012345678";
    private final DiscordButtons bot = new DiscordButtons(null, "guild", "channel");
    private final DiscordButtons.Subject subject = new DiscordButtons.Subject(UUID.randomUUID(), "Steve", "Reach", 7);
    private final List<DiscordButtons.Button> buttons = DiscordButtons.compile(
            List.of(Map.of("label", "Kick", "permission", "staff", "action", "kick")),
            Map.of("staff", Map.of("roles", List.of(role), "actions", List.of("kick"))),
            Map.of("kick", "kick %player%"));

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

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

    private JsonObject interaction(String id) {
        var event = JsonParser.parseString("""
                {"type":3,"guild_id":"guild","channel_id":"channel","id":"1","token":"test","application_id":"2",
                 "member":{"user":{"id":"a"},"roles":["123456789012345678"]},"data":{}}
                """).getAsJsonObject();
        event.getAsJsonObject("data").addProperty("custom_id", id);
        return event;
    }

    private static HttpResponse<?> status(int code) {
        HttpResponse<?> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(code);
        return response;
    }

    @Test
    void aFailedCallbackReleasesBothConfirmationAndParentButAFailedEditKeepsTheOutcome() {
        var http = mock(HttpClient.class);
        var pending = new CompletableFuture<HttpResponse<?>>();
        doReturn(
                        pending,
                        CompletableFuture.completedFuture(status(204)),
                        CompletableFuture.completedFuture(status(503)))
                .when(http)
                .sendAsync(any(), any());
        var live = new DiscordButtons(http, "guild", "channel");
        var acknowledge = new DiscordButtons.Button("OK", "", 2, Set.of(role), "acknowledge", "", true);
        long now = System.currentTimeMillis();
        String root = id(live.controls(subject, List.of(acknowledge), false, now));
        String confirmation =
                id(live.decide(root, "guild", "channel", "a", Set.of(role), now).controls());

        live.interaction(interaction(confirmation));
        assertNull(live.decide(root, "guild", "channel", "b", Set.of(role), now).controls());
        pending.completeExceptionally(new java.net.http.HttpTimeoutException("timeout"));
        assertNotNull(
                live.decide(root, "guild", "channel", "b", Set.of(role), now).controls());
        live.interaction(interaction(confirmation));

        var retry = live.decide(confirmation, "guild", "channel", "a", Set.of(role), now);
        assertNull(retry.button());
        assertEquals("Acknowledged.", retry.reply());
        assertNull(live.decide(root, "guild", "channel", "b", Set.of(role), now).controls());
        verify(http, times(3)).sendAsync(any(), any());
    }

    @Test
    void callbackRejectionOrSynchronousFailureAllowsRetryWithoutConfirmation() {
        var http = mock(HttpClient.class);
        var rejected = CompletableFuture.completedFuture(status(429));
        doThrow(new IllegalStateException()).doReturn(rejected).when(http).sendAsync(any(), any());
        var live = new DiscordButtons(http, "guild", "channel");
        var button = new DiscordButtons.Button("OK", "", 2, Set.of(role), "acknowledge", "", false);
        long now = System.currentTimeMillis();
        String key = id(live.controls(subject, List.of(button), false, now));
        live.interaction(interaction(key));
        live.interaction(interaction(key));
        assertEquals(
                button,
                live.decide(key, "guild", "channel", "a", Set.of(role), now).button());
        verify(http, times(2)).sendAsync(any(), any());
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
