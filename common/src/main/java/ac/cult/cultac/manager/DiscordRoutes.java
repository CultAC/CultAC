package ac.cult.cultac.manager;

import static ac.cult.cultac.manager.AlertModules.*;

import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.data.webhook.discord.CompiledDiscordTemplate;
import ac.cult.cultac.utils.data.webhook.discord.DiscordLayout;
import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** One configuration generation. Queues and button registrations never move to another destination on reload. */
final class DiscordRoutes {
    private final Set<String> failed = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Route> routes = new HashMap<>();
    private final Map<String, Template> templates = new HashMap<>();

    private record Route(
            URI endpoint, DiscordManager.WebhookQueue queue, DiscordButtons buttons, DiscordGateway gateway) {
        boolean bot() {
            return buttons != null;
        }
    }

    private record Template(Route route, DiscordLayout layout, List<DiscordButtons.Button> buttons, String role) {}

    private static Map<?, ?> map(ConfigManager config, String key) {
        return CheckNames.written(config, key) instanceof Map<?, ?> values ? values : Map.of();
    }

    static String secret(String value) {
        if (!value.matches("[$][{][a-zA-Z_][a-zA-Z_0-9]*[}]")) return value;
        String secret = System.getenv(value.substring(2, value.length() - 1));
        if (secret == null || secret.isBlank()) throw new IllegalArgumentException();
        return secret.strip();
    }

    static DiscordRoutes load(ConfigManager config, URI fallback, boolean strict, HttpClient client) {
        DiscordRoutes result = new DiscordRoutes();
        if (fallback != null) result.routes.put("main", webhook(client, fallback));
        Set<String> tokens = new HashSet<>();
        for (var entry : map(config, "connections").entrySet()) {
            String name = entry.getKey().toString();
            result.routes.remove(name);
            try {
                Map<?, ?> c = (Map<?, ?>) entry.getValue();
                if (!value(c, "enabled", "true").equalsIgnoreCase("true")) continue;
                switch (required(c, "type").toUpperCase(Locale.ROOT)) {
                    case "WEBHOOK" -> {
                        URI uri = DiscordManager.endpoint(required(c, "url"), strict);
                        result.routes.put(name, webhook(client, Objects.requireNonNull(uri)));
                    }
                    case "BOT" -> {
                        String token = secret(required(c, "token"));
                        String guild = required(c, "guild-id");
                        String channel = required(c, "channel-id");
                        if (!guild.matches("[0-9]{17,20}") || !channel.matches("[0-9]{17,20}") || !tokens.add(token))
                            throw new IllegalArgumentException();
                        URI endpoint = URI.create(DiscordButtons.API + "channels/" + channel + "/messages");
                        DiscordButtons buttons = new DiscordButtons(client, guild, channel);
                        DiscordManager.WebhookQueue queue = new DiscordManager.WebhookQueue(
                                (ignored, body) -> {
                                    HttpRequest request = HttpRequest.newBuilder(endpoint)
                                            .timeout(Duration.ofSeconds(15))
                                            .header("Authorization", "Bot " + token)
                                            .header("User-Agent", DiscordButtons.USER_AGENT)
                                            .header("Content-Type", "application/json")
                                            .POST(HttpRequest.BodyPublishers.ofString(body))
                                            .build();
                                    return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
                                },
                                System::currentTimeMillis,
                                LogUtil::getLogger);
                        result.routes.put(
                                name,
                                new Route(
                                        endpoint,
                                        queue,
                                        buttons,
                                        new DiscordGateway(client, token, buttons::interaction)));
                    }
                    default -> throw new IllegalArgumentException();
                }
            } catch (RuntimeException invalid) {
                LogUtil.warn("Disabled invalid discord.yml connection '" + name
                        + "'. Check type, URL, environment and IDs.");
            }
        }
        Map<?, ?> permissions = map(config, "permissions");
        Map<?, ?> actions = map(config, "button-actions");
        for (var entry : map(config, "templates").entrySet()) {
            String name = entry.getKey().toString();
            try {
                Map<?, ?> t = (Map<?, ?>) entry.getValue();
                if (!value(t, "enabled", "true").equalsIgnoreCase("true")) continue;
                Route route = result.routes.get(value(t, "connection", "main"));
                if (route == null) throw new IllegalArgumentException();
                String format = value(t, "format", "YAML");
                Object data = t.containsKey("data") ? t.get("data") : t;
                DiscordLayout layout = DiscordLayout.compile(format, data);
                var buttons = DiscordButtons.compile(t.get("buttons"), permissions, actions);
                if (!buttons.isEmpty() && !route.bot()) throw new IllegalArgumentException();
                String role = value(t, "role-id", "");
                if (!role.isBlank() && !role.matches("[0-9]{17,20}")) throw new IllegalArgumentException();
                result.templates.put(name, new Template(route, layout, buttons, role));
            } catch (RuntimeException invalid) {
                LogUtil.warn("Disabled invalid discord.yml template '" + name
                        + "'. Check connection, message, button roles and actions.");
            }
        }
        result.routes
                .values()
                .retainAll(
                        result.templates.values().stream().map(Template::route).toList());
        return result;
    }

    private static Route webhook(HttpClient client, URI uri) {
        return new Route(
                uri,
                new DiscordManager.WebhookQueue(
                        (destination, body) -> DiscordManager.post(client, destination, body),
                        System::currentTimeMillis,
                        LogUtil::getLogger),
                null,
                null);
    }

    Set<String> names() {
        return Collections.unmodifiableSet(templates.keySet());
    }

    CompletableFuture<Boolean> send(
            String name,
            DiscordButtons.Subject subject,
            Function<CompiledDiscordTemplate, String> resolve,
            boolean preview) {
        Template template = templates.get(name);
        if (template == null) return CompletableFuture.completedFuture(false);
        Route route = template.route;
        try {
            List<JsonObject> messages = template.layout.render(resolve, route.bot(), preview ? "" : template.role);
            if (!template.buttons.isEmpty()) {
                messages.getLast()
                        .add(
                                "components",
                                route.buttons.controls(subject, template.buttons, preview, System.currentTimeMillis()));
            }
            List<CompletableFuture<Boolean>> sent = new ArrayList<>();
            for (JsonObject message : messages)
                sent.add(route.queue.add(route.endpoint, WebhookMessage.rendered(message)));
            return CompletableFuture.allOf(sent.toArray(CompletableFuture[]::new))
                    .thenApply(v -> sent.stream().allMatch(f -> f.getNow(false)));
        } catch (RuntimeException invalid) {
            if (failed.add(name))
                LogUtil.warn("Could not render Discord template '" + name + "'. Check placeholders and media URLs.");
            return CompletableFuture.completedFuture(false);
        }
    }

    void tick() {
        for (Route route : routes.values()) {
            if (route.bot()) route.gateway.tick();
            route.queue.tick();
        }
    }

    void stop() {
        for (Route route : routes.values()) {
            if (route.bot()) {
                route.buttons.stop();
                route.gateway.stop();
            }
            route.queue.stop();
        }
    }
}
