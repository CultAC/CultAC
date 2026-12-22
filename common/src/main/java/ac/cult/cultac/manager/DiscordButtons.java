package ac.cult.cultac.manager;

import static ac.cult.cultac.manager.AlertModules.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Opaque, expiring references to local actions. Neither the imported JSON nor a click supplies command text. */
final class DiscordButtons {
    static final String USER_AGENT = "DiscordBot (https://github.com/CultAC/CultAC, 1.0)";
    static final String API = "https://discord.com/api/v10/";
    private static final String PREFIX = "cult:";
    private final HttpClient http;
    private final String guild;
    private final String channel;
    private final LinkedHashMap<String, Card> active = new LinkedHashMap<>();
    private volatile boolean stopped;

    record Subject(UUID uuid, String name, String check, int vl) {}

    record Button(
            String label, String emoji, int style, Set<String> roles, String action, String command, boolean confirm) {}

    private record Card(Subject subject, List<Button> buttons, long expires, String owner, String parent) {}

    record Decision(String reply, JsonArray controls, Subject subject, Button button, String moderator) {
        Decision(String reply) {
            this(reply, null, null, null, null);
        }
    }

    DiscordButtons(HttpClient http, String guild, String channel) {
        this.http = http;
        this.guild = guild;
        this.channel = channel;
    }

    static List<Button> compile(Object entries, Map<?, ?> permissions, Map<?, ?> commands) {
        if (entries == null) return List.of();
        if (!(entries instanceof List<?> list) || list.size() > 25) throw new IllegalArgumentException();
        List<Button> result = new ArrayList<>();
        for (Object raw : list) {
            Map<?, ?> button = (Map<?, ?>) raw;
            String name = required(button, "action");
            String label = required(button, "label");
            int style = List.of("", "PRIMARY", "SECONDARY", "SUCCESS", "DANGER")
                    .indexOf(value(button, "style", "SECONDARY").toUpperCase(Locale.ROOT));
            if (style < 1 || label.length() > 80) throw new IllegalArgumentException();
            if (!(permissions.get(required(button, "permission")) instanceof Map<?, ?> permission)
                    || !(permission.get("roles") instanceof List<?> ids)
                    || !(permission.get("actions") instanceof List<?> allowed)
                    || (!allowed.contains(name) && !allowed.contains("*"))) throw new IllegalArgumentException();
            Set<String> roles = new HashSet<>();
            for (Object role : ids) {
                if (!role.toString().matches("[0-9]{17,20}")) throw new IllegalArgumentException();
                roles.add(role.toString());
            }
            if (roles.isEmpty()) throw new IllegalArgumentException();
            String command = switch (name) {
                case "profile", "acknowledge" -> "";
                default -> required(commands, name);
            };
            if (command.contains("\n") || command.contains("\r") || command.startsWith("/"))
                throw new IllegalArgumentException();
            result.add(new Button(
                    label,
                    value(button, "emoji", ""),
                    style,
                    Set.copyOf(roles),
                    name,
                    command,
                    !"false".equalsIgnoreCase(value(button, "confirm", Boolean.toString(!command.isEmpty())))));
        }
        return List.copyOf(result);
    }

    synchronized void stop() {
        stopped = true;
        active.clear();
    }

    synchronized JsonArray controls(Subject subject, List<Button> buttons, boolean preview, long now) {
        if (stopped) throw new IllegalStateException("Bot stopped");
        String key = UUID.randomUUID().toString();
        if (!preview) remember(key, new Card(subject, buttons, now + 900_000, null, null), now);
        return components(key, buttons, preview);
    }

    private void remember(String key, Card card, long now) {
        while (!active.isEmpty()
                && (active.size() >= 4096 || active.firstEntry().getValue().expires <= now)) active.pollFirstEntry();
        active.put(key, card);
    }

    private static JsonArray components(String key, List<Button> buttons, boolean disabled) {
        JsonArray rows = new JsonArray();
        JsonArray row = null;
        for (int i = 0; i < buttons.size(); i++) {
            if (i % 5 == 0) {
                JsonObject group = new JsonObject();
                group.addProperty("type", 1);
                row = new JsonArray();
                group.add("components", row);
                rows.add(group);
            }
            Button b = buttons.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("type", 2);
            item.addProperty("label", b.label);
            item.addProperty("style", b.style);
            item.addProperty("custom_id", PREFIX + key + ":" + i);
            item.addProperty("disabled", disabled);
            if (!b.emoji.isBlank()) {
                JsonObject icon = new JsonObject();
                icon.addProperty("name", b.emoji);
                item.add("emoji", icon);
            }
            row.add(item);
        }
        return rows;
    }

    synchronized Decision decide(
            String id, String guildId, String channelId, String moderator, Set<String> roles, long now) {
        if (stopped || !guild.equals(guildId) || !channel.equals(channelId))
            return new Decision("Wrong server or channel.");
        String[] parts = id.split(":", -1);
        if (parts.length != 3 || !id.startsWith(PREFIX) || !parts[2].matches("[0-9]{1,2}"))
            return new Decision("Unknown action.");
        Card card = active.get(parts[1]);
        int index = Integer.parseInt(parts[2]);
        if (card == null
                || card.expires <= now
                || index >= card.buttons.size()
                || (card.parent != null && !active.containsKey(card.parent)))
            return new Decision("Expired or already handled.");
        Button button = card.buttons.get(index);
        if (Collections.disjoint(roles, button.roles) || (card.owner != null && !card.owner.equals(moderator)))
            return new Decision("Permission denied.");
        Subject subject = card.subject;
        if (button.action.equals("profile"))
            return new Decision(subject.name + " • " + subject.uuid + " • " + subject.check + " • VL " + subject.vl);
        if (button.confirm && card.owner == null) {
            String key = UUID.randomUUID().toString();
            remember(
                    key,
                    new Card(subject, List.of(button), Math.min(now + 30_000, card.expires), moderator, parts[1]),
                    now);
            return new Decision(
                    "Confirm " + button.label + " · " + subject.name + "?",
                    components(key, List.of(button), false),
                    null,
                    null,
                    moderator);
        }
        active.remove(parts[1]);
        if (card.parent != null) active.remove(card.parent);
        return new Decision(null, null, subject, button, moderator);
    }

    void interaction(JsonObject event) {
        try {
            if (event.get("type").getAsInt() != 3 || !event.has("guild_id")) return;
            String id = event.getAsJsonObject("data").get("custom_id").getAsString();
            if (!id.startsWith(PREFIX)) return;
            JsonObject member = event.getAsJsonObject("member");
            String actor = member.getAsJsonObject("user").get("id").getAsString();
            Set<String> roles = new HashSet<>();
            for (JsonElement role : member.getAsJsonArray("roles")) roles.add(role.getAsString());
            Decision result = decide(
                    id,
                    event.get("guild_id").getAsString(),
                    event.get("channel_id").getAsString(),
                    actor,
                    roles,
                    System.currentTimeMillis());
            String token = event.get("token").getAsString();
            String callback = "interactions/" + event.get("id").getAsString() + "/" + token + "/callback";
            String edit = "webhooks/" + event.get("application_id").getAsString() + "/" + token + "/messages/@original";
            JsonObject data = response(result.reply);
            data.addProperty("flags", 64);
            if (result.controls != null) data.add("components", result.controls);
            JsonObject envelope = new JsonObject();
            envelope.addProperty("type", result.button == null ? 4 : 5);
            envelope.add("data", data);
            request("POST", callback, envelope)
                    .thenCompose(ok -> {
                        if (!ok || stopped || result.button == null) return CompletableFuture.completedFuture(ok);
                        return execute(result).thenCompose(text -> request("PATCH", edit, response(text)));
                    })
                    .whenComplete((ok, error) -> {
                        if (error != null || !Boolean.TRUE.equals(ok))
                            LogUtil.warn("Discord interaction response failed.");
                    });
        } catch (RuntimeException invalid) {
            LogUtil.warn("Invalid Discord interaction.");
        }
    }

    private static JsonObject response(String message) {
        JsonObject result = new JsonObject();
        if (message != null) {
            result.addProperty("content", message);
            JsonObject mentions = new JsonObject();
            mentions.add("parse", new JsonArray());
            result.add("allowed_mentions", mentions);
        }
        return result;
    }

    private CompletableFuture<Boolean> request(String method, String path, JsonObject data) {
        var request = HttpRequest.newBuilder(URI.create(API + path))
                .timeout(Duration.ofSeconds(5))
                .header("User-Agent", DiscordButtons.USER_AGENT)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(data.toString()))
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .thenApply(r -> r.statusCode() >= 200 && r.statusCode() < 300);
    }

    private CompletableFuture<String> execute(Decision decision) {
        Subject subject = decision.subject;
        Button button = decision.button;
        LogUtil.info("Discord moderator " + decision.moderator + " selected " + button.action + " for " + subject.uuid);
        if (button.action.equals("acknowledge")) return CompletableFuture.completedFuture("Acknowledged.");
        CompletableFuture<String> response = new CompletableFuture<>();
        var api = CultAPI.INSTANCE;
        api.getScheduler().getGlobalRegionScheduler().run(api.getGrimPlugin(), () -> {
            try {
                var player = api.getPlayerDataManager().getPlayer(subject.uuid);
                if (stopped
                        || response.isDone()
                        || player == null
                        || player.platformPlayer == null
                        || !player.platformPlayer.isOnline()
                        || !subject.name.equals(player.getName())
                        || player.isImmune()
                        || player.isObserveOnly()
                        || player.isPunishmentsPaused()
                        || !subject.name.matches("[a-zA-Z0-9_.-]{1,32}")) {
                    response.complete("Player unavailable or protected.");
                    return;
                }
                String line = button.command
                        .replace("%player%", subject.name)
                        .replace("%uuid%", subject.uuid.toString())
                        .replace("%moderator%", decision.moderator);
                var server = api.getPlatformServer();
                server.runCommand(server.getConsoleSender(), line, player.platformPlayer)
                        .whenComplete((outcome, error) -> response.complete(
                                error == null && outcome != null && outcome.ok()
                                        ? "Dispatched: " + button.label + " · " + subject.name
                                        : "Command failed."));
            } catch (RuntimeException e) {
                response.complete("Command failed.");
            }
        });
        return response.completeOnTimeout("No confirmation from server.", 15, java.util.concurrent.TimeUnit.SECONDS);
    }
}
