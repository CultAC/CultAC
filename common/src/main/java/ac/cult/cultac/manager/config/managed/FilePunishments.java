package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckNameAudit;
import ac.cult.cultac.manager.AlertLevel;
import ac.cult.cultac.manager.AlertLevel.Every;
import ac.cult.cultac.manager.BanCommand;
import ac.cult.cultac.manager.FirstAlerts;
import ac.cult.cultac.manager.PunishmentRules;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Step;
import ac.cult.cultac.manager.config.managed.ConfigTexts.OwnCommands;
import ac.cult.cultac.manager.config.managed.ServerFiles.WrittenGroup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * A server's punishments.yml read as a managed config has it: every group with an id, its checks by their newest names
 * and its console commands as steps, and what the first flags of each check would alert.
 */
final class FilePunishments {
    private static final String EXACT_CLOUD = "=cloud:";
    private static final int MAX_ID = 20;
    /** Leaves room for a number within {@link ConfigChecker#MAX_NAME}. */
    private static final int MAX_TITLE = 58;
    private static final int MAX_TOLD = 2_000;
    /** What a kick and a ban step run where neither the website nor a group says. */
    private static final Map<String, String> COMMANDS =
            Map.of("ban", "ban %player% Cheating", "kick", "kick %player% Unfair advantage");

    /**
     * A console command and the step it shows as.
     *
     * @param command the command as the file has it, after its flags
     * @param step the step; one that builds before {@code told} cannot show has no command text of its own
     * @param told the step with its command, whatever that is
     */
    record FileStep(PunishmentRules.Command command, Step step, Step told) {
        boolean is(Step given) {
            return given.equals(step) || given.equals(told);
        }
    }

    /**
     * One group of the file.
     *
     * @param title its name as the website takes one: a short line no other group has
     * @param checks whether each check the entries name is in it, by the check's newest name; an exact cloud check the
     *     entries leave out of its category stands as false
     * @param steps its console commands, fewest flags first
     */
    record FileGroup(
            String id, String title, PunishmentRules.Group rule, Map<String, Boolean> checks, List<FileStep> steps) {
        /** The commands of the steps only the server's own file knows, in the order of the steps. */
        List<String> hidden() {
            return steps.stream()
                    .filter(step -> step.step().hidden())
                    .map(step -> step.command().command())
                    .toList();
        }

        /** The {@link #hidden} steps as they are, for the people who edit the config; none when one cannot be sent. */
        List<Step> told() {
            List<Step> told = steps.stream()
                    .filter(step -> step.step().hidden())
                    .map(FileStep::told)
                    .toList();
            return told.stream().allMatch(step -> ConfigTexts.line(step.cmd(), MAX_TOLD) == null) ? told : List.of();
        }
    }

    private final PunishmentRules rules;
    private final int nameVersion;
    private final OwnCommands commands;
    private final List<FileGroup> groups = new ArrayList<>();
    private final Map<String, AlertLevel> levels = new LinkedHashMap<>();
    private final Map<String, Integer> alertSharers = new HashMap<>();
    private final Map<String, Integer> discordSharers = new HashMap<>();

    /**
     * @param any whether {@code cloud.remote-config-commands} allows every command
     * @param words the first words it allows a step to run
     */
    FilePunishments(ServerFiles files, boolean any, Set<String> words) {
        List<WrittenGroup> written = files.groups();
        nameVersion = files.punishmentVersion();
        rules = PunishmentRules.parse(written.stream().map(WrittenGroup::group).toList(), nameVersion);
        commands = commands(any, words);
        Set<String> ids = new HashSet<>();
        Set<String> titles = new HashSet<>();
        for (int g = 0; g < rules.groups().size(); g++) {
            WrittenGroup group = written.get(g);
            PunishmentRules.Group rule = rules.groups().get(g);
            groups.add(new FileGroup(
                    id(group.name(), g, ids),
                    title(group.name(), g, titles),
                    rule,
                    checks(rule, entries(group.group())),
                    steps(rule)));
        }
        for (String check : ServerChecks.names()) levels.put(check, level(check));
    }

    private OwnCommands commands(boolean any, Set<String> words) {
        Set<String> kicks = new HashSet<>();
        Set<String> bans = new HashSet<>();
        Set<String> whole = new HashSet<>();
        for (PunishmentRules.Group rule : rules.groups()) {
            for (PunishmentRules.Command command : rule.commands()) {
                if (builtin(command.command())) continue;
                BanCommand ban = BanCommand.parse(command.command());
                String text = ConfigTexts.bare(ban.command());
                String kind = ConfigTexts.kind(text, ban.ban());
                whole.add(kind + " " + text);
                switch (kind) {
                    case "kick" -> kicks.add(OwnCommands.head(text));
                    case "ban" -> bans.add(OwnCommands.head(text));
                    default -> {}
                }
            }
        }
        return new OwnCommands(any, Set.copyOf(words), Set.copyOf(kicks), Set.copyOf(bans), Set.copyOf(whole));
    }

    static boolean builtin(String command) {
        return PunishmentRules.isAlert(command)
                || command.equals("[webhook]")
                || command.equals("[log]")
                || command.equals("[proxy]");
    }

    /** The groups the plugin runs; a file with a mistake ends before it. */
    PunishmentRules rules() {
        return rules;
    }

    int nameVersion() {
        return nameVersion;
    }

    /** What the server's own files let a step run. */
    OwnCommands commands() {
        return commands;
    }

    List<FileGroup> groups() {
        return groups;
    }

    @Nullable
    FileGroup group(String id) {
        for (FileGroup group : groups) if (group.id().equals(id)) return group;
        return null;
    }

    /** The command steps without one of their own run: the first of its kind the groups run, else a plain one. */
    String shared(String kind) {
        for (FileGroup group : groups)
            for (FileStep step : group.steps())
                if (step.step().does().equals(kind)) return step.step().cmd();
        return COMMANDS.get(kind);
    }

    /** What the first flags of each check alert, by its newest name. */
    Map<String, AlertLevel> levels() {
        return levels;
    }

    /** How many checks count together for the staff alert of {@code check}. */
    int alertSharers(String check) {
        return alertSharers.getOrDefault(check, 1);
    }

    /** How many checks count together for the Discord alert of {@code check}. */
    int discordSharers(String check) {
        return discordSharers.getOrDefault(check, 1);
    }

    /** The lower-case letters and digits of {@code name}, at most {@value #MAX_ID}, with a number added when taken. */
    private static String id(String name, int place, Set<String> taken) {
        String plain = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (plain.isEmpty()) plain = "group" + (place + 1);
        if (plain.length() > MAX_ID) plain = plain.substring(0, MAX_ID);
        String id = plain;
        for (int number = 2; !taken.add(id); number++) id = plain + number;
        return id;
    }

    private static String title(String name, int place, Set<String> taken) {
        String line = name.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", " ").strip();
        if (line.isEmpty()) line = "Group " + (place + 1);
        if (line.length() > MAX_TITLE) line = line.substring(0, MAX_TITLE);
        String title = line;
        for (int number = 2; !taken.add(title.toLowerCase(Locale.ROOT)); number++) title = line + " (" + number + ")";
        return title;
    }

    private static List<String> entries(Object group) {
        List<String> entries = new ArrayList<>();
        if (group instanceof Map<?, ?> parts && parts.get("checks") instanceof List<?> checks)
            for (Object check : checks) entries.add(String.valueOf(check));
        return entries;
    }

    private Map<String, Boolean> checks(PunishmentRules.Group rule, List<String> entries) {
        Map<String, Boolean> checks = new LinkedHashMap<>();
        for (String check : ServerChecks.names()) if (holds(rule, check)) checks.put(check, true);
        for (String entry : rule.exact() ? entries : List.<String>of()) {
            String match = entry.startsWith("!") ? entry.substring(1) : entry;
            if (!match.toLowerCase(Locale.ROOT).startsWith(EXACT_CLOUD)) continue;
            String name = match.substring(EXACT_CLOUD.length());
            boolean held = false;
            for (CheckCatalog.Entry kind : stableKinds())
                held |= rule.holds(lower(kind.name(nameVersion)), lower(kind.altName()), lower(name));
            boolean kinds = stableKinds().stream().anyMatch(kind -> checks.containsKey(kind.name()));
            if (held || kinds) checks.put(ConfigKey.cloud(name), held);
        }
        return Collections.unmodifiableMap(checks);
    }

    private static List<CheckCatalog.Entry> stableKinds() {
        return CheckCatalog.ENTRIES.stream()
                .filter(check -> CloudFlagCheck.of(check.name()) != null && !ServerChecks.alertsOnly(check.name()))
                .toList();
    }

    /** Whether the group holds a check with the newest name {@code check}, by the name its file has for it. */
    private boolean holds(PunishmentRules.Group rule, String check) {
        for (CheckCatalog.Entry entry : ServerChecks.named(check))
            if (CheckNameAudit.holds(rule.selectors(), entry, nameVersion)) return true;
        return false;
    }

    private static @Nullable String lower(@Nullable String name) {
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    private List<FileStep> steps(PunishmentRules.Group rule) {
        List<FileStep> steps = new ArrayList<>();
        for (PunishmentRules.Command command : rule.commands()) {
            if (builtin(command.command())) continue;
            BanCommand ban = BanCommand.parse(command.command());
            String text = ConfigTexts.bare(ban.command());
            String kind = ConfigTexts.kind(text, ban.ban());
            boolean shown =
                    ConfigTexts.command(kind, text, ConfigRules.get().limits().command(), commands.listed()) == null;
            Every when = FirstAlerts.when(command);
            steps.add(new FileStep(
                    command,
                    new Step(when.at(), shown ? kind : "run", when.every(), shown ? text : ConfigTexts.ON_SERVER),
                    new Step(when.at(), kind, when.every(), text)));
        }
        steps.sort(Comparator.comparingInt(step -> step.step().at()));
        return List.copyOf(steps);
    }

    private AlertLevel level(String check) {
        FirstAlerts first = FirstAlerts.of(check, rules.groups(), group -> holds(group, check));
        if (first.alertGroup() >= 0) alertSharers.put(check, sharers(groups.get(first.alertGroup())));
        if (first.discordGroup() >= 0) discordSharers.put(check, sharers(groups.get(first.discordGroup())));
        return first.level();
    }

    private static int sharers(FileGroup group) {
        return (int) group.checks().values().stream().filter(held -> held).count();
    }
}
