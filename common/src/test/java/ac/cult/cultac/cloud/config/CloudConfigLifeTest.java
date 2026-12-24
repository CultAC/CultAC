package ac.cult.cultac.cloud.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.config.FakeCloud.Answer;
import ac.cult.cultac.cloud.config.FakeCloud.Call;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.FilesReport;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.ServerChecks;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A long random life of one server and one player. {@link Model} hears what happens to them and nothing of what the
 * plugin does; after every step both have to agree on what the server runs, what it saved, what it told the service and
 * every flag the player has in every group.
 */
@Timeout(900)
class CloudConfigLifeTest {
    private static final int STEPS = 10_000;
    private static final long SEED = 20_261_223L;
    private static final List<String> CHECKS = List.of("Timer", "Post", "FreecamA", "SprintD");
    private static final String IN_NO_SHIPPED_GROUP = "FreecamA";
    private static final List<String> NAMES = List.of("Alpha", "Beta", "Gamma", "Delta");
    private static final List<Integer> WINDOWS = List.of(60, 300, 900);

    // ---------------------------------------------------------------- what the files and the website say

    /** The count a group of punishments.yml runs its command at first, and then at every flag that makes it a new high. */
    private static final int FROM = 2;

    /** A group of punishments.yml that runs one command; another number makes it another group. */
    private record FileGroup(String name, int number, int window, Set<String> checks) {
        String id() {
            return name.toLowerCase(Locale.ROOT);
        }
    }

    /** What the server's own files say, or that nobody can read them. */
    private record OwnFiles(int number, List<FileGroup> groups, boolean readable) {}

    /** A config of the website. */
    private record Wanted(String id, int number, boolean files, Map<String, Object> values) {
        static Wanted of(int number, boolean files, Map<String, Object> values) throws Exception {
            String text = TestRevisions.config("", 0, files, values);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return new Wanted(HexFormat.of().formatHex(hash), number, files, values);
        }

        Wanted again(int number) {
            return new Wanted(id, number, files, values);
        }

        boolean isWrong() {
            return values.containsValue(-1);
        }

        /** Whether the server's own files decide everything with it. */
        boolean setsNothing() {
            return files && values.isEmpty();
        }
    }

    // ---------------------------------------------------------------- the model

    /** What a player's flags count in. Two with the same parts are the same one. */
    private record Counted(
            String what, String line, int from, int window, boolean each, Set<String> checks, Object rest) {}

    private record Flag(long time, String check) {}

    /** The flags of one group, and the count at which one of punishments.yml runs its command next. */
    private static final class Flags extends ArrayList<Flag> {
        int next = FROM;
    }

    /** What stands over the files: a config of the website, nothing, or the silence after a save nobody can read. */
    private record Over(@Nullable Wanted wanted, boolean withheld) {
        static final Over NOTHING = new Over(null, false);
        static final Over WITHHELD = new Over(null, true);

        boolean isSame(Over other) {
            return withheld == other.withheld
                    && (wanted == null ? "" : wanted.id).equals(other.wanted == null ? "" : other.wanted.id);
        }
    }

    /** How a reload goes: well, it reads nothing, one part of the server refuses it, or one value comes out wrong. */
    private enum Reload {
        FINE,
        UNREAD,
        TAKEN_BACK,
        WRONG_VALUE
    }

    /** The groups of the files, where they count, and every group with its flags. */
    private record Ran(List<FileGroup> files, Map<Counted, Flags> counts) {
        boolean isSame(Ran other) {
            return files.equals(other.files) && List.copyOf(counts.keySet()).equals(List.copyOf(other.counts.keySet()));
        }
    }

    /** Where the server has to be. */
    private static final class Model {
        final Map<String, String> shown;
        OwnFiles disk;
        OwnFiles loaded;
        /** What a start finds. */
        Over saved = Over.NOTHING;
        /** What a reload puts over the files. */
        Over kept = Over.NOTHING;
        /** What the running server has over them. */
        Over runs = Over.NOTHING;
        /** What an apply under way tries. */
        @Nullable
        Over trying;

        /** The config that apply is for; null where the website wants none. */
        @Nullable
        Wanted asked;

        /** What the server says it has where it runs its own files. */
        String nothing = "";

        String sentToTry = "";
        boolean valueWrong;
        Map<Counted, Flags> counts = new LinkedHashMap<>();
        /** What the service sent when this server last did not take it. */
        @Nullable
        String rejected;
        /** The last result told since the start, and the one the service has yet to take. */
        @Nullable
        String told;

        @Nullable
        String owed;

        boolean fresh;
        /** What ran before the last change of the groups, which the way back from that change brings back. */
        @Nullable
        Ran replaced;

        long now;
        int survived;

        Model(OwnFiles files, Map<String, String> shown) {
            this.shown = shown;
            disk = files;
            start();
        }

        void start() {
            loaded = disk;
            kept = saved;
            runs = saved;
            trying = null;
            nothing = "";
            valueWrong = false;
            counts.clear();
            replaced = null;
            count();
            rejected = null;
            told = null;
            owed = null;
            fresh = false;
        }

        /** A reload that reads the files and puts {@code over} over them; only staff's starts the counts over. */
        private void reload(Over over, boolean staff) {
            Ran ran = ran();
            loaded = disk;
            runs = over;
            valueWrong = false;
            if (staff) counts = new LinkedHashMap<>();
            count();
            if (staff) replaced = null;
            else if (!ran.isSame(ran())) replaced = ran;
        }

        /** The way back to {@code over}: every count is where it was before the change, unless the files changed too. */
        private void goBack(Over over) {
            Ran changed = ran();
            Ran then = replaced;
            reload(over, false);
            if (then == null || changed.isSame(ran()) || !then.isSame(ran())) return;
            counts = then.counts;
            replaced = changed;
        }

        private Ran ran() {
            boolean files = runs.wanted == null || runs.wanted.files;
            return new Ran(files ? loaded.groups : List.of(), counts);
        }

        /** Every group that is the same goes on, and any other starts empty. */
        private void count() {
            Map<Counted, Flags> next = new LinkedHashMap<>();
            for (Counted group : groups()) {
                Flags before = counts.get(group);
                if (before != null && !before.isEmpty()) survived++;
                next.put(group, before == null ? new Flags() : before);
            }
            counts = next;
        }

        void staffReload() {
            if (!disk.readable) return;
            reload(trying == null ? kept : trying, true);
            if (trying == null) rejected = null;
        }

        /** The running poller gets an answer: what the website wants, null for nothing. True when it starts an apply. */
        boolean answered(@Nullable Wanted wanted) {
            if (trying != null) return false;
            String sent = wanted == null ? "" : wanted.id + wanted.number;
            if (!sent.equals(rejected)) rejected = null;
            boolean own = runs.isSame(Over.NOTHING) && kept.isSame(Over.NOTHING);
            if (wanted == null) {
                nothing = "";
                return !own && rejected == null && tries(null, sent);
            }
            if (kept.wanted != null && kept.wanted.id.equals(wanted.id)) {
                if (kept.wanted.number != wanted.number) saved = kept = new Over(wanted, false);
                if (runs.isSame(kept)) tell("applied", wanted, List.of());
                else if (rejected == null) {
                    if (disk.readable) goBack(kept);
                    else rejected = sent;
                }
                return false;
            }
            if (rejected != null) return false;
            if (own && wanted.setsNothing()) {
                nothing = wanted.id;
                tell("applied", wanted, List.of());
                return false;
            }
            if (!wanted.isWrong()) return tries(wanted, sent);
            rejected = sent;
            List<String> wrong = new ArrayList<>(wanted.values.keySet());
            wrong.removeIf(key -> !wanted.values.get(key).equals(-1));
            tell("refused", wanted, wrong);
            return false;
        }

        private boolean tries(@Nullable Wanted wanted, String sent) {
            asked = wanted;
            trying = wanted == null || wanted.setsNothing() ? Over.NOTHING : new Over(wanted, false);
            sentToTry = sent;
            return true;
        }

        /** The apply under way ends. {@code stuck} is a server that cannot go back at once. */
        void ends(Reload how, boolean stuck) {
            Over tried = trying;
            if (how == Reload.FINE || how == Reload.WRONG_VALUE) reload(tried, false);
            trying = null;
            if (how == Reload.FINE) {
                saved = kept = tried;
                nothing = asked != null && asked.setsNothing() ? asked.id : "";
                if (tried.wanted == null) told = null;
                if (asked != null) tell("applied", asked, List.of());
                return;
            }
            // Without a reload the server goes on with what it has, right or wrong.
            if (how == Reload.WRONG_VALUE) valueWrong = true;
            rejected = sentToTry;
            if ((kept.withheld || !runs.isSame(kept)) && disk.readable && !stuck) goBack(kept);
            if (asked != null) tell("rolled-back", asked, List.of(how == Reload.WRONG_VALUE ? "prefix" : ""));
        }

        /** @param reasons what the result says is wrong, by key */
        private void tell(String state, Wanted about, List<String> reasons) {
            List<String> skipped = state.equals("applied") ? skipped(about) : List.of();
            String result = result(state, about.number, about.id, skipped, reasons);
            if (result.equals(told)) return;
            told = result;
            owed = result;
            fresh = true;
        }

        static String result(String state, int number, String id, List<String> skipped, Collection<String> reasons) {
            return state + " " + number + " " + id.substring(0, 8) + " " + skipped + " " + reasons;
        }

        private static List<String> skipped(Wanted wanted) {
            return wanted.values.keySet().stream()
                    .filter(key -> key.contains("NextYear"))
                    .toList();
        }

        String prefix() {
            if (valueWrong) return "wrong";
            return runs.wanted == null ? "files " + loaded.number : (String) runs.wanted.values.get("prefix");
        }

        /** The groups that punish or alert, in the order they do. */
        private List<Counted> groups() {
            Map<String, Object> values = runs.wanted == null ? Map.of() : runs.wanted.values;
            boolean files = runs.wanted == null || runs.wanted.files;
            List<Counted> groups = new ArrayList<>();
            for (String check : CHECKS) {
                if (values.get("al:" + check) == null) continue;
                // The website sets when a check alerts; what else it does then is the files', or the shipped files'.
                boolean logs = !files && !check.equals(IN_NO_SHIPPED_GROUP);
                int window = (Integer) values.get("aw:" + check);
                groups.add(new Counted("level", "", 1, window, false, Set.of(check), logs));
            }
            Set<String> ids = new LinkedHashSet<>();
            for (String key : values.keySet()) if (key.startsWith("g:")) ids.add(key.split("[:+]")[1]);
            for (FileGroup group : files ? loaded.groups : List.<FileGroup>of()) {
                String own = "g:" + group.id();
                boolean named = ids.remove(group.id());
                if (runs.withheld || Boolean.FALSE.equals(values.get(own + ":on"))) continue;
                Set<String> checks = members(values, own, group.checks);
                boolean same = !named || !values.containsKey(own + ":steps") && checks.equals(group.checks);
                String line = "say " + group.name + " " + group.number;
                groups.add(
                        same
                                ? new Counted("file", line, FROM, group.window, false, group.checks, group)
                                : site(values, own, line, group.window, checks, group));
            }
            for (String id : ids)
                if (Boolean.TRUE.equals(values.get("g:" + id + ":on")))
                    groups.add(site(values, "g:" + id, null, 900, members(values, "g:" + id, Set.of()), "new"));
            return groups;
        }

        private static Set<String> members(Map<String, Object> values, String group, Set<String> from) {
            Set<String> members = new TreeSet<>(from);
            for (String check : CHECKS) {
                Object in = values.get(group + "+" + check);
                if (in != null && (Boolean) in) members.add(check);
                else if (in != null) members.remove(check);
            }
            return members;
        }

        private static Counted site(
                Map<String, Object> values, String group, String line, int window, Set<String> checks, Object rest) {
            int from = FROM;
            if (values.get(group + ":steps") instanceof List<?> steps) {
                line = ((String) ((Map<?, ?>) steps.getFirst()).get("cmd")).replace(" %group_flags%", "");
                from = 1;
            }
            // A group that runs no command says nothing.
            if (line == null) line = "";
            Object own = values.get(group + ":win");
            boolean each = "each".equals(values.get(group + ":mode"));
            return new Counted("site " + group, line, from, own == null ? window : (Integer) own, each, checks, rest);
        }

        @Override
        public String toString() {
            return "loaded " + loaded + "\ndisk " + disk + "\nruns " + runs + "\nkept " + kept + "\ntries " + trying
                    + "\nrejected " + rejected + "\ncounts " + counts.keySet();
        }

        /** What a flag of {@code check} runs. */
        List<String> flag(String check) {
            List<String> ran = new ArrayList<>();
            if (runs.wanted != null && Boolean.FALSE.equals(runs.wanted.values.get("on:" + check))) return ran;
            counts.forEach((group, flags) -> {
                if (!group.checks.contains(check)) return;
                flags.add(new Flag(now, check));
                Map<String, Integer> counted = new TreeMap<>();
                for (Flag flag : flags) {
                    if (now - flag.time > group.window * 1000L || group.each && !flag.check.equals(check)) continue;
                    counted.merge(shown.get(flag.check), 1, Integer::sum);
                }
                if (group.what.equals("level")) {
                    if (runs.wanted.files) ran.add("ALERT " + shown.get(check) + " x" + counted.get(shown.get(check)));
                    return;
                }
                int count = counted.values().stream().mapToInt(Integer::intValue).sum();
                boolean file = group.what.equals("file");
                if (count < group.from) flags.next = FROM;
                else if (!file || count >= flags.next) {
                    flags.next = count + 1;
                    if (!group.line.isEmpty()) ran.add(group.line + " " + text(counted));
                }
            });
            return ran;
        }

        private static String text(Map<String, Integer> counted) {
            List<Map.Entry<String, Integer>> entries = new ArrayList<>(counted.entrySet());
            // The map has the names in order, and the sort leaves equal counts in it.
            entries.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
            return String.join(
                    ", ",
                    entries.stream()
                            .map(entry -> entry.getKey() + " x" + entry.getValue())
                            .toList());
        }
    }

    // ---------------------------------------------------------------- the server

    private record Task(long time, long order, Runnable run) implements Comparable<Task> {
        @Override
        public int compareTo(Task other) {
            return time != other.time ? Long.compare(time, other.time) : Long.compare(order, other.order);
        }
    }

    /** A question nobody answered yet, with what the service would have said when it was asked. */
    private record Late(
            CompletableFuture<Answer> answer,
            Answer then,
            @Nullable Wanted wanted,
            int asker,
            int step) {}

    /** How many steps a question waits at most; in earnest a call gives up after seconds. */
    private static final int PATIENCE = 30;

    @TempDir
    Path folder;

    @TempDir
    Path copies;

    private final SplittableRandom random = new SplittableRandom(SEED);
    private Model model;
    private FlagServer player;
    private ConfigManager running;
    private final PriorityQueue<Task> tasks = new PriorityQueue<>();
    private long tasksGiven;
    private Generation generation = new Generation();
    private CloudConfig.Memory memory;
    /** How many pollers there were; only the last may do anything. */
    private int pollers;

    // The service and the way to it.
    private int status = 200;
    private boolean nonsense;
    private boolean slowAnswers;
    private final List<Late> late = new ArrayList<>();
    private @Nullable Wanted wanted;
    private int version;
    private final List<Wanted> versions = new ArrayList<>();
    private boolean asksForFiles;
    private String filesSha = "";

    // The next reloads.
    private Reload nextReload = Reload.FINE;
    private boolean stuck;
    private boolean slowReload;
    private @Nullable CompletableFuture<Boolean> reloading;

    private int numbers;
    private int step;
    /** What went wrong inside a call, where a future would swallow it. */
    private @Nullable Throwable wrong;

    private Logger logger;
    private Level level;
    private final Map<String, Integer> happened = new TreeMap<>();

    @BeforeEach
    void start() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        logger = LogUtil.getLogger();
        level = logger.getLevel();
        logger.setLevel(Level.OFF);
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        TestRevisions.write(messages, "alerts-format", ParsedCommandText.ALERT + "%check_name% x%vl%");
        TestRevisions.write(messages, "alerts-format-proxy", ParsedCommandText.PROXY);
        TestRevisions.write(folder.resolve("config.yml"), "experimental-checks", true);
        TestRevisions.write(folder.resolve("config.yml"), "cloud.url", "https://cloud.example");
        TestRevisions.write(folder.resolve("config.yml"), "cloud.api-key", "key");
        TestRevisions.write(folder.resolve("config.yml"), "cloud.remote-config", true);
        OwnFiles files = files(List.of(group("Alpha"), group("Beta")), true);
        write(files);
        process(files);
    }

    @AfterEach
    void stop() throws Exception {
        if (player != null) player.close();
        end();
        logger.setLevel(level);
    }

    /** Ends the server's process: what it waited for reaches nobody, and what it knew is gone. */
    private void end() {
        generation.next();
        while (!late.isEmpty()) late.removeFirst().answer.complete(new Answer(0, ""));
        TestRevisions.stop(folder);
    }

    /** Starts the server's process: nothing but its folder is left of the last one. */
    private void process(OwnFiles files) throws Exception {
        end();
        running = TestConfigFiles.read(folder, "en");
        player = new FlagServer(running);
        if (model == null) {
            Map<String, String> shown = new LinkedHashMap<>();
            for (String check : CHECKS)
                shown.put(check, player.checks().get(key(check)).getDisplayName());
            model = new Model(files, shown);
        } else {
            model.start();
        }
        player.pass(model.now);
        tasks.clear();
        reloading = null;
        slowReload = false;
        memory = new CloudConfig.Memory(() -> model.now * 1_000_000);
        generation = new Generation();
        configured();
    }

    private static String key(String check) {
        assertEquals(1, ServerChecks.named(check).size(), check);
        return ServerChecks.named(check).getFirst().stableKey();
    }

    /** What every reload that worked ends with. */
    private void configured() {
        pollers++;
        generation.next();
        memory.configured();
        new CloudConfig(
                        "https://cloud.example",
                        "key",
                        "arena-1",
                        "backend",
                        new FakeCloud(this::answer),
                        Runnable::run,
                        this::after,
                        new Host(),
                        RevisionStore.at(folder),
                        generation,
                        memory)
                .start();
    }

    /** Runs a task {@code seconds} from now, without the spread that keeps servers from asking all at once. */
    private Executor after(long seconds) {
        long wait = seconds <= 6 ? 5 : seconds > 400 ? 600 : seconds;
        return task -> tasks.add(new Task(model.now + wait * 1000, tasksGiven++, task));
    }

    private void pass(long millis) {
        long end = model.now + millis;
        while (!tasks.isEmpty() && tasks.peek().time <= end) {
            Task next = tasks.poll();
            advance(next.time);
            next.run.run();
        }
        advance(end);
    }

    private void advance(long to) {
        player.pass(to - model.now);
        model.now = to;
    }

    private final class Host implements CloudConfig.Host {
        @Override
        public ConfigManager running() {
            return running;
        }

        @Override
        public CompletableFuture<Boolean> reload() {
            return noting(() -> {
                if (!slowReload) return CompletableFuture.completedFuture(applies());
                slowReload = false;
                reloading = new CompletableFuture<>();
                return reloading;
            });
        }

        /** The way back from an apply works or does not. */
        @Override
        public CompletableFuture<Boolean> putBack() {
            return noting(() -> {
                boolean fails = stuck;
                stuck = false;
                return CompletableFuture.completedFuture(!fails && goesBack());
            });
        }

        @Override
        public boolean current() {
            return true;
        }

        @Override
        public String build() {
            return "0.1.0-b631-stable-abc1234@0123456789ab";
        }
    }

    /** The reload of the apply under way, which goes as the test meant the next one to go. */
    private boolean applies() {
        Reload how = model.disk.readable ? nextReload : Reload.UNREAD;
        nextReload = Reload.FINE;
        // Nothing is read back where nothing is set.
        if (how == Reload.WRONG_VALUE && model.trying.wanted == null) how = Reload.FINE;
        stuck &= how == Reload.WRONG_VALUE;
        model.ends(how, stuck);
        return reloads(how);
    }

    /** The files with what stands over them, as a reload prepares them; null when nobody can read them. */
    private @Nullable ConfigManagerFileImpl read(boolean wrongValue) {
        try {
            ConfigManagerFileImpl next = TestConfigFiles.read(folder, "en");
            if (wrongValue) TestRevisions.put(next, "prefix", "wrong");
            new BaseConfigManager().load(next);
            return next;
        } catch (RuntimeException unreadable) {
            if (model.disk.readable) throw unreadable;
            return null;
        }
    }

    private boolean goesBack() {
        ConfigManagerFileImpl next = read(false);
        if (next == null) return false;
        try {
            player.undo(next);
        } catch (ReflectiveOperationException impossible) {
            throw new IllegalStateException(impossible);
        }
        running = next;
        configured();
        return true;
    }

    private boolean reloads(Reload how) {
        ConfigManagerFileImpl next = how == Reload.UNREAD ? null : read(how == Reload.WRONG_VALUE);
        if (next == null) return false;
        try {
            ConfigManager before = running;
            player.reload(next, true);
            running = next;
            configured();
            if (how != Reload.TAKEN_BACK) return true;
            player.undo(before);
            running = before;
            configured();
            return false;
        } catch (ReflectiveOperationException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // ---------------------------------------------------------------- the service

    private <T> T noting(Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException | AssertionError failure) {
            if (wrong == null) wrong = failure;
            throw failure;
        }
    }

    private CompletableFuture<Answer> answer(Call call) {
        return noting(() -> call.path().endsWith("/pending") ? pending(call) : told(call));
    }

    private CompletableFuture<Answer> told(Call call) {
        JsonObject body = JsonParser.parseString(call.body()).getAsJsonObject();
        if (call.path().endsWith("/files")) {
            if (status == 200) {
                filesSha = body.get("sha").getAsString();
                asksForFiles = false;
            }
        } else {
            happened("a result");
            List<String> skipped = new ArrayList<>();
            body.getAsJsonArray("skipped").forEach(key -> skipped.add(key.getAsString()));
            String id = call.path().split("/")[4];
            assertEquals(
                    model.owed,
                    Model.result(
                            body.get("state").getAsString(),
                            body.get("number").getAsInt(),
                            id,
                            skipped,
                            body.getAsJsonObject("reasons").keySet()));
            model.fresh = false;
            if (status == 200 || status == 404) model.owed = null;
        }
        return CompletableFuture.completedFuture(new Answer(status, "{}"));
    }

    private CompletableFuture<Answer> pending(Call call) {
        happened("a question");
        String have = call.uri().getQuery().replaceAll(".*&have=([^&]*).*", "$1");
        Wanted kept = model.kept.wanted;
        assertEquals(kept == null ? model.nothing : kept.id, have);
        Answer then = new Answer(
                status,
                nonsense
                        ? "<html>"
                        : "{\"pollSeconds\":5,\"enabled\":true,\"report\":" + asksForFiles + ",\"config\":" + config(have) + "}");
        if (slowAnswers) {
            CompletableFuture<Answer> answer = new CompletableFuture<>();
            late.add(new Late(answer, then, wanted, pollers, step));
            return answer;
        }
        if (then.status() == 200 && !nonsense) model.answered(wanted);
        return CompletableFuture.completedFuture(then);
    }

    private String config(String have) {
        if (wanted == null) return "null";
        String config = TestRevisions.config(wanted.id, wanted.number, wanted.files, wanted.values);
        return wanted.id.equals(have) ? config.replaceAll(",\"values\":.*", "}") : config;
    }

    private void answerLate(Late one, boolean lost) {
        late.remove(one);
        if (one.asker != pollers) happened("an answer nobody waits for");
        boolean read = !lost && one.then.status() == 200 && !one.then.body().startsWith("<");
        if (read && one.asker == pollers) model.answered(one.wanted);
        one.answer.complete(lost ? new Answer(0, "") : one.then);
    }

    private void endSlowReload() {
        CompletableFuture<Boolean> ends = reloading;
        reloading = null;
        ends.complete(applies());
    }

    // ---------------------------------------------------------------- what people do

    private <T> T pick(List<T> of) {
        return of.get(random.nextInt(of.size()));
    }

    private Set<String> someChecks() {
        Set<String> some = new TreeSet<>();
        for (String check : CHECKS) if (random.nextBoolean()) some.add(check);
        return some;
    }

    private FileGroup group(String name) {
        return new FileGroup(name, ++numbers, pick(WINDOWS), someChecks());
    }

    private OwnFiles files(List<FileGroup> groups, boolean readable) {
        return new OwnFiles(++numbers, List.copyOf(groups), readable);
    }

    private void write(OwnFiles files) throws IOException {
        StringBuilder yaml = new StringBuilder("Punishments:\n");
        for (FileGroup group : files.groups) {
            yaml.append("  ").append(group.name).append(":\n    remove-violations-after: ");
            yaml.append(group.window).append("\n    checks: [");
            yaml.append(String.join(
                    ", ",
                    group.checks.stream().map(check -> "\"=" + check + "\"").toList()));
            yaml.append("]\n    commands: [\"" + FROM + ":1 say ")
                    .append(group.name)
                    .append(' ')
                    .append(group.number);
            yaml.append(" %group_flags%\"]\n");
        }
        if (!files.readable) yaml.append("  - : [\n");
        yaml.append("punishment-check-name-version: 5\ncult-config-version: 7\n");
        Files.writeString(folder.resolve("punishments.yml"), yaml);
        TestRevisions.write(folder.resolve("messages.yml"), "prefix", "files " + files.number);
    }

    private void editFiles(boolean readable) throws IOException {
        List<FileGroup> groups = new ArrayList<>(model.disk.groups);
        switch (random.nextInt(5)) {
            case 0 -> groups.removeIf(group -> random.nextInt(3) == 0);
            case 1 -> Collections.reverse(groups);
            case 2 -> {
                if (!groups.isEmpty()) groups.set(random.nextInt(groups.size()), group(pick(groups).name));
            }
            default -> groups.add(random.nextInt(groups.size() + 1), group(pick(NAMES)));
        }
        if (groups.isEmpty()) groups.add(group("Alpha"));
        Map<String, FileGroup> named = new LinkedHashMap<>();
        for (FileGroup group : groups) named.putIfAbsent(group.name, group);
        OwnFiles files = files(List.copyOf(named.values()), readable);
        write(files);
        model.disk = files;
    }

    /** The website sends its config with one thing changed, one with a value that is not allowed when {@code wrong}. */
    private void send(boolean wrong) throws Exception {
        Map<String, Object> values = new LinkedHashMap<>(wanted == null ? Map.of() : wanted.values);
        values.remove("al:NextYear");
        values.values().removeIf(value -> value.equals(-1));
        boolean files = wanted == null || wanted.files;
        String check = pick(CHECKS);
        String group = "g:" + pick(List.of("alpha", "beta", "gamma", "mine", "yours"));
        switch (random.nextInt(9)) {
            case 0 -> files = !files;
            case 1 -> values.put("on:" + check, random.nextBoolean());
            case 2 -> {
                values.put("al:" + check, 1);
                values.put("ae:" + check, 1);
                values.put("aw:" + check, pick(WINDOWS));
            }
            case 3 -> values.keySet().removeIf(key -> key.endsWith(":" + check));
            case 4 -> values.keySet().removeIf(key -> key.startsWith(group));
            case 5 -> values.put(group + "+" + check, random.nextBoolean());
            case 6 -> values.put(group + ":on", random.nextInt(3) > 0);
            default -> {
                values.put(group + ":on", true);
                values.put(group + ":name", group.substring(2) + random.nextInt(3));
                values.put(
                        group + ":steps",
                        List.of(Map.of(
                                "at",
                                1,
                                "do",
                                "run",
                                "every",
                                1,
                                "cmd",
                                "warn " + group.substring(2) + " " + ++numbers + " %group_flags%")));
                values.put(group + ":win", pick(WINDOWS));
                values.put(group + ":mode", random.nextInt(3) == 0 ? "each" : "all");
                values.put(group + "+" + check, true);
            }
        }
        if (random.nextInt(4) == 0) values.put("al:NextYear", 1);
        if (wrong) values.put("al:" + check, -1);
        values.put("prefix", "site " + (version + 1));
        // What stays the same keeps its place, so the order of the groups is the order they came in.
        wanted = Wanted.of(++version, files, Collections.unmodifiableMap(values));
        versions.add(wanted);
    }

    private void restart() throws Exception {
        if (!model.disk.readable) editFiles(true);
        player.close();
        player = null;
        process(model.disk);
    }

    /** One thing that happens to the server; its name. */
    private String step() throws Exception {
        int kind = random.nextInt(1000);
        if (kind < 480) {
            for (int flags = random.nextInt(1, 4); flags > 0; flags--) flag(pick(CHECKS));
            return "flags";
        }
        if (kind < 640) {
            pass(random.nextBoolean() ? 5_000 : random.nextLong(200_000));
            return "time passes";
        }
        if (kind < 730) {
            send(false);
            return "a new version";
        }
        if (kind < 740) {
            send(true);
            return "a version that is not allowed";
        }
        if (kind < 770 && !versions.isEmpty()) {
            Wanted before = versions.get(Math.max(0, versions.size() - 1 - random.nextInt(4)));
            wanted = before.again(++version);
            versions.add(wanted);
            return "undo";
        }
        if (kind < 773) {
            wanted = null;
            return "the website sets nothing";
        }
        if (kind < 780) {
            wanted = Wanted.of(++version, true, Map.of());
            versions.add(wanted);
            return "a version without a value";
        }
        if (kind < 805) {
            int cloud = random.nextInt(12);
            status = cloud < 8 ? 200 : cloud == 8 ? 500 : cloud == 9 ? 503 : cloud == 10 ? 0 : 404;
            nonsense = cloud == 7;
            return status == 200 ? nonsense ? "the cloud talks nonsense" : "the cloud is there" : "the cloud is away";
        }
        if (kind < 825) {
            slowAnswers = !slowAnswers && random.nextBoolean();
            return "answers " + (slowAnswers ? "take long" : "come at once");
        }
        if (kind < 870 && !late.isEmpty()) {
            answerLate(pick(late), random.nextInt(5) == 0);
            return "a late answer";
        }
        if (kind < 890) {
            nextReload = Reload.values()[random.nextInt(4)];
            stuck = nextReload == Reload.WRONG_VALUE && random.nextInt(4) == 0;
            return "the next apply: " + nextReload + (stuck ? " and no way back" : "");
        }
        if (kind < 900) {
            slowReload = true;
            return "the next apply takes long";
        }
        if (kind < 930 && reloading != null) {
            endSlowReload();
            return "a slow apply ends";
        }
        if (kind < 955) {
            boolean readable = random.nextInt(8) > 0;
            editFiles(readable);
            return readable ? "an edit of the files" : "an edit nobody can read";
        }
        if (kind < 963) {
            model.staffReload();
            staffReload();
            return "staff reload";
        }
        if (kind < 967) {
            restart();
            return "a restart";
        }
        if (kind < 971) {
            asksForFiles = true;
            return "the service asks for the files";
        }
        if (kind < 975) return stopInTheMiddleOfASave();
        if (kind < 977) {
            Files.writeString(folder.resolve(RevisionStore.FILE), pick(List.of("", "{\"format\":1,\"rev", "\0\0\0")));
            model.saved = Over.WITHHELD;
            restart();
            return "a restart with a damaged save";
        }
        player.reconnect();
        return "a reconnect";
    }

    private void flag(String check) {
        List<String> expected = model.flag(check);
        player.flag(key(check));
        List<String> ran = new ArrayList<>();
        for (String event : player.take()) {
            boolean alert = event.startsWith("due " + ParsedCommandText.ALERT);
            // A server on the default has alerts for every check, and the model knows only the ones set here.
            if (alert && (model.runs.wanted == null || model.runs.wanted.files))
                ran.add(event.substring("due ".length()));
            if (event.startsWith("ran ")) ran.add(event.substring("ran ".length()));
        }
        assertEquals(expected, ran);
        if (!ran.isEmpty()) happened("a flag that counts");
    }

    private void staffReload() throws ReflectiveOperationException {
        ConfigManagerFileImpl next = read(false);
        if (next == null) return;
        player.reload(next, false);
        running = next;
        configured();
    }

    /** The process ends while a save is being written: the old one is whole, and a part of the new one lies beside it. */
    private String stopInTheMiddleOfASave() throws Exception {
        Path file = folder.resolve(RevisionStore.FILE);
        byte[] before = Files.exists(file) ? Files.readAllBytes(file) : null;
        Over saved = model.saved;
        pass(5_000);
        if (Files.exists(file)) {
            String next = Files.readString(file);
            Files.writeString(folder.resolve(".cloud-config-123.tmp"), next.substring(0, next.length() / 2));
        }
        if (before == null) Files.deleteIfExists(file);
        else Files.write(file, before);
        model.saved = saved;
        restart();
        try (var left = Files.list(folder)) {
            assertFalse(left.anyMatch(each -> each.toString().endsWith(".tmp")));
        }
        return "a stop in the middle of a save";
    }

    // ---------------------------------------------------------------- the comparison

    private void happened(String what) {
        happened.merge(what, 1, Integer::sum);
    }

    private void compare() throws IOException {
        if (wrong != null) throw new AssertionError("inside a call: " + wrong, wrong);
        assertEquals(model.prefix(), running.getStringElse("prefix", ""));
        ManagedConfig managed = ((ConfigManagerFileImpl) running).managed();
        assertEquals(model.runs.equals(Over.NOTHING), managed == null);
        Revision runs = managed == null ? null : managed.revision();
        assertEquals(model.runs.wanted == null ? null : model.runs.wanted.id, runs == null ? null : runs.id());
        if (!model.saved.withheld) {
            Path file = folder.resolve(RevisionStore.FILE);
            assertEquals(model.saved.wanted != null, Files.exists(file));
            if (model.saved.wanted != null) {
                Revision saved = TestRevisions.saved(Files.readString(file));
                assertEquals(model.saved.wanted.id, saved.id());
                assertEquals(model.saved.wanted.number, saved.number());
                assertEquals(model.saved.wanted.files, saved.files());
                assertEquals(model.saved.wanted.values, saved.values());
            }
        }
        assertFalse(model.fresh, "a result is told at once: " + model.owed);
    }

    /** With everything in order again the server runs what the website wants, and the service knows all it should. */
    private void settle() throws Exception {
        status = 200;
        nonsense = false;
        slowAnswers = false;
        nextReload = Reload.FINE;
        stuck = false;
        slowReload = false;
        if (reloading != null) endSlowReload();
        while (!late.isEmpty()) answerLate(late.getFirst(), false);
        if (!model.disk.readable) editFiles(true);
        asksForFiles = true;
        pass(620_000);
        compare();
        assertNull(model.owed);
        if (model.rejected == null) {
            boolean own = wanted == null || wanted.setsNothing();
            assertEquals(own ? null : wanted.id, model.runs.wanted == null ? null : model.runs.wanted.id);
            happened("all is as the website wants");
        }
        if (model.loaded != model.disk) return;
        Path copy = Files.createDirectory(copies.resolve("" + step));
        for (String file : List.of("config", "messages", "discord", "punishments"))
            Files.copy(folder.resolve(file + ".yml"), copy.resolve(file + ".yml"));
        assertEquals(
                FilesReport.of(TestConfigFiles.read(copy, "en").serverFiles()).sha(), filesSha);
        TestRevisions.stop(copy);
    }

    @Test
    void theServerIsAlwaysWhereItHasToBe() throws Exception {
        String what;
        Deque<String> last = new ArrayDeque<>();
        for (step = 1; step <= STEPS; step++) {
            try {
                while (!late.isEmpty() && step - late.getFirst().step > PATIENCE) answerLate(late.getFirst(), true);
                what = step();
                last.addLast(step + " " + what);
                if (last.size() > 15) last.removeFirst();
                compare();
                if (step % 100 == 0) settle();
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError(
                        "step " + step + ", after " + last + ": " + failure.getMessage() + "\n" + model, failure);
            }
            happened(what);
        }
        System.out.println(
                STEPS + " steps, " + model.survived + " groups with flags went on over a reload: " + happened);
        assertTrue(model.survived > 300, model.survived + " groups went on");
        for (String each : List.of(
                "a new version",
                "a version without a value",
                "undo",
                "a version that is not allowed",
                "the next apply: TAKEN_BACK",
                "the next apply: UNREAD",
                "the next apply: WRONG_VALUE",
                "a slow apply ends",
                "a late answer",
                "an answer nobody waits for",
                "a restart",
                "a restart with a damaged save",
                "a stop in the middle of a save",
                "staff reload",
                "an edit nobody can read",
                "all is as the website wants"))
            assertTrue(happened.getOrDefault(each, 0) > 0, each + " in " + happened);
    }
}
