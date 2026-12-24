package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Random flags, reconnects, second connections and reloads of both kinds: every command the punishments run has to be the
 * one {@link Model} runs at that step, with the same flags in its text.
 */
class PunishmentLedgerModelTest {
    private static final int SEQUENCES = 1_500;
    private static final int STEPS = 300;
    private static final List<String> CHECKS = List.of("SprintD", "Timer", "Reach", "AimAssist 1", "KillAura 2");

    private record Command(int threshold, int interval, String text) {}

    private record Rule(List<String> checks, List<Command> commands, long windowSeconds, int minimumChecks) {
        boolean fromEnoughChecks(List<Flag> flags) {
            return flags.stream().map(Flag::check).distinct().count() >= minimumChecks;
        }
    }

    private record Group(@Nullable String name, Rule rule) {}

    private record Flag(long time, String check) {}

    /** The groups of one punishments.yml. Two groups with one number are the same group. */
    private record Settings(List<Group> groups, List<Integer> numbers) {}

    /**
     * What the punishments should do. It keeps every flag and drops nothing, so whatever counts follows from the flags'
     * times, and a count can only be another group's when its number is.
     */
    private static final class Model {
        final List<String> ran = new ArrayList<>();
        long now = 1_800_000_000_000L;
        boolean reachable = true;
        boolean holding;
        private final List<Runnable> onTheirWay = new ArrayList<>();
        private Settings current;
        private Settings before;
        private int numbers;
        // How often staff reloaded.
        private int epoch;

        Model(List<Group> groups) {
            current = new Settings(groups, unused(groups));
        }

        private List<Integer> unused(List<Group> groups) {
            return groups.stream().map(group -> numbers++).toList();
        }

        /** Staff reload: every group is a new one. */
        void startOver(List<Group> groups) {
            epoch++;
            current = new Settings(groups, unused(groups));
        }

        /** The other reload: a group with an unchanged rule keeps its number, found by its name or else in order. */
        void change(List<Group> groups) {
            before = current;
            List<Integer> next = new ArrayList<>(Collections.nCopies(groups.size(), null));
            List<Integer> free = new ArrayList<>(before.numbers);
            for (int n = 0; n < groups.size(); n++) {
                Group group = groups.get(n);
                int same = group.name == null ? -1 : before.groups.indexOf(group);
                if (same < 0) continue;
                next.set(n, before.numbers.get(same));
                free.remove(before.numbers.get(same));
            }
            for (int n = 0; n < groups.size(); n++) {
                for (int b = 0; next.get(n) == null && b < before.groups.size(); b++) {
                    if (before.groups.get(b).rule.equals(groups.get(n).rule) && free.remove(before.numbers.get(b))) {
                        next.set(n, before.numbers.get(b));
                    }
                }
                if (next.get(n) == null) next.set(n, numbers++);
            }
            current = new Settings(groups, next);
        }

        void undo() {
            current = before;
        }

        /** The connection adds to what the player's others count, or to what counted when the last one left. */
        void connect(Player player, Connection connection, Settings settings) {
            if (player.counts == null || player.counts.epoch != epoch) player.counts = new Counts(epoch);
            else if (player.connections.isEmpty()) player.counts.comeBack(now);
            connection.counts = player.counts;
            connection.settings = settings;
        }

        /** A connection gets to a reload. Staff's starts the player over unless another connection already did. */
        void reload(Player player, Connection connection, Settings settings, boolean keepCounts) {
            boolean over = player.counts.epoch != epoch || !keepCounts && connection.counts == player.counts;
            if (over) player.counts = new Counts(epoch);
            connection.counts = player.counts;
            connection.settings = settings;
        }

        void flag(Connection connection, String check) {
            for (int g = 0; g < connection.settings.groups.size(); g++) {
                Rule rule = connection.settings.groups.get(g).rule;
                if (!rule.checks.contains(check)) continue;
                Tally tally = connection.counts.tally(connection.settings.numbers.get(g), rule);
                tally.flags.add(new Flag(now, check));
                List<Flag> window = tally.window(0, now);
                for (Progress progress : tally.commands) {
                    // What reaches a command nobody runs is spent, from however few checks it came.
                    if (connection.immune && progress.reached(tally, now)) {
                        progress.pass(tally, now);
                        progress.forget(tally);
                    } else if (!connection.immune && progress.due(tally, now)) {
                        progress.pass(tally, now);
                        send(progress, progress.command.text + " " + count(window, check) + " of " + counts(window));
                    }
                }
            }
        }

        void deliverWaiting(Connection connection) {
            for (int g = 0; g < connection.settings.groups.size(); g++) {
                Tally tally = connection.counts.tally(
                        connection.settings.numbers.get(g), connection.settings.groups.get(g).rule);
                for (Progress progress : tally.commands) {
                    if (progress.waiting == null || progress.onItsWay) continue;
                    if (connection.immune) progress.forget(tally);
                    else if (progress.due(tally, now)) send(progress, progress.waiting);
                    else progress.waiting = null;
                }
            }
        }

        private void send(Progress progress, String line) {
            progress.onItsWay = true;
            onTheirWay.add(() -> {
                progress.onItsWay = false;
                if (reachable) ran.add(line);
                if (progress.command.interval > 0) return;
                progress.usedAt = reachable ? (Long) now : null;
                progress.waiting = reachable ? null : line;
            });
            if (!holding) land();
        }

        void land() {
            holding = false;
            onTheirWay.forEach(Runnable::run);
            onTheirWay.clear();
        }

        private static long count(List<Flag> flags, String check) {
            return flags.stream().filter(flag -> flag.check.equals(check)).count();
        }

        private static String counts(List<Flag> flags) {
            Map<String, Long> byCheck =
                    flags.stream().collect(Collectors.groupingBy(Flag::check, TreeMap::new, Collectors.counting()));
            return byCheck.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .map(entry -> entry.getKey() + " x" + entry.getValue())
                    .collect(Collectors.joining(", "));
        }
    }

    /** What a player's connections count in together, by the number of the group. */
    private static final class Counts {
        final int epoch;
        private final Map<Integer, Tally> tallies = new HashMap<>();

        Counts(int epoch) {
            this.epoch = epoch;
        }

        Tally tally(int number, Rule rule) {
            return tallies.computeIfAbsent(number, group -> new Tally(rule));
        }

        /** A command used longer ago than the window can run again, for the flags from here on. Nothing waits. */
        void comeBack(long now) {
            for (Tally tally : tallies.values()) {
                for (Progress progress : tally.commands) {
                    progress.waiting = null;
                    if (progress.usedAt == null || !tally.isOld(progress.usedAt, now)) continue;
                    progress.usedAt = null;
                    progress.forget(tally);
                }
            }
        }
    }

    /** Every flag a player ever got in one group. */
    private static final class Tally {
        final Rule rule;
        final List<Flag> flags = new ArrayList<>();
        final List<Progress> commands;

        Tally(Rule rule) {
            this.rule = rule;
            commands = rule.commands.stream().map(Progress::new).toList();
        }

        boolean isOld(long time, long now) {
            return now - time > rule.windowSeconds * 1000;
        }

        /** The flags that count, without the first {@code forgotten} ever. */
        List<Flag> window(int forgotten, long now) {
            return flags.stream()
                    .skip(forgotten)
                    .filter(flag -> !isOld(flag.time, now))
                    .toList();
        }
    }

    /** How far one command of a group is. Only a one-time command is ever used or waits. */
    private static final class Progress {
        final Command command;
        int forgotten;
        boolean onItsWay;
        /** The count a repeated command runs at next; the first again once a flag finds fewer in the window. */
        int next;

        @Nullable
        Long usedAt;

        @Nullable
        String waiting;

        Progress(Command command) {
            this.command = command;
            next = command.threshold;
        }

        private List<Flag> counting(Tally tally, long now) {
            return tally.window(command.interval == 0 ? forgotten : 0, now);
        }

        boolean reached(Tally tally, long now) {
            int count = counting(tally, now).size();
            if (count < command.threshold) {
                next = command.threshold;
                return false;
            }
            return command.interval == 0 ? usedAt == null && !onItsWay : count >= next;
        }

        /** A repeated command ran at the count of now: the next time is the next one above it. */
        void pass(Tally tally, long now) {
            while (command.interval > 0 && next <= counting(tally, now).size()) next += command.interval;
        }

        boolean due(Tally tally, long now) {
            return reached(tally, now) && tally.rule.fromEnoughChecks(counting(tally, now));
        }

        void forget(Tally tally) {
            forgotten = tally.flags.size();
            waiting = null;
        }
    }

    private static final class Player {
        final UUID id = UUID.randomUUID();
        final List<Connection> connections = new ArrayList<>();

        @Nullable
        Counts counts;
    }

    /** One connection of a player, to the punishments and to the model. */
    private static final class Connection {
        final CultPlayer player = mock(CultPlayer.class, withSettings().stubOnly());
        final Map<String, Check> checks = new HashMap<>();
        final PunishmentManager punishments;
        // Whether each reload it still has to run keeps the counts.
        final Deque<Boolean> reloads = new ArrayDeque<>();
        boolean immune;
        Counts counts;
        Settings settings;

        Connection(UUID id, Model model, PunishmentLedger ledger) {
            Check cloud = new CloudCombat(player);
            for (String name : CHECKS) {
                CheckInfo info = CheckInfo.builder()
                        .name(name)
                        .stableKey("cult.test." + name)
                        .build();
                checks.put(name, isCloudCheck(name) ? cloud : new Check(player, info) {});
            }
            doReturn(List.copyOf(new HashSet<>(checks.values()))).when(player).getChecks();
            when(player.getUniqueId()).thenReturn(id);
            doAnswer(asked -> immune).when(player).isImmune();
            punishments = new PunishmentManager(player, () -> model.now, ledger);
        }

        void flag(String name) {
            Check check = checks.get(name);
            CloudCause cause = isCloudCheck(name) ? new CloudCause(name, true) : null;
            punishments.handleViolation(check, cause);
            punishments.handleAlert(player, () -> "", () -> "", check, cause);
        }
    }

    private static boolean isCloudCheck(String check) {
        return check.contains(" ");
    }

    @Test
    void thePunishmentsDoWhatTheModelDoes() throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        Logger logger = CultAPI.INSTANCE.getGrimPlugin().getLogger();
        Level level = logger.getLevel();
        // Every command that starts to wait is a warning.
        logger.setLevel(Level.SEVERE);
        try (CommandRecorder platform = new CommandRecorder()) {
            Map<String, Integer> steps = new TreeMap<>();
            for (int s = 0; s < SEQUENCES; s++) new Sequence(s, platform).run(steps);
            for (String step : List.of("change", "publish", "undo", "staff reload", "second connection", "back"))
                assertTrue(steps.getOrDefault(step, 0) > SEQUENCES, step + " in " + steps);
            assertTrue(steps.get("commands") > 20 * SEQUENCES, steps.toString());
        } finally {
            logger.setLevel(level);
        }
    }

    /** One random run; the same number is the same run. */
    private static final class Sequence {
        private final int number;
        private final SplittableRandom random;
        private final CommandRecorder platform;
        private final PunishmentLedger ledger = new PunishmentLedger(100);
        private final List<Rule> rules = new ArrayList<>();
        private final Model model;
        private final List<Player> players = List.of(new Player(), new Player(), new Player());
        // Every punishments.yml so far.
        private final List<List<Group>> read = new ArrayList<>();
        // What a connection reads. A change of the counts comes before its settings are out.
        private Settings published;
        private boolean unpublished;
        private boolean undoable;

        Sequence(int number, CommandRecorder platform) {
            this.number = number;
            this.platform = platform;
            random = new SplittableRandom(20_261_223L + number);
            for (int r = 0; r < 4; r++) rules.add(rule(r));
            model = new Model(edited(List.of()));
            published = model.current;
            read.add(published.groups);
            ledger.clear(PunishmentManager.namedGroups(config(published.groups)));
            platform.reachable = true;
            platform.held = null;
        }

        void run(Map<String, Integer> steps) {
            for (int i = 0; i < STEPS; i++) {
                model.now += gap();
                String step = step();
                steps.merge(step, 1, Integer::sum);
                steps.merge("commands", model.ran.size(), Integer::sum);
                compare(i + ": " + step);
            }
            land();
            compare("the end");
        }

        private void compare(String step) {
            assertEquals(model.ran, platform.ran, "sequence " + number + ", step " + step);
            model.ran.clear();
            platform.ran.clear();
        }

        private String step() {
            Player player = players.get(random.nextInt(players.size()));
            int kind = random.nextInt(100);
            if (kind < 10) return reload();
            if (kind < 14) return platform();
            if (kind < 18) return player.connections.size() < 2 ? connect(player) : leave(player);
            if (player.connections.isEmpty()) return kind < 40 ? connect(player) : "nothing";
            if (kind < 21) return leave(player);
            Connection connection = player.connections.get(random.nextInt(player.connections.size()));
            if (kind < 35) return runReload(player, connection);
            if (kind < 40) {
                connection.punishments.deliverWaiting();
                model.deliverWaiting(connection);
                return "deliver waiting";
            }
            if (kind < 42) {
                connection.immune = !connection.immune;
                return "immunity";
            }
            String check = CHECKS.get(random.nextInt(CHECKS.size()));
            connection.flag(check);
            model.flag(connection, check);
            return "flag";
        }

        private String connect(Player player) {
            Connection connection = new Connection(player.id, model, ledger);
            String step = !player.connections.isEmpty() ? "second connection" : player.counts == null ? "join" : "back";
            connection.punishments.reload(config(published.groups));
            model.connect(player, connection, published);
            player.connections.add(connection);
            return step;
        }

        private String leave(Player player) {
            // No command is on its way for as long as a window lasts.
            if (player.connections.size() == 1) land();
            player.connections
                    .remove(random.nextInt(player.connections.size()))
                    .punishments
                    .release();
            return "leave";
        }

        private String reload() {
            if (unpublished && random.nextBoolean()) {
                unpublished = false;
                publish(true);
                return "publish";
            }
            if (undoable && random.nextInt(3) == 0) {
                ledger.undo(PunishmentManager.namedGroups(config(model.before.groups)));
                model.undo();
                unpublished = false;
                undoable = false;
                publish(true);
                return "undo";
            }
            if (unpublished) return "nothing";
            List<Group> next =
                    random.nextInt(3) == 0 ? read.get(random.nextInt(read.size())) : edited(model.current.groups);
            read.add(next);
            if (random.nextInt(3) == 0) {
                ledger.clear(PunishmentManager.namedGroups(config(next)));
                model.startOver(next);
                undoable = false;
                publish(false);
                return "staff reload";
            }
            ledger.change(PunishmentManager.namedGroups(config(next)));
            model.change(next);
            unpublished = true;
            undoable = true;
            return "change";
        }

        private void publish(boolean keepCounts) {
            published = model.current;
            for (Player player : players) player.connections.forEach(connection -> connection.reloads.add(keepCounts));
        }

        private String runReload(Player player, Connection connection) {
            Boolean keepCounts = connection.reloads.poll();
            if (keepCounts == null) return "nothing";
            ConfigManager config = config(published.groups);
            if (keepCounts) connection.punishments.reloadKeepingCounts(config);
            else connection.punishments.reload(config);
            model.reload(player, connection, published, keepCounts);
            return "reload of a connection";
        }

        private String platform() {
            switch (random.nextInt(3)) {
                case 0 -> platform.reachable = model.reachable = random.nextInt(3) > 0;
                case 1 -> {
                    if (platform.held == null) platform.held = new ArrayList<>();
                    model.holding = true;
                }
                default -> land();
            }
            return "platform";
        }

        private void land() {
            platform.release();
            model.land();
        }

        private long gap() {
            int kind = random.nextInt(100);
            if (kind < 60) return 0;
            if (kind < 85) return random.nextLong(1_000);
            if (kind < 96) return random.nextLong(10_000);
            if (kind < 98) return random.nextLong(100_000);
            return rules.get(random.nextInt(rules.size())).windowSeconds * 1000 + random.nextInt(2);
        }

        private Rule rule(int number) {
            List<String> checks =
                    CHECKS.stream().filter(check -> random.nextInt(3) > 0).toList();
            int minimum = 1 + random.nextInt(6) / 4;
            List<Command> commands = new ArrayList<>();
            for (int c = 1 + random.nextInt(3); c > 0; c--) {
                // A recurring command that lacks enough checks runs late, which only the punishments keep track of.
                int interval = random.nextBoolean() ? 0 : minimum > 1 ? 1 : 1 + random.nextInt(4);
                // One that recurs starts over at a count under its threshold. At a threshold of one, only the state of a
                // player who left can be gone, which only the punishments keep track of.
                int threshold = Math.max(interval == 0 ? 1 : 2, 1 + random.nextInt(6));
                commands.add(new Command(threshold, interval, "kick " + number + "." + c));
            }
            return new Rule(checks, commands, List.of(5L, 30L, 300L).get(random.nextInt(3)), minimum);
        }

        /** {@code groups} after a few edits: groups come, go, move and take another rule or name. */
        private List<Group> edited(List<Group> groups) {
            Map<String, Rule> next = new LinkedHashMap<>();
            for (Group group : groups) next.put(group.name == null ? "Unnamed " + next.size() : group.name, group.rule);
            for (int e = random.nextInt(4); e > 0 || next.isEmpty(); e--) {
                String name = "Group " + random.nextInt(5);
                switch (random.nextInt(4)) {
                    case 0, 1 -> next.put(name, rules.get(random.nextInt(rules.size())));
                    case 2 -> next.remove(name);
                    default -> {
                        Rule moved = next.remove(name);
                        if (moved != null) next.put("Group " + random.nextInt(5), moved);
                    }
                }
            }
            boolean named = random.nextInt(4) > 0;
            return next.entrySet().stream()
                    .map(entry -> new Group(named ? entry.getKey() : null, entry.getValue()))
                    .toList();
        }

        private static ConfigManager config(List<Group> groups) {
            Map<String, Object> named = new LinkedHashMap<>();
            List<Object> unnamed = new ArrayList<>();
            for (Group group : groups) {
                Map<String, Object> written = new LinkedHashMap<>();
                written.put(
                        "checks",
                        group.rule.checks.stream()
                                .map(check -> isCloudCheck(check) ? "=cloud:" + check : check)
                                .toList());
                written.put(
                        "commands",
                        group.rule.commands.stream()
                                .map(command -> command.threshold + ":" + command.interval + " " + command.text
                                        + " %vl% of %group_flags%")
                                .toList());
                written.put("remove-violations-after", (int) group.rule.windowSeconds);
                written.put("minimum-checks", group.rule.minimumChecks);
                if (group.name == null) unnamed.add(written);
                else named.put(group.name, written);
            }
            return StampedConfig.of(Map.of(
                    CheckNames.PUNISHMENTS_KEY, CheckNames.LATEST, "Punishments", named.isEmpty() ? unnamed : named));
        }
    }
}
