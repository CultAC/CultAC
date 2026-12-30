package ac.cult.cultac.cloud.bans;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.LeasedJobs;
import ac.cult.cultac.cloud.Pace;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SortedSet;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Runs the bans staff issue from the cloud panel with this server's own {@code cloud.staff-ban} commands, apart from
 * automatic punishments and observe-only. While the upload is configured and a command is set, it polls the cloud
 * service's pending bans, claims each one this instance should run, dispatches it as console and reports the result.
 * The key goes only into the {@code Authorization} header.
 */
public final class StaffBans extends LeasedJobs<StaffBans.Ban> {
    /** The least grace an offline player's ban waits. */
    static final long DEFAULT_GRACE_SECONDS = 15;
    /** {@code cloud.staff-ban.max-per-minute} when unset: the most bans this instance claims a minute. */
    public static final int DEFAULT_MAX_PER_MINUTE = 300;
    /** How long a dispatch may wait for the server's thread before it is given up unrun, inside the claim's lease. */
    static final Duration DISPATCH_TIMEOUT = Duration.ofSeconds(30);

    static final CommandOutcome BUSY = new CommandOutcome(false, "not run: the server was busy", true);
    static final String FAILED = "the command failed";
    /** Why a permanent ban that only {@code temp-command} runs, whose {@code %duration%} fills empty, is refused. */
    static final String PERMANENT_WITHOUT_LENGTH =
            "permanent bans need cloud.staff-ban.command, or a permanent length set in the ban policy";
    /** How Velocity and Bukkit start the message of the exception they wrap around what a command threw. */
    private static final Pattern WRAPPER = Pattern.compile("Unable to invoke command |Unhandled exception executing ");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /** Bumped on every configure, so only the latest poller claims and dispatches. */
    private static final Generation GENERATION = new Generation();
    /** Ban ids this instance claimed and results it still owes, across reloads. */
    private static final Handled HANDLED = new Handled(MAX_HANDLED);
    /** Bans claimed this minute, across reloads. */
    private static final Pace<Object> PACE = new Pace<>(60_000, DEFAULT_MAX_PER_MINUTE);
    private static final Kind KIND = new Kind("Staff bans", "bans", "bans", "ban");

    /**
     * How long a ban lasts: a length staff picked ({@code timed}), {@code permanent}, or whatever this server's own
     * command decides ({@code server}, when the panel asks staff for no length).
     */
    public enum Term {
        PERMANENT,
        TIMED,
        SERVER;

        /** The term's name on the wire. */
        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The term {@code wire} names; null when it names none. */
        static @Nullable Term named(String wire) {
            for (Term term : values()) {
                if (term.wire().equals(wire)) return term;
            }
            return null;
        }

        /** The term a service that sends none means: timed with a length, else permanent. */
        static Term of(@Nullable Long durationSeconds) {
            return durationSeconds == null ? PERMANENT : TIMED;
        }
    }

    /** The commands {@code cloud.staff-ban.command} and {@code cloud.staff-ban.temp-command}; empty never runs. */
    public record Commands(String command, String tempCommand) {
        public static final Commands NONE = new Commands("", "");

        public Commands {
            command = command == null ? "" : command.strip();
            tempCommand = tempCommand == null ? "" : tempCommand.strip();
        }

        public static Commands read(ConfigManager config) {
            return new Commands(
                    config.getStringElse("cloud.staff-ban.command", ""),
                    config.getStringElse("cloud.staff-ban.temp-command", ""));
        }

        boolean any() {
            return !command.isEmpty() || !tempCommand.isEmpty();
        }

        /**
         * The command that runs a {@code term} ban; empty when none can. A timed ban runs {@link #tempCommand} when it
         * holds {@code %duration%} or {@code %seconds%}, else {@link #command} when it does; a permanent one
         * {@link #command}, else {@link #tempCommand} when it holds {@code %duration%}; one whose length the server
         * decides {@link #command}, else {@link #tempCommand} only when it holds neither {@code %duration%} nor
         * {@code %seconds%}. A command without a length never runs a timed ban, and a command that needs a length
         * never runs a ban whose length the server decides.
         */
        String of(Term term) {
            return switch (term) {
                case TIMED -> lengthened(tempCommand) ? tempCommand : lengthened(command) ? command : "";
                case PERMANENT -> !command.isEmpty()
                        ? command
                        : tempCommand.contains("%duration%") ? tempCommand : "";
                case SERVER -> !command.isEmpty() ? command : lengthened(tempCommand) ? "" : tempCommand;
            };
        }

        /**
         * The filled command that runs {@code ban}.
         *
         * @throws BanCommand.Refused when none here can
         */
        String fill(Ban ban) {
            String template = of(ban.term());
            if (template.isEmpty()) throw new BanCommand.Refused(unrunnable(ban.term()));
            if (ban.term() == Term.PERMANENT
                    && command.isEmpty()
                    && BanCommand.duration(ban).isEmpty()) {
                throw new BanCommand.Refused(PERMANENT_WITHOUT_LENGTH);
            }
            return BanCommand.fill(template, ban);
        }

        /** Whether {@code template} holds {@code %duration%} or {@code %seconds%}. */
        private static boolean lengthened(String template) {
            return template.contains("%duration%") || template.contains("%seconds%");
        }

        /** The terms these commands can run, as the pending query's comma-separated {@code terms}. */
        String terms() {
            StringJoiner terms = new StringJoiner(",");
            for (Term term : Term.values()) {
                if (!of(term).isEmpty()) terms.add(term.wire());
            }
            return terms.toString();
        }

        /**
         * The pending query's {@code durations}, for services that read no {@code terms}: the bans without a length
         * when only {@link #command} is set, those with one when only {@link #tempCommand} is, else both.
         */
        String durations() {
            if (command.isEmpty()) return "timed";
            return tempCommand.isEmpty() ? "permanent" : "all";
        }

        /**
         * The placeholders every set command holds, sorted, as the pending query's comma-separated {@code vars}; empty
         * when neither is set. A placeholder CultAC does not fill is never listed.
         */
        String vars() {
            SortedSet<String> vars = null;
            for (String template : List.of(command, tempCommand)) {
                if (template.isEmpty()) continue;
                SortedSet<String> used = BanCommand.used(template);
                if (vars == null) {
                    vars = used;
                } else {
                    vars.retainAll(used);
                }
            }
            return vars == null ? "" : String.join(",", vars);
        }

        /**
         * The pending query's {@code cmds}: the first 16 lowercase hex characters of the SHA-256 of {@link #command},
         * a line feed and {@link #tempCommand} in UTF-8, so the panel can tell whether these are the lines it generated.
         */
        String cmds() {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest((command + "\n" + tempCommand).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest, 0, 8);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Why a {@code term} ban cannot run here, as its result says. */
        static String unrunnable(Term term) {
            return switch (term) {
                case TIMED -> "no command here runs timed bans: put %duration% in temp-command or command";
                case PERMANENT -> "no command here runs permanent bans: set command, or put %duration% in temp-command";
                case SERVER -> "no command here runs bans whose length the server decides: set command";
            };
        }
    }

    /**
     * One pending ban; a null {@code durationSeconds} is permanent or of a length the server decides, a zero
     * {@code createdAtMillis} unknown, a null {@code cheat} a gameplay ban, and a null {@code staffUuid} or
     * {@code evidence} unknown to the service. {@code duration} is the service's ready {@code %duration%} (for a
     * permanent ban its token), {@code reasonLabel} the reason as staff saw it, and {@code silentFlag} the flag staff
     * asked for, else empty; a null {@code duration} or {@code reasonLabel} was not sent.
     */
    public record Ban(
            String id,
            UUID player,
            @Nullable String name,
            String reason,
            @Nullable String cheat,
            @Nullable String cheatName,
            @Nullable Long durationSeconds,
            String staff,
            long createdAtMillis,
            String link,
            @Nullable String staffUuid,
            @Nullable String evidence,
            Term term,
            @Nullable String duration,
            @Nullable String reasonLabel,
            String silentFlag) {

        /** A ban from a service that sends no term, length token, reason label or silent flag. */
        public Ban(
                String id,
                UUID player,
                @Nullable String name,
                String reason,
                @Nullable String cheat,
                @Nullable String cheatName,
                @Nullable Long durationSeconds,
                String staff,
                long createdAtMillis,
                String link,
                @Nullable String staffUuid,
                @Nullable String evidence) {
            this(
                    id,
                    player,
                    name,
                    reason,
                    cheat,
                    cheatName,
                    durationSeconds,
                    staff,
                    createdAtMillis,
                    link,
                    staffUuid,
                    evidence,
                    Term.of(durationSeconds),
                    null,
                    null,
                    "");
        }

        /** The ban, of a player known here by {@code name}. */
        public Ban named(String name) {
            return new Ban(
                    id,
                    player,
                    name,
                    reason,
                    cheat,
                    cheatName,
                    durationSeconds,
                    staff,
                    createdAtMillis,
                    link,
                    staffUuid,
                    evidence,
                    term,
                    duration,
                    reasonLabel,
                    silentFlag);
        }
    }

    /** Where bans run: whether a player is connected here, and the dispatch of a command as console. */
    public interface Host {
        boolean online(UUID player);

        /** Whether another instance of the network has {@code player} online. */
        default boolean elsewhere(UUID player) {
            return false;
        }

        /** Whether a console can take {@code command} for {@code player} now; a ban waits while none can. */
        default boolean reaches(String command, UUID player) {
            return true;
        }

        /** Runs {@code task} on the thread commands run on. */
        void schedule(Runnable task);

        /**
         * Dispatches {@code command} from a {@link #schedule} task; completes with what the platform reports,
         * exceptionally when it threw.
         */
        CompletableFuture<CommandOutcome> dispatch(String command, UUID player);
    }
    private final Commands commands;
    /** {@link #caps}, worked out once per configure. */
    private final String caps;
    /** {@link Commands#vars}, worked out once per configure. */
    private final String vars;
    /** {@link Commands#cmds}, worked out once per configure. */
    private final String cmds;

    private final Host host;
    private final LongSupplier clock;
    private final Pace<Object> pace;
    private final BanRunner runner;

    StaffBans(
            String base,
            String apiKey,
            String serverId,
            Commands commands,
            boolean proxy,
            HttpClient http,
            Executor executor,
            Host host,
            LongSupplier clock,
            Generation generation,
            Handled handled,
            Pace<Object> pace,
            LongFunction<Executor> after) {
        super(KIND, base, apiKey, serverId, http, executor, generation, handled, after);
        this.commands = commands;
        this.caps = caps(proxy);
        this.vars = commands.vars();
        this.cmds = commands.cmds();
        this.host = host;
        this.clock = clock;
        this.pace = pace;
        this.runner = new BanRunner(host, after);
    }

    /**
     * Applies a configure: polling starts when the upload is configured, a command is set and this instance has a
     * {@code serverId}; any chain an earlier configure started stops. {@code proxy} is whether this instance is a
     * proxy rather than a backend server.
     */
    public static void configure(
            CloudSettings settings, Commands commands, @Nullable String serverId, boolean proxy) {
        if (!settings.enabled() || !commands.any()) {
            stop();
            return;
        }
        if (serverId == null) {
            stop();
            LogUtil.warn("Staff bans from the cloud panel are off: this instance has no server id; set cloud.proxy-id");
            return;
        }
        new StaffBans(
                        settings.url(),
                        settings.apiKey(),
                        serverId,
                        commands,
                        proxy,
                        CloudHttp.HTTP,
                        CloudHttp.CALLS,
                        new PlatformHost(),
                        System::currentTimeMillis,
                        GENERATION,
                        HANDLED,
                        PACE,
                        seconds -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS, CloudHttp.CALLS))
                .start();
    }

    /** Sets {@code cloud.staff-ban.max-per-minute}, at least one, from the next claim on. */
    public static void maxPerMinute(int max) {
        PACE.max(Math.max(1, max));
    }

    /**
     * Stops the running poller: it claims and dispatches nothing more, a claim not yet dispatched is let go for its
     * lease to run out, and results already owed are still delivered.
     */
    public static void stop() {
        GENERATION.next();
    }

    /**
     * What this build reads beyond the oldest pending bans and the tier it runs on, as the pending query's
     * comma-separated {@code caps}: {@code terms}, then {@code proxy} or {@code backend}.
     */
    static String caps(boolean proxy) {
        return "terms," + (proxy ? "proxy" : "backend");
    }

    @Override
    protected String pendingQuery() {
        return "?terms=" + commands.terms() + "&durations=" + commands.durations() + "&server="
                + URLEncoder.encode(serverId, StandardCharsets.UTF_8) + "&caps=" + caps + "&vars=" + vars + "&cmds="
                + cmds;
    }

    @Override
    protected @Nullable Ban parse(JsonObject job) {
        return ban(job);
    }

    @Override
    protected String id(Ban ban) {
        return ban.id();
    }

    /**
     * The bans with a command a console takes now whose player is online here, or whose grace since the ban was made ran
     * out, at most {@code cloud.staff-ban.max-per-minute} a minute; the rest wait for a later round.
     */
    @Override
    protected Function<Ban, Runnable> due(JsonObject pending) {
        long grace = Math.max(DEFAULT_GRACE_SECONDS, number(pending, "graceSeconds", DEFAULT_GRACE_SECONDS));
        return ban -> !commands.of(ban.term()).isEmpty()
                        && runner.reaches(commands.of(ban.term()), ban.player())
                        && (host.online(ban.player()) || clock.getAsLong() >= ban.createdAtMillis() + grace * 1000)
                ? paced()
                : null;
    }

    private @Nullable Runnable paced() {
        Runnable unclaimed = pace.take(null);
        if (unclaimed == null) {
            problem("paced", "Staff bans: " + pace.max() + " claimed this minute; the rest run in later rounds");
        }
        return unclaimed;
    }

    @Override
    protected CompletableFuture<Void> run(Ban ban) {
        return ran(ban).thenCompose(ran -> {
            if (ran == null) {
                release(ban);
                LogUtil.info(
                        "Staff ban " + ban.id() + " from the cloud panel was not run: no server can take its command"
                                + " now, or CultAC stopped or reloaded; it can be claimed again once"
                                + " its lease runs out");
                return CompletableFuture.completedFuture(null);
            }
            if (ran.command() == null) {
                LogUtil.warn("Staff ban " + ban.id() + " from the cloud panel was not run: " + ran.message());
                return report(ban, false, LogThrottle.oneLine("not run: " + ran.message(), BanCommand.MAX_TEXT));
            }
            if (ran.ok()) {
                LogUtil.info("Ran staff ban " + ban.id() + " from the cloud panel (" + ran.message() + "): "
                        + ran.command());
            } else {
                LogUtil.warn("Staff ban " + ban.id() + " from the cloud panel failed: " + ran.message() + ": "
                        + ran.command());
            }
            String message = LogThrottle.oneLine(ran.message(), BanCommand.MAX_TEXT);
            if (!ran.again()) return report(ban, ran.ok(), message);
            CompletableFuture<Void> reported = runner.waits(ran.command(), ban.player())
                    ? CompletableFuture.completedFuture(null)
                    : reportUnrun(ban, message);
            release(ban);
            return reported;
        });
    }

    private CompletableFuture<BanRunner.@Nullable Ran> ran(Ban ban) {
        String command;
        try {
            command = commands.fill(ban);
        } catch (BanCommand.Refused refused) {
            return CompletableFuture.completedFuture(latest() ? BanRunner.Ran.not(refused.getMessage()) : null);
        }
        return runner.run(command, ban.player(), DISPATCH_TIMEOUT, this::whileLatest);
    }

    /**
     * What a failed dispatch of {@code command} says: the message of the innermost cause that has its own, since
     * platforms wrap what the command threw; else {@link #FAILED}. A message that only repeats its cause, as a wrapper
     * made from the cause alone has, is not its own, and neither is one that names the command, which may carry
     * values the service must not get back.
     */
    static String why(Throwable error, String command) {
        String spaced = WHITESPACE.matcher(command.strip()).replaceAll(" ");
        String why = FAILED;
        Set<Throwable> seen = new HashSet<>();
        for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
            String message = cause.getMessage();
            Throwable inner = cause.getCause();
            if (message == null
                    || message.isBlank()
                    || (inner != null && message.equals(inner.toString()))
                    || (!spaced.isEmpty() && (message.contains(command) || message.contains(spaced)))
                    || WRAPPER.matcher(message).lookingAt()) continue;
            why = message;
        }
        return why;
    }

    /**
     * A pending ban; null when an id, the player or the duration is not usable, or the term is unknown or disagrees
     * with the duration: only a timed ban has {@code durationSeconds}. A ban without a term is timed when it has
     * {@code durationSeconds}, else permanent.
     */
    public static @Nullable Ban ban(JsonObject ban) {
        String id = text(ban, "id");
        String player = text(ban, "player");
        if (id == null
                || !ID.matcher(id).matches()
                || player == null
                || !ID.matcher(player).matches()) return null;
        Long duration;
        JsonElement seconds = ban.get("durationSeconds");
        if (seconds == null || seconds.isJsonNull()) {
            duration = null;
        } else if (seconds.isJsonPrimitive() && seconds.getAsJsonPrimitive().isNumber()) {
            duration = seconds.getAsLong();
            if (duration <= 0) return null;
        } else {
            return null;
        }
        String named = string(ban, "term");
        Term term = named == null ? Term.of(duration) : Term.named(named);
        if (term == null || (term == Term.TIMED) != (duration != null)) return null;
        return new Ban(
                id,
                UUID.fromString(player),
                text(ban, "name"),
                orEmpty(text(ban, "reason")),
                text(ban, "cheat"),
                text(ban, "cheatName"),
                duration,
                orEmpty(text(ban, "staff")),
                createdAt(ban.get("createdAt")),
                orEmpty(text(ban, "link")),
                string(ban, "staffUuid"),
                string(ban, "evidence"),
                term,
                string(ban, "duration"),
                string(ban, "reasonLabel"),
                orEmpty(string(ban, "silentFlag")));
    }

    /** An ISO instant or epoch millis; 0 when it is neither. */
    private static long createdAt(@Nullable JsonElement value) {
        if (value == null || !value.isJsonPrimitive()) return 0;
        if (value.getAsJsonPrimitive().isNumber()) return value.getAsLong();
        try {
            return Instant.parse(value.getAsString()).toEpochMilli();
        } catch (DateTimeParseException unreadable) {
            return 0;
        }
    }

    /** {@code key}'s value when it is a JSON string; null for any other type. */
    private static @Nullable String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString()
                : null;
    }

    private static String orEmpty(@Nullable String text) {
        return text == null ? "" : text;
    }

    /**
     * One claimed ban's command: QUEUED until the server's thread starts it (RUNNING, then DONE) or it is given up
     * unrun (ABANDONED), so a dispatch that waited too long never runs late.
     */
    static final class Dispatch {
        enum State {
            QUEUED,
            RUNNING,
            DONE,
            ABANDONED
        }

        private final AtomicReference<State> state = new AtomicReference<>(State.QUEUED);
        /** What the platform reported; null when the dispatch was let go unrun for a reload. */
        final CompletableFuture<@Nullable CommandOutcome> outcome = new CompletableFuture<>();

        boolean start() {
            return state.compareAndSet(State.QUEUED, State.RUNNING);
        }

        /** Waits for a started dispatch however long the platform takes. */
        void finish(String command, UUID player, Host host) {
            CompletableFuture<CommandOutcome> ran;
            try {
                ran = host.dispatch(command, player);
            } catch (RuntimeException failure) {
                ran = CompletableFuture.failedFuture(failure);
            }
            ran.whenComplete((reported, error) -> {
                state.set(State.DONE);
                if (error != null) {
                    outcome.completeExceptionally(error);
                } else {
                    outcome.complete(reported);
                }
            });
        }

        void abandon(@Nullable CommandOutcome why) {
            if (state.compareAndSet(State.QUEUED, State.ABANDONED)) outcome.complete(why);
        }

        void fail(Throwable failure) {
            if (state.compareAndSet(State.QUEUED, State.ABANDONED)) outcome.completeExceptionally(failure);
        }
    }

    /**
     * The running platform: a player is online here while this instance holds their connection or the platform lists
     * them online, inspected or not, and a command runs as console on the global scheduler (the main thread on a
     * server).
     */
    static final class PlatformHost implements Host {
        @Override
        public boolean online(UUID player) {
            User user = CultAPI.INSTANCE.getNetworkManager().getUser(player);
            if (user != null && !user.getCultConnection().disconnected()) return true;
            return CultAPI.INSTANCE.getPlatformPlayerFactory().getFromUUID(player) != null;
        }

        @Override
        public boolean elsewhere(UUID player) {
            return NetworkModule.onlineElsewhere(player);
        }

        @Override
        public boolean reaches(String command, UUID player) {
            return CultAPI.INSTANCE.getPlatformServer().reaches(command, player);
        }

        @Override
        public void schedule(Runnable task) {
            CultAPI api = CultAPI.INSTANCE;
            api.getScheduler().getGlobalRegionScheduler().run(api.getGrimPlugin(), task);
        }

        @Override
        public CompletableFuture<CommandOutcome> dispatch(String command, UUID player) {
            PlatformServer server = CultAPI.INSTANCE.getPlatformServer();
            return server.runCommand(server.getConsoleSender(), command, player);
        }
    }
}
