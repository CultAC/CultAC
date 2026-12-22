package ac.cult.cultac.manager;

import ac.cult.cultac.utils.anticheat.LogUtil;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/** Discord Gateway v10. Receives component interactions only, without privileged intents or a member cache. */
final class DiscordGateway {
    private static final String DEFAULT = "wss://gateway.discord.gg";
    private final HttpClient client;
    private final String token;
    private final Consumer<JsonObject> handler;
    private String gateway = DEFAULT;
    private String session;
    private long sequence = -1;
    private Listener current;
    private boolean stopped;
    private long retryAt = now();
    private int failures;

    DiscordGateway(HttpClient client, String token, Consumer<JsonObject> handler) {
        this.client = client;
        this.token = token;
        this.handler = handler;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    synchronized void tick() {
        if (stopped) return;
        long time = now();
        if (current == null) {
            if (time < retryAt) return;
            Listener listener = new Listener();
            current = listener;
            try {
                client.newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(URI.create(gateway + "/?v=10&encoding=json"), listener)
                        .whenComplete((socket, error) -> {
                            if (error != null) handleGatewayLoss(listener, 0);
                        });
            } catch (RuntimeException e) {
                handleGatewayLoss(listener, 0);
            }
        } else if (time >= current.nextBeat) {
            if (current.interval == 0 || current.waiting) handleGatewayLoss(current, 0);
            else current.heartbeat();
        }
    }

    synchronized void stop() {
        stopped = true;
        if (current != null && current.socket != null) current.socket.abort();
        current = null;
    }

    private synchronized void handleGatewayLoss(Listener source, int code) {
        if (source != current) return;
        current = null;
        if (source.socket != null) source.socket.abort();
        if (Set.of(4004, 4010, 4011, 4012, 4013, 4014).contains(code)) {
            stopped = true;
            LogUtil.warn("Discord bot login rejected (" + code + "). Check bot settings and reload.");
            return;
        }
        if (code == 4007 || code == 4009 || failures >= 3) {
            session = null;
            sequence = -1;
            gateway = DEFAULT;
        }
        retryAt = now() + Math.min(60_000L, 5500L << Math.min(4, failures++));
        if (failures == 1) LogUtil.warn("Discord gateway disconnected (" + code + "). Reconnecting.");
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();
        private WebSocket socket;
        private long interval;
        private long nextBeat = now() + 20_000;
        private boolean waiting;
        private CompletableFuture<?> writes = CompletableFuture.completedFuture(null);

        @Override
        public void onOpen(WebSocket ws) {
            synchronized (DiscordGateway.this) {
                if (this != current) {
                    ws.abort();
                    return;
                }
                socket = ws;
                ws.request(1);
            }
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            synchronized (DiscordGateway.this) {
                if (this != current) return null;
                try {
                    if (data.length() + text.length() > 2_000_000) throw new IllegalArgumentException();
                    text.append(data);
                    if (last) {
                        JsonObject event =
                                JsonParser.parseString(text.toString()).getAsJsonObject();
                        text.setLength(0);
                        receive(event);
                    }
                    ws.request(1);
                } catch (RuntimeException badFrame) {
                    handleGatewayLoss(this, 0);
                }
            }
            return null;
        }

        private void send(JsonObject frame) {
            writes = writes.thenCompose(v -> socket.sendText(frame.toString(), true))
                    .whenComplete((ignored, error) -> {
                        if (error != null) handleGatewayLoss(this, 0);
                    });
        }

        private void heartbeat() {
            JsonObject frame = new JsonObject();
            frame.addProperty("op", 1);
            if (sequence < 0) frame.add("d", JsonNull.INSTANCE);
            else frame.addProperty("d", sequence);
            waiting = true;
            nextBeat = now() + interval;
            send(frame);
        }

        private void receive(JsonObject event) {
            if (event.has("s") && !event.get("s").isJsonNull())
                sequence = event.get("s").getAsLong();
            switch (event.get("op").getAsInt()) {
                case 10 -> {
                    interval =
                            event.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
                    nextBeat = now() + ThreadLocalRandom.current().nextLong(interval);
                    JsonObject auth = new JsonObject();
                    JsonObject params = new JsonObject();
                    params.addProperty("token", token);
                    if (session == null) {
                        auth.addProperty("op", 2);
                        params.addProperty("intents", 0);
                        JsonObject properties = new JsonObject();
                        properties.addProperty("os", System.getProperty("os.name"));
                        properties.addProperty("browser", "CultAC");
                        properties.addProperty("device", "CultAC");
                        params.add("properties", properties);
                    } else {
                        auth.addProperty("op", 6);
                        params.addProperty("session_id", session);
                        params.addProperty("seq", sequence);
                    }
                    auth.add("d", params);
                    send(auth);
                }
                case 1 -> heartbeat();
                case 11 -> waiting = false;
                case 7 -> handleGatewayLoss(this, 0);
                case 9 -> handleGatewayLoss(this, event.get("d").getAsBoolean() ? 0 : 4009);
                case 0 -> {
                    String type = event.get("t").getAsString();
                    JsonObject data = event.getAsJsonObject("d");
                    if (type.equals("READY")) {
                        session = data.get("session_id").getAsString();
                        String resume = data.get("resume_gateway_url").getAsString();
                        if (resume.matches("wss://[a-zA-Z0-9.-]+\\.discord\\.gg")) gateway = resume;
                        failures = 0;
                        LogUtil.info("CultAC Discord buttons connected.");
                    } else if (type.equals("RESUMED")) failures = 0;
                    else if (type.equals("INTERACTION_CREATE")) handler.accept(data);
                }
                default -> {}
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            handleGatewayLoss(this, code);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            handleGatewayLoss(this, 0);
        }
    }
}
