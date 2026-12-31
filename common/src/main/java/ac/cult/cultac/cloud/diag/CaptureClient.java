package ac.cult.cultac.cloud.diag;

import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudService;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.labels.LabelClient;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

/**
 * Requests to the intake service to capture a named player on demand, at {@code cloud.url} with {@code cloud.api-key}.
 * Every call runs once, off the calling thread, with timeouts. The key goes only into the {@code Authorization}
 * header; every answer has it masked before it is read, and it is never logged, shown or put in an error.
 */
public final class CaptureClient {
    public static final String PATH = "/api/v1/diag/capture";
    public static final int DEFAULT_MINUTES = 10;
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 60;
    /** The most characters of a reason sent. */
    public static final int MAX_REASON = 200;
    /** The most bytes of an answer read, whatever its status; past it the call fails. */
    static final int MAX_BODY = 64 << 10;
    /** The most live requests taken from one answer. */
    public static final int MAX_RESULTS = 50;
    /** The most characters of one field or service message shown. */
    public static final int MAX_FIELD = 160;

    /**
     * A finished call: the HTTP status and the body, the caller's key masked. {@code mask} masks it again in text
     * read out of the body, where JSON escapes can spell it differently.
     */
    public record Reply(int status, String body, UnaryOperator<String> mask) {
        public Reply(int status, String body) {
            this(status, body, UnaryOperator.identity());
        }

        public boolean ok() {
            return status >= 200 && status < 300;
        }

        /** What the service said in the body as one line, empty when it said nothing readable. */
        public String said() {
            return LogThrottle.oneLine(mask.apply(LabelClient.said(body)), MAX_FIELD);
        }

        public Started started() {
            return CaptureClient.started(body, mask);
        }

        public List<Live> live() {
            return CaptureClient.live(body, mask);
        }

        public List<String> activePlayers() {
            return CaptureClient.activePlayers(body, mask);
        }

        /** The {@code error} code of a JSON object answer, empty when it has none. */
        public String error() {
            JsonObject object = object(body);
            return object == null ? "" : text(object, "error", mask);
        }
    }

    /** A live request: the player's UUID as the service gave it, and the other fields as text, absent ones empty. */
    public record Live(
            String player,
            String until,
            String reason,
            String by,
            @Nullable Integer cutSeconds) {}

    /** A started request: when it ends, how often it cuts (0 for flags only), and the organization's live count. */
    public record Started(
            String until,
            @Nullable Integer cutSeconds,
            @Nullable Integer active) {}

    private final String base;
    private final String apiKey;
    /** The key as it appears inside a JSON string. */
    private final String writtenKey;

    private final HttpClient http;
    private final Executor executor;

    CaptureClient(String base, String apiKey, HttpClient http, Executor executor) {
        this.base = base;
        this.apiKey = apiKey;
        String written = new JsonPrimitive(apiKey).toString();
        this.writtenKey = written.substring(1, written.length() - 1);
        this.http = http;
        this.executor = executor;
    }

    /** The client for this server's cloud settings; null while the upload is not configured. */
    public static @Nullable CaptureClient configured() {
        CloudSettings settings = CloudService.settings();
        if (settings.url().isEmpty() || settings.apiKey().isEmpty()) return null;
        return new CaptureClient(settings.url(), settings.apiKey(), CloudHttp.HTTP, CloudHttp.CALLS);
    }

    /** Asks the service to capture {@code player} for {@code minutes}; {@code by} names the staff member. */
    public CompletableFuture<Reply> start(UUID player, int minutes, @Nullable String reason, String by) {
        JsonObject body = new JsonObject();
        body.addProperty("player", player.toString());
        body.addProperty("minutes", minutes);
        if (reason != null && !reason.isBlank()) {
            String trimmed = reason.strip();
            body.addProperty("reason", trimmed.length() > MAX_REASON ? trimmed.substring(0, MAX_REASON) : trimmed);
        }
        body.addProperty("by", by);
        return send(request(PATH).POST(HttpRequest.BodyPublishers.ofString(body.toString())));
    }

    /** The organization's live requests. */
    public CompletableFuture<Reply> list() {
        return send(request(PATH).GET());
    }

    /** Ends the live request for {@code player}. */
    public CompletableFuture<Reply> stop(UUID player) {
        return send(request(PATH + "/" + player).DELETE());
    }

    private HttpRequest.Builder request(String path) {
        return CloudHttp.request(base, path, apiKey);
    }

    private CompletableFuture<Reply> send(HttpRequest.Builder request) {
        return CloudHttp.send(http, executor, request, MAX_BODY)
                .thenApply(response -> new Reply(response.statusCode(), mask(response.body()), this::mask));
    }

    /** {@code text} with this client's key masked, as it is and as a JSON string writes it. */
    private String mask(String text) {
        if (text == null || apiKey.isEmpty()) return text == null ? "" : text;
        String masked = text.replace(apiKey, "<api-key>");
        return writtenKey.equals(apiKey) ? masked : masked.replace(writtenKey, "<api-key>");
    }

    /** The answer to a started request; fields the body lacks are empty or null. */
    public static Started started(String body) {
        return started(body, UnaryOperator.identity());
    }

    private static Started started(String body, UnaryOperator<String> mask) {
        JsonObject object = object(body);
        if (object == null) return new Started("", null, null);
        return new Started(text(object, "until", mask), number(object, "cutSeconds"), number(object, "active"));
    }

    /** The live requests in a list answer, at most {@link #MAX_RESULTS}: a list, or an object holding one. */
    public static List<Live> live(String body) {
        return live(body, UnaryOperator.identity());
    }

    private static List<Live> live(String body, UnaryOperator<String> mask) {
        List<Live> live = new ArrayList<>();
        JsonArray array = array(body, "captures", "requests", "active");
        if (array == null) return live;
        for (JsonElement item : array) {
            if (live.size() >= MAX_RESULTS) break;
            if (!item.isJsonObject()) continue;
            JsonObject request = item.getAsJsonObject();
            live.add(new Live(
                    text(request, "player", mask),
                    text(request, "until", mask),
                    text(request, "reason", mask),
                    text(request, "by", mask),
                    number(request, "cutSeconds")));
        }
        return live;
    }

    /** The players a 409 answer lists as the organization's live requests: UUIDs, or objects naming one. */
    public static List<String> activePlayers(String body) {
        return activePlayers(body, UnaryOperator.identity());
    }

    private static List<String> activePlayers(String body, UnaryOperator<String> mask) {
        List<String> players = new ArrayList<>();
        JsonArray array = array(body, "active");
        if (array == null) return players;
        for (JsonElement item : array) {
            if (players.size() >= MAX_RESULTS) break;
            if (item.isJsonPrimitive()) players.add(LogThrottle.oneLine(mask.apply(item.getAsString()), MAX_FIELD));
            else if (item.isJsonObject()) players.add(text(item.getAsJsonObject(), "player", mask));
        }
        return players;
    }

    private static @Nullable JsonObject object(String body) {
        try {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonParseException | IllegalStateException notJson) {
            return null;
        }
    }

    private static @Nullable JsonArray array(String body, String... wrappers) {
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (parsed.isJsonArray()) return parsed.getAsJsonArray();
            if (!parsed.isJsonObject()) return null;
            for (String wrapper : wrappers) {
                JsonElement inner = parsed.getAsJsonObject().get(wrapper);
                if (inner != null && inner.isJsonArray()) return inner.getAsJsonArray();
            }
            return null;
        } catch (JsonParseException | IllegalStateException notJson) {
            return null;
        }
    }

    private static String text(JsonObject object, String name, UnaryOperator<String> mask) {
        JsonElement value = object.get(name);
        if (value == null || value.isJsonNull()) return "";
        String text = value.isJsonPrimitive() ? value.getAsString() : value.toString();
        return LogThrottle.oneLine(mask.apply(text), MAX_FIELD);
    }

    private static @Nullable Integer number(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) return null;
        try {
            return value.getAsInt();
        } catch (NumberFormatException notAnInt) {
            return null;
        }
    }
}
