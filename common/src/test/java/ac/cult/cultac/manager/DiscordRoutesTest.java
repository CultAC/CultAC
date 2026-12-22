package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DiscordRoutesTest {
    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    @SuppressWarnings("unchecked")
    void editorBackupUsesOnlyTheLocalDestinationAndNoBotCredentials() {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(204);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (k, v) -> true));
        doReturn(CompletableFuture.completedFuture(response)).when(client).sendAsync(any(), any());
        var config = mock(ConfigManagerFileImpl.class);
        String url = "https://discord.com/api/webhooks/1/local";
        when(config.written("connections")).thenReturn(Map.of("staff", Map.of("type", "WEBHOOK", "url", url)));
        String json = """
                {"webhooks":["https://example.com/remote"],"messages":[{"data":{"content":"%player%"}},{"data":{"content":"two"}}]}
                """;
        String data = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(config.written("templates"))
                .thenReturn(Map.of(
                        "violation",
                        Map.of(
                                "connection",
                                "staff",
                                "format",
                                "DISCOHOOK",
                                "data",
                                "https://discohook.org/?data=" + data)));
        var routes = DiscordRoutes.load(config, null, true, client);
        var result = routes.send(
                "violation",
                new DiscordButtons.Subject(UUID.randomUUID(), "Test", "Reach", 1),
                t -> t.render(null, Map.of("%player%", "Test"), Map.of(), 'ˋ'),
                false);
        routes.tick();
        assertFalse(result.isDone());
        routes.tick();
        assertTrue(result.join());
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).sendAsync(requests.capture(), any());
        for (HttpRequest request : requests.getAllValues()) {
            assertEquals(URI.create(url), request.uri());
            assertEquals(
                    DiscordButtons.USER_AGENT,
                    request.headers().firstValue("User-Agent").orElseThrow());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
        }
        verify(client, never()).newWebSocketBuilder();
        routes.stop();
    }

    @Test
    @SuppressWarnings("unchecked")
    void botUsesFixedApiAndGatewayAndAnInvalidTemplateDoesNotBlockDelivery() {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (k, v) -> true));
        doReturn(CompletableFuture.completedFuture(response)).when(client).sendAsync(any(), any());
        var socket = mock(WebSocket.class);
        when(socket.sendText(any(), eq(true))).thenReturn(CompletableFuture.completedFuture(socket));
        var builder = mock(WebSocket.Builder.class, RETURNS_SELF);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenReturn(CompletableFuture.completedFuture(socket));

        var config = mock(ConfigManagerFileImpl.class);
        when(config.written("connections"))
                .thenReturn(Map.of(
                        "staff",
                        Map.of(
                                "type",
                                "BOT",
                                "token",
                                "test",
                                "guild-id",
                                "123456789012345678",
                                "channel-id",
                                "987654321098765432")));
        when(config.written("templates"))
                .thenReturn(Map.of(
                        "valid", Map.of("connection", "staff", "content", "Hello"),
                        "bad", Map.of("connection", "staff", "format", "DISCOHOOK", "data", "!!!")));
        var routes = DiscordRoutes.load(config, null, true, client);
        assertEquals(Set.of("valid"), routes.names());
        var result = routes.send(
                "valid",
                new DiscordButtons.Subject(UUID.randomUUID(), "Test", "Reach", 1),
                t -> t.render(null, Map.of(), Map.of(), 'ˋ'),
                false);
        routes.tick();
        assertTrue(result.join());
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).sendAsync(request.capture(), any());
        assertEquals(
                URI.create("https://discord.com/api/v10/channels/987654321098765432/messages"),
                request.getValue().uri());
        assertEquals(
                "Bot test",
                request.getValue().headers().firstValue("Authorization").orElseThrow());

        var listener = ArgumentCaptor.forClass(WebSocket.Listener.class);
        verify(builder).buildAsync(eq(URI.create("wss://gateway.discord.gg/?v=10&encoding=json")), listener.capture());
        var gateway = listener.getValue();
        gateway.onOpen(socket);
        gateway.onText(socket, "{\"op\":10,", false);
        gateway.onText(socket, "\"d\":{\"heartbeat_interval\":41000}}", true);
        var frame = ArgumentCaptor.forClass(CharSequence.class);
        verify(socket).sendText(frame.capture(), eq(true));
        var identify = JsonParser.parseString(frame.getValue().toString()).getAsJsonObject();
        assertEquals(2, identify.get("op").getAsInt());
        assertEquals(0, identify.getAsJsonObject("d").get("intents").getAsInt());
        gateway.onText(socket, "{\"op\":1}", true);
        verify(socket, times(2)).sendText(any(), eq(true));
        routes.stop();
        verify(socket).abort();
    }
}
