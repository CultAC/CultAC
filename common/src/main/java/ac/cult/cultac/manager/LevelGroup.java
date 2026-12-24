package ac.cult.cultac.manager;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.manager.AlertLevel.Every;
import ac.cult.cultac.manager.ManagedPunishments.AlertLevels;
import ac.cult.cultac.manager.PunishmentLedger.GroupState;
import ac.cult.cultac.manager.ViolationWindow.Toward;
import ac.grim.grimac.api.AbstractCheck;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/** The checks of one connection that alert by their own flags: a table, with counts only for those that flagged. */
final class LevelGroup extends PunishGroup {
    private final AlertLevels levels;
    private final AbstractCheck[] known;
    private final Map<AlertLevel, PunishGroup> byLevel = new HashMap<>();

    /** @param known every check of the connection */
    LevelGroup(AlertLevels levels, GroupState state, AbstractCheck[] known) {
        super(Set.of(), List.of(), state, "", 1);
        this.levels = levels;
        this.known = known;
    }

    @Override
    @Nullable
    Toward toward(AbstractCheck check, @Nullable CloudCause cloud) {
        return counts(check, CloudCause.check(cloud)) ? Toward.BOTH : null;
    }

    @Override
    boolean counts(AbstractCheck check, @Nullable String cloudCheck) {
        return check instanceof Check known && levels.of(known, cloudCheck) != null;
    }

    @Override
    boolean holds(Check check, @Nullable String cloudCheck) {
        return counts(check, cloudCheck);
    }

    @Override
    boolean holdsExactCloudChecks() {
        return !levels.cloud().isEmpty();
    }

    @Override
    PunishGroup counting(Check check, @Nullable String cloudCheck) {
        AlertLevel level = levels.of(check, cloudCheck);
        synchronized (byLevel) {
            return byLevel.computeIfAbsent(
                    level,
                    counted -> new PunishGroup(
                            named(check.getLatestName()),
                            List.of(),
                            state.of(counted, () -> counting(counted)),
                            "",
                            1));
        }
    }

    /** The checks with the newest name {@code name}, which count as one. */
    private Set<AbstractCheck> named(String name) {
        Set<AbstractCheck> named = new HashSet<>();
        for (AbstractCheck check : known)
            if (check instanceof Check each && name.equals(each.getLatestName())) named.add(check);
        return named;
    }

    private static GroupState counting(AlertLevel level) {
        List<ParsedCommand> actions = new ArrayList<>();
        add(actions, level.alert(), alert(level.format()));
        add(actions, level.log(), "[log]");
        add(actions, level.discord(), "[webhook]");
        add(actions, level.proxy(), "[proxy]");
        return GroupState.create(actions, level.window() * 1000, false);
    }

    private static void add(List<ParsedCommand> actions, Every when, String action) {
        if (!when.never()) actions.add(new ParsedCommand(when.at(), when.every(), action));
    }

    /** The built-in action that alerts staff with the message {@code format} names. */
    static String alert(String format) {
        return format.equals(AlertLevel.DETECTED) ? "[alert]" : "[alert:" + format + "]";
    }
}
