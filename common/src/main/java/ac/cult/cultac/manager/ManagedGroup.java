package ac.cult.cultac.manager;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.manager.PunishmentLedger.GroupState;
import ac.grim.grimac.api.AbstractCheck;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * A punishment group of a managed config on one connection. It runs console commands only, and a command that runs once
 * runs once in a window.
 */
final class ManagedGroup extends PunishGroup {
    private final ManagedPunishments.Group group;
    // Where each check counts by itself, the groups of those that flagged, by name: several checks may have one.
    private final @Nullable Map<String, PunishGroup> byCheck;

    /** @param checks the checks in the group, which are the cloud's categories for flags without an exact check */
    ManagedGroup(
            ManagedPunishments.Group group,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state) {
        this(group, checks, cloudCategories, state, group.rule().each() ? new HashMap<>() : null);
    }

    private ManagedGroup(
            ManagedPunishments.Group group,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state,
            @Nullable Map<String, PunishGroup> byCheck) {
        super(checks, cloudCategories, state, group.title(), group.rule().minimumChecks());
        this.group = group;
        this.byCheck = byCheck;
    }

    /** What a player's flags count in when they first count in a group with {@code rule}. */
    static GroupState state(ManagedPunishments.Rule rule) {
        return rule.each() ? GroupState.eachCheck() : counting(rule);
    }

    private static GroupState counting(ManagedPunishments.Rule rule) {
        List<ParsedCommand> commands = new ArrayList<>();
        for (ManagedPunishments.Step step : rule.steps())
            commands.add(new ParsedCommand(step.at(), step.every(), new BanCommand(step.command(), step.bans())));
        return GroupState.create(commands, rule.window() * 1000, false);
    }

    @Override
    PunishGroup counting(Check check, @Nullable String cloudCheck) {
        if (byCheck == null) return this;
        String key = cloudCheck == null ? check.getLatestName() : ManagedPunishments.cloudKey(cloudCheck);
        synchronized (byCheck) {
            return byCheck.computeIfAbsent(
                    key,
                    counted -> new ManagedGroup(
                            group, checks, cloudCategories, state.of(counted, () -> counting(group.rule())), null));
        }
    }

    @Override
    Collection<PunishGroup> counting() {
        if (byCheck == null) return List.of(this);
        synchronized (byCheck) {
            return List.copyOf(byCheck.values());
        }
    }

    @Override
    boolean fellBack(ParsedCommand command, int violationCount) {
        return false;
    }

    /**
     * Goes up with every flag, however many leave the window, and starts over at the window's count once a flag finds
     * the window empty or the count under the threshold.
     */
    @Override
    long reached(ParsedCommand command, int violationCount) {
        boolean emptied = violations.countAfter(command.countedThrough, true) == violations.size(true);
        if (emptied) command.nextBoundary = command.threshold;
        command.counted = emptied || violationCount < command.threshold ? violationCount : countedOn(command);
        command.countedThrough = violations.added(true);
        return command.counted;
    }

    /** The count of {@code command} with the flags added since {@link #reached} gave it. */
    private long countedOn(ParsedCommand command) {
        return command.counted + violations.added(true) - command.countedThrough;
    }

    /** A whole interval on, also where the command ran late for want of different checks. */
    @Override
    long nextBoundary(ParsedCommand command, long reached) {
        return reached + command.interval;
    }

    @Override
    boolean mayReach(ParsedCommand command, int violationCount, int pending, long now) {
        return violationCount == pending
                || violations.expires(now, removeViolationsAfter)
                || countedOn(command) + pending >= command.nextBoundary;
    }

    @Override
    boolean holdsExactCloudChecks() {
        return group.rule().namesCloudChecks();
    }

    @Override
    boolean names(@Nullable String cloudCheck) {
        return cloudCheck != null && group.rule().names(cloudCheck);
    }

    @Override
    boolean holds(Check check, @Nullable String cloudCheck) {
        return group.rule().holds(check, cloudCheck);
    }
}
