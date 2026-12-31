package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.AlertLevel;
import ac.cult.cultac.manager.ManagedPunishments;
import ac.cult.cultac.manager.ManagedPunishments.AlertLevels;
import ac.cult.cultac.manager.ManagedPunishments.Categories;
import ac.cult.cultac.manager.ManagedPunishments.CloudText;
import ac.cult.cultac.manager.ManagedPunishments.OwnLevel;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Server;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Step;
import ac.cult.cultac.manager.config.managed.FilePunishments.FileGroup;
import ac.cult.cultac.manager.config.managed.FilePunishments.FileStep;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * What one server makes of a {@link Revision}: the settings it reads in place of its files', and its punishments.
 *
 * @param revision null when nobody can read the revision the server ran
 * @param settings by the dotted keys this server's files have them under
 * @param punishments null when punishments.yml alone decides
 * @param cloudOff the exact cloud checks that are off, as {@link ManagedPunishments#cloudKey} names them
 * @param skipped the keys this build does not know or cannot use
 * @param kept the keys the server's own files decide: those they keep for themselves, with one word for all of
 *     punishments.yml, and the switches staff set to something else since the revision did
 * @param switches when the server took each switch of the revision that staff set too, but those its files keep
 * @param ban the command a ban without one of its own runs; null when the server has none it can run
 */
public record ManagedConfig(
        @Nullable Revision revision,
        Map<String, Object> settings,
        @Nullable ManagedPunishments punishments,
        Set<String> cloudOff,
        List<String> skipped,
        List<String> kept,
        Map<String, Long> switches,
        @Nullable String ban) {

    /** A revision this server does not run: why, by key. */
    public static final class Refused extends Exception {
        private final transient Map<String, String> reasons;

        Refused(Map<String, String> reasons) {
            super(reasons.toString());
            this.reasons = reasons;
        }

        public Map<String, String> reasons() {
            return reasons;
        }
    }

    /** The command a ban without one of its own runs on a server whose {@code files} alone decide. */
    public static String ban(ServerFiles files) {
        return files.punishments().shared("ban");
    }

    private static final Set<String> LEVEL_FIELDS = Set.of("al", "ae", "dc", "de", "aw", "hi", "tx");

    /**
     * What this server runs for a revision the service sent.
     *
     * @throws Refused when one value of it is not allowed
     */
    public static ManagedConfig of(Revision revision, ServerFiles files) throws Refused {
        Builder builder = new Builder(revision, files);
        if (!builder.reasons.isEmpty()) throw new Refused(builder.reasons);
        return builder.build();
    }

    /**
     * What this server runs for a revision it ran before. What does not fit the server after an update or a change of its
     * files is left out, a group with such a part as a whole: nothing is punished sooner than the revision says.
     */
    public static ManagedConfig saved(Revision revision, ServerFiles files) {
        return new Builder(revision, files).build();
    }

    /**
     * {@link #kept} as the switches are in force on the server, by its files or a command of staff: {@code settings} by
     * their keys, and {@code off} the checks that are off, by their stable keys.
     */
    public List<String> kept(Map<String, Boolean> settings, Set<String> off) {
        Set<String> now = new LinkedHashSet<>(kept);
        for (String key : switches.keySet()) {
            Object value = revision.values().get(key);
            boolean same = key.startsWith("on:")
                    ? ServerChecks.named(key.substring("on:".length())).stream()
                            .allMatch(check -> value.equals(!off.contains(check.stableKey())))
                    : value.equals(settings.get(key));
            if (same) now.remove(key);
            else now.add(key);
        }
        return List.copyOf(now);
    }

    /** The settings of {@link #kept(Map, Set)} that staff switched, as they are in force: {@code settings} by their keys. */
    public Map<String, Boolean> staffSet(Map<String, Boolean> settings) {
        Map<String, Boolean> set = new LinkedHashMap<>();
        settings.forEach((key, now) -> {
            if (switches.containsKey(key) && !now.equals(revision.values().get(key))) set.put(key, now);
        });
        return set;
    }

    /**
     * What this server runs when the revision it ran cannot be read: its own files, without the kicks, bans and other
     * commands the revision may have taken out of them.
     */
    static ManagedConfig withheld(ServerFiles files) {
        FilePunishments own = files.punishments();
        Set<Integer> every = new HashSet<>();
        for (int g = 0; g < own.groups().size(); g++) every.add(g);
        AlertLevels levels = new AlertLevels(Map.of(), Map.of(), new Categories(List.of(), own.nameVersion()));
        return new ManagedConfig(
                null,
                Map.of(),
                new ManagedPunishments(true, Set.copyOf(every), Map.of(), List.of(), levels, Map.of(), Set.of(), false),
                Set.of(),
                List.of(),
                List.of(),
                Map.of(),
                null);
    }

    /** Sorts the values of a revision and makes them into what the server runs. */
    private static final class Builder {
        private final Revision revision;
        private final ServerFiles files;
        private final FilePunishments own;
        private final ConfigChecker checker = new ConfigChecker(ConfigRules.get());
        private final Server server;
        private final Map<String, Object> values = new LinkedHashMap<>();
        private final Map<String, String> reasons = new LinkedHashMap<>();
        private final Set<String> skipped = new LinkedHashSet<>();
        private final List<String> kept = new ArrayList<>();
        private final Map<String, Long> switches = new LinkedHashMap<>();
        /** The groups with a part this server cannot use, which punish nobody. */
        private final Set<String> broken = new HashSet<>();

        Builder(Revision revision, ServerFiles files) {
            this.revision = revision;
            this.files = files;
            own = files.punishments();
            server = files.checked();
            if (files.keepsPunishments()) kept.add(ServerFiles.PUNISHMENTS);
            revision.values().forEach(this::sort);
            ConfigChecker.whole(values, revision.files())
                    .forEach((key, reason) -> refuse(key, values.get(key), reason));
            for (String key : reasons.keySet()) values.remove(key);
        }

        private void sort(String key, Object value) {
            if (files.keeps(key)) {
                if (!ServerFiles.isPunishment(key)) kept.add(key);
                return;
            }
            if (!checker.known(key)) {
                skipped.add(key);
                return;
            }
            String reason = checker.refusal(key, value, server);
            if (reason != null) refuse(key, value, reason);
            else if (staffSetOtherwise(key, value)) kept.add(key);
            else values.put(key, value);
        }

        /** Whether {@code key} is a switch staff set to something else than {@code value} since the revision did. */
        private boolean staffSetOtherwise(String key, Object value) {
            String now = files.switched(key);
            if (now == null) return false;
            Revision.Word word = revision.words().get(key);
            switches.put(key, word == null ? 0 : word.at());
            return word != null && word.staff(now) && !now.equals(value.toString());
        }

        private void refuse(String key, Object value, String reason) {
            reasons.put(key, reason);
            skipped.add(key);
            if (!(ConfigKey.parse(key) instanceof ConfigKey.GroupField field)) return;
            broken.add(field.group());
        }

        private ManagedConfig build() {
            return new ManagedConfig(
                    revision,
                    Collections.unmodifiableMap(settings()),
                    punishments(),
                    cloudOff(),
                    List.copyOf(skipped),
                    List.copyOf(kept),
                    Collections.unmodifiableMap(switches),
                    shared("ban"));
        }

        // ---------------------------------------------------------------- the settings

        private Map<String, Object> settings() {
            Map<String, Object> settings = new LinkedHashMap<>();
            Set<String> off = files.checksOff();
            Set<String> offNow = new LinkedHashSet<>(off);
            int nameVersion = files.nameVersion();
            values.forEach((key, value) -> {
                switch (ConfigKey.parse(key)) {
                    case ConfigKey.Setting setting -> {
                        for (String there : ServerChecks.settingKeys(setting.key(), nameVersion))
                            settings.put(there, value);
                    }
                    case ConfigKey.CheckField field
                    when field.field().equals("nm") || field.field().equals("ds") -> {
                        String option = field.field().equals("nm") ? "displayname" : "description";
                        for (String there : ServerChecks.optionKeys(field.check(), option, nameVersion))
                            settings.put(there, value);
                    }
                    case ConfigKey.CheckField field
                    when field.field().equals("on") -> {
                        for (CheckCatalog.Entry check : ServerChecks.named(field.check())) {
                            if (Boolean.TRUE.equals(value)) offNow.remove(check.stableKey());
                            else offNow.add(check.stableKey());
                        }
                    }
                    default -> {}
                }
            });
            if (!offNow.equals(off))
                settings.put(BaseConfigManager.CHECKS_OFF_KEY, List.copyOf(offNow));
            return settings;
        }

        private Set<String> cloudOff() {
            Set<String> off = new HashSet<>();
            values.forEach((key, value) -> {
                if (ConfigKey.parse(key) instanceof ConfigKey.CheckField field
                        && field.field().equals("on")
                        && ServerChecks.cloud(field.check())
                        && Boolean.FALSE.equals(value)) off.add(cloudKey(field.check()));
            });
            return Set.copyOf(off);
        }

        // ---------------------------------------------------------------- the punishments

        /** The key flags of an exact cloud check go by. */
        private static String cloudKey(String check) {
            return check.toLowerCase(Locale.ROOT);
        }

        private @Nullable ManagedPunishments punishments() {
            if (files.keepsPunishments()) return null;
            FilePunishments levelsFrom =
                    revision.files() ? own : files.asShipped().punishments();
            AlertLevels levels = levels(levelsFrom);
            Map<String, CloudText> texts = cloudTexts();
            Set<Integer> changed = new HashSet<>();
            Map<Integer, String> titles = new LinkedHashMap<>();
            List<ManagedPunishments.Group> groups = new ArrayList<>();
            Set<String> ids = new LinkedHashSet<>();
            for (String key : values.keySet()) {
                String id = ConfigKey.groupOf(key);
                if (id != null) ids.add(id);
            }
            ids.addAll(broken);
            Set<String> held = held();
            for (String id : ids) {
                FileGroup file = revision.files() ? own.group(id) : null;
                if (file == null || file.steps().isEmpty()) {
                    if (Boolean.TRUE.equals(part(id, "on")) && !broken.contains(id))
                        groups.add(new ManagedPunishments.Group(id, title(id, "New group"), -1, rule(id, null)));
                    continue;
                }
                int place = own.groups().indexOf(file);
                if (broken.contains(id) || Boolean.FALSE.equals(part(id, "on"))) {
                    changed.add(place);
                } else if (changes(id, file)) {
                    changed.add(place);
                    groups.add(new ManagedPunishments.Group(id, title(id, file.title()), place, rule(id, file)));
                } else if (part(id, "name") != null) {
                    titles.put(place, title(id, file.title()));
                }
            }
            boolean untouched = changed.isEmpty() && titles.isEmpty() && groups.isEmpty();
            if (revision.files() && untouched && levels.none() && texts.isEmpty() && held.isEmpty()) return null;
            return new ManagedPunishments(
                    revision.files(),
                    Set.copyOf(changed),
                    Map.copyOf(titles),
                    List.copyOf(groups),
                    levels,
                    texts,
                    revision.files() ? held : null,
                    !revision.files() || values.keySet().stream().anyMatch(Builder::ofCloudCheck));
        }

        /** Whether {@code key} says what the flags of an exact cloud check do. */
        private static boolean ofCloudCheck(String key) {
            return switch (ConfigKey.parse(key)) {
                case ConfigKey.CheckField field -> !field.field().equals("on") && ServerChecks.cloud(field.check());
                case ConfigKey.Member member -> ServerChecks.cloud(member.check());
                default -> false;
            };
        }

        private @Nullable Object part(String group, String field) {
            return values.get(new ConfigKey.GroupField(group, field).text());
        }

        private String title(String id, String otherwise) {
            return part(id, "name") instanceof String name ? name.strip() : otherwise;
        }

        /** The checks the revision turns on, which run even where no group of the files names them. */
        private Set<String> held() {
            Set<String> held = new HashSet<>();
            values.forEach((key, value) -> {
                if (ConfigKey.parse(key) instanceof ConfigKey.CheckField field
                        && field.field().equals("on")
                        && Boolean.TRUE.equals(value)
                        && !ServerChecks.cloud(field.check())) held.add(field.check());
            });
            return Collections.unmodifiableSet(held);
        }

        /** The checks the revision puts into the group or takes out of it. */
        private Map<String, Boolean> members(String id) {
            Map<String, Boolean> members = new LinkedHashMap<>();
            values.forEach((key, value) -> {
                if (ConfigKey.parse(key) instanceof ConfigKey.Member member
                        && member.group().equals(id)) members.put(member.check(), (Boolean) value);
            });
            return members;
        }

        /** Whether what the revision says of the group makes it another than the file's. */
        private boolean changes(String id, FileGroup file) {
            if (part(id, "win") instanceof Integer window
                    && window != file.rule().removeViolationsAfter()) return true;
            if (part(id, "min") instanceof Integer minimum
                    && minimum != file.rule().minimumChecks()) return true;
            if ("each".equals(part(id, "mode"))) return true;
            if (part(id, "steps") instanceof List<?> steps && !same(Step.of(steps), file.steps())) return true;
            return members(id).entrySet().stream()
                    .anyMatch(member -> differs(member.getKey(), member.getValue(), file));
        }

        private static boolean same(List<Step> given, List<FileStep> file) {
            if (given.size() != file.size()) return false;
            for (int i = 0; i < given.size(); i++) if (!file.get(i).is(given.get(i))) return false;
            return true;
        }

        /** Whether a group that holds {@code check}, or does not, is another than its {@code file}'s or an empty one. */
        private static boolean differs(String check, boolean in, @Nullable FileGroup file) {
            Boolean named = file == null ? null : file.checks().get(check);
            // An exact cloud check may be in the file's group with its category.
            if (named == null && file != null && ServerChecks.cloud(check)) return true;
            return in != (named != null && named);
        }

        /** What the group does: what the revision says, else its group in the file, else what a new group does. */
        private ManagedPunishments.Rule rule(String id, @Nullable FileGroup file) {
            Map<String, Boolean> checks = new LinkedHashMap<>();
            members(id).forEach((check, in) -> {
                if (differs(check, in, file)) checks.put(ServerChecks.cloud(check) ? cloudKey(check) : check, in);
            });
            Object window = part(id, "win");
            Object minimum = part(id, "min");
            return new ManagedPunishments.Rule(
                    window != null
                            ? (Integer) window
                            : file != null ? file.rule().removeViolationsAfter() : 900,
                    "each".equals(part(id, "mode")),
                    minimum != null
                            ? (Integer) minimum
                            : file != null ? file.rule().minimumChecks() : 1,
                    List.copyOf(steps(id, file)),
                    Collections.unmodifiableMap(checks),
                    file == null ? null : file.rule(),
                    own.nameVersion());
        }

        private List<ManagedPunishments.Step> steps(String id, @Nullable FileGroup file) {
            List<ManagedPunishments.Step> steps = new ArrayList<>();
            if (!(part(id, "steps") instanceof List<?> given)) {
                if (file != null)
                    for (FileStep step : file.steps())
                        steps.add(asInTheFile(step.step(), step.command().command()));
                return steps;
            }
            List<String> hidden = file == null ? List.of() : file.hidden();
            int next = 0;
            for (Step step : Step.of(given)) {
                if (step.hidden()) {
                    if (next < hidden.size()) steps.add(asInTheFile(step, hidden.get(next)));
                    next++;
                    continue;
                }
                String command = step.cmd().isEmpty() ? shared(step.does()) : step.cmd();
                if (command != null)
                    steps.add(new ManagedPunishments.Step(
                            step.at(), step.every(), command, step.does().equals("ban")));
            }
            return steps;
        }

        /** A command of punishments.yml, which says itself whether it bans, run when {@code step} says. */
        private static ManagedPunishments.Step asInTheFile(Step step, String command) {
            return ManagedPunishments.Step.of(step.at(), step.every(), command);
        }

        /** The command of the steps without one of their own; null when the revision's cannot run here. */
        private @Nullable String shared(String kind) {
            String key = new ConfigKey.SharedCommand(kind).text();
            if (skipped.contains(key)) return null;
            return values.get(key) instanceof String command ? ConfigTexts.bare(command) : own.shared(kind);
        }

        private AlertLevels levels(FilePunishments from) {
            Map<String, Map<String, Object>> set = new LinkedHashMap<>();
            values.forEach((key, value) -> {
                if (ConfigKey.parse(key) instanceof ConfigKey.CheckField field && LEVEL_FIELDS.contains(field.field()))
                    set.computeIfAbsent(field.check(), check -> new LinkedHashMap<>())
                            .put(field.field(), value);
            });
            Map<String, AlertLevel> checks = new LinkedHashMap<>();
            if (!revision.files()) checks.putAll(from.levels());
            Map<String, OwnLevel> cloud = new LinkedHashMap<>();
            set.forEach((check, fields) -> {
                OwnLevel level = level(fields);
                if (ServerChecks.cloud(check)) cloud.put(cloudKey(check), level);
                else checks.put(check, level.over(check, from.levels().get(check)));
            });
            return new AlertLevels(
                    Collections.unmodifiableMap(checks),
                    Collections.unmodifiableMap(cloud),
                    new Categories(from.rules().groups(), from.nameVersion()));
        }

        private static OwnLevel level(Map<String, Object> fields) {
            Object text = fields.get("tx");
            return new OwnLevel(
                    (Integer) fields.get("al"),
                    (Integer) fields.get("ae"),
                    (Integer) fields.get("dc"),
                    (Integer) fields.get("de"),
                    (Integer) fields.get("aw"),
                    (Boolean) fields.get("hi"),
                    text == null
                            ? null
                            : text.equals(ConfigChecker.SUSPECTED) ? AlertLevel.SUSPECTED : AlertLevel.DETECTED);
        }

        private Map<String, CloudText> cloudTexts() {
            Map<String, CloudText> texts = new LinkedHashMap<>();
            values.forEach((key, value) -> {
                if (!(ConfigKey.parse(key) instanceof ConfigKey.CheckField field) || !ServerChecks.cloud(field.check()))
                    return;
                CloudText now = texts.getOrDefault(cloudKey(field.check()), CloudText.NONE);
                if (field.field().equals("nm"))
                    texts.put(cloudKey(field.check()), new CloudText((String) value, now.description()));
                else if (field.field().equals("ds"))
                    texts.put(cloudKey(field.check()), new CloudText(now.name(), (String) value));
            });
            return Collections.unmodifiableMap(texts);
        }
    }
}
