package ac.cult.cultac.manager;

import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckNameAudit;
import ac.cult.cultac.manager.ManagedPunishments.AlertLevels;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/**
 * The punishment groups' flags and used commands of each player, shared by the player's connections and kept after
 * the last one ends while a group's window still holds something.
 *
 * <p>A reload tells it the groups it loads: {@link #clear} starts every player over, while {@link #change} keeps every
 * player's state of each group that stays the same.
 */
final class PunishmentLedger {
    static final PunishmentLedger INSTANCE = new PunishmentLedger(10_000);

    private final int capacity;
    private final Map<UUID, Entry> connected = new HashMap<>();
    // Players with no connection whose kept state feeds only built-in actions, oldest first.
    private final LinkedHashMap<UUID, Departed> left = new LinkedHashMap<>();
    // Players with no connection whose kept state feeds a console command, oldest first; dropped last.
    private final LinkedHashMap<UUID, Departed> leftPunishable = new LinkedHashMap<>();
    // The groups connections load, and the ones the last change replaced: a connection that has yet to reload counts in
    // those, and undo returns to them.
    private @Nullable Loaded current;
    private @Nullable Loaded replaced;
    private long generation;

    /** @param capacity the most players with no connection whose state is kept */
    PunishmentLedger(int capacity) {
        this.capacity = capacity;
    }

    /**
     * Joins the connection {@code owner} of {@code id} to the state its other connection counts in, or to the state
     * its last connection left while that still counts, as long as no {@link #clear} came between; otherwise to {@code
     * fresh}. A connection may read changed groups before the {@link #change} to them, or the ones before it after it:
     * each group that is the same goes on for it, and another starts fresh.
     */
    synchronized List<GroupState> attach(
            UUID id, Object owner, List<NamedGroup> groups, List<GroupState> fresh, long now) {
        Entry entry = connected.get(id);
        if (entry == null) {
            Departed departed = left.remove(id);
            if (departed == null) departed = leftPunishable.remove(id);
            Loaded loaded = departed == null ? null : goingOn(groups, departed.loaded);
            entry = new Entry();
            entry.start(loaded == null ? load(groups) : loaded, generation);
            if (loaded != null) departed.restore(entry.states, now);
            connected.put(id, entry);
        } else {
            Loaded loaded = goingOn(groups, entry.loaded);
            if (entry.generation != generation || loaded == null) entry.start(load(groups), generation);
            else entry.loaded = loaded;
        }
        Share share = new Share(owner);
        entry.shares.add(share);
        return entry.join(share, fresh);
    }

    /**
     * Starts the state of {@code id} over with {@code fresh} for a reload of the connection {@code owner}; joins the
     * state another connection of {@code id} already started over, and leaves the shared state alone for a connection
     * that has ended.
     */
    synchronized List<GroupState> restart(UUID id, Object owner, List<NamedGroup> groups, List<GroupState> fresh) {
        Entry entry = connected.get(id);
        Share share = entry == null ? null : entry.share(owner);
        if (share == null) return fresh;
        Loaded loaded = find(groups, entry.loaded);
        if (share.states == entry.states || entry.generation != generation || loaded == null) {
            entry.start(load(groups), generation);
        } else {
            entry.loaded = loaded;
        }
        return entry.join(share, fresh);
    }

    /**
     * Takes the connection {@code owner} of {@code id} to {@code groups} after a {@link #change}: the state of each group
     * that stayed the same goes on, and the others start with {@code fresh}. A connection that has yet to start over
     * for an earlier {@link #clear} starts over.
     */
    synchronized List<GroupState> keep(UUID id, Object owner, List<NamedGroup> groups, List<GroupState> fresh) {
        Entry entry = connected.get(id);
        Share share = entry == null ? null : entry.share(owner);
        if (share == null) return fresh;
        if (entry.generation != generation) {
            entry.start(load(groups), generation);
        } else {
            Loaded loaded = find(groups, entry.loaded);
            entry.loaded = loaded == null ? entry.loaded.changed(groups) : loaded;
        }
        return entry.join(share, fresh);
    }

    /**
     * {@code groups} with ids that go on from those of {@code own}, or null when no change led from one to the other.
     * Settings another plugin hands one connection are in no change, and may come without the groups' names.
     */
    private @Nullable Loaded find(List<NamedGroup> groups, Loaded own) {
        if (current != null && current.line == own.line) {
            if (current.groups.equals(groups)) return current;
            if (replaced != null && replaced.groups.equals(groups)) return replaced;
        }
        return own.rules().equals(rules(groups)) ? own : null;
    }

    /** {@link #find}, else the ids of the groups that are the same in the ones connections load; null when none can be. */
    private @Nullable Loaded goingOn(List<NamedGroup> groups, Loaded own) {
        Loaded loaded = find(groups, own);
        return loaded == null && current != null && current.line == own.line ? current.changed(groups) : loaded;
    }

    private static List<Object> rules(List<NamedGroup> groups) {
        return groups.stream().map(NamedGroup::rule).toList();
    }

    /** {@code groups} for states that start over, with the ids other players' states have in them. */
    private Loaded load(List<NamedGroup> groups) {
        if (current == null) current = Loaded.first(groups);
        if (current.groups.equals(groups)) return current;
        return replaced != null && replaced.groups.equals(groups) ? replaced : Loaded.first(groups);
    }

    /**
     * Ends the connection {@code owner} of {@code id}; the groups whose window still holds something stay. Past the
     * capacity, the players whose state feeds only built-in actions go first, oldest first.
     */
    synchronized void detach(UUID id, Object owner, long now) {
        Entry entry = connected.get(id);
        if (entry == null || !entry.shares.removeIf(share -> share.owner == owner) || !entry.shares.isEmpty()) return;
        connected.remove(id);
        if (entry.generation == generation) {
            Departed departed = Departed.of(entry.loaded, entry.states, now);
            if (departed != null) (departed.punishable ? leftPunishable : left).put(id, departed);
        }
        dropExpired(left, now, true);
        dropExpired(leftPunishable, now, true);
        if (kept() <= capacity) return;
        dropExpired(left, now, false);
        dropExpired(leftPunishable, now, false);
        dropOldest(left);
        dropOldest(leftPunishable);
    }

    /** Drops the expired players, up to the first one that lasts when {@code headOnly}. */
    private static void dropExpired(LinkedHashMap<UUID, Departed> players, long now, boolean headOnly) {
        Iterator<Departed> oldest = players.values().iterator();
        while (oldest.hasNext()) {
            if (oldest.next().lasts(now)) {
                if (headOnly) return;
            } else {
                oldest.remove();
            }
        }
    }

    private void dropOldest(LinkedHashMap<UUID, Departed> players) {
        Iterator<Departed> oldest = players.values().iterator();
        while (kept() > capacity && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    /** Drops the state of every player with no connection, and of each connection that has not reloaded since. */
    synchronized void clear() {
        left.clear();
        leftPunishable.clear();
        current = null;
        replaced = null;
        generation++;
    }

    /** {@link #clear()} for a reload that loads {@code groups}. */
    synchronized void clear(List<NamedGroup> groups) {
        clear();
        current = Loaded.first(groups);
    }

    /**
     * Moves every player to {@code groups}, which connections take with {@link #keep}. Each group that is the same
     * before and after goes on where it is, for players with no connection too; a new or changed one starts empty.
     */
    synchronized void change(List<NamedGroup> groups) {
        if (current == null) current = Loaded.first(groups);
        if (current.groups.equals(groups)) return;
        if (replaced != null) {
            // Undo reaches back over one change, so what the one before this took away is over.
            Set<GroupId> over = new HashSet<>(replaced.ids);
            over.removeAll(new HashSet<>(current.ids));
            for (Entry entry : connected.values()) entry.states.keySet().removeAll(over);
            left.values().removeIf(departed -> over.containsAll(Arrays.asList(departed.groups)));
            leftPunishable.values().removeIf(departed -> over.containsAll(Arrays.asList(departed.groups)));
            dropLevels(replaced.levels(), current.levels());
        }
        replaced = current;
        current = current.changed(groups);
    }

    /** Drops what checks counted by levels {@code before} had and {@code now} has not. */
    private void dropLevels(@Nullable AlertLevels before, @Nullable AlertLevels now) {
        if (before == null || now == null || before.equals(now)) return;
        for (Entry entry : connected.values()) entry.states.values().forEach(state -> state.keep(now, before));
        for (Map<UUID, Departed> players : List.of(left, leftPunishable))
            for (Departed departed : players.values()) for (GroupState state : departed.held) state.keep(now, before);
    }

    /** Takes back the {@link #change} that replaced {@code groups}: every player's state is where it was before it. */
    synchronized void undo(List<NamedGroup> groups) {
        if (current == null || current.groups.equals(groups)) return;
        if (replaced == null || !replaced.groups.equals(groups)) {
            change(groups);
            return;
        }
        Loaded undone = current;
        current = replaced;
        replaced = undone;
    }

    /** The players with no connection whose state is kept. */
    synchronized int kept() {
        return left.size() + leftPunishable.size();
    }

    /**
     * A group with its name in the file, or null without one, and the version of the check names its entries are
     * written in.
     *
     * @param rule what the group does: a {@link PunishmentRules.Group}, a {@link ManagedPunishments.Rule}, or the {@link
     *     AlertLevels} of all checks that alert by their own flags, which count as one group that never changes
     * @param punishes whether its console commands run
     */
    record NamedGroup(@Nullable String name, int nameVersion, Object rule, boolean punishes) {
        /** Whether both are the same group, whatever its name. In another version an entry may mean other checks. */
        private boolean same(NamedGroup other) {
            if (rule instanceof AlertLevels) return other.rule instanceof AlertLevels;
            if (!rule.equals(other.rule)) return false;
            if (nameVersion == other.nameVersion || !(rule instanceof PunishmentRules.Group group)) return true;
            for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
                if (CheckNameAudit.holds(group.selectors(), check, nameVersion)
                        != CheckNameAudit.holds(group.selectors(), check, other.nameVersion)) return false;
            }
            return true;
        }
    }

    /** What a group's states go by, the same object for as long as every {@link #change} leaves the group as it is. */
    private static final class GroupId {}

    /**
     * The groups one reload read, each with its id.
     *
     * @param line the same object in every one a change led to from the same first one; ids of two lines tell nothing
     *     about each other
     * @param commandIds what the counts of each group's console commands go by, another one once a change stopped or
     *     started them
     */
    private record Loaded(Object line, List<NamedGroup> groups, List<GroupId> ids, List<GroupId> commandIds) {
        private List<Object> rules() {
            return PunishmentLedger.rules(groups);
        }

        private @Nullable AlertLevels levels() {
            for (NamedGroup group : groups) if (group.rule instanceof AlertLevels levels) return levels;
            return null;
        }

        private static Loaded first(List<NamedGroup> groups) {
            return new Loaded(new Object(), groups, unused(groups), unused(groups));
        }

        private static List<GroupId> unused(List<NamedGroup> groups) {
            return groups.stream().map(group -> new GroupId()).toList();
        }

        /**
         * {@code next} with the ids of the groups that are the same here, each taken once: by the group of the same name,
         * else in order.
         */
        private Loaded changed(List<NamedGroup> next) {
            GroupId[] taken = new GroupId[next.size()];
            GroupId[] commands = new GroupId[next.size()];
            List<GroupId> free = new ArrayList<>(ids);
            for (boolean byName : new boolean[] {true, false}) {
                for (int n = 0; n < taken.length; n++) {
                    for (int g = 0; taken[n] == null && g < ids.size(); g++) {
                        NamedGroup group = groups.get(g);
                        if (group.same(next.get(n))
                                && (!byName || group.name != null && group.name.equals(next.get(n).name))
                                && free.remove(ids.get(g))) {
                            taken[n] = ids.get(g);
                            if (group.punishes == next.get(n).punishes) commands[n] = commandIds.get(g);
                        }
                    }
                }
            }
            for (int n = 0; n < taken.length; n++) {
                if (taken[n] == null) taken[n] = new GroupId();
                if (commands[n] == null) commands[n] = new GroupId();
            }
            return new Loaded(line, next, List.of(taken), List.of(commands));
        }
    }

    /** A group's flags and commands, apart from the checks of a connection. */
    static final class GroupState {
        private final List<ParsedCommand> commands;
        private final ViolationWindow violations = new ViolationWindow();
        private final int removeViolationsAfter;
        private final @Nullable GroupState notifications;
        // Where each check counts by itself, the state of each by what it counts as; the group has no flags of its own.
        private final @Nullable Map<Object, GroupState> byCheck;
        private @Nullable GroupId commandId;
        private long commandsFrom;

        private GroupState(
                List<ParsedCommand> commands,
                int removeViolationsAfter,
                @Nullable GroupState notifications,
                @Nullable Map<Object, GroupState> byCheck) {
            this.commands = commands;
            this.removeViolationsAfter = removeViolationsAfter;
            this.notifications = notifications;
            this.byCheck = byCheck;
        }

        // A mixed group needs two independent windows, including across disconnects. Only built-in actions
        // may use the window containing experimental flags. Console commands can have arbitrary aliases.
        static GroupState create(List<ParsedCommand> commands, int lifetime, boolean includesAlertsOnly) {
            GroupState notifications = null;
            if (includesAlertsOnly && commands.stream().anyMatch(command -> !command.builtin())) {
                List<ParsedCommand> actions =
                        commands.stream().filter(ParsedCommand::builtin).toList();
                if (!actions.isEmpty()) {
                    notifications = new GroupState(actions, lifetime, null, null);
                    commands.removeIf(ParsedCommand::builtin);
                }
            }
            return new GroupState(commands, lifetime, notifications, null);
        }

        /** The state of a group in which each check counts by itself. */
        static GroupState eachCheck() {
            return new GroupState(List.of(), 0, null, new HashMap<>());
        }

        /** The state of the check that counts as {@code key} here; {@code fresh} from its first flag on. */
        GroupState of(Object key, Supplier<GroupState> fresh) {
            synchronized (byCheck) {
                return byCheck.computeIfAbsent(key, ignored -> fresh.get());
            }
        }

        List<ParsedCommand> commands() {
            return commands;
        }

        ViolationWindow violations() {
            return violations;
        }

        int removeViolationsAfter() {
            return removeViolationsAfter;
        }

        /** The window mark after which flags count toward the console commands. */
        long commandsFrom() {
            return commandsFrom;
        }

        @Nullable
        GroupState notifications() {
            return notifications;
        }

        /** Drops the states of the levels {@code now} does not have, which {@code before} may have had. */
        private void keep(AlertLevels now, AlertLevels before) {
            if (byCheck == null) return;
            synchronized (byCheck) {
                byCheck.keySet().removeIf(key -> key instanceof AlertLevel level && !now.gives(level, before));
            }
        }

        /** Starts the console commands over when they last ran under another id than {@code commandId}. */
        private void runCommands(GroupId commandId) {
            synchronized (violations) {
                if (this.commandId != null && this.commandId != commandId) {
                    commandsFrom = violations.added(true);
                    for (ParsedCommand command : commands) if (!command.builtin()) command.startOver(commandsFrom);
                }
                this.commandId = commandId;
            }
        }

        /** Drops what is older than the window and the runs waiting for a server; true when something is left. */
        boolean age(long now) {
            if (byCheck != null) {
                synchronized (byCheck) {
                    byCheck.values().removeIf(state -> !state.age(now));
                    return !byCheck.isEmpty();
                }
            }
            synchronized (violations) {
                violations.expire(now, removeViolationsAfter);
                boolean holds = violations.size() > 0;
                if (notifications != null) holds |= notifications.age(now);
                for (ParsedCommand command : commands) {
                    command.waiting = null;
                    if (command.interval > 0 || command.executeCount == 0) continue;
                    if (now - command.usedAt > removeViolationsAfter) {
                        command.executeCount = 0;
                        command.withheldThrough = violations.added(!command.builtin());
                    } else {
                        holds = true;
                    }
                }
                return holds;
            }
        }

        boolean runsConsoleCommands() {
            if (byCheck != null) {
                synchronized (byCheck) {
                    return byCheck.values().stream().anyMatch(GroupState::runsConsoleCommands);
                }
            }
            for (ParsedCommand command : commands) {
                if (!command.builtin()) return true;
            }
            return false;
        }
    }

    /** The groups of a player with no connection whose window still holds something. */
    private record Departed(Loaded loaded, GroupId[] groups, GroupState[] held, boolean punishable) {
        private static @Nullable Departed of(Loaded loaded, Map<GroupId, GroupState> states, long now) {
            GroupId[] groups = new GroupId[states.size()];
            GroupState[] held = new GroupState[states.size()];
            int count = 0;
            boolean punishable = false;
            for (Map.Entry<GroupId, GroupState> state : states.entrySet()) {
                GroupState group = state.getValue();
                if (!group.age(now)) continue;
                groups[count] = state.getKey();
                held[count++] = group;
                punishable |= group.runsConsoleCommands();
            }
            if (count == 0) return null;
            return new Departed(loaded, Arrays.copyOf(groups, count), Arrays.copyOf(held, count), punishable);
        }

        private void restore(Map<GroupId, GroupState> states, long now) {
            for (int i = 0; i < held.length; i++) {
                held[i].age(now);
                states.put(groups[i], held[i]);
            }
        }

        private boolean lasts(long now) {
            boolean lasts = false;
            for (GroupState group : held) lasts |= group.age(now);
            return lasts;
        }
    }

    /** A connection and the states it counts in, which are not the entry's after another connection started those over. */
    private static final class Share {
        private final Object owner;
        private Map<GroupId, GroupState> states;

        private Share(Object owner) {
            this.owner = owner;
        }
    }

    private static final class Entry {
        private final List<Share> shares = new ArrayList<>(1);
        private Loaded loaded;
        private Map<GroupId, GroupState> states;
        // The ledger's generation when the states started; a clear moves the ledger to the next one.
        private long generation;

        private void start(Loaded loaded, long generation) {
            this.loaded = loaded;
            this.states = new HashMap<>();
            this.generation = generation;
        }

        private @Nullable Share share(Object owner) {
            for (Share share : shares) if (share.owner == owner) return share;
            return null;
        }

        /** Moves {@code share} to the entry's states, in the groups' order; a group without one takes its fresh one. */
        private List<GroupState> join(Share share, List<GroupState> fresh) {
            share.states = states;
            List<GroupState> joined = new ArrayList<>(fresh.size());
            for (int g = 0; g < fresh.size(); g++) {
                GroupState state = states.putIfAbsent(loaded.ids.get(g), fresh.get(g));
                if (state == null) state = fresh.get(g);
                if (loaded.groups.get(g).punishes) state.runCommands(loaded.commandIds.get(g));
                joined.add(state);
            }
            return joined;
        }
    }
}
