package ac.cult.cultac.checks.info;

import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.manager.AlertLevel;
import ac.cult.cultac.manager.BanCommand;
import ac.cult.cultac.manager.ManagedPunishments;
import ac.cult.cultac.manager.PunishmentRules;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/**
 * What this server does with each check, from the groups {@code PunishmentManager} loads: those of {@code
 * punishments.yml}, and what the website set over them.
 */
public final class CheckPolicy {
    /** A command by its first word; {@code bans}: it bans, whatever that word is. */
    public record Action(String command, int threshold, boolean bans) {}

    public record Group(
            List<String> selectors,
            @Nullable Integer alertAt,
            boolean recorded,
            boolean webhook,
            List<Action> actions) {}

    public enum Handling {
        AUTOMATIC,
        ALERTS,
        RECORDED,
        NONE,
        OFF
    }

    public record Status(List<Group> groups) {
        public Handling handling(boolean running) {
            if (!running) return Handling.OFF;
            if (!actions().isEmpty()) return Handling.AUTOMATIC;
            if (alertAt() != null) return Handling.ALERTS;
            if (recorded() || webhook()) return Handling.RECORDED;
            return Handling.NONE;
        }

        public @Nullable Integer alertAt() {
            Integer lowest = null;
            for (Group group : groups) {
                if (group.alertAt() != null && (lowest == null || group.alertAt() < lowest)) lowest = group.alertAt();
            }
            return lowest;
        }

        public boolean recorded() {
            return groups.stream().anyMatch(Group::recorded);
        }

        public boolean webhook() {
            return groups.stream().anyMatch(Group::webhook);
        }

        public List<Action> actions() {
            List<Action> actions = new ArrayList<>();
            for (Group group : groups) actions.addAll(group.actions());
            return actions;
        }
    }

    private final List<Group> groups;
    private final int nameVersion;
    private final @Nullable ManagedPunishments managed;

    private CheckPolicy(List<Group> groups, int nameVersion, @Nullable ManagedPunishments managed) {
        this.groups = groups;
        this.nameVersion = nameVersion;
        this.managed = managed;
    }

    public static CheckPolicy of(ConfigManager config) {
        CheckPolicy files = parse(
                config.getStringListElse("Punishments", new ArrayList<>()),
                CheckNames.version(config, CheckNames.PUNISHMENTS_KEY));
        ManagedPunishments managed = ManagedPunishments.of(config);
        return managed == null ? files : new CheckPolicy(files.groups, files.nameVersion, managed);
    }

    /** The {@code Punishments} groups {@link PunishmentRules} reads, naming checks as the newest name version does. */
    public static CheckPolicy parse(List<?> punishments) {
        return parse(punishments, CheckNames.LATEST);
    }

    /** The {@code Punishments} groups {@link PunishmentRules} reads, naming checks as {@code nameVersion} does. */
    public static CheckPolicy parse(List<?> punishments, int nameVersion) {
        List<Group> groups = new ArrayList<>();
        for (PunishmentRules.Group rule :
                PunishmentRules.parse(punishments, nameVersion).groups()) {
            Integer alertAt = null;
            boolean recorded = false;
            boolean webhook = false;
            List<Action> actions = new ArrayList<>();
            for (PunishmentRules.Command command : rule.commands()) {
                int threshold = command.threshold();
                switch (PunishmentRules.isAlert(command.command()) ? "[alert]" : command.command()) {
                    case "[alert]", "[proxy]" -> {
                        if (alertAt == null || threshold < alertAt) alertAt = threshold;
                    }
                    case "[log]" -> recorded = true;
                    case "[webhook]" -> webhook = true;
                    default -> {
                        BanCommand read = BanCommand.parse(command.command());
                        actions.add(new Action(commandWord(read.command()), threshold, read.ban()));
                    }
                }
            }
            groups.add(new Group(rule.selectors(), alertAt, recorded, webhook, List.copyOf(actions)));
        }
        return new CheckPolicy(List.copyOf(groups), nameVersion, null);
    }

    // The word lands in a MiniMessage template: strip anything that could be a tag, color code or placeholder.
    private static String commandWord(String command) {
        String word = command.strip();
        int space = word.indexOf(' ');
        if (space >= 0) word = word.substring(0, space);
        if (word.startsWith("/")) word = word.substring(1);
        return "/" + word.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_:.-]", "");
    }

    public Status status(CheckCatalog.Entry entry) {
        String name = entry.name(nameVersion).toLowerCase(Locale.ROOT);
        String altName = entry.altName();
        if (altName != null) altName = altName.toLowerCase(Locale.ROOT);
        Class<? extends CloudFlagCheck> cloud = CloudFlagCheck.of(entry.name());
        boolean alertsOnly = cloud != null && CloudFlagCheck.alertsOnly(cloud);
        AlertLevel level = managed == null ? null : managed.levels().checks().get(entry.name());
        List<Group> matched = new ArrayList<>();
        if (level != null) {
            matched.add(new Group(
                    List.of(),
                    level.alert().never() ? null : level.alert().at(),
                    !level.log().never(),
                    !level.discord().never(),
                    List.of()));
        }
        for (int g = 0; g < groups.size() && (managed == null || managed.files()); g++) {
            Group group = groups.get(g);
            if (!PunishmentRules.holds(group.selectors(), name, altName, nameVersion)) continue;
            boolean punishes =
                    !alertsOnly && (managed == null || !managed.changed().contains(g));
            matched.add(new Group(
                    group.selectors(),
                    level == null ? group.alertAt() : null,
                    level == null && group.recorded(),
                    level == null && group.webhook(),
                    punishes ? group.actions() : List.of()));
        }
        if (managed != null && !alertsOnly) {
            for (ManagedPunishments.Group group : managed.groups()) {
                if (group.rule().holds(entry)) matched.add(new Group(List.of(), null, false, false, actions(group)));
            }
        }
        return new Status(List.copyOf(matched));
    }

    private static List<Action> actions(ManagedPunishments.Group group) {
        List<Action> actions = new ArrayList<>();
        for (ManagedPunishments.Step step : group.rule().steps())
            actions.add(new Action(commandWord(step.command()), step.at(), step.bans()));
        return actions;
    }
}
