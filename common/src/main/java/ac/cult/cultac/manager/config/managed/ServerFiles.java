package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Server;
import ac.cult.cultac.manager.config.managed.ConfigRules.Rule;
import ac.cult.cultac.manager.config.managed.ConfigRules.Type;
import ac.cult.cultac.manager.config.managed.ConfigTexts.OwnCommands;
import ac.cult.cultac.manager.config.managed.FilePunishments.FileGroup;
import alexh.weak.Dynamic;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jetbrains.annotations.Nullable;

/**
 * What a server's own config files say, without anything the website set: the trees one reload read, and those the jar
 * ships in the server's language, which answer what the files leave out. A setting reads as the plugin reads it.
 */
public final class ServerFiles {
    private static final List<String> SHIPPED_FILES = List.of("config", "messages", "discord");
    /** What the code reads for a setting no shipped file has, beside a check's own decay and setback level. */
    private static final Map<String, Object> OTHERWISE = Map.ofEntries(
            Map.entry("embed-image-url", ""),
            Map.entry("include-verbose", true),
            Map.entry("test-mode", false),
            Map.entry("ChatC.exempt-regex", ""),
            Map.entry("ChatD.exempt-regex", ""),
            Map.entry("ChatE.exempt-regex", ""),
            Map.entry("GhostFriction.threshold", 0.05),
            Map.entry("KeepSprint.threshold", 0.001),
            Map.entry("TimerVehicle.drift", 120),
            Map.entry("Cloud.min-confidence", 0),
            Map.entry("force-slow-movement", true),
            Map.entry("force-stuck-speed", true),
            Map.entry("exempt-elytra", false),
            Map.entry("AirLiquidPlace.cancelvl", 0));

    private static final int CANCEL_LEVEL = 5;

    private static final String KEEP_KEY = "cloud.remote-config-keep";
    /** The entry that keeps the whole punishments.yml, and what a server says it keeps then. */
    static final String PUNISHMENTS = "punishments";

    /** The settings staff switch too, beside a check's {@code on:}. */
    static final Set<String> SWITCHES = Set.of(
            BaseConfigManager.DORMANT_KEY, BaseConfigManager.OBSERVE_ONLY_KEY, BaseConfigManager.PAUSE_PUNISHMENTS_KEY);

    private static final String COMMANDS_KEY = "cloud.remote-config-commands";
    private static final List<String> COMMANDS = List.of("warn", "mute", "tempmute");

    private final List<Map<?, ?>> written;
    private final List<Map<?, ?>> shipped;
    private volatile @Nullable FilePunishments punishments;
    private volatile @Nullable Set<String> checksOff;

    /** Each list holds one tree per file; of two files with a key the first answers. */
    public ServerFiles(List<Map<?, ?>> written, List<Map<?, ?>> shipped) {
        this.written = List.copyOf(written);
        this.shipped = List.copyOf(shipped);
    }

    /** The files as the jar ships them in this server's language. */
    ServerFiles asShipped() {
        return new ServerFiles(shipped, shipped);
    }

    /** The files' own value of the dotted {@code key}; null when none has it. */
    @Nullable
    Object written(String key) {
        return find(written, key);
    }

    private static @Nullable Object find(List<Map<?, ?>> trees, String key) {
        String[] path = key.split("\\.");
        for (Map<?, ?> tree : trees) {
            Object value = tree;
            for (String name : path) value = value instanceof Map<?, ?> section ? section.get(name) : null;
            if (value != null) return value;
        }
        return null;
    }

    /** The files' value of {@code key}, else the shipped one of this server's language; null for none. */
    @Nullable
    Object find(String key) {
        Object value = written(key);
        return value != null ? value : find(shipped, key);
    }

    /** The version of the check names config.yml is written in. */
    int nameVersion() {
        return CheckNames.version(written(CheckNames.CONFIG_KEY));
    }

    /** A message's lines in the server's own file, and those the jar ships in this server's language. */
    List<String> lines(String key) {
        List<String> lines = new ArrayList<>(ConfigChecker.lines(written(key)));
        lines.addAll(ConfigChecker.lines(find(shipped, key)));
        return lines;
    }

    /** The setting {@code key} of the rules file as the plugin reads it, in the form a config has it. */
    Object setting(String key) {
        Rule rule = ConfigRules.get().rule(key);
        if (rule == null) throw new IllegalArgumentException(key + " is no setting of the website");
        for (String there : ServerChecks.settingKeys(key, nameVersion())) {
            Object value = read(rule.type(), key, find(there));
            if (value != null) return value;
        }
        Object otherwise = otherwise(key);
        return otherwise != null ? otherwise : read(rule.type(), key, english(key));
    }

    /** Whether this build has a value for {@code key} where no file says one. */
    static boolean hasDefault(String key) {
        return otherwise(key) != null || english(key) != null;
    }

    private static @Nullable Object english(String key) {
        for (String file : SHIPPED_FILES) {
            Object value = EnglishDefaults.find(file, key);
            if (value != null) return value;
        }
        return null;
    }

    private static @Nullable Object otherwise(String key) {
        Object otherwise = OTHERWISE.get(key);
        if (otherwise != null) return otherwise;
        int dot = key.lastIndexOf('.');
        String option = key.substring(dot + 1);
        if (option.equals("cancelvl")) return CANCEL_LEVEL;
        if (dot < 0 || !(option.equals("decay") || option.equals("setbackvl"))) return null;
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
            if (check.configName().equals(key.substring(0, dot)))
                return whole(option.equals("decay") ? check.decay() : check.setback());
        }
        return null;
    }

    /** {@code raw} as the getters of the plugin's config read it; null when they answer the default. */
    private static @Nullable Object read(Type type, String key, @Nullable Object raw) {
        if (raw == null) return null;
        try {
            return switch (type) {
                case SWITCH -> flag(raw);
                case NUMBER -> whole(Dynamic.from(raw).convert().intoDouble());
                case LIST -> lines(raw);
                case MESSAGE -> ConfigChecker.shipped(key) instanceof List<?> ? lines(raw) : text(raw);
                case TEXT, COLOR, URL, CHOICE, BUILD -> text(raw);
            };
        } catch (RuntimeException otherType) {
            return null;
        }
    }

    private static String text(Object raw) {
        return Dynamic.from(raw).convert().intoString();
    }

    private static List<String> lines(Object raw) {
        List<String> lines = new ArrayList<>();
        for (Object line : Dynamic.from(raw).convert().intoList()) lines.add(String.valueOf(line));
        return lines;
    }

    private static @Nullable Boolean flag(Object raw) {
        return switch (text(raw).toLowerCase(Locale.ROOT)) {
            case "true", "yes", "on", "1" -> true;
            case "false", "no", "off", "0" -> false;
            default -> null;
        };
    }

    /** Reads a local switch as the running config does. Only an absent switch takes its default. */
    public static boolean localSwitch(Map<?, ?> values, String key) {
        if (!values.containsKey(key)) return false;
        Object raw = values.get(key);
        Boolean pause = raw instanceof Boolean || raw instanceof String || raw instanceof Number ? flag(raw) : null;
        if (pause == null) throw new IllegalStateException(key + " in config.yml must be true or false");
        return pause;
    }

    private static Object whole(double number) {
        return number == (int) number ? (Object) (int) number : (Object) number;
    }

    /** A check's own {@code option}, such as its shown name, where a file sets it; null when none does. */
    @Nullable
    String option(String check, String option) {
        for (String key : ServerChecks.optionKeys(check, option, nameVersion())) {
            Object value = written(key);
            if (value != null && !(value instanceof Map<?, ?>)) return text(value);
        }
        return null;
    }

    /** A punishment group as its file has it: its name there, or its place where the file only lists it. */
    record WrittenGroup(String name, Object group) {}

    /** The groups of punishments.yml in its order. */
    List<WrittenGroup> groups() {
        Object punishments = written("Punishments");
        List<WrittenGroup> groups = new ArrayList<>();
        if (punishments instanceof Map<?, ?> named) {
            named.forEach((name, group) ->
                    groups.add(new WrittenGroup(name instanceof String text ? text : place(groups), group)));
            return groups;
        }
        if (punishments == null) punishments = find(shipped, "Punishments");
        Iterable<?> listed = punishments instanceof Map<?, ?> named
                ? named.values()
                : punishments instanceof List<?> list ? list : List.of();
        for (Object group : listed) groups.add(new WrittenGroup(place(groups), group));
        return groups;
    }

    private static String place(List<WrittenGroup> groups) {
        return "Group " + (groups.size() + 1);
    }

    /** The version of the check names punishments.yml is written in. */
    int punishmentVersion() {
        return CheckNames.version(written(CheckNames.PUNISHMENTS_KEY));
    }

    /** punishments.yml, read once. */
    FilePunishments punishments() {
        FilePunishments read = punishments;
        if (read == null) punishments = read = new FilePunishments(this, everyCommand(), commandWords());
        return read;
    }

    /** The stable keys of the checks config.yml turns off, read once. */
    Set<String> checksOff() {
        Set<String> read = checksOff;
        if (read == null)
            checksOff = read = find(BaseConfigManager.CHECKS_OFF_KEY) instanceof List<?> names
                    ? Set.copyOf(BaseConfigManager.checkKeys(names, BaseConfigManager.CHECKS_OFF_KEY))
                    : Set.of();
        return read;
    }

    /** Whether staff set {@code key} too, with a command or by hand in config.yml. */
    static boolean isSwitch(String key) {
        return SWITCHES.contains(key) || !checks(key).isEmpty();
    }

    /** What config.yml says of the switch {@code key}, as the text of its value; null for any other key. */
    @Nullable
    String switched(String key) {
        if (SWITCHES.contains(key)) return String.valueOf(setting(key));
        List<String> checks = checks(key);
        if (checks.isEmpty()) return null;
        List<String> off = checks.stream().filter(checksOff()::contains).toList();
        return off.isEmpty() ? "true" : off.size() == checks.size() ? "false" : off.toString();
    }

    /** The stable keys of this build's checks {@code key} switches. */
    private static List<String> checks(String key) {
        if (!key.startsWith("on:")) return List.of();
        return ServerChecks.named(key.substring("on:".length())).stream()
                .map(CheckCatalog.Entry::stableKey)
                .toList();
    }

    /** Whether a check no punishment group names does not run. */
    boolean skipsUnheld() {
        Object skips = find(Check.SKIP_UNHELD_KEY);
        return skips != null && Boolean.TRUE.equals(flag(skips));
    }

    /** The first words {@code cloud.remote-config-commands} names, with commas between; {@code *} for every command. */
    public String allowedCommands() {
        return everyCommand()
                ? "*"
                : commandWords().stream()
                        .filter(word -> word.matches("[A-Za-z0-9_:.-]{1,64}"))
                        .sorted()
                        .limit(50)
                        .collect(Collectors.joining(","));
    }

    /** Whether {@code cloud.remote-config-commands} names no commands but all of them. */
    private boolean everyCommand() {
        Object words = find(COMMANDS_KEY);
        return words == null || words instanceof List<?> list && list.contains("*");
    }

    /** The first words a step of the website may run beside a kick and a ban, {@code cloud.remote-config-commands}. */
    private Set<String> commandWords() {
        Object words = everyCommand() ? COMMANDS : find(COMMANDS_KEY);
        Set<String> allowed = new HashSet<>();
        if (words instanceof List<?> list)
            for (Object word : list) allowed.add(String.valueOf(word).strip());
        return allowed;
    }

    /** The entries of {@code cloud.remote-config-keep}: what the server keeps for itself, whatever the website says. */
    private List<String> kept() {
        List<String> kept = new ArrayList<>();
        if (!(find(KEEP_KEY) instanceof List<?> entries)) return kept;
        for (Object entry : entries) {
            String text = String.valueOf(entry).strip();
            kept.add(text.endsWith(".") ? text.substring(0, text.length() - 1) : text);
        }
        return kept;
    }

    /** Whether the server keeps {@code key} for itself. */
    boolean keeps(String key) {
        List<String> kept = kept();
        if (kept.isEmpty()) return false;
        return switch (ConfigKey.parse(key)) {
            case ConfigKey.Setting setting -> keepsSetting(kept, setting.key());
            case ConfigKey.CheckField field when field.field().equals("on") -> keepsCheck(kept, field.check());
            default -> isPunishment(key) && kept.contains(PUNISHMENTS);
        };
    }

    /** Whether the server keeps the whole punishments.yml for itself. */
    boolean keepsPunishments() {
        return kept().contains(PUNISHMENTS);
    }

    /** Whether {@code key} says what punishments.yml does: who alerts when, what a group holds, what a step runs. */
    static boolean isPunishment(String key) {
        return switch (ConfigKey.parse(key)) {
            case ConfigKey.Setting ignored -> false;
            case ConfigKey.CheckField field -> !Set.of("on", "nm", "ds").contains(field.field());
            default -> true;
        };
    }

    /** By the setting's key, the one this server's files have it under, or a beginning of either up to a dot. */
    private boolean keepsSetting(List<String> kept, String key) {
        List<String> keys = new ArrayList<>(ServerChecks.settingKeys(key, nameVersion()));
        keys.add(key);
        for (String entry : kept)
            for (String each : keys) if (each.equals(entry) || each.startsWith(entry + ".")) return true;
        return false;
    }

    private boolean keepsCheck(List<String> kept, String check) {
        for (String entry : kept) {
            if (!entry.startsWith("on:")) continue;
            String name = entry.substring("on:".length());
            if (name.equalsIgnoreCase(check)) return true;
            for (CheckCatalog.Entry named : CheckCatalog.named(name, nameVersion()))
                if (named.name().equals(check)) return true;
        }
        return false;
    }

    /** The entries of {@code cloud.remote-config-keep} that keep nothing the website could set. */
    public List<String> keptForNothing() {
        List<String> nothing = new ArrayList<>();
        for (String entry : kept()) {
            boolean something = entry.equals(PUNISHMENTS)
                    || entry.startsWith("on:" + ConfigKey.CLOUD)
                    || ConfigRules.get().settings().stream().anyMatch(key -> keepsSetting(List.of(entry), key))
                    || ServerChecks.names().stream().anyMatch(check -> keepsCheck(List.of(entry), check));
            if (!something) nothing.add(entry);
        }
        return nothing;
    }

    /** What the values of a managed config depend on here. */
    Server checked() {
        FilePunishments punishments = punishments();
        Set<String> staff = new HashSet<>();
        Set<String> whole = new HashSet<>();
        for (String key : List.of("cloud.staff-ban.command", "cloud.staff-ban.temp-command")) {
            String command = ConfigTexts.bare((String) setting(key));
            if (command.isEmpty()) continue;
            staff.add(OwnCommands.head(command));
            whole.add("ban " + command);
        }
        return new Server(
                punishments.commands(),
                new OwnCommands(everyCommand(), commandWords(), Set.of(), staff, whole),
                id -> {
                    FileGroup group = punishments.group(id);
                    return group == null ? 0 : group.hidden().size();
                },
                this::lines);
    }
}
