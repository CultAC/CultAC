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
    private final GroupState owner;
    // Where each check counts by itself, the groups of those that flagged, by name: several checks may have one.
    private final @Nullable Map<String, PunishGroup> byCheck;

    /** @param checks the checks in the group, which are the cloud's categories for flags without an exact check */
    ManagedGroup(
            ManagedPunishments.Group group,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state) {
        this(group, checks, cloudCategories, state, state, group.rule().each() ? new HashMap<>() : null);
    }

    private ManagedGroup(
            ManagedPunishments.Group group,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state,
            GroupState owner,
            @Nullable Map<String, PunishGroup> byCheck) {
        super(checks, cloudCategories, state, group.title(), group.rule().minimumChecks());
        this.group = group;
        this.owner = owner;
        this.byCheck = byCheck;
    }

    @Override
    GroupState commandGroup() {
        return owner;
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
                            group, checks, cloudCategories, state.of(counted, () -> counting(group.rule())), owner, null));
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
