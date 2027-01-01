package ac.cult.cultac.cloud.flags;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.LeasedJobs;
import ac.cult.cultac.cloud.Pace;
import ac.cult.cultac.cloud.bans.BanRunner;
import ac.cult.cultac.cloud.bans.StaffBans;
import ac.cult.cultac.manager.BanReason;
import ac.cult.cultac.manager.CloudBanNotice;
import ac.cult.cultac.manager.PunishmentManager;
import ac.cult.cultac.manager.alerts.AlertSubject;
import ac.cult.cultac.manager.config.managed.ConfigKey;
import ac.cult.cultac.network.routing.NetSettings;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.netty.util.concurrent.EventExecutor;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

/**
 * Raises the cloud flags the service sends: each is one violation of the {@link CloudFlagCheck} of the broad category
 * the service flags a player under, so this server's punishment groups decide what follows. While the upload is
 * configured it polls the service's pending flags, claims each one whose player is online on this instance, raises it
 * on the player's packet thread and reports the result. The key goes only into the {@code Authorization} header.
 *
 * <p>A flag that carries the ban the service made of it raises no violation and reaches no punishment group: this server
 * bans the player with the ban command of its punishments, once, and tells staff, unless punishments are off or the
 * player is exempt; observe-only holds no ban back. A player who left is banned by what they were when they did.
 */
public final class CloudFlags extends LeasedJobs<CloudFlags.Flag> {
    /** How long a claimed flag may wait for the player's packet thread before it is let go unraised. */
    static final Duration RAISE_TIMEOUT = Duration.ofSeconds(30);

    /** How much of a ban's outcome the service is told. */
    private static final int MAX_MESSAGE = 200;

    /** How much of a flag name a log line shows. */
    static final int MAX_NAME = 64;

    static final String RAISED = "flagged";
    static final String UNKNOWN = "unknown flag";
    static final String FAILED = "the flag failed";
    static final String REFUSED = "the check took no violation";
    static final String UNREADABLE = "the ban could not be read";
    static final String WITHHELD = "not banned: ";
    static final String EXEMPT = WITHHELD + "the check is off here, or the player is exempt from it";
    /** How long a ban may wait for the server's thread: with {@link #RAISE_TIMEOUT} inside the claim's lease. */
    static final Duration BAN_TIMEOUT = Duration.ofSeconds(20);

    /** Bumped on every configure, so only the latest poller claims and raises. */
    private static final Generation GENERATION = new Generation();
    /** Flag ids this instance claimed and results it still owes, across reloads. */
    private static final Handled HANDLED = new Handled(MAX_HANDLED);
    /** The most flags claimed per player and hour. */
    static final int MAX_PER_PLAYER_HOUR = 32;
    /** Flags claimed per player this hour, across reloads. */
    private static final Pace<UUID> PACE = new Pace<>(3_600_000, MAX_PER_PLAYER_HOUR);
    /** The players who left this instance, across reloads. */
    private static final LeftPlayers LEFT = new LeftPlayers();

    private static final Kind KIND = new Kind("Cloud flags", "cloud-flags", "flags", "flag");
    /** Asks the service to tell the exact check behind each flag. */
    private static final String EXACT = "exact=1";
    /** Tells the service that the cloud portal sets this server's config. */
    private static final String MANAGED = "&config=1";
    /** Tells the service whether this server can run its bans. */
    private static final String BANS = "&bans=";
    /**
     * Every ban, since the server's ban command says its reason and length: {@code config} by name, and all terms for a
     * service that knows no other command than that of staff bans.
     */
    private static final String EVERY = "timed,permanent,server,config";

    /** Tells the service that this server asks for the bans of players who left, too. */
    private static final String AWAY = "&away=1";
    /** Tells the service with each poll whether this server's punishments are on: {@code on}, {@code off} or {@code some}. */
    private static final String PUNISHES = "&punish=";

    /** No ban: the ban command is missing. */
    private static final String NONE = "none";

    private static final String NO_COMMAND = "this server has no ban command it can run";

    /** The most categories read from a flag, and the most characters of each. */
    static final int MAX_CATEGORIES = 32;

    static final int MAX_CATEGORY = 40;

    /**
     * One pending flag: its id, the player, the category it flags them under, what the service told of the check behind
     * it, null when it told nothing, and the display names of the categories the player is suspected of, the flag's own
     * first; none when the service names none. {@code banned}: whether the service bans the player for it, and
     * {@code ban} that ban with {@code why}, both null when it can't be read and in a list of pending flags.
     * {@code away}: the ban is of a player who left the network, from this server.
     */
    public record Flag(
            String id,
            UUID player,
            String flag,
            @Nullable CloudCause cause,
            List<String> categories,
            boolean banned,
            StaffBans.@Nullable Ban ban,
            @Nullable BanReason why,
            boolean away) {}

    /** A player the service bans, as read while they are here: the ban disconnects them. */
    interface Subject {
        String name();

        /** {@code template}, the server's ban command, filled for this ban; on the player's packet thread. */
        String fill(String template);

        /** Staff are told that this server bans the player for nothing now, for the reason {@code why}. */
        void withheld(String why);

        /** Staff are told of the ban {@code command} carried out. */
        void banned(String command);

        /** Staff are told that the ban did not go through, for the reason {@code why}. */
        void failed(String why);
    }

    /** Where flags are raised: whether a player is connected here, and their check on their packet thread. */
    interface Host {
        boolean online(UUID player);

        /** Whether the connection whose check took the flag is still the player's current one. */
        default boolean current(UUID player, CloudFlagCheck check) {
            return online(player);
        }

        /**
         * Runs {@code flag} with {@code player}'s check of {@code type} on the player's packet thread; false when the
         * player or the check is not here to take it.
         *
         * @throws RejectedExecutionException when the packet thread no longer takes tasks
         */
        boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag);

        /** Who the ban of {@code flag} is of, on their packet thread; null when they left. */
        @Nullable
        Subject subject(Flag flag, Class<? extends CloudFlagCheck> type);

        /** Whether the punishments of the players here are on; null where that depends on their backend server. */
        @Nullable
        Boolean punishes();

        /** Whether {@code player}, who is not here, was, and this instance bans on the server they were on. */
        default boolean left(UUID player) {
            return false;
        }

        /** The ban of {@code flag}, whose player {@link #left} this instance; null once that no longer holds. */
        default @Nullable Away away(Flag flag, Class<? extends CloudFlagCheck> type) {
            return null;
        }
    }

    /**
     * A ban of a player who left.
     *
     * @param applies whether the flag concerned them at all
     * @param withheld why this server bans them for nothing, by what they were when they left; null when it does
     * @param current whether this is still their last quit and its server still allows punishments
     */
    record Away(Subject subject, boolean applies, @Nullable String withheld, BooleanSupplier current) {}

    private final Host host;
    private final Pace<UUID> pace;
    private final String takes;
    private final @Nullable String command;
    private final BanRunner bans;

    CloudFlags(
            String base,
            String apiKey,
            String serverId,
            HttpClient http,
            Executor executor,
            Host host,
            Generation generation,
            Handled handled,
            Pace<UUID> pace,
            LongFunction<Executor> after,
            boolean managed,
            @Nullable String command,
            BanRunner bans) {
        super(KIND, base, apiKey, serverId, http, executor, generation, handled, after);
        this.host = host;
        this.pace = pace;
        this.takes = (managed ? EXACT + MANAGED : EXACT)
                + BANS
                + (command == null ? NONE : EVERY)
                + (command != null && PunishmentManager.runsAway(command) ? AWAY : "");
        this.command = command;
        this.bans = bans;
    }

    /**
     * Applies a configure: polling starts when the upload is configured and this instance has a {@code serverId}; any
     * chain an earlier configure started stops. {@code managed}: whether the cloud portal sets this server's config;
     * {@code command}: what runs the bans the service sends, null for none.
     */
    public static void configure(
            CloudSettings settings, @Nullable String serverId, boolean managed, @Nullable String command) {
        if (!settings.enabled() || serverId == null) {
            stop();
            return;
        }
        new CloudFlags(
                        settings.url(),
                        settings.apiKey(),
                        serverId,
                        CloudHttp.HTTP,
                        CloudHttp.CALLS,
                        new PlatformHost(),
                        GENERATION,
                        HANDLED,
                        PACE,
                        seconds -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS, CloudHttp.CALLS),
                        managed,
                        command,
                        BanRunner.platform())
                .start();
    }

    /**
     * Stops the running poller: it claims and raises nothing more, a claim not yet raised is let go for its lease to
     * run out, and results already owed are still delivered.
     */
    public static void stop() {
        GENERATION.next();
    }

    /** {@code player} left this instance: a ban that comes later goes by what they were. */
    public static void left(CultPlayer player) {
        if (player.platformPlayer == null || player.getName() == null || !player.permissionsRead) return;
        LEFT.add(player.getUniqueId(), LeftPlayers.Left.of(player));
    }

    @Override
    protected HttpRequest.Builder request(String path) {
        return super.request(path).header("X-CultAC-Experimental-Alerts", "1");
    }

    @Override
    protected String pendingQuery() {
        Boolean punishes = host.punishes();
        return "?server=" + URLEncoder.encode(serverId, StandardCharsets.UTF_8) + "&" + takes + PUNISHES
                + (punishes == null ? "some" : punishes ? NetSettings.ON : NetSettings.OFF);
    }

    @Override
    protected String claimQuery() {
        return "?" + takes;
    }

    @Override
    protected @Nullable Flag parse(JsonObject job) {
        return flag(job);
    }

    @Override
    protected String id(Flag flag) {
        return flag.id();
    }

    /**
     * The flags whose player is online here, and the bans of those who left, at most {@link #MAX_PER_PLAYER_HOUR} per
     * player an hour; a ban also waits for a console that takes its command.
     */
    @Override
    protected Function<Flag, Runnable> due(JsonObject pending) {
        return flag -> (host.online(flag.player()) || isAway(flag))
                        && (!flag.banned() || command == null || bans.reaches(command, flag.player()))
                ? pace.take(flag.player())
                : null;
    }

    private boolean isAway(Flag flag) {
        return flag.away() && command != null && PunishmentManager.runsAway(command) && host.left(flag.player());
    }

    @Override
    protected boolean answers(Flag answered, Flag pending) {
        return answered.id().equals(pending.id()) && answered.player().equals(pending.player());
    }

    @Override
    protected CompletableFuture<Void> run(Flag flag) {
        Class<? extends CloudFlagCheck> type = CloudFlagCheck.of(flag.flag());
        if (type == null) {
            problem(
                    "unknown " + flag.flag(),
                    "Cloud flags: the cloud service sent a flag this version does not know: "
                            + LogThrottle.oneLine(flag.flag(), MAX_NAME));
            return report(flag, false, UNKNOWN);
        }
        if (flag.banned() && flag.ban() == null) return report(flag, false, UNREADABLE);
        if (flag.banned() && !host.online(flag.player()) && isAway(flag)) {
            Away away = latest() ? host.away(flag, type) : null;
            if (away != null) return ban(flag, away);
        }
        AtomicReference<Subject> banned = new AtomicReference<>();
        AtomicReference<String> withheld = new AtomicReference<>();
        AtomicReference<String> filled = new AtomicReference<>();
        CompletableFuture<CloudFlagCheck> raised = new CompletableFuture<>();
        AtomicBoolean started = new AtomicBoolean();
        AtomicBoolean refused = new AtomicBoolean();
        after(RAISE_TIMEOUT.toSeconds()).execute(() -> {
            if (started.compareAndSet(false, true)) raised.complete(null);
        });
        boolean queued;
        try {
            queued = latest()
                    && host.schedule(flag.player(), type, check -> {
                        if (!whileLatest(() -> started.compareAndSet(false, true))) {
                            raised.complete(null);
                            return;
                        }
                        if (!host.current(flag.player(), check)) {
                            raised.complete(null);
                            return;
                        }
                        try {
                            if (flag.banned()) {
                                Subject subject = host.subject(flag, type);
                                banned.set(subject);
                                if (subject != null) withheld.set(withheld(check, flag, subject));
                                if (subject != null && command != null && withheld.get() == null)
                                    filled.set(subject.fill(command));
                                raised.complete(subject == null ? null : check);
                                return;
                            }
                            CloudCause cause = flag.cause();
                            List<String> suspected = flag.categories();
                            refused.set(!(cause == null ? check.raise(suspected) : check.raise(cause, suspected)));
                            raised.complete(check);
                        } catch (RuntimeException | Error failure) {
                            raised.completeExceptionally(failure);
                            throw failure;
                        }
                    });
        } catch (RejectedExecutionException closed) {
            queued = false;
        } catch (RuntimeException | LinkageError failure) {
            queued = true;
            raised.completeExceptionally(failure);
        }
        if (!queued && started.compareAndSet(false, true)) raised.complete(null);
        return raised.handle((check, error) -> {
                    if (error != null) {
                        problem("raise", "Cloud flags: raising a flag failed: " + error);
                        return report(flag, false, FAILED);
                    }
                    if (check == null) {
                        release(flag);
                        LogUtil.info("Cloud flag " + flag.id() + " was not raised: the player left, or CultAC stopped"
                                + " or reloaded; it can be claimed again once its lease runs out");
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    if (refused.get()) return report(flag, false, REFUSED);
                    if (!flag.banned()) return report(flag, true, RAISED);
                    if (withheld.get() != null) return report(flag, true, withheld.get());
                    return ban(
                            flag,
                            banned.get(),
                            filled.get(),
                            () -> host.current(flag.player(), check)
                                    ? check.withheld() == null
                                    : !host.online(flag.player()) && bansAway(flag, type));
                })
                .thenCompose(Function.identity());
    }

    /** What the service is told when this server bans the player for nothing now; null when it does ban them. */
    private static @Nullable String withheld(CloudFlagCheck check, Flag flag, Subject subject) {
        if (!check.applies(flag.cause())) return EXEMPT;
        String why = check.withheld();
        if (why == null) return null;
        tell(subject, () -> subject.withheld(why));
        return WITHHELD + why;
    }

    /** Runs {@code message}, whose failure changes nothing about the ban or what the service is told of it. */
    private static void tell(Subject subject, Runnable message) {
        try {
            message.run();
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.error("Could not tell staff of the cloud ban of " + subject.name(), failure);
        }
    }

    /** Whether this server still bans the player, who is gone, by what they were when they left. */
    private boolean bansAway(Flag flag, Class<? extends CloudFlagCheck> type) {
        Away away = host.away(flag, type);
        return away != null
                && away.applies()
                && away.withheld() == null
                && away.current().getAsBoolean();
    }

    private CompletableFuture<Void> ban(Flag flag, Away away) {
        if (!away.applies()) return report(flag, true, EXEMPT);
        if (away.withheld() != null) {
            tell(away.subject(), () -> away.subject().withheld(away.withheld()));
            return report(flag, true, WITHHELD + away.withheld());
        }
        return ban(
                flag,
                away.subject(),
                away.subject().fill(command),
                () -> !host.online(flag.player()) && away.current().getAsBoolean());
    }

    private CompletableFuture<Void> ban(
            Flag flag, Subject subject, @Nullable String filled, BooleanSupplier eligible) {
        return (filled == null
                        ? CompletableFuture.completedFuture(BanRunner.Ran.not(NO_COMMAND))
                        : bans.run(
                                filled,
                                flag.player(),
                                BAN_TIMEOUT,
                                action -> eligible.getAsBoolean() && whileLatest(action)))
                .thenCompose(ran -> {
                    if (ran == null) {
                        release(flag);
                        LogUtil.info(
                                "The cloud ban of " + subject.name() + " was not run: no server can take its command"
                                        + " now, the player or the punishments changed, or CultAC stopped or reloaded; it can be"
                                        + " claimed again once its lease runs out");
                        return CompletableFuture.completedFuture(null);
                    }
                    String message = LogThrottle.oneLine(
                            ran.command() == null ? "not run: " + ran.message() : ran.message(), MAX_MESSAGE);
                    if (ran.again()) {
                        LogUtil.warn(
                                "The cloud ban of " + subject.name() + " did not run and is tried again: " + message);
                        CompletableFuture<Void> reported = bans.waits(ran.command(), flag.player())
                                ? CompletableFuture.completedFuture(null)
                                : reportUnrun(flag, message);
                        release(flag);
                        return reported;
                    }
                    tell(subject, () -> {
                        if (ran.ok()) subject.banned(ran.command());
                        else subject.failed(message);
                    });
                    return report(flag, ran.ok(), message);
                });
    }

    /** A pending flag; null when its id, player or flag is not usable. */
    static @Nullable Flag flag(JsonObject flag) {
        String id = text(flag, "id");
        String player = text(flag, "player");
        String name = text(flag, "flag");
        if (id == null
                || !ID.matcher(id).matches()
                || player == null
                || !ID.matcher(player).matches()
                || name == null) return null;
        UUID whom = UUID.fromString(player);
        JsonElement sent = flag.get("ban");
        boolean banned = sent != null && !sent.isJsonNull() || yes(flag, "bans");
        StaffBans.Ban ban = sent instanceof JsonObject told ? StaffBans.ban(told) : null;
        if (ban != null && !ban.player().equals(whom)) ban = null;
        CloudCause cause = cause(flag);
        List<String> categories = categories(flag);
        BanReason why = null;
        if (ban != null) {
            why = BanReason.read(sent.getAsJsonObject(), categories.isEmpty() ? name : categories.get(0));
        }
        return new Flag(id, whom, name, cause, categories, banned, ban, why, yes(flag, "away"));
    }

    private static boolean yes(JsonObject flag, String key) {
        return flag.get(key) instanceof JsonPrimitive said && said.isBoolean() && said.getAsBoolean();
    }

    private static List<String> categories(JsonObject flag) {
        if (!(flag.get("categories") instanceof JsonArray sent)) return List.of();
        Set<String> categories = new LinkedHashSet<>();
        for (JsonElement category : sent) {
            if (categories.size() == MAX_CATEGORIES) break;
            if (!(category instanceof JsonPrimitive name) || !name.isString()) continue;
            String line =
                    LogThrottle.oneLine(name.getAsString().replace("%", "").strip(), MAX_CATEGORY);
            if (!line.isEmpty()) categories.add(line);
        }
        return List.copyOf(categories);
    }

    /**
     * What a flag tells of the check behind it, {@code check} ({@code c:AimAssist1}), {@code name} ({@code AimAssist 1})
     * and {@code broad}; null when it tells neither the check nor whether its category may punish. One that tells the
     * check alone punishes only where that check is named.
     */
    private static @Nullable CloudCause cause(JsonObject flag) {
        String check = text(flag, "check");
        JsonElement broad = flag.get("broad");
        boolean told = broad instanceof JsonPrimitive value && value.isBoolean();
        if (check == null && !told) return null;
        boolean punishes = told && broad.getAsBoolean();
        if (check == null || !check.startsWith(ConfigKey.CLOUD)) return new CloudCause(null, punishes);
        String name = text(flag, "name");
        return new CloudCause(name != null ? name : check.substring(ConfigKey.CLOUD.length()), check, punishes);
    }

    /** The running platform: a player is online here while CultAC tracks them on a connection this instance holds. */
    static final class PlatformHost implements Host {
        @Override
        public @Nullable Boolean punishes() {
            return NetworkModule.punishes();
        }

        @Override
        public boolean online(UUID player) {
            CultPlayer cult = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player);
            return cult != null && !cult.user.getCultConnection().disconnected();
        }

        @Override
        public boolean current(UUID player, CloudFlagCheck check) {
            CultPlayer cult = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player);
            return cult != null && cult == check.getPlayer() && !cult.user.getCultConnection().disconnected();
        }

        @Override
        public boolean schedule(UUID player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
            CultPlayer cult = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player);
            return cult != null && !cult.user.getCultConnection().disconnected() && schedule(cult, type, flag);
        }

        @Override
        public @Nullable Subject subject(Flag flag, Class<? extends CloudFlagCheck> type) {
            CultPlayer cult = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(flag.player());
            CloudFlagCheck check = cult == null ? null : cult.checkManager.getCheck(type);
            if (check == null) return null;
            return new Told(
                    cult.getName(),
                    template ->
                            cult.punishmentManager.cloudBan(template, flag.why().group(), check),
                    CloudBanNotice.of(cult, flag.why()));
        }

        @Override
        public boolean left(UUID player) {
            LeftPlayers.Left left = LEFT.get(player);
            return left != null && bans(left);
        }

        /** Another instance may ban where this one does not, so a ban this one withholds is not claimed. */
        private static boolean bans(LeftPlayers.Left left) {
            NetSettings.Value punish =
                    NetworkModule.playerSetting(NetSettings.PUNISH, left.who().server());
            return punish != null && punish.on();
        }

        @Override
        public @Nullable Away away(Flag flag, Class<? extends CloudFlagCheck> type) {
            LeftPlayers.Left left = LEFT.get(flag.player());
            if (left == null || !bans(left)) return null;
            LeftPlayers.Described check = left.checks().get(type);
            AlertSubject who = left.who();
            Subject subject = new Told(
                    who.name(),
                    template -> PunishmentManager.cloudBan(
                            template,
                            flag.why().group(),
                            check.description(),
                            check.stableKey(),
                            who.name(),
                            flag.player()),
                    CloudBanNotice.left(who, flag.why()));
            boolean applies = check != null
                    && (flag.cause() == null
                            || !CloudFlagCheck.isOff(flag.cause(), PunishmentManager::isCloudCheckOffNow));
            return new Away(
                    subject,
                    applies,
                    CloudFlagCheck.withheld(false, left.immune()),
                    () -> LEFT.get(flag.player()) == left && bans(left));
        }

        /** A player whose staff lines {@code notice} has, and whose name and values {@code filled} puts into a command. */
        private record Told(String name, UnaryOperator<String> filled, CloudBanNotice notice) implements Subject {
            @Override
            public String fill(String template) {
                return filled.apply(template);
            }

            @Override
            public void withheld(String why) {
                notice.withheld(why);
            }

            @Override
            public void banned(String command) {
                notice.banned(command);
            }

            @Override
            public void failed(String why) {
                notice.failed(why);
            }
        }

        /** Runs {@code flag} with {@code player}'s check of {@code type} on the player's packet thread. */
        static boolean schedule(
                CultPlayer player, Class<? extends CloudFlagCheck> type, Consumer<CloudFlagCheck> flag) {
            CloudFlagCheck check = player.checkManager.getCheck(type);
            if (check == null) return false;
            Runnable task = () -> flag.accept(check);
            EventExecutor owner = player.user.getPacketExecutor();
            if (owner.inEventLoop()) {
                task.run();
            } else {
                owner.execute(task);
            }
            return true;
        }
    }
}
