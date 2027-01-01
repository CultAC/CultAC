package ac.cult.cultac.cloud.config;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.LeasedJobs;
import ac.cult.cultac.cloud.labels.LabelClient;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.managed.ConfigRules;
import ac.cult.cultac.manager.config.managed.ConfigValues;
import ac.cult.cultac.manager.config.managed.FilesReport;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.ServerFiles;
import ac.cult.cultac.network.routing.NetSettings;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Takes this server's config from the cloud service, where its owner sets it on the website: asks for the revision it
 * should run, checks all of it, reloads with it over the server's own files, reads every value back, saves it and says
 * how it went. A revision with a value that is not allowed changes nothing, and one the server cannot reload with gives
 * way to what ran before it. It also tells the service what the server's own files say. The key goes only into the
 * {@code Authorization} header.
 */
public final class CloudConfig {
    static final long POLL_SECONDS = 5;
    /** How long to wait before asking a service without managed configs again. */
    static final long ABSENT_POLL_SECONDS = 600;

    /** The most reasons a result holds, the longest of them, and the most keys of each of its lists. */
    static final int MAX_REASONS = 50;

    static final int MAX_REASON = 200;
    static final int MAX_KEYS = 500;

    private static final int MAX_BODY = 4 << 20;
    /** How long a kind of problem that came back stays unlogged. */
    private static final long QUIET_NANOS = TimeUnit.MINUTES.toNanos(10);
    /** How long a return to the server's own files that failed waits before it is tried again. */
    static final long RETURN_NANOS = TimeUnit.MINUTES.toNanos(1);
    /** How long a config waits for this server to finish starting before it counts as failed. */
    private static final long STARTING_NANOS = TimeUnit.MINUTES.toNanos(2);

    private static final int MAX_LOGGED = 300;

    static final String APPLIED = "applied";
    static final String REFUSED = "refused";
    static final String ROLLED_BACK = "rolled-back";
    /** The key of a reason about the whole revision. */
    private static final String WHOLE = "";

    private static final String NOW = "now";
    private static final String JOIN = "join";
    private static final Pattern NUMBERED = Pattern.compile("[0-9.]+-b([0-9]+)-.*");

    /** Bumped on every configure, so only the latest poller goes on. */
    private static final Generation GENERATION = new Generation();

    private static final Memory MEMORY = new Memory(System::nanoTime);
    /** The entries of {@code cloud.remote-config-keep} the log says already that they keep nothing. */
    private static final Set<String> KEPT_FOR_NOTHING = ConcurrentHashMap.newKeySet();
    /** A newer runtime generation asks for this server from here on. */
    private static volatile boolean superseded;

    /** The running anticheat. */
    interface Host {
        ConfigManager running();

        /** Reads the config files into every live generation, counts kept; false when the old config stays. */
        CompletableFuture<Boolean> reload();

        /** {@link #reload()} for a config that gives way to the one before it: every count goes back to where it was. */
        CompletableFuture<Boolean> putBack();

        /** The keys of {@code config} this server decides itself, by its own files or as staff switched them. */
        default List<String> kept(ManagedConfig config) {
            return config.kept();
        }

        /** The settings of those keys that staff switched, as they are in force. */
        default Map<String, Boolean> staffSet(ManagedConfig config) {
            return Map.of();
        }

        /** The switches config.yml holds by their keys, those a command of staff wrote since it was read included. */
        default Map<String, Boolean> switched() {
            return Map.of();
        }

        /** This moment, or a later one when a network command of staff on the switch {@code key} bears a later time. */
        default long now(String key) {
            return System.currentTimeMillis();
        }

        /** Whether this runtime generation is the one players join. */
        boolean current();

        String build();
    }

    /** What outlives a poller, since every reload, one of its own included, starts another. */
    static final class Memory {
        private final LongSupplier nanos;
        private final AtomicBoolean applying = new AtomicBoolean();
        private final AtomicLong reports = new AtomicLong();
        /** Only the newest result is owed. */
        private volatile LeasedJobs.Handled owed = new LeasedJobs.Handled(1);
        /** When each kind of problem was last logged, and whether the service answered since. */
        private final Map<String, Long> logged = new ConcurrentHashMap<>();

        private volatile boolean answeredSince;
        /**
         * What was last refused or rolled back, as {@link CloudConfig#pushed} names it: not tried again until the
         * service sends something else or someone else reloads the config.
         */
        private volatile @Nullable String rejected;
        /** The last result reported and its revision, without how long it took. */
        private volatile @Nullable JsonObject reported;
        /** When a return to the server's own files was last tried. */
        private volatile long returnedAt;
        /** When a reload first read nothing, null where the last one read the files. */
        private volatile @Nullable Long unreadSince;
        /** The id of the last revision taken here that sets nothing, empty for none: what this server has without a save. */
        private volatile String nothing = "";
        /** The last report of the files the service took, by its sha; empty before the first. */
        private volatile String files = "";
        /** The files the last report was made of, and its sha. */
        private volatile @Nullable ServerFiles read;

        private volatile Map<String, Boolean> switched = Map.of();
        private volatile String readSha = "";
        /** Whether the log says already that the files are too large to report. */
        private final AtomicBoolean tooLarge = new AtomicBoolean();
        /** The settings read once at a start, as this process started with them. */
        private volatile @Nullable Map<String, Object> started;
        /** The settings read at a join that the last apply changed. */
        private volatile Map<String, String> atNextJoin = Map.of();

        Memory(LongSupplier nanos) {
            this.nanos = nanos;
        }

        /** The config was reloaded; when someone else than an apply did, what was rejected may fit. */
        void configured() {
            if (!applying.get()) rejected = null;
        }

        /** The service sets nothing here: it is owed nothing, and a later poller tells it everything anew. */
        void forget() {
            owed = new LeasedJobs.Handled(1);
            rejected = null;
            reported = null;
            nothing = "";
            files = "";
            read = null;
            switched = Map.of();
            readSha = "";
            atNextJoin = Map.of();
        }
    }

    private record Reply(int status, String body) {}

    private final String base;
    private final String apiKey;
    private final String serverId;
    private final String tier;
    private final HttpClient http;
    private final Executor executor;
    private final LongFunction<Executor> after;
    private final Host host;
    private final RevisionStore store;
    private final Generation generation;
    private final Memory memory;

    private long chain;

    CloudConfig(
            String base,
            String apiKey,
            String serverId,
            String tier,
            HttpClient http,
            Executor executor,
            LongFunction<Executor> after,
            Host host,
            RevisionStore store,
            Generation generation,
            Memory memory) {
        this.base = base;
        this.apiKey = apiKey;
        this.serverId = serverId;
        this.tier = tier;
        this.http = http;
        this.executor = executor;
        this.after = after;
        this.host = host;
        this.store = store;
        this.generation = generation;
        this.memory = memory;
        chain = generation.current();
        if (memory.started == null) memory.started = values(applying("restart"), host.running());
    }

    /**
     * Applies a configure: polling starts when the upload is configured, this instance has a {@code serverId} and it is
     * {@code managed}, as {@link CloudModule#manages} says; any chain an earlier configure started stops.
     */
    public static void configure(CloudSettings settings, @Nullable String serverId, boolean proxy, boolean managed) {
        GENERATION.next();
        MEMORY.configured();
        if (!managed) {
            MEMORY.forget();
            return;
        }
        if (new PlatformHost().running() instanceof ConfigManagerFileImpl files && files.managed() != null)
            RevisionStore.at(PlatformHost.folder()).heard(files.serverFiles());
        if (superseded || !settings.enabled() || serverId == null) return;
        if (new PlatformHost().running() instanceof ConfigManagerFileImpl files) warnOfKept(files.serverFiles());
        new CloudConfig(
                        settings.url(),
                        settings.apiKey(),
                        serverId,
                        proxy ? "proxy" : "backend",
                        CloudHttp.HTTP,
                        CloudHttp.CALLS,
                        seconds -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS, CloudHttp.CALLS),
                        new PlatformHost(),
                        RevisionStore.at(PlatformHost.folder()),
                        GENERATION,
                        MEMORY)
                .start();
    }

    private static void warnOfKept(ServerFiles files) {
        for (String entry : files.keptForNothing()) {
            if (KEPT_FOR_NOTHING.add(entry))
                LogUtil.warn("config.yml: cloud.remote-config-keep names " + LogThrottle.clip(entry)
                        + ", which is no setting, no on:<check> and not punishments; it keeps nothing");
        }
    }

    /** Stops the running poller; an apply already under way finishes, and its result is still delivered. */
    public static void stop() {
        GENERATION.next();
    }

    /** {@link #stop()} for good: a newer runtime generation asks for this server from here on. */
    public static void supersede() {
        superseded = true;
        stop();
    }

    void start() {
        chain = generation.next();
        after.apply((long) (POLL_SECONDS * ThreadLocalRandom.current().nextDouble()))
                .execute(this::poll);
    }

    private void poll() {
        if (!generation.latest(chain)) return;
        pollOnce()
                .whenComplete((next, error) -> after.apply(LeasedJobs.spread(
                                error == null ? next : POLL_SECONDS,
                                ThreadLocalRandom.current().nextDouble()))
                        .execute(this::poll));
    }

    /** One round: asks for this server's revision and applies a new one; completes with the seconds to wait. */
    CompletableFuture<Long> pollOnce() {
        if (!host.current()) return CompletableFuture.completedFuture(POLL_SECONDS);
        Revision runs = store.runs();
        String have = runs == null ? memory.nothing : runs.id();
        String query = "?server=" + encoded(serverId) + "&tier=" + tier + "&build=" + encoded(build(host.build()))
                + "&rules=" + ConfigRules.get().sha() + "&commands=" + commands() + "&have=" + have + "&files="
                + memory.files;
        return send(CloudHttp.request(base, "/api/v1/config/pending" + query, apiKey)
                        .GET())
                .handle((reply, error) -> {
                    if (!generation.latest(chain)) return CompletableFuture.completedFuture(POLL_SECONDS);
                    if (error != null) {
                        problem("answer", "no answer from the cloud service (" + LabelClient.unanswered(error) + ")");
                        return CompletableFuture.completedFuture(POLL_SECONDS);
                    }
                    if (reply.status() == 404) return CompletableFuture.completedFuture(ABSENT_POLL_SECONDS);
                    if (reply.status() != 200) {
                        problem("answer", "the cloud service answered HTTP " + reply.status());
                        return CompletableFuture.completedFuture(POLL_SECONDS);
                    }
                    return round(reply.body(), have);
                })
                .thenCompose(Function.identity());
    }

    /** What a group of the portal may run here beside the commands of this server's own files. */
    private String commands() {
        return host.running() instanceof ConfigManagerFileImpl config
                ? encoded(config.serverFiles().allowedCommands())
                : "*";
    }

    /** What the service answered; null for anything it does not say, such as a proxy's words in its place. */
    private static @Nullable JsonObject answer(String body) {
        try {
            JsonObject answer = JsonParser.parseString(body).getAsJsonObject();
            JsonElement config = answer.get("config");
            JsonElement enabled = answer.get("enabled");
            // A legacy poll may carry only its interval. A managed reply names the config, even when it is null.
            if (enabled != null
                    && (!(enabled instanceof JsonPrimitive on) || !on.isBoolean() || on.getAsBoolean() && config == null))
                return null;
            boolean whole = answer.get("pollSeconds") instanceof JsonPrimitive seconds
                    && seconds.isNumber()
                    && (config == null || config.isJsonNull() || config.isJsonObject());
            return whole ? answer : null;
        } catch (JsonParseException | IllegalStateException | StackOverflowError unreadable) {
            return null;
        }
    }

    /** @param have the revision the question named */
    private CompletableFuture<Long> round(String body, String have) {
        JsonObject answer = answer(body);
        if (answer == null) {
            problem("answer", "the answer of the cloud service cannot be read");
            return CompletableFuture.completedFuture(POLL_SECONDS);
        }
        memory.answeredSince = true;
        long next = Math.clamp(
                number(answer.get("pollSeconds"), POLL_SECONDS),
                LeasedJobs.MIN_POLL_SECONDS,
                LeasedJobs.MAX_POLL_SECONDS);
        if (!memory.applying.compareAndSet(false, true)) return CompletableFuture.completedFuture(next);
        CompletableFuture<Void> followed;
        try {
            // Older services may ask for files on the very first poll. Local permission alone is insufficient.
            boolean enabled = answer.get("enabled") instanceof JsonPrimitive on && on.isBoolean() && on.getAsBoolean();
            if (enabled) {
                tellFiles(answer.get("report") instanceof JsonPrimitive asked && asked.isBoolean() && asked.getAsBoolean());
            } else {
                memory.files = "";
                memory.reported = null;
            }
            followed = follow(enabled ? answer.get("config") : null, have);
        } catch (RuntimeException failure) {
            followed = CompletableFuture.failedFuture(failure);
        }
        return followed.handle((done, error) -> {
            store.withdraw();
            memory.applying.set(false);
            if (error != null) problem("apply", "a config could not be applied: " + error);
            return next;
        });
    }

    // ---------------------------------------------------------------- the files

    /** Sends what the server's own files say when the service {@code asked}, or when it changed since it was sent. */
    private void tellFiles(boolean asked) {
        if (!(host.running() instanceof ConfigManagerFileImpl config)) return;
        if (!asked && memory.files.isEmpty()) return;
        ServerFiles files = config.serverFiles();
        Map<String, Boolean> switched = host.switched();
        if (!asked
                && files == memory.read
                && switched.equals(memory.switched)
                && memory.readSha.equals(memory.files)) return;
        FilesReport report = FilesReport.of(files, switched);
        String sha = report.sha();
        memory.read = files;
        memory.switched = switched;
        memory.readSha = sha;
        if (!asked && sha.equals(memory.files)) return;
        String body = report.json(serverId, tier, build(host.build()));
        if (body == null) {
            if (memory.tooLarge.compareAndSet(false, true))
                LogUtil.warn("Cloud config: this server's config files are too large to show in the cloud portal");
            return;
        }
        send(CloudHttp.request(base, "/api/v1/config/files", apiKey).POST(HttpRequest.BodyPublishers.ofString(body)))
                .whenComplete((reply, error) -> {
                    if (error == null && reply.status() == 200) memory.files = sha;
                    else if (error != null)
                        problem(
                                "files",
                                "no answer from the cloud service to what the config files say ("
                                        + LabelClient.unanswered(error) + ")");
                    else
                        problem(
                                "files",
                                "the cloud service answered HTTP " + reply.status() + " to what the config files say");
                });
    }

    // ---------------------------------------------------------------- the revision

    /** Brings this server to the revision the service answered with; none leaves its own files alone to decide. */
    private CompletableFuture<Void> follow(@Nullable JsonElement wanted, String have) {
        Revision runs = store.runs();
        String pushed = pushed(wanted);
        if (!pushed.equals(memory.rejected)) memory.rejected = null;
        if (!(wanted instanceof JsonObject config)) {
            memory.nothing = "";
            // A server whose files alone decide runs nothing over them, not even what an unreadable save withholds.
            if (runs == null && managed() == null) return CompletableFuture.completedFuture(null);
            long now = memory.nanos.getAsLong();
            if (memory.rejected != null && now - memory.returnedAt < RETURN_NANOS)
                return CompletableFuture.completedFuture(null);
            memory.returnedAt = now;
            return attempt(null, pushed);
        }
        String id = config.get("revision") instanceof JsonPrimitive text ? text.getAsString() : "";
        if (!Revision.isId(id)) {
            problem("answer", "the cloud service sent a config without its name");
            return CompletableFuture.completedFuture(null);
        }
        if (runs != null && runs.id().equals(id)) {
            int number = (int) number(config.get("number"), runs.number());
            if (number != runs.number()) {
                save(() -> store.number(number));
                runs = runs.numbered(number);
            }
            ManagedConfig running = managed();
            if (running == null || !id.equals(revision(running))) return runSaved(id, pushed);
            report(runs, result(APPLIED, runs, running, Map.of()), 0);
            return CompletableFuture.completedFuture(null);
        }
        if (memory.rejected != null) return CompletableFuture.completedFuture(null);
        // The service leaves the values out of the revision a server has.
        if (runs == null && memory.nothing.equals(id)) config.add("values", new JsonObject());
        // A reload can have dropped it since the question: the next one says so.
        else if (id.equals(have) && !config.has("values")) return CompletableFuture.completedFuture(null);
        Revision candidate;
        try {
            candidate = Revision.read(config);
        } catch (IllegalArgumentException unreadable) {
            memory.rejected = pushed;
            problem("answer", "the cloud service sent a config that cannot be read: " + unreadable.getMessage());
            Revision named = new Revision(id, (int) number(config.get("number"), 0), true, Map.of());
            report(named, result(REFUSED, named, null, Map.of(WHOLE, "This config can't be read.")), 0);
            return CompletableFuture.completedFuture(null);
        }
        if (candidate.setsNothing() && runs == null && managed() == null) {
            tookNothing(candidate, 0);
            return CompletableFuture.completedFuture(null);
        }
        return attempt(candidate, pushed);
    }

    /** The files alone decide here, as {@code revision}, which sets nothing, wants it. */
    private void tookNothing(Revision revision, long millis) {
        memory.nothing = revision.id();
        ManagedConfig config = host.running() instanceof ConfigManagerFileImpl files
                ? ManagedConfig.saved(revision, files.serverFiles())
                : null;
        report(revision, result(APPLIED, revision, config, Map.of()), millis);
    }

    /** Reloads a server that runs something else than the revision {@code id} it saved, once for each {@code pushed}. */
    private CompletableFuture<Void> runSaved(String id, String pushed) {
        if (memory.rejected != null) return CompletableFuture.completedFuture(null);
        return host.putBack()
                .handleAsync(
                        (reloaded, error) -> {
                            ManagedConfig running = managed();
                            if (running == null || !id.equals(revision(running))) memory.rejected = pushed;
                            return null;
                        },
                        executor);
    }

    private @Nullable ManagedConfig managed() {
        return host.running() instanceof ConfigManagerFileImpl files ? files.managed() : null;
    }

    private static @Nullable String revision(ManagedConfig config) {
        return config.revision() == null ? null : config.revision().id();
    }

    /**
     * Whether {@code revision} says of the switch {@code key} what staff here set in the game and the service was told:
     * then it stays theirs, and what they set since stands. Not for punishments off, where the last word may be the
     * website's too.
     */
    private boolean staffTold(String key, Revision revision) {
        if (key.equals(BaseConfigManager.PAUSE_PUNISHMENTS_KEY)
                && Boolean.TRUE.equals(revision.values().get(key))) return false;
        JsonObject told = memory.reported;
        return told != null
                && told.get("switched") instanceof JsonObject switched
                && switched.get(key) instanceof JsonPrimitive value
                && value.isBoolean()
                && Boolean.valueOf(value.getAsBoolean()).equals(revision.values().get(key));
    }

    /** Names what the service sent: a revision and its number, or no revision. */
    private static String pushed(@Nullable JsonElement wanted) {
        return wanted instanceof JsonObject config ? config.get("revision") + " " + config.get("number") : "";
    }

    /** Reloads with {@code candidate}, null for the files alone, and keeps it once every value reads back. */
    private CompletableFuture<Void> attempt(@Nullable Revision candidate, String pushed) {
        long started = System.nanoTime();
        if (!(host.running() instanceof ConfigManagerFileImpl files)) {
            memory.rejected = pushed;
            if (candidate != null)
                refuse(candidate, Map.of(WHOLE, "Another plugin sets the config of this server."), started);
            return CompletableFuture.completedFuture(null);
        }
        if (candidate != null) {
            try {
                ManagedConfig.of(candidate, files.serverFiles());
            } catch (ManagedConfig.Refused refused) {
                memory.rejected = pushed;
                refuse(candidate, refused.reasons(), started);
                return CompletableFuture.completedFuture(null);
            } catch (RuntimeException unusable) {
                memory.rejected = pushed;
                LogUtil.error("Cloud config: cannot use version " + candidate.number(), unusable);
                refuse(candidate, Map.of(WHOLE, "This config can't be read."), started);
                return CompletableFuture.completedFuture(null);
            }
        }
        Map<String, Object> before = values(applying(JOIN), files);
        ServerFiles read = files.serverFiles();
        Revision over = candidate == null || candidate.setsNothing() ? null : candidate;
        store.attempt(over, key -> staffTold(key, over) ? 0 : host.now(key));
        return host.reload()
                .handleAsync(
                        (reloaded, error) -> {
                            boolean loaded = error == null && reloaded;
                            if (loaded && starting(read)) return CompletableFuture.<Void>completedFuture(null);
                            Map<String, String> wrong = loaded
                                    ? unread(over)
                                    : Map.of(WHOLE, "This server could not reload its config. Its console says why.");
                            if (wrong.isEmpty()) {
                                keep(candidate, before, started);
                                return CompletableFuture.<Void>completedFuture(null);
                            }
                            boolean stands = store.withdraw();
                            if (stands || !loaded) memory.rejected = pushed;
                            // Files that let the service set nothing here end the attempt: no failure of the revision.
                            if (!stands) return CompletableFuture.<Void>completedFuture(null);
                            return putBack().<Void>handle((back, failure) -> {
                                rolledBack(candidate, wrong, started, failure == null && back);
                                return null;
                            });
                        },
                        executor)
                .thenCompose(Function.identity());
    }

    private void refuse(Revision candidate, Map<String, String> reasons, long started) {
        LogUtil.warn("Cloud config: refused version " + candidate.number() + ", and nothing changed: " + text(reasons));
        report(candidate, result(REFUSED, candidate, null, reasons), millis(started));
    }

    /** A change of the save; false when it changed nothing. */
    private interface Saving {
        boolean run() throws IOException;
    }

    private static boolean save(Saving change) {
        try {
            return change.run();
        } catch (IOException unsaved) {
            LogUtil.warn("Cloud config: cannot save " + RevisionStore.FILE + ", so a restart without the cloud service"
                    + " runs the config saved before: " + unsaved);
            return true;
        }
    }

    private void keep(@Nullable Revision revision, Map<String, Object> before, long started) {
        boolean nothing = revision == null || revision.setsNothing();
        if (!save(() -> store.keep(nothing ? null : revision))) return;
        if (host.running() instanceof ConfigManagerFileImpl files) store.heard(files.serverFiles());
        Map<String, String> waiting = new LinkedHashMap<>();
        values(applying(JOIN), host.running()).forEach((key, value) -> {
            if (!ConfigValues.same(before.get(key), value)) waiting.put(key, JOIN);
        });
        memory.atNextJoin = waiting;
        ManagedConfig config = managed();
        if (nothing) {
            memory.reported = null;
            LogUtil.info("Cloud config: the cloud portal sets nothing here, and this server's own files decide ("
                    + millis(started) + " ms)");
            if (revision != null) tookNothing(revision, millis(started));
            return;
        }
        // Another reload can take it away again at any time.
        if (config == null) return;
        JsonObject result = result(APPLIED, revision, config, Map.of());
        LogUtil.info("Cloud config: running version " + revision.number() + " with "
                + revision.values().size() + " values (" + millis(started) + " ms)" + notes(config));
        report(revision, result, millis(started));
    }

    private void rolledBack(@Nullable Revision candidate, Map<String, String> wrong, long started, boolean back) {
        Revision runs = store.runs();
        String now = runs == null ? "its own files" : "version " + runs.number();
        LogUtil.warn("Cloud config: took back "
                + (candidate == null ? "the return to its own files" : "version " + candidate.number())
                + (back ? ", and this server runs " + now + ": " : ", but the reload back to " + now + " failed: ")
                + text(wrong));
        if (candidate != null) report(candidate, result(ROLLED_BACK, candidate, null, wrong), millis(started));
    }

    /**
     * Whether a reload that went well read nothing, {@code read} being what the server had read before it: the loader
     * reloads no runtime that is still starting. The next round tries again, until the start has taken too long.
     */
    private boolean starting(ServerFiles read) {
        if (!(host.running() instanceof ConfigManagerFileImpl files) || files.serverFiles() != read) {
            memory.unreadSince = null;
            return false;
        }
        long now = memory.nanos.getAsLong();
        Long since = memory.unreadSince;
        if (since == null) memory.unreadSince = now;
        return since == null || now - since < STARTING_NANOS;
    }

    /** Runs what ran before again, unless the failed reload already left it running. */
    private CompletableFuture<Boolean> putBack() {
        if (host.running() instanceof ConfigManagerFileImpl files) {
            Revision runs = store.runs();
            ManagedConfig managed = files.managed();
            String running = managed == null ? null : revision(managed);
            boolean there = runs == null ? managed == null : runs.id().equals(running);
            if (there) return CompletableFuture.completedFuture(true);
        }
        return host.putBack();
    }

    /** Why the server does not run {@code revision}, by key; empty when it does, with every value read back. */
    private Map<String, String> unread(@Nullable Revision revision) {
        if (!(host.running() instanceof ConfigManagerFileImpl files)) return Map.of(WHOLE, "The reload failed.");
        ManagedConfig running = files.managed();
        if (revision == null) return running == null ? Map.of() : Map.of(WHOLE, "The reload failed.");
        if (running == null || !revision.id().equals(revision(running))) return Map.of(WHOLE, "The reload failed.");
        Map<String, String> wrong = new LinkedHashMap<>();
        running.settings().forEach((key, wanted) -> {
            Object value = read(files, key, wanted);
            if (!ConfigValues.same(value, wanted))
                wrong.put(key, "It read back " + LogThrottle.clip(String.valueOf(value)) + ".");
        });
        return wrong;
    }

    /** {@code key} through the getter the plugin reads a value of {@code wanted}'s type with. */
    private static @Nullable Object read(ConfigManager config, String key, Object wanted) {
        return switch (wanted) {
            case Boolean flag -> config.getBooleanElse(key, !flag);
            case Integer whole -> config.getIntElse(key, whole == 0 ? 1 : 0);
            case Number ignored -> config.getDoubleElse(key, Double.NaN);
            case String ignored -> config.getStringElse(key, null);
            case List<?> ignored -> config.getStringListElse(key, null);
            default -> config.getElse(key, null);
        };
    }

    // ---------------------------------------------------------------- the results

    /** The settings of the website a server takes up {@code when}. */
    private static List<String> applying(String when) {
        ConfigRules rules = ConfigRules.get();
        return rules.settings().stream()
                .filter(key -> rules.rule(key).applies().equals(when))
                .toList();
    }

    private static Map<String, Object> values(Collection<String> keys, ConfigManager config) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : keys) values.put(key, config.getElse(key, null));
        return values;
    }

    /** @param config what the server runs of the revision, or null when it does not */
    private JsonObject result(
            String state, Revision revision, @Nullable ManagedConfig config, Map<String, String> reasons) {
        JsonObject result = new JsonObject();
        result.addProperty("server", serverId);
        result.addProperty("state", state);
        result.addProperty("number", revision.number());
        result.addProperty("build", build(host.build()));
        JsonObject why = new JsonObject();
        reasons.entrySet().stream()
                .limit(MAX_REASONS)
                .forEach(reason -> why.addProperty(reason.getKey(), cut(reason.getValue())));
        result.add("reasons", why);
        result.add("skipped", keys(config == null ? List.of() : config.skipped()));
        JsonObject waiting = new JsonObject();
        if (config != null) waiting(config).forEach(waiting::addProperty);
        result.add("waiting", waiting);
        result.add("kept", keys(config == null ? List.of() : host.kept(config)));
        JsonObject switched = new JsonObject();
        if (config != null) host.staffSet(config).forEach(switched::addProperty);
        if (!switched.isEmpty()) result.add("switched", switched);
        return result;
    }

    /** What of {@code config} this server has yet to take up, and when it does. */
    private Map<String, String> waiting(ManagedConfig config) {
        Map<String, String> waiting = new LinkedHashMap<>();
        Map<String, Object> started = memory.started;
        ConfigManager running = host.running();
        for (String key : config.settings().keySet()) {
            ConfigRules.Rule rule = ConfigRules.get().rule(key);
            if (rule == null || rule.applies().equals(NOW)) continue;
            boolean late = rule.applies().equals(JOIN)
                    ? memory.atNextJoin.containsKey(key)
                    : started != null
                            && started.containsKey(key)
                            && !ConfigValues.same(started.get(key), running.getElse(key, null));
            if (late) waiting.put(key, rule.applies());
        }
        return waiting;
    }

    private static JsonArray keys(List<String> keys) {
        JsonArray array = new JsonArray();
        keys.stream().limit(MAX_KEYS).forEach(array::add);
        return array;
    }

    private static String cut(String reason) {
        return reason.length() <= MAX_REASON ? reason : reason.substring(0, MAX_REASON);
    }

    /** Owes the service {@code result} until it takes it or a newer one comes; the same one again is not sent. */
    private void report(Revision revision, JsonObject result, long millis) {
        JsonObject reported = result.deepCopy();
        reported.addProperty("revision", revision.id());
        if (reported.equals(memory.reported)) return;
        memory.reported = reported;
        result.addProperty("tookMillis", millis);
        String id = revision.id() + " " + memory.reports.incrementAndGet();
        memory.owed.owe(id);
        deliver(id, "/api/v1/config/" + revision.id() + "/result", result.toString());
    }

    private void deliver(String id, String path, String body) {
        send(CloudHttp.request(base, path, apiKey).POST(HttpRequest.BodyPublishers.ofString(body)))
                .whenComplete((reply, error) -> {
                    if (error == null && (reply.status() == 200 || reply.status() / 100 == 4)) {
                        memory.owed.paid(id);
                        if (reply.status() != 200)
                            problem("result", "the cloud service answered HTTP " + reply.status() + " to a result");
                        return;
                    }
                    problem("result", "the cloud service did not take a result; it is sent again");
                    after.apply(LeasedJobs.RESULT_RETRY_SECONDS).execute(() -> {
                        if (memory.owed.owing(id)) deliver(id, path, body);
                    });
                });
    }

    private CompletableFuture<Reply> send(HttpRequest.Builder request) {
        return CloudHttp.send(http, executor, request, MAX_BODY)
                .thenApply(response -> new Reply(response.statusCode(), response.body()));
    }

    /**
     * Logs a kind of problem once, and again only when it is back after the service answered and some time passed. For a
     * server the website sets nothing for, it is no news.
     */
    private void problem(String kind, String message) {
        if (store.runs() == null && managed() == null) {
            LogUtil.debug("Cloud config: " + message);
            return;
        }
        long now = memory.nanos.getAsLong();
        Long last = memory.logged.get(kind);
        if (last != null && (!memory.answeredSince || now - last < QUIET_NANOS)) return;
        memory.logged.put(kind, now);
        memory.answeredSince = false;
        LogUtil.warn("Cloud config: " + message + ". This server keeps the config it has");
    }

    // ---------------------------------------------------------------- texts

    private static String text(Map<String, String> reasons) {
        StringJoiner text = new StringJoiner("; ");
        reasons.forEach((key, reason) -> {
            if (text.length() < 2000)
                text.add(
                        key.isEmpty()
                                ? reason
                                : LogThrottle.clip(key) + ": " + LogThrottle.oneLine(reason, MAX_LOGGED));
        });
        return text.toString();
    }

    private String notes(ManagedConfig config) {
        List<String> kept = host.kept(config);
        return (kept.isEmpty() ? "" : "; this server keeps its own: " + some(kept))
                + (config.skipped().isEmpty() ? "" : "; not for this build: " + some(config.skipped()));
    }

    private static String some(List<String> keys) {
        return LogThrottle.oneLine(String.join(", ", keys), MAX_LOGGED);
    }

    private static long number(@Nullable JsonElement json, long otherwise) {
        return json instanceof JsonPrimitive number && number.isNumber() ? number.getAsLong() : otherwise;
    }

    private static long millis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    /** The number of a numbered build, else the version without what no header of the service takes. */
    static String build(String version) {
        Matcher numbered = NUMBERED.matcher(version);
        if (numbered.matches()) return numbered.group(1);
        String plain = version.split("@", 2)[0].replaceAll("[^A-Za-z0-9._+-]", "");
        return plain.substring(0, Math.min(64, plain.length()));
    }

    private static String encoded(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    static final class PlatformHost implements Host {
        static Path folder() {
            var host = RuntimeEnvironment.host();
            return host == null
                    ? CultAPI.INSTANCE.getGrimPlugin().getDataFolder().toPath()
                    : host.directory();
        }

        @Override
        public ConfigManager running() {
            return CultAPI.INSTANCE.getConfigManager().getConfig();
        }

        @Override
        public CompletableFuture<Boolean> reload() {
            return CultAPI.INSTANCE.getExternalAPI().reloadKeepingCounts();
        }

        @Override
        public CompletableFuture<Boolean> putBack() {
            return CultAPI.INSTANCE.getExternalAPI().reloadBack();
        }

        @Override
        public List<String> kept(ManagedConfig config) {
            return config.kept(inForce(), NetworkModule.checksOff(null));
        }

        @Override
        public Map<String, Boolean> staffSet(ManagedConfig config) {
            return config.staffSet(inForce());
        }

        private static Map<String, Boolean> inForce() {
            return Map.of(
                    BaseConfigManager.DORMANT_KEY,
                    !NetworkModule.setting(NetSettings.TOGGLE).on(),
                    BaseConfigManager.OBSERVE_ONLY_KEY,
                    NetworkModule.setting(NetSettings.OBSERVE).on(),
                    BaseConfigManager.PAUSE_PUNISHMENTS_KEY,
                    !NetworkModule.setting(NetSettings.PUNISH).on());
        }

        @Override
        public Map<String, Boolean> switched() {
            return NetworkModule.switched();
        }

        @Override
        public long now(String key) {
            return Math.max(System.currentTimeMillis(), NetworkModule.lastSet(key) + 1);
        }

        @Override
        public boolean current() {
            var host = RuntimeEnvironment.host();
            return host == null || host.current();
        }

        @Override
        public String build() {
            return CultAPI.INSTANCE.getExternalAPI().getGrimVersion();
        }
    }
}
