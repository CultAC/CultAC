package ac.cult.cultac.manager;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Parsed once per configuration generation. Each step inherits the calling punishment's threshold and interval. */
public final class AlertModules {
    public static final AlertModules EMPTY = new AlertModules(Map.of());
    static final Set<String> BUILTIN_ACTIONS =
            Set.of("[webhook]", "[urgent]", "[warn]", "[console]", "[log]", "[proxy]", "[alert]");
    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private final Map<String, List<Step>> modules;

    private AlertModules(Map<String, List<Step>> modules) {
        this.modules = Map.copyOf(modules);
    }

    enum Type {
        CHAT,
        ACTIONBAR,
        TITLE,
        SOUND,
        BOSSBAR,
        DISCORD,
        PROXY,
        LOG,
        CONSOLE,
        COMMAND
    }

    enum Target {
        STAFF,
        PLAYER,
        ALL,
        PERMISSION
    }

    record Step(
            Type type,
            Target target,
            String permission,
            String message,
            String subtitle,
            String template,
            Sound sound,
            BossBar.Color color,
            int ticks,
            int cooldown,
            int minVl,
            int maxPing) {
        boolean matches(CultPlayer player, int vl) {
            return vl >= minVl && (maxPing < 0 || player.getTransactionPing() <= maxPing);
        }

        Target effectiveTarget(boolean testMode) {
            return switch (type) {
                case CHAT, TITLE, SOUND, ACTIONBAR, BOSSBAR -> testMode ? Target.PLAYER : target;
                default -> target;
            };
        }

        boolean staffChat() {
            return type == Type.CHAT && target == Target.STAFF;
        }

        String line(String invocation) {
            return switch (type) {
                case COMMAND -> message;
                case LOG -> "[log]";
                default -> invocation;
            };
        }
    }

    public static AlertModules read(String yaml, Consumer<String> warn) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(16);
        Object root = new Yaml(new SafeConstructor(options)).load(yaml);
        if (root == null) return EMPTY;
        if (!(root instanceof Map<?, ?> raw)) throw new IllegalArgumentException("Expected modules");
        // SnakeYAML resolves unquoted numeric keys to numbers, including in nested references.
        Map<String, Object> entries = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            String name = String.valueOf(entry.getKey());
            if (entries.containsKey(name)) throw new IllegalArgumentException("Duplicate alerts.yml module " + name);
            entries.put(name, entry.getValue());
        }
        Map<String, List<Step>> result = new HashMap<>();
        for (String name : entries.keySet()) {
            try {
                if (!NAME.matcher(name).matches() || BUILTIN_ACTIONS.contains("[" + name + "]"))
                    throw new IllegalArgumentException();
                List<Step> steps = new ArrayList<>();
                expand(entries, name, new HashSet<>(), steps, 0, new int[1]);
                result.put("[" + name + "]", List.copyOf(steps));
            } catch (RuntimeException invalid) {
                warn.accept("Invalid alerts.yml module '" + name + "'; check actions, targets, references and limits.");
            }
        }
        return new AlertModules(result);
    }

    private static void expand(
            Map<?, ?> entries, String name, Set<String> path, List<Step> steps, int inherited, int[] visits) {
        if (path.size() >= 8 || !path.add(name) || ++visits[0] > 64 || !(entries.get(name) instanceof Map<?, ?> module))
            throw new IllegalArgumentException();
        if (enabled(module)) {
            int cooldown = number(module, "cooldown", inherited, 0, 86_400_000);
            if (!(module.get("actions") instanceof List<?> actions) || actions.size() > 64)
                throw new IllegalArgumentException();
            for (Object raw : actions) {
                if (!(raw instanceof Map<?, ?> action) || steps.size() >= 64) throw new IllegalArgumentException();
                if (!enabled(action)) continue;
                String type = required(action, "type").toUpperCase(Locale.ROOT);
                if (type.equals("MODULE")) {
                    expand(entries, required(action, "module"), path, steps, cooldown, visits);
                    continue;
                }
                steps.add(step(Type.valueOf(type), action, cooldown));
            }
        }
        path.remove(name);
    }

    private static Step step(Type type, Map<?, ?> a, int cooldown) {
        String target = value(a, "target", "STAFF").toUpperCase(Locale.ROOT);
        if (type == Type.CHAT && target.equals("CONSOLE")) type = Type.CONSOLE;
        if (type == Type.CHAT && target.equals("NETWORK")) type = Type.PROXY;
        Target audience = switch (type) {
            case CHAT, ACTIONBAR, TITLE, BOSSBAR, SOUND -> Target.valueOf(target);
            default -> Target.STAFF;
        };
        String text = switch (type) {
            case COMMAND -> required(a, "command");
            case LOG, DISCORD, SOUND -> "";
            default -> required(a, "message");
        };
        if (type == Type.COMMAND
                && (text.contains("\n") || text.contains("\r") || (text.startsWith("[") && !text.startsWith("[ban] "))))
            throw new IllegalArgumentException();
        Sound sound = null;
        if (type == Type.SOUND) {
            float volume = Float.parseFloat(value(a, "volume", "1"));
            float pitch = Float.parseFloat(value(a, "pitch", "1"));
            if (!(volume >= 0 && volume <= 16 && pitch >= 0 && pitch <= 2)) throw new IllegalArgumentException();
            sound = Sound.sound(Key.key(required(a, "sound")), Sound.Source.MASTER, volume, pitch);
        }
        return new Step(
                type,
                audience,
                audience == Target.PERMISSION ? required(a, "permission") : "",
                text,
                value(a, "subtitle", ""),
                type == Type.DISCORD ? required(a, "template") : "",
                sound,
                type == Type.BOSSBAR
                        ? BossBar.Color.valueOf(value(a, "color", "RED").toUpperCase(Locale.ROOT))
                        : null,
                number(a, "ticks", 60, 1, 1200),
                number(a, "cooldown", cooldown, 0, 86_400_000),
                number(a, "min-vl", 0, 0, Integer.MAX_VALUE),
                number(a, "max-ping", -1, -1, 60000));
    }

    private static boolean enabled(Map<?, ?> item) {
        return switch (value(item, "enabled", "true").toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Expected true or false");
        };
    }

    static String value(Map<?, ?> map, String key, String fallback) {
        Object v = map.get(key);
        return v == null ? fallback : v.toString();
    }

    static String required(Map<?, ?> map, String key) {
        String v = value(map, key, "").strip();
        if (v.isEmpty()) throw new IllegalArgumentException("Missing " + key);
        return v;
    }

    static int number(Map<?, ?> map, String key, int fallback, int min, int max) {
        int n = Integer.parseInt(value(map, key, Integer.toString(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException("Invalid " + key);
        return n;
    }

    List<Step> lookup(String line) {
        return modules.get(line);
    }

    /** A dry run for the caller only. Do not dispatch commands or create history entries. */
    public CompletableFuture<Void> preview(String module, CultPlayer player, Sender sender, DiscordManager discord) {
        return CompletableFuture.completedFuture(null)
                .thenComposeAsync(ignored -> renderPreview(module, player, sender, discord), player::runSafely);
    }

    private CompletableFuture<Void> renderPreview(
            String module, CultPlayer player, Sender sender, DiscordManager discord) {
        List<Step> steps = lookup("[" + module + "]");
        if (steps == null || steps.isEmpty()) {
            sender.sendMessage(Component.text("Unknown or disabled module: " + module));
            return CompletableFuture.completedFuture(null);
        }
        List<CompletableFuture<Void>> reports = new ArrayList<>();
        for (Step step : steps) {
            if (step.type == Type.DISCORD) {
                // Report a pending retry before the forwarded command's 20s deadline. Never time out the queue itself.
                reports.add(CompletableFuture.completedFuture(step.template)
                        .thenCompose(name -> discord.sendTemplate(name, player, "test=true", "Test", 1, true))
                        .completeOnTimeout(null, 15, TimeUnit.SECONDS)
                        .handle((ok, error) -> {
                            String status = error != null || Boolean.FALSE.equals(ok)
                                    ? "failed"
                                    : ok == null ? "pending" : "sent";
                            sender.sendMessage(Component.text("Discord " + step.template + ": " + status));
                            return null;
                        }));
                continue;
            }
            String info = step.type + " "
                    + switch (step.type) {
                        case COMMAND, LOG -> "(skipped)";
                        case SOUND -> step.sound.name().asString();
                        default -> step.target.toString();
                    };
            sender.sendMessage(Component.text(info));
            if (step.type == Type.COMMAND || step.message.isEmpty()) continue;
            String text = step.message
                    .replace("%check%", "Test")
                    .replace("%check_name%", "Test")
                    .replace("%vl%", "1")
                    .replace("%violations%", "1")
                    .replace("%verbose%", "test=true");
            sender.sendMessage(MessageUtil.miniMessage(MessageUtil.replacePlaceholdersForMiniMessage(player, text)));
        }
        return CompletableFuture.allOf(reports.toArray(CompletableFuture[]::new));
    }

    public void validate(PunishmentRules rules, Set<String> templates) {
        Set<String> missing = new HashSet<>();
        for (var group : rules.groups()) {
            for (var cmd : group.commands()) {
                String name = cmd.command();
                if (!isReference(name)) continue;
                List<Step> steps = lookup(name);
                if (steps == null) missing.add("alerts.yml module " + name);
                else
                    for (Step step : steps) {
                        if (step.type == Type.DISCORD && !templates.contains(step.template))
                            missing.add("discord.yml template " + step.template);
                    }
            }
        }
        missing.forEach(key -> LogUtil.warn("Unavailable " + key + ". This action will be skipped."));
    }

    static boolean isReference(String line) {
        return line.startsWith("[")
                && line.endsWith("]")
                && !BUILTIN_ACTIONS.contains(line)
                && !PunishmentRules.isAlert(line)
                && !line.contains(" ");
    }
}
