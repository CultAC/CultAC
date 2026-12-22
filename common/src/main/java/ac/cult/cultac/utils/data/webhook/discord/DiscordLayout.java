package ac.cult.cultac.utils.data.webhook.discord;

import com.google.gson.*;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

/** A Discohook backup contains editor state in addition to messages. Only compile known presentation fields. */
public final class DiscordLayout {
    private static final Gson GSON = new Gson();
    private static final int MAX_INPUT = 512 * 1024;
    private final List<Node> messages;

    private interface Node {
        JsonElement render(Function<CompiledDiscordTemplate, String> resolve, Budget budget);
    }

    private static final class Budget {
        int remaining = 6000;
    }

    private DiscordLayout(List<Node> messages) {
        this.messages = List.copyOf(messages);
    }

    public static DiscordLayout compile(String format, Object data) {
        JsonElement source = switch (format.toUpperCase(Locale.ROOT)) {
            case "YAML" -> GSON.toJsonTree(data);
            case "JSON" -> parse(data.toString());
            case "DISCOHOOK" -> parse(decode(data.toString().strip()));
            default -> throw new IllegalArgumentException("Unknown Discord format");
        };
        if (source.isJsonObject() && source.getAsJsonObject().has("messages"))
            source = source.getAsJsonObject().get("messages");
        List<Node> messages = new ArrayList<>();
        if (source.isJsonArray()) {
            for (JsonElement item : source.getAsJsonArray()) {
                if (messages.size() >= 10) throw new IllegalArgumentException("Too many messages");
                messages.add(message(item.getAsJsonObject()));
            }
        } else messages.add(message(source.getAsJsonObject()));
        if (messages.isEmpty()) throw new IllegalArgumentException("No messages");
        return new DiscordLayout(messages);
    }

    private static JsonElement parse(String s) {
        if (s.length() > MAX_INPUT) throw new IllegalArgumentException("Template too large");
        return JsonParser.parseString(s);
    }

    private static String decode(String input) {
        if (input.length() > MAX_INPUT) throw new IllegalArgumentException("Template too large");
        if (input.startsWith("https://")) {
            URI uri = URI.create(input);
            if (!Set.of("discohook.org", "discohook.app").contains(uri.getHost()) || uri.getRawQuery() == null)
                throw new IllegalArgumentException("Expected Discohook editor URL");
            input = Arrays.stream(uri.getRawQuery().split("&"))
                    .filter(param -> param.startsWith("data="))
                    .findFirst()
                    .orElseThrow()
                    .substring(5);
            input = URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8);
        }
        byte[] bytes = Base64.getUrlDecoder().decode(input.replace('+', '-').replace('/', '_'));
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid UTF-8");
        }
    }

    public List<JsonObject> render(Function<CompiledDiscordTemplate, String> resolve, boolean bot, String allowedRole) {
        List<JsonObject> results = new ArrayList<>();
        for (Node node : messages) {
            JsonObject result = node.render(resolve, new Budget()).getAsJsonObject();
            if (bot) {
                result.remove("username");
                result.remove("avatar_url");
            }
            if (!result.has("content") && !result.has("embeds")) throw new IllegalArgumentException("Empty message");
            result.add("allowed_mentions", WebhookMessage.mentions(allowedRole));
            results.add(result);
        }
        return results;
    }

    private static Node message(JsonObject object) {
        JsonObject raw = object.has("data") ? object.getAsJsonObject("data") : object;
        if (raw.has("attachments")
                && !raw.get("attachments").isJsonNull()
                && raw.getAsJsonArray("attachments").size() > 0)
            throw new IllegalArgumentException("Use hosted images");
        Map<String, Node> parts = new LinkedHashMap<>();
        text(parts, raw, "content", 2000, false, false);
        text(parts, raw, "username", 80, false, false);
        url(parts, raw, "avatar_url");
        if (raw.has("embed")) parts.put("embeds", array(List.of(embed(raw.getAsJsonObject("embed")))));
        collection(parts, raw, "embeds", 10, DiscordLayout::embed);
        if (!parts.containsKey("content") && !parts.containsKey("embeds"))
            throw new IllegalArgumentException("No content or embeds");
        return object(parts);
    }

    private static Node embed(JsonObject raw) {
        Map<String, Node> parts = new LinkedHashMap<>();
        text(parts, raw, "title", 256, true, false);
        text(parts, raw, "description", 4096, true, false);
        url(parts, raw, "url");
        if (present(raw, "color")) {
            String color = raw.get("color").getAsString();
            int rgb = color.startsWith("#") ? Integer.parseInt(color.substring(1), 16) : Integer.parseInt(color);
            if (rgb < 0 || rgb > 0xFFFFFF) throw new IllegalArgumentException("Invalid RGB");
            parts.put("color", (r, b) -> new JsonPrimitive(rgb));
        }
        if (present(raw, "timestamp")) {
            String time = raw.get("timestamp").getAsString();
            if (time.equals("true"))
                parts.put("timestamp", (r, b) -> new JsonPrimitive(Instant.now().toString()));
            else if (!time.equals("false")) {
                Instant stamp = Instant.parse(time);
                parts.put("timestamp", (r, b) -> new JsonPrimitive(stamp.toString()));
            }
        }
        for (String key : List.of("author", "footer", "thumbnail", "image")) {
            if (!present(raw, key)) continue;
            Map<String, Node> sub = new LinkedHashMap<>();
            JsonObject child = raw.getAsJsonObject(key);
            if (key.equals("footer")) text(sub, child, "text", 2048, true, true);
            if (key.equals("author")) text(sub, child, "name", 256, true, true);
            if (!key.equals("footer")) url(sub, child, "url");
            if (key.equals("footer") || key.equals("author")) url(sub, child, "icon_url");
            if (!sub.isEmpty()) parts.put(key, object(sub));
        }
        collection(parts, raw, "fields", 25, field -> {
            Map<String, Node> values = new LinkedHashMap<>();
            text(values, field, "name", 256, true, true);
            text(values, field, "value", 1024, true, true);
            if (present(field, "inline") && field.get("inline").getAsBoolean())
                values.put("inline", (r, b) -> new JsonPrimitive(true));
            return object(values);
        });
        if (parts.isEmpty()) throw new IllegalArgumentException("Empty embed");
        return object(parts);
    }

    private static boolean present(JsonObject raw, String key) {
        return raw.has(key) && !raw.get(key).isJsonNull();
    }

    private static void collection(
            Map<String, Node> parts, JsonObject raw, String key, int max, Function<JsonObject, Node> compile) {
        if (!present(raw, key)) return;
        JsonArray array = raw.getAsJsonArray(key);
        if (array.size() > max) throw new IllegalArgumentException("Too many " + key);
        List<Node> nodes = new ArrayList<>();
        for (JsonElement item : array) nodes.add(compile.apply(item.getAsJsonObject()));
        if (!nodes.isEmpty()) parts.put(key, array(nodes));
    }

    private static Node array(List<Node> nodes) {
        return (resolve, budget) -> {
            JsonArray array = new JsonArray();
            for (Node child : nodes) {
                if (budget.remaining <= 0) break;
                JsonElement rendered = child.render(resolve, budget);
                if (!rendered.isJsonNull()) array.add(rendered);
            }
            return array.isEmpty() ? JsonNull.INSTANCE : array;
        };
    }

    private static Node object(Map<String, Node> parts) {
        return (resolve, budget) -> {
            JsonObject out = new JsonObject();
            for (var entry : parts.entrySet()) {
                JsonElement value = entry.getValue().render(resolve, budget);
                if (!value.isJsonNull()) out.add(entry.getKey(), value);
                // Do not send a half-filled field if the preceding text used the budget.
                else if (entry.getKey().equals("value")
                        || entry.getKey().equals("name")
                        || entry.getKey().equals("text")) return JsonNull.INSTANCE;
            }
            return out.size() == 0 ? JsonNull.INSTANCE : out;
        };
    }

    private static void text(
            Map<String, Node> parts, JsonObject raw, String key, int limit, boolean counted, boolean required) {
        if (!present(raw, key) || raw.get(key).getAsString().isBlank()) {
            if (required) throw new IllegalArgumentException("Missing " + key);
            return;
        }
        var template = CompiledDiscordTemplate.compile(raw.get(key).getAsString());
        parts.put(key, (resolve, budget) -> {
            String value = resolve.apply(template);
            if (value.isBlank()) {
                if (!required) return JsonNull.INSTANCE;
                value = "\u200b";
            }
            int max = counted ? Math.min(limit, budget.remaining) : limit;
            if (max <= 0) return JsonNull.INSTANCE;
            if (value.length() > max) {
                int end = max - 1;
                if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
                value = value.substring(0, end) + "…";
            }
            if (counted) budget.remaining -= value.length();
            return new JsonPrimitive(value);
        });
    }

    private static void url(Map<String, Node> parts, JsonObject raw, String key) {
        if (!present(raw, key) || raw.get(key).getAsString().isBlank()) return;
        var template = CompiledDiscordTemplate.compileUrl(raw.get(key).getAsString());
        parts.put(key, (resolve, budget) -> {
            String value = resolve.apply(template);
            URI uri = URI.create(value);
            if (value.length() > 2048
                    || uri.getHost() == null
                    || !Set.of("https", "http").contains(uri.getScheme()))
                throw new IllegalArgumentException("Invalid media URL");
            return new JsonPrimitive(value);
        });
    }
}
