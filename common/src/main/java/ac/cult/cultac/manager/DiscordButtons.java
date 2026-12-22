package ac.cult.cultac.manager;

import static ac.cult.cultac.manager.AlertModules.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.PlayerDataManager;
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
import java.util.concurrent.Executor;

/** Opaque, expiring references to local actions. Neither the imported JSON nor a click supplies command text. */
final class DiscordButtons {
    static final String USER_AGENT = "DiscordBot (https://github.com/CultAC/CultAC, 1.0)";
    static final String API = "https://discord.com/api/v10/";
    private static final String PREFIX = "cult:";
    private final HttpClient http;
    private final String guild;
    private final String channel;
    private final LinkedHashMap<String, Card> active = new LinkedHashMap<>();
    // All confirmations of a card share one reservation and one result, bounded by the card lifetime.
    private final Map<String, String> outcomes = new HashMap<>();
    private volatile boolean stopped;

    // Cards outlive player connections. Keep only flag data and resolve the live check by stable key on click.
    record Subject(UUID uuid, String name, String check, int vl, String checkKey, double violations, String verbose) {
        Subject(UUID uuid, String name, String check, int vl) {
            this(uuid, name, check, vl, "", 0, "");
        }

        boolean matches(PlayerDataManager players, CultPlayer player) {
            return players.getPlayer(uuid) == player && player.platformPlayer != null && name.equals(player.getName());
        }

        static Subject flagged(CultPlayer player, Check check, int vl, String verbose) {
            return new Subject(
                    player.getUniqueId(),
                    player.getName(),
                    check.getDisplayName(),
                    vl,
                    check.getStableKey(),
                    check.getViolations(),
                    verbose);
        }
    }

    record Button(
            String label, String emoji, int style, Set<String> roles, String action, String command, boolean confirm) {}

    private record Card(Subject subject, List<Button> buttons, long expires, String owner, String parent) {}

    private record Claim(String key, String root) {}

    record Decision(String reply, JsonArray controls, Subject subject, Button button, String moderator, Claim claim) {
        Decision(String reply) {
            this(reply, null, null, null, null, null);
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
        outcomes.clear();
    }

    synchronized JsonArray controls(Subject subject, List<Button> buttons, boolean preview, long now) {
        if (stopped) throw new IllegalStateException("Bot stopped");
        String key = UUID.randomUUID().toString();
        if (!preview) remember(key, new Card(subject, buttons, now + 900_000, null, null), now);
        return components(key, buttons, preview);
    }

    private void remember(String key, Card card, long now) {
        while (!active.isEmpty()
                && (active.size() >= 4096 || active.firstEntry().getValue().expires <= now)) {
            outcomes.remove(active.pollFirstEntry().getKey());
        }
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
        String root = card.parent == null ? parts[1] : card.parent;
        String outcome = outcomes.get(root);
        if (outcome != null) return new Decision(outcome);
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
                    moderator,
                    null);
        }
        outcomes.put(root, "Waiting for Discord acknowledgement.");
        return new Decision(null, null, subject, button, moderator, new Claim(parts[1], root));
    }

    private synchronized boolean begin(Claim claim, boolean acknowledged, long now) {
        Card card = active.get(claim.key);
        if (!acknowledged || stopped || card == null || card.expires <= now || !active.containsKey(claim.root)) {
            outcomes.remove(claim.root);
            return false;
        }
        outcomes.put(claim.root, "Action accepted. Waiting for the server.");
        return true;
    }

    private synchronized void recordOutcome(Claim claim, String text) {
        // A failed response edit must never make a dispatched command available for a second run.
        outcomes.replace(claim.root, text);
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
            String token = event.get("token").getAsString();
            String callback = "interactions/" + event.get("id").getAsString() + "/" + token + "/callback";
            String edit = "webhooks/" + event.get("application_id").getAsString() + "/" + token + "/messages/@original";
            Decision result = decide(
                    id,
                    event.get("guild_id").getAsString(),
                    event.get("channel_id").getAsString(),
                    actor,
                    roles,
                    System.currentTimeMillis());
            JsonObject data = response(result.reply);
            data.addProperty("flags", 64);
            if (result.controls != null) data.add("components", result.controls);
            JsonObject envelope = new JsonObject();
            envelope.addProperty("type", result.button == null ? 4 : 5);
            envelope.add("data", data);
            request("POST", callback, envelope).whenComplete((ok, error) -> {
                boolean accepted = Boolean.TRUE.equals(ok);
                if (result.claim == null) {
                    if (!accepted) LogUtil.warn("Discord interaction response failed.");
                    return;
                }
                if (!begin(result.claim, accepted, System.currentTimeMillis())) {
                    if (!accepted) LogUtil.warn("Discord callback failed before execution. No action started.");
                    else report(edit, "Card expired. No action started.");
                    return;
                }
                CompletableFuture.completedFuture(result)
                        .thenCompose(this::execute)
                        .whenComplete((text, failure) -> {
                            String outcome = failure == null ? text : "Server outcome unknown. Check the log.";
                            recordOutcome(result.claim, outcome);
                            report(edit, outcome);
                        });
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

    private void report(String edit, String outcome) {
        request("PATCH", edit, response(outcome)).whenComplete((ok, error) -> {
            if (!Boolean.TRUE.equals(ok)) LogUtil.warn("Discord could not display the action result: " + outcome);
        });
    }

    private CompletableFuture<Boolean> request(String method, String path, JsonObject data) {
        try {
            var request = HttpRequest.newBuilder(URI.create(API + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("User-Agent", DiscordButtons.USER_AGENT)
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(data.toString()))
                    .build();
            return http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .thenApply(r -> r.statusCode() >= 200 && r.statusCode() < 300);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private CompletableFuture<String> execute(Decision decision) {
        Subject subject = decision.subject;
        Button button = decision.button;
        LogUtil.info("Discord moderator " + decision.moderator + " selected " + button.action + " for " + subject.uuid);
        if (button.action.equals("acknowledge")) return CompletableFuture.completedFuture("Acknowledged.");
        var api = CultAPI.INSTANCE;
        return executeCommand(
                decision,
                api.getPlayerDataManager(),
                api.getPlatformServer(),
                task -> api.getScheduler().getGlobalRegionScheduler().run(api.getGrimPlugin(), task));
    }

    CompletableFuture<String> executeCommand(
            Decision decision, PlayerDataManager players, PlatformServer server, Executor global) {
        Subject subject = decision.subject;
        CultPlayer player = players.getPlayer(subject.uuid);
        String unavailable = "Player unavailable or protected.";
        if (player == null || !subject.name.matches("[a-zA-Z0-9_.-]{1,32}"))
            return CompletableFuture.completedFuture(unavailable);
        CompletableFuture<String> response = new CompletableFuture<>();
        player.runSafely(() -> {
            try {
                if (stopped
                        || response.isDone()
                        || !subject.matches(players, player)
                        || player.isImmune()
                        || player.isObserveOnly()
                        || player.isPunishmentsPaused()) {
                    response.complete(unavailable);
                    return;
                }
                Check check = subject.checkKey.isBlank()
                        ? null
                        : PunishmentManager.findCheck(player.getChecks(), subject.checkKey);
                if (check == null) {
                    response.complete("Original check unavailable.");
                    return;
                }
                Button button = decision.button;
                String line = button.command
                        .replace("%player%", subject.name)
                        .replace("%uuid%", subject.uuid.toString())
                        .replace("%moderator%", decision.moderator);
                if (PunishmentManager.commandCancelled(player, check, subject::verbose, line)) {
                    response.complete("Cancelled by a plugin.");
                    return;
                }
                response.completeAsync(
                        () -> {
                            if (stopped
                                    || response.isDone()
                                    || !subject.matches(players, player)
                                    || !player.platformPlayer.isOnline()
                                    || player.isImmune()
                                    || player.isObserveOnly()
                                    || player.isPunishmentsPaused()) return unavailable;
                            // The punishment overload lets a listening backend veto the command too.
                            boolean submitted = server.dispatchCommand(
                                    server.getConsoleSender(),
                                    line,
                                    player.platformPlayer,
                                    check,
                                    subject.violations,
                                    subject.verbose);
                            return submitted
                                    ? "Submitted: " + button.label + " · " + subject.name
                                    : "Command not dispatched.";
                        },
                        global);
            } catch (RuntimeException | LinkageError failure) {
                response.complete("Command failed.");
            }
        });
        return response.completeOnTimeout("No confirmation from server.", 15, java.util.concurrent.TimeUnit.SECONDS);
    }
}
