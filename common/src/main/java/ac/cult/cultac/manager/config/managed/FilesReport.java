package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.AlertLevel;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Step;
import ac.cult.cultac.manager.config.managed.ConfigRules.Type;
import ac.cult.cultac.manager.config.managed.FilePunishments.FileGroup;
import ac.cult.cultac.manager.config.managed.FilePunishments.FileStep;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * What a server's own files say, in the keys of a managed config, for the website to show. It holds the settings of the
 * rules file, the checks and the punishment groups and nothing else: what stays on the server has no way into it.
 *
 * @param values each key as the files give it
 * @param commands by a group's steps, the ones that stand there without their command, with it
 * @param shared for an alert level that counts together with other checks, how many checks share the count
 * @param fresh whether the files are as the jar ships them, for everything the website could set
 */
public record FilesReport(
        Map<String, Object> values, Map<String, Object> commands, Map<String, Object> shared, boolean fresh) {
    /** The most the service takes of one report, and of its parts. */
    static final int MAX_BYTES = 1 << 20;

    private static final int MAX_KEYS = 20_000;
    private static final int MAX_GROUPS = 1_000;
    private static final int MAX_STEPS = 64;
    private static final int MAX_TEXT = 8_000;

    public static FilesReport of(ServerFiles files) {
        return of(files, Map.of());
    }

    /** {@code switched}: the switches config.yml holds by their keys, which {@code files}, read before, may lack. */
    public static FilesReport of(ServerFiles files, Map<String, Boolean> switched) {
        FilePunishments punishments = files.punishments();
        Map<String, Object> shared = new LinkedHashMap<>();
        punishments.levels().keySet().forEach(check -> {
            share(shared, check, "al", "ae", punishments.alertSharers(check));
            share(shared, check, "dc", "de", punishments.discordSharers(check));
        });
        Map<String, Object> values = values(files);
        values.putAll(switched);
        ServerFiles shipped = files.asShipped();
        boolean fresh = files.groups().equals(shipped.groups())
                && files.punishmentVersion() == shipped.punishmentVersion()
                && values.equals(values(shipped));
        return new FilesReport(
                Collections.unmodifiableMap(values),
                Collections.unmodifiableMap(commands(punishments)),
                Collections.unmodifiableMap(shared),
                fresh);
    }

    private static Map<String, Object> commands(FilePunishments punishments) {
        Map<String, Object> commands = new LinkedHashMap<>();
        for (FileGroup group : punishments.groups()) {
            List<Object> told = new ArrayList<>();
            for (Step step : group.told()) told.add(step.value());
            if (!told.isEmpty()) commands.put("g:" + group.id() + ":steps", told);
        }
        return commands;
    }

    private static void share(Map<String, Object> shared, String check, String at, String every, int sharers) {
        if (sharers < 2) return;
        shared.put(at + ":" + check, sharers);
        shared.put(every + ":" + check, sharers);
    }

    private static Map<String, Object> values(ServerFiles files) {
        Map<String, Object> values = new LinkedHashMap<>();
        ConfigRules rules = ConfigRules.get();
        for (String key : rules.settings()) {
            Object value = files.setting(key);
            // An address with a password in it, or a webhook, is no picture to show.
            if (rules.rule(key).type() == Type.URL
                    && ConfigTexts.url((String) value, rules.limits().text()) != null) continue;
            values.put(key, value);
        }
        FilePunishments punishments = files.punishments();
        Set<String> off = files.checksOff();
        for (String check : ServerChecks.names()) {
            values.put("on:" + check, runs(files, punishments, off, check));
            level(values, punishments.levels().get(check));
            for (String option : List.of("nm", "ds")) {
                String text = files.option(check, option.equals("nm") ? "displayname" : "description");
                if (text != null) values.put(option + ":" + check, text);
            }
        }
        for (FileGroup group : punishments.groups()) if (!group.steps().isEmpty()) group(values, group);
        for (String kind : List.of("ban", "kick")) values.put("cmd:" + kind, punishments.shared(kind));
        return values;
    }

    /** Whether the check runs: no file turns it off, and it is in a group where the others are skipped. */
    private static boolean runs(ServerFiles files, FilePunishments punishments, Set<String> off, String check) {
        if (ServerChecks.named(check).stream()
                .map(CheckCatalog.Entry::stableKey)
                .allMatch(off::contains)) return false;
        return !files.skipsUnheld()
                || punishments.groups().stream()
                        .anyMatch(group -> Boolean.TRUE.equals(group.checks().get(check)));
    }

    private static void level(Map<String, Object> values, AlertLevel level) {
        String check = level.check();
        values.put("al:" + check, level.alert().at());
        values.put("ae:" + check, level.alert().never() ? 1 : level.alert().every());
        values.put("dc:" + check, level.discord().at());
        values.put("de:" + check, level.discord().never() ? 1 : level.discord().every());
        values.put("aw:" + check, level.window());
        values.put("hi:" + check, !level.log().never());
        values.put(
                "tx:" + check,
                level.format().equals(AlertLevel.SUSPECTED) ? ConfigChecker.SUSPECTED : ConfigChecker.DETECTED);
    }

    private static void group(Map<String, Object> values, FileGroup group) {
        String prefix = "g:" + group.id();
        values.put(prefix + ":on", true);
        values.put(prefix + ":name", group.title());
        values.put(prefix + ":win", Math.max(0, group.rule().removeViolationsAfter()));
        values.put(prefix + ":mode", "all");
        values.put(prefix + ":min", group.rule().minimumChecks());
        List<Object> steps = new ArrayList<>();
        for (FileStep step : group.steps()) steps.add(step.step().value());
        values.put(prefix + ":steps", steps);
        group.checks().forEach((check, held) -> {
            // Flags that only alert are in no punishment.
            if (!ServerChecks.alertsOnly(check)) values.put(prefix + "+" + check, held);
        });
    }

    /** Names what the report says: another text once anything in it changed. */
    public String sha() {
        return ConfigValues.sha256(
                Map.of("values", values, "commands", commands, "shared", shared, "fresh", fresh));
    }

    /** The report as the service takes it; null when it is larger than the service takes. */
    public @Nullable String json(String server, String tier, String build) {
        if (values.size() > MAX_KEYS || !values.values().stream().allMatch(value -> fits(value, MAX_TEXT))) return null;
        Set<String> groups = new HashSet<>();
        for (Map.Entry<String, Object> value : values.entrySet()) {
            String group = ConfigKey.groupOf(value.getKey());
            if (group == null) continue;
            groups.add(group);
            if (value.getValue() instanceof List<?> steps && steps.size() > MAX_STEPS) return null;
        }
        if (groups.size() > MAX_GROUPS) return null;
        JsonObject json = new JsonObject();
        json.addProperty("server", server);
        json.addProperty("tier", tier);
        json.addProperty("build", build);
        json.addProperty("sha", sha());
        json.addProperty("fresh", fresh);
        json.add("values", ConfigValues.json(values));
        json.add("commands", ConfigValues.json(commands));
        json.add("shared", ConfigValues.json(shared));
        String text = json.toString();
        return text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES ? null : text;
    }

    private static boolean fits(Object value, int max) {
        if (value instanceof String text) return text.length() <= max;
        if (value instanceof Map<?, ?> map) return map.values().stream().allMatch(item -> fits(item, max));
        return !(value instanceof List<?> list)
                || list.size() <= max && list.stream().allMatch(item -> fits(item, max));
    }
}
