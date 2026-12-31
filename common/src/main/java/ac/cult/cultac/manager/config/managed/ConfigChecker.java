package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.manager.config.managed.ConfigRules.Rule;
import ac.cult.cultac.manager.config.managed.ConfigTexts.OwnCommands;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * What a managed config may hold. The cloud service checks the same before it sends one, so a refusal here means a
 * service this server should not follow, or a limit only this server knows. Every reason says what is wrong in one short
 * sentence for a server owner.
 */
final class ConfigChecker {
    static final String DETECTED = "detected";
    static final String SUSPECTED = "suspected";
    static final int MAX_GROUPS = 64;
    static final int MAX_STEPS = 8;
    static final int MAX_FLAGS = 100_000;
    static final int MAX_SECONDS = 604_800;
    static final int MAX_CHECKS = 50;
    static final int MAX_NAME = 64;
    static final int MAX_WORDS = 500;

    static final String STAYS = "This setting stays on your server.";

    private static final Pattern COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");
    private static final Pattern BUILD = Pattern.compile("[0-9]{1,6}|latest");
    private static final Set<String> STAFF_BAN = Set.of("cloud.staff-ban.command", "cloud.staff-ban.temp-command");
    private static final Set<String> STEP_PARTS = Set.of("at", "do", "every", "cmd");
    private static final Set<String> DOES = Set.of("kick", "ban", "run");

    /**
     * What of the checked server's own files its values depend on.
     *
     * @param commands the commands its groups may run
     * @param staff the commands a panel ban may run
     * @param hidden how many commands only its own file knows the punishment group of an id has
     * @param shipped the lines of a message in the server's own file and the ones the plugin ships in its language, beside
     *     the English ones
     */
    record Server(
            OwnCommands commands,
            OwnCommands staff,
            Function<String, Integer> hidden,
            Function<String, List<String>> shipped) {
        /** One whose files say nothing. */
        static final Server ANY = new Server(OwnCommands.NONE, OwnCommands.NONE, id -> 0, key -> List.of());
    }

    /** One punishment of a group: at {@code at} flags do {@code kick}, {@code ban} or {@code run}, again every {@code every}. */
    record Step(int at, String does, int every, String cmd) {
        /** The steps of a checked {@code g:<id>:steps}. */
        static List<Step> of(Object value) {
            List<Step> steps = new ArrayList<>();
            for (Object element : (List<?>) value) {
                Map<?, ?> step = (Map<?, ?>) element;
                Object every = step.get("every");
                Object cmd = step.get("cmd");
                steps.add(new Step(
                        (Integer) step.get("at"),
                        (String) step.get("do"),
                        every == null ? 0 : (Integer) every,
                        cmd == null ? "" : ConfigTexts.bare((String) cmd)));
            }
            return steps;
        }

        Map<String, Object> value() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("at", at);
            value.put("do", does);
            value.put("every", every);
            value.put("cmd", cmd);
            return value;
        }

        /** Whether it runs a command only the server's own file has. */
        boolean hidden() {
            return cmd.equals(ConfigTexts.ON_SERVER);
        }
    }

    private final ConfigRules rules;

    ConfigChecker(ConfigRules rules) {
        this.rules = rules;
    }

    /** Whether this build can use {@code key}; a newer service may send others, which stop nothing. */
    boolean known(String key) {
        return switch (ConfigKey.parse(key)) {
            case ConfigKey.Setting setting -> {
                Rule rule = rules.rule(setting.key());
                yield rule == null ? rules.serverOnly(setting.key()) : rule.type() != ConfigRules.Type.BUILD;
            }
            case ConfigKey.CheckField field -> ServerChecks.known(field.check());
            case ConfigKey.Member member -> ServerChecks.known(member.check());
            case ConfigKey.GroupField ignored -> true;
            case ConfigKey.SharedCommand ignored -> true;
        };
    }

    /** Why {@code value} is not allowed for the {@linkplain #known known} {@code key}; null when it is. */
    @Nullable
    String refusal(String key, Object value, Server server) {
        return switch (ConfigKey.parse(key)) {
            case ConfigKey.Setting setting -> setting(setting.key(), value, server);
            case ConfigKey.CheckField field -> checkField(field.field(), value);
            case ConfigKey.GroupField field -> groupField(field, value, server);
            case ConfigKey.Member ignored -> flag(value);
            case ConfigKey.SharedCommand command ->
                value instanceof String text
                        ? ConfigTexts.command(
                                command.kind(),
                                ConfigTexts.bare(text),
                                rules.limits().command(),
                                server.commands())
                        : "Type a text.";
        };
    }

    private static @Nullable String flag(Object value) {
        return value instanceof Boolean ? null : "Choose on or off.";
    }

    private static @Nullable String number(Object value, @Nullable Double min, @Nullable Double max, boolean whole) {
        if (!(value instanceof Number number)) return "Enter a number.";
        if (whole && !(number instanceof Integer || number instanceof Long)) return "Use a whole number.";
        if (min != null && number.doubleValue() < min) return "Use at least " + ConfigTexts.number(min) + ".";
        if (max != null && number.doubleValue() > max) return "Use at most " + ConfigTexts.number(max) + ".";
        return null;
    }

    private static @Nullable String whole(Object value, int min, int max) {
        return number(value, (double) min, (double) max, true);
    }

    private static @Nullable String seconds(Object value) {
        if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() > MAX_SECONDS)
            return "Use at most 7 days.";
        return whole(value, 1, MAX_SECONDS);
    }

    private @Nullable String setting(String key, Object value, Server server) {
        Rule rule = rules.rule(key);
        if (rule == null) return STAYS;
        if (rule.off() != null && ConfigValues.same(rule.off(), value)) return null;
        int max = rule.pattern() ? rules.limits().pattern() : rules.limits().text();
        return switch (rule.type()) {
            case SWITCH -> flag(value);
            case NUMBER -> number(value, rule.min(), rule.max(), rule.whole());
            case TEXT -> {
                if (!(value instanceof String text)) yield "Type a text.";
                if (STAFF_BAN.contains(key)) yield staffBan(text, server);
                yield rule.pattern() ? ConfigTexts.patterns(List.of(text), max) : ConfigTexts.line(text, max);
            }
            case MESSAGE -> message(key, value, server);
            case COLOR -> {
                if (!(value instanceof String text)) yield "Type a text.";
                yield COLOR.matcher(text).matches() ? null : "Use a color like #FAA543.";
            }
            case URL -> value instanceof String text ? ConfigTexts.url(text, max) : "Type a text.";
            case LIST -> {
                String wrong = entries(value);
                if (wrong != null) yield wrong;
                List<String> entries = texts(value);
                if (rule.pattern()) yield ConfigTexts.patterns(entries, max);
                for (String entry : entries) {
                    wrong = ConfigTexts.line(entry, max);
                    if (wrong != null) yield wrong;
                }
                yield null;
            }
            case CHOICE -> {
                if (!(value instanceof String text)) yield "Type a text.";
                yield rule.choices().contains(text) ? null : "Choose " + String.join(" or ", rule.choices()) + ".";
            }
            case BUILD -> {
                String build = String.valueOf(value).strip().toLowerCase(Locale.ROOT);
                yield (value instanceof String || value instanceof Integer)
                                && BUILD.matcher(build).matches()
                        ? null
                        : "Use a build number, or latest.";
            }
        };
    }

    /** An empty command leaves panel bans to the other one, or to another server. */
    private @Nullable String staffBan(String text, Server server) {
        String command = ConfigTexts.bare(text);
        return command.isEmpty()
                ? null
                : ConfigTexts.staffBan(command, rules.limits().command(), server.staff());
    }

    private @Nullable String entries(Object value) {
        if (!(value instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance))
            return "Use a list of texts.";
        return list.size() > rules.limits().entries()
                ? "Use at most " + rules.limits().entries() + " entries."
                : null;
    }

    private static List<String> texts(Object value) {
        return ((List<?>) value).stream().map(String.class::cast).toList();
    }

    /** A message is one text, or a list of lines where the shipped one is. */
    private @Nullable String message(String key, Object value, Server server) {
        Object english = shipped(key);
        List<String> given;
        if (english instanceof List<?>) {
            String wrong = entries(value);
            if (wrong != null) return wrong;
            given = texts(value);
        } else if (value instanceof String text) {
            given = List.of(text);
        } else {
            return "Type a text.";
        }
        for (String line : given) {
            String wrong = ConfigTexts.text(line, rules.limits().text());
            if (wrong != null) return wrong;
        }
        List<String> shipped = new ArrayList<>(server.shipped().apply(key));
        shipped.addAll(lines(english));
        String wrong = ConfigTexts.tags(given, shipped);
        return wrong != null ? wrong : ConfigTexts.names(given);
    }

    /** The English text, or lines, the plugin ships for the message {@code key}; null for none. */
    static @Nullable Object shipped(String key) {
        for (String file : List.of("messages", "discord")) {
            Object text = EnglishDefaults.find(file, key);
            if (text != null) return text;
        }
        return null;
    }

    /** A message's value as its lines. */
    static List<String> lines(@Nullable Object message) {
        if (message == null) return List.of();
        return message instanceof List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of(String.valueOf(message));
    }

    private static @Nullable String checkField(String field, Object value) {
        return switch (field) {
            case "on", "hi" -> flag(value);
            case "al", "ae", "dc", "de" -> whole(value, 0, MAX_FLAGS);
            case "aw" -> seconds(value);
            case "tx" -> DETECTED.equals(value) || SUSPECTED.equals(value) ? null : "Choose detected or suspected.";
            case "nm" -> shown(value, MAX_NAME, true);
            default -> shown(value, MAX_WORDS, false);
        };
    }

    /** A check's name or words, which stand inside a message: they never act on a click themselves. */
    private static @Nullable String shown(Object value, int max, boolean required) {
        if (!(value instanceof String text)) return "Type a text.";
        if (required && text.isBlank()) return "Type a name.";
        String wrong = ConfigTexts.line(text, max);
        if (wrong == null) wrong = ConfigTexts.tags(List.of(text), List.of());
        return wrong != null ? wrong : ConfigTexts.names(List.of(text));
    }

    private @Nullable String groupField(ConfigKey.GroupField field, Object value, Server server) {
        return switch (field.field()) {
            case "on" -> flag(value);
            case "name" -> {
                if (!(value instanceof String text)) yield "Type a text.";
                yield text.isBlank() ? "Give the group a name." : ConfigTexts.line(text.strip(), MAX_NAME);
            }
            case "win" -> seconds(value);
            case "min" -> whole(value, 1, MAX_CHECKS);
            case "mode" -> "all".equals(value) || "each".equals(value) ? null : "Count flags together or per check.";
            default -> steps(value, server, server.hidden().apply(field.group()));
        };
    }

    private @Nullable String steps(Object value, Server server, int hidden) {
        if (!(value instanceof List<?> list)) return "Send a list of punishments.";
        if (list.size() > MAX_STEPS) return "Use at most " + MAX_STEPS + " punishments in a group.";
        for (Object element : list) {
            String wrong = step(element);
            if (wrong != null) return wrong;
        }
        int last = 0;
        int onServer = 0;
        for (Step step : Step.of(value)) {
            if (step.at() < last) return "Put the punishments in the order of their flags.";
            last = step.at();
            if (step.hidden()) {
                if (!step.does().equals("run") || ++onServer > hidden) return "Type the command to run.";
            } else if (!step.cmd().isEmpty() || step.does().equals("run")) {
                String wrong = ConfigTexts.command(
                        step.does(), step.cmd(), rules.limits().command(), server.commands());
                if (wrong != null) return wrong;
            }
        }
        return null;
    }

    private static @Nullable String step(Object element) {
        if (!(element instanceof Map<?, ?> step) || !STEP_PARTS.containsAll(step.keySet()))
            return "This punishment can't be read.";
        if (!(step.get("do") instanceof String does) || !DOES.contains(does)) return "Choose kick, ban or a command.";
        if (step.get("at") == null) return "Say at how many flags.";
        String wrong = whole(step.get("at"), 1, MAX_FLAGS);
        if (wrong != null) return wrong;
        if (step.get("every") != null && (wrong = whole(step.get("every"), 0, MAX_FLAGS)) != null) return wrong;
        return step.get("cmd") == null || step.get("cmd") instanceof String ? null : "Type a text.";
    }

    /**
     * Why the groups of {@code values} do not fit together, by key: names nobody else has, no more checks needed than a
     * group holds, no more groups than a server takes. Only groups the values turn on count; their values are checked.
     *
     * @param files whether the values change the server's own files, where a group may hold checks no value names; one
     *     that needs more checks than it has never acts
     */
    static Map<String, String> whole(Map<String, Object> values, boolean files) {
        Map<String, String> refused = new LinkedHashMap<>();
        Map<String, Integer> members = new HashMap<>();
        List<String> groups = new ArrayList<>();
        values.forEach((key, value) -> {
            if (!Boolean.TRUE.equals(value)) return;
            switch (ConfigKey.parse(key)) {
                case ConfigKey.GroupField field when field.field().equals("on") -> groups.add(field.group());
                case ConfigKey.Member member -> members.merge(member.group(), 1, Integer::sum);
                default -> {}
            }
        });
        if (groups.size() > MAX_GROUPS)
            refused.put(part(groups.get(MAX_GROUPS), "on"), "Use at most " + MAX_GROUPS + " groups.");
        Set<String> names = new HashSet<>();
        for (String group : groups) {
            if (values.get(part(group, "name")) instanceof String name
                    && !names.add(name.strip().toLowerCase(Locale.ROOT)))
                refused.put(part(group, "name"), "Another group has this name.");
            int held = members.getOrDefault(group, 0);
            if (!files
                    && values.get(part(group, "min")) instanceof Integer needed
                    && !"each".equals(values.get(part(group, "mode")))
                    && needed > Math.max(1, held)) {
                refused.put(
                        part(group, "min"),
                        "This group has " + held + (held == 1 ? " check." : " checks.") + " Use at most that many.");
            }
        }
        return refused;
    }

    private static String part(String group, String field) {
        return new ConfigKey.GroupField(group, field).text();
    }
}
