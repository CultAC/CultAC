package ac.cult.cultac.checks;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.verdict.FlagArbiter;
import ac.cult.cultac.checks.verdict.FlagOutcome;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.event.events.FlagEvent;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.api.storage.verbose.VerboseRenderContext;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

// Class from https://github.com/Tecnio/AntiCheatBase/blob/master/src/main/java/me/tecnio/anticheat/check/Check.java
@Getter
public class Check extends CultProcessor implements AbstractCheck {
    private static final FlagEvent.Channel FLAG_CHANNEL =
            CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);

    public static final String SKIP_UNHELD_KEY = "skip-unheld-checks";

    /** Counts the changes of any check's {@link #runs()}, which a cache of the running checks compares. */
    private static final AtomicInteger RUNS_CHANGES = new AtomicInteger();

    // violations
    public double violations;
    private long lastViolationTime;
    private boolean lastFlagStoredBinaryVerbose;
    @Getter(AccessLevel.NONE)
    private @Nullable VerboseBuf verbose;

    // Touched only on the player's packet thread, and only while a FlagArbiter defers flags.
    @Getter(AccessLevel.NONE)
    private int deferredFlags;

    /** The violation level a check on trial gives the player's observer; {@link #violations} stays 0. */
    @Getter(AccessLevel.NONE)
    private double observedViolations;

    // check data
    @Getter(AccessLevel.NONE)
    private final @Nullable CheckNames names;

    @Getter(AccessLevel.NONE)
    private final @Nullable String declaredConfigName;

    // The check's name and the prefix of its config keys, as the name version of config.yml has them: reload sets
    // both, first from the constructor.
    private @Nullable String checkName;
    private @Nullable String configName;
    private final @Nullable String alternativeName;
    private final @NotNull String stableKey;
    private final boolean experimental;
    private final @NotNull String defaultDescription;
    private final double defaultDecay;
    private final double defaultSetbackVL;

    // configurable
    private @MonotonicNonNull String displayName;
    private @MonotonicNonNull String description;
    private double decay;
    private double setbackVL;

    private boolean isEnabled;

    @Getter(AccessLevel.NONE)
    private final boolean runsUnheld;

    /** {@link CloudVerboseOnly}: the check's flags reach the player's observer and nothing else. */
    private final boolean cloudVerboseOnly;

    @Getter(AccessLevel.NONE)
    private final boolean readsRide;

    @Getter(AccessLevel.NONE)
    private final @Nullable RunsInLobby runsInLobby;

    /** config.yml's {@value #SKIP_UNHELD_KEY}: a check no punishments.yml group holds stops running and recording. */
    @Getter(AccessLevel.NONE)
    private boolean skipUnheld;

    @Getter(AccessLevel.NONE)
    private boolean runs = true;

    @Getter(AccessLevel.NONE)
    private boolean feedsRunning;

    /** A network check switch holds this check off: no flags, setbacks or packet changes, whatever punishments.yml says. */
    @Setter
    private volatile boolean switchedOff;

    // permissions
    private boolean exemptPermission;
    private boolean noSetbackPermission;
    private boolean noModifyPacketPermission;

    public Check(final @NotNull CultPlayer player) {
        super(Objects.requireNonNull(player, "player"));

        final CheckData checkData = this.getClass().getAnnotation(CheckData.class);
        if (checkData != null) {
            this.names = CheckNames.forClass(this.getClass());
            this.declaredConfigName = checkData.configName();
            this.defaultDecay = checkData.decay();
            this.defaultSetbackVL = checkData.setback();
            this.alternativeName = checkData.alternativeName();
            this.experimental = checkData.experimental();
            this.defaultDescription = checkData.description();
            this.stableKey = checkData.stableKey();
        } else {
            this.defaultDescription = CheckData.DEFAULT_DESCRIPTION;
            this.defaultDecay = CheckData.DEFAULT_DECAY;
            this.defaultSetbackVL = CheckData.DEFAULT_SETBACK;
            this.stableKey = "";
            this.alternativeName = null;
            this.names = null;
            this.declaredConfigName = null;
            this.experimental = false;
        }
        this.runsUnheld = runsUnheld(names, getClass());
        this.cloudVerboseOnly = getClass().isAnnotationPresent(CloudVerboseOnly.class);
        this.readsRide = getClass().isAnnotationPresent(ReadsRide.class);
        this.runsInLobby = getClass().getAnnotation(RunsInLobby.class);

        reload();
    }

    /** Identity and defaults supplied at runtime instead of through {@link CheckData}. */
    public Check(final @NotNull CultPlayer player, final @NotNull CheckInfo checkInfo) {
        super(Objects.requireNonNull(player, "player"));
        Objects.requireNonNull(checkInfo, "checkInfo");

        this.names = checkInfo.getNames();
        this.declaredConfigName = checkInfo.getConfigName();
        this.defaultDecay = checkInfo.getDecay();
        this.defaultSetbackVL = checkInfo.getSetback();
        this.alternativeName = checkInfo.getAltName();
        this.experimental = checkInfo.isExperimental();
        this.defaultDescription = checkInfo.getDescription();
        this.stableKey = Objects.requireNonNull(checkInfo.getStableKey(), "checkInfo.stableKey");
        this.runsUnheld = runsUnheld(names, getClass());
        this.cloudVerboseOnly = getClass().isAnnotationPresent(CloudVerboseOnly.class);
        this.readsRide = getClass().isAnnotationPresent(ReadsRide.class);
        this.runsInLobby = getClass().getAnnotation(RunsInLobby.class);

        reload();
    }

    /** No group can hold a check without a name, and a check on trial runs whatever the groups hold. */
    private static boolean runsUnheld(@Nullable CheckNames names, Class<?> type) {
        return names == null
                || type.isAnnotationPresent(RunsUnheld.class)
                || type.isAnnotationPresent(CloudVerboseOnly.class);
    }

    /**
     * Whether the check's handlers run: {@value #SKIP_UNHELD_KEY} is off, a punishments.yml group holds it, other logic
     * depends on it running ({@link RunsUnheld}, or a check no group can hold), or it is on trial
     * ({@link CloudVerboseOnly}).
     */
    public final boolean runs() {
        return runs;
    }

    /** How many times any check's {@link #runs()} has changed; it changes only on a hold. */
    public static int runsChanges() {
        return RUNS_CHANGES.get();
    }

    /**
     * Holds or releases the check as a punishments.yml group does, {@value #SKIP_UNHELD_KEY} unchanged. While the key
     * is on the hold applies on the player's packet owner, where the check starts and stops.
     */
    @Override
    public void setEnabled(boolean held) {
        if (!skipUnheld) {
            isEnabled = held;
            return;
        }
        player.runSafely(() -> hold(held, skipUnheld));
    }

    /**
     * Applies punishments.yml's hold and {@value #SKIP_UNHELD_KEY} together, on the player's packet owner. A check that
     * stops running settles what it leaves pending ({@link #onStop}); one that runs again forgets what its handlers
     * kept ({@link #onResume}). Flags a check that runs unheld counted while no group held it do not carry over into a
     * hold.
     */
    public final void hold(boolean held, boolean skipUnheld) {
        hold(held, skipUnheld, feedsRunning);
    }

    /**
     * {@link #hold(boolean, boolean)}, where {@code feedsRunning} says whether a check this one {@link Feeds} runs; while
     * it does, this check runs too.
     */
    public final void hold(boolean held, boolean skipUnheld, boolean feedsRunning) {
        boolean recorded = records();
        this.isEnabled = held;
        this.skipUnheld = skipUnheld;
        this.feedsRunning = feedsRunning;
        boolean records = records();
        if (runsUnheld && records && !recorded) violations = 0;
        boolean running = records || runsUnheld || feedsRunning;
        if (running == runs) return;
        runs = running;
        RUNS_CHANGES.incrementAndGet();
        if (running) onResume();
        else onStop();
    }

    /** Called on the player's packet owner when the check stops running; it settles anything the check holds open. */
    protected void onStop() {}

    /**
     * Called on the player's packet owner when the check runs again: its handlers missed the packets in between, so
     * state they keep across packets starts over.
     */
    protected void onResume() {}

    /**
     * The player leaves a server whose companion turned CultAC's checks off. {@code modelStopped}: even the checks that
     * ran there missed packets. On the player's packet owner.
     */
    public final void serverLeft(boolean modelStopped) {
        if (runs && (modelStopped || runsInLobby == null)) onResume();
    }

    /** Whether punishments.yml lets the check record flags: a group holds it, or {@value #SKIP_UNHELD_KEY} is off. */
    private boolean records() {
        return isEnabled || !skipUnheld;
    }

    /** Whether the check runs whatever punishments.yml holds. */
    public final boolean runsUnheld() {
        return runsUnheld;
    }

    /**
     * Whether a punishments reload under the current {@value #SKIP_UNHELD_KEY} may stop the check. What a check holds
     * when the reload that turns the key on stops it reaches the server at the client's tick end.
     */
    protected final boolean mayStop() {
        return skipUnheld && !runsUnheld;
    }

    /** The prefix of a check's config keys: the declared config name, or the check name when it declares none. */
    public static @NotNull String configName(@NotNull String checkName, @Nullable String declared) {
        return declared == null || declared.equals("DEFAULT") ? checkName : declared;
    }

    /** The check's name as name version {@code version} has it, or null for a check without a name. */
    public @Nullable String nameIn(int version) {
        return names == null ? null : names.in(version);
    }

    /** The prefix of the check's config keys and its permission id as name version {@code version} has them. */
    public @Nullable String configNameIn(int version) {
        return names == null ? null : configName(names.in(version), declaredConfigName);
    }

    /** The check's name in the newest name version, whichever version this server's files are written in. */
    public @Nullable String getLatestName() {
        return names == null ? null : names.latest();
    }

    /** Whether this check may run for Bedrock-platform players. */
    public boolean isBedrockSupported() {
        return getClass().isAnnotationPresent(BedrockSupported.class);
    }

    /** Whether punishments.yml holds this check or it is on trial, and no network check switch holds it off. */
    public boolean isEnabled() {
        return (isEnabled || cloudVerboseOnly) && !switchedOff;
    }

    /**
     * Whether this check may cancel or rewrite the player's packets at all: false while a network switch holds it off,
     * the player is observed only or the check is on trial. {@link #shouldModifyPackets()} also asks punishments.yml
     * and the permissions.
     */
    public boolean mayModifyPackets() {
        return !cloudVerboseOnly && !switchedOff && !observes();
    }

    public boolean shouldModifyPackets() {
        return isEnabled()
                && !cloudVerboseOnly
                && !observes()
                && !player.isDisabled()
                && !player.noModifyPacketPermission
                && !noModifyPacketPermission
                && !exemptPermission
                && !rideUntracked();
    }

    /** Whether the server's companion turned CultAC's checks off for the player, and with them this one. */
    private boolean stoppedByServer() {
        return !runsWithChecksOff() && (player.inLobby() || player.serverChecksOff());
    }

    private boolean runsWithChecksOff() {
        return runsInLobby != null && !(runsInLobby.readsModel() && player.inLobby());
    }

    /** Whether the check leaves the player's packets alone: a {@link RunsInLobby} one acts where others observe. */
    private boolean observes() {
        return runsWithChecksOff() ? player.isSetToObserve() : player.isObserveOnly();
    }

    /** Whether the check reads the player's ride, which goes over a display nothing tracks: see {@link ReadsRide}. */
    private boolean rideUntracked() {
        return readsRide && player.compensatedEntities.displays.carrySelfUntracked();
    }

    /**
     * Implementations must only depend on immutable connection properties.
     */
    public boolean isApplicable() {
        return true;
    }

    public final void updatePermissions() {
        if (configName == null) return;
        final String id = permissionId(configName);
        exemptPermission = player.hasPermission("cult.exempt." + id);
        noSetbackPermission = player.hasPermission("cult.nosetback." + id);
        noModifyPacketPermission = player.hasPermission("cult.nomodifypacket." + id);
    }

    /** The lower-case check id in this check's permission nodes, whatever the default locale. */
    public static String permissionId(String configName) {
        return configName.toLowerCase(Locale.ROOT);
    }

    public final boolean flag() {
        return flag("");
    }

    /**
     * Flags as {@link #flag()} does. The punishment groups count the flag as one of the exact cloud check {@code cause}
     * names, and alerts and ban reports name that check.
     */
    protected final boolean flagFor(@NotNull CloudCause cause) {
        Supplier<String> empty = memoize(constant(""));
        return recordFlag(empty, empty, null, cause);
    }

    /**
     * Records a violation and alerts, unless the check is exempt or a FlagEvent handler cancels the flag.
     *
     * <p>When the player's {@link FlagArbiter} defers the flag, this returns true at once and the violation,
     * punishments, storage and alert apply only when the verdict commits it. Setbacks and anything else a caller does
     * on the return value act at once, counting the flag toward the setback VL; a cancelling verdict cannot undo them.
     */
    public boolean flag(String verbose) {
        return flag(constant(verbose));
    }

    /** Flags with verbose text that is rendered only if a flag consumer or alert reads it. */
    public boolean flag(@NotNull Supplier<String> verbose) {
        Supplier<String> alertText = memoize(Objects.requireNonNull(verbose, "verbose"));
        return recordFlag(alertText, alertText);
    }

    /**
     * Flags with {@code verbose} for flag consumers and the flag history, and {@code alertText} for alerts, verbose,
     * webhooks, proxy forwards and punishment commands. Each is rendered only if something reads it.
     */
    public boolean flag(@NotNull Supplier<String> verbose, @NotNull Supplier<String> alertText) {
        return recordFlag(
                memoize(Objects.requireNonNull(verbose, "verbose")),
                memoize(Objects.requireNonNull(alertText, "alertText")));
    }

    /** Flags as {@link #flag(Supplier, Supplier)} does and gives the player's observer {@code recorded} as the verbose. */
    public boolean flag(
            @NotNull Supplier<String> verbose,
            @NotNull Supplier<String> alertText,
            @NotNull Supplier<String> recorded) {
        return recordFlag(
                memoize(Objects.requireNonNull(verbose, "verbose")),
                memoize(Objects.requireNonNull(alertText, "alertText")),
                memoize(Objects.requireNonNull(recorded, "recorded")));
    }

    /**
     * Flags exactly as {@link #flag()} does for every flag consumer and alert, and gives the player's observer
     * {@code recorded} as the flag's verbose. Call it only when {@link #observerRecordsVerbose()} is true.
     */
    protected final boolean flagRecorded(@NotNull Supplier<String> recorded) {
        Supplier<String> empty = memoize(constant(""));
        return recordFlag(empty, empty, memoize(Objects.requireNonNull(recorded, "recorded")));
    }

    /** Whether the player's observer records a verbose of this check's flags that no other consumer reads. */
    protected final boolean observerRecordsVerbose() {
        PlayerObserver observer = player.observer;
        return observer != null && observer.recordsVerbose(this);
    }

    public final boolean flag(@NotNull Verbose.Writer verbose) {
        BinaryVerbose binary = lazyVerbose(verbose);
        return recordFlag(binary, binary.rendered(), null);
    }

    public final boolean flag(@NotNull Verbose.Writer verbose, @NotNull Supplier<String> alertText) {
        BinaryVerbose binary = lazyVerbose(verbose);
        return recordFlag(binary, alertText, null);
    }

    /** Flags as {@link #flag(Verbose.Writer)} does and gives the player's observer {@code recorded}. */
    protected final boolean flagRecording(@NotNull Verbose.Writer verbose, @NotNull Supplier<String> recorded) {
        BinaryVerbose binary = lazyVerbose(verbose);
        return recordFlag(binary, binary.rendered(), memoize(recorded));
    }

    /** Flags as {@link #flag(Verbose.Writer, Supplier)} does and gives the player's observer {@code recorded}. */
    public final boolean flag(
            @NotNull Verbose.Writer verbose, @NotNull Supplier<String> alertText, @NotNull Supplier<String> recorded) {
        BinaryVerbose binary = lazyVerbose(verbose);
        return recordFlag(binary, alertText, memoize(Objects.requireNonNull(recorded, "recorded")));
    }

    /**
     * Whether a flag of this check reaches its consumers: false while {@value #SKIP_UNHELD_KEY} is on and no
     * punishments.yml group holds it, the player is disabled or exempt from it, the check is switched off or stopped by
     * the player's server, or it is on trial.
     */
    public final boolean canRecordFlags() {
        return !cloudVerboseOnly && records() && flagsApply();
    }

    protected final boolean flagsApply() {
        return !switchedOff
                && !stoppedByServer()
                && !player.isDisabled()
                && (!experimental || player.isExperimentalChecks())
                && !exemptPermission
                && !rideUntracked();
    }

    /**
     * A flag of a check on trial: the player's observer takes it with its verbose, unless the check is switched off or
     * the player is disabled or exempt from it. False as for a flag that does not apply, so nothing a caller does on a
     * flag follows.
     */
    private boolean observeFlag(@NotNull Supplier<String> verbose) {
        PlayerObserver observer = player.observer;
        if (observer == null || switchedOff || player.isDisabled() || exemptPermission || rideUntracked()) return false;
        if (stoppedByServer()) return false;
        observer.flagged(this, ++observedViolations, verbose);
        return false;
    }

    /** A flag of an unheld check that runs counts toward the check's own setbacks and reaches no consumer. */
    private boolean countUnheldFlag() {
        if (records() || !runsUnheld || !flagsApply()) return false;
        violations++;
        return true;
    }

    private boolean recordFlag(@NotNull Supplier<String> verbose, @NotNull Supplier<String> alertText) {
        return recordFlag(verbose, alertText, null);
    }

    private boolean recordFlag(
            @NotNull Supplier<String> verbose,
            @NotNull Supplier<String> alertText,
            @Nullable Supplier<String> recorded) {
        return recordFlag(verbose, alertText, recorded, null);
    }

    /** {@code recorded} is the verbose only the player's observer reads; null gives it {@code verbose}. */
    private boolean recordFlag(
            @NotNull Supplier<String> verbose,
            @NotNull Supplier<String> alertText,
            @Nullable Supplier<String> recorded,
            @Nullable CloudCause cloud) {
        if (cloudVerboseOnly) return observeFlag(recorded != null ? recorded : verbose);
        if (!canRecordFlags()) return countUnheldFlag(); // Avoid calling event if disabled

        if (FLAG_CHANNEL.fire(RuntimeEnvironment.outwardUser(player), RuntimeEnvironment.outwardCheck(this), verbose))
            return false;

        FlagArbiter arbiter = player.getFlagArbiter();
        if (arbiter == null || !defer(arbiter, verbose, null, alertText, recorded, cloud)) {
            commitFlag(null, verbose, alertText, recorded, cloud);
        }
        return true;
    }

    private boolean recordFlag(
            @NotNull BinaryVerbose verbose, @NotNull Supplier<String> alertText, @Nullable Supplier<String> recorded) {
        Supplier<String> rendered = verbose.rendered();
        byte[] verboseData = verbose.data();

        if (cloudVerboseOnly) return observeFlag(recorded != null ? recorded : rendered);
        if (!canRecordFlags()) return countUnheldFlag(); // Avoid calling event if disabled

        if (FLAG_CHANNEL.fire(
                RuntimeEnvironment.outwardUser(player),
                RuntimeEnvironment.outwardCheck(this),
                RuntimeEnvironment.outwardVerbose(rendered))) return false;

        FlagArbiter arbiter = player.getFlagArbiter();
        if (arbiter == null || !defer(arbiter, rendered, verboseData, alertText, recorded, null)) {
            commitFlag(verboseData, rendered, alertText, recorded, null);
        }
        return true;
    }

    /**
     * {@code verboseData} is null for a text verbose, which stores no binary flag row; {@code recorded} is null unless
     * the observer reads a verbose of its own, and {@code cloud} unless {@link #flagFor} raised it.
     */
    private void commitFlag(
            byte @Nullable [] verboseData,
            @NotNull Supplier<String> verbose,
            @NotNull Supplier<String> alertText,
            @Nullable Supplier<String> recorded,
            @Nullable CloudCause cloud) {
        lastFlagStoredBinaryVerbose = verboseData != null;
        player.punishmentManager.handleViolation(this, cloud);
        lastViolationTime = System.currentTimeMillis();
        violations++;
        PlayerObserver observer = player.observer;
        if (observer != null) observer.flagged(this, violations, recorded != null ? recorded : verbose);
        if (verboseData != null && player.punishmentManager.savesFlags(this)) {
            CultAPI.INSTANCE
                    .getDataStoreLifecycle()
                    .liveWriteHooks()
                    .recordFlagDataFromCheck(player, this, violations, verboseData);
        }
        player.punishmentManager.handleAlert(player, memoize(alertText), memoize(verbose), this, cloud);
    }

    private boolean defer(
            @NotNull FlagArbiter arbiter,
            @NotNull Supplier<String> verbose,
            byte @Nullable [] verboseData,
            @NotNull Supplier<String> alertText,
            @Nullable Supplier<String> recorded,
            @Nullable CloudCause cloud) {
        double prospective = violations + deferredFlags + 1;
        Supplier<String> alert = memoize(alertText);
        DeferredFlag deferred = new DeferredFlag(verboseData, verbose, alert, recorded, cloud);
        if (!arbiter.defer(this, verbose, prospective, deferred)) return false;
        deferredFlags++;
        // The verdict commits after this prediction's listeners, too late for a Cult Log identifier the alert shows to
        // build its log. Render the alert now if committing could render it.
        if (player.punishmentManager.mayRenderVerbose(this, cloud, deferredFlags)) alert.get();
        return true;
    }

    private @NotNull BinaryVerbose lazyVerbose(@NotNull Verbose.Writer writer) {
        Objects.requireNonNull(writer, "writer");
        byte[] verboseData = writer.end().toByteArray();
        Verbose template = writer.verbose();
        Supplier<String> rendered = memoize(() -> template.render(
                verboseData,
                new VerboseRenderContext(
                        player.getClientVersion().getProtocolVersion(),
                        CultAPI.INSTANCE.getPlatformServer().getPlatformImplementationString())));
        return new BinaryVerbose(verboseData, rendered);
    }

    protected final @NotNull VerboseBuf verbose() {
        VerboseBuf buffer = verbose;
        if (buffer == null) {
            buffer = new VerboseBuf();
            verbose = buffer;
        }
        return buffer;
    }

    public final boolean flagWithSetback() {
        return flagWithSetback("");
    }

    public final boolean flagWithSetback(String verbose) {
        if (flag(verbose)) {
            setbackIfAboveSetbackVL();
            return true;
        }
        return false;
    }

    public final boolean flagWithSetback(@NotNull Verbose.Writer verbose) {
        if (flag(verbose)) {
            setbackIfAboveSetbackVL();
            return true;
        }
        return false;
    }

    public final boolean flagWithSetback(@NotNull Verbose.Writer verbose, @NotNull Supplier<String> alertText) {
        if (flag(verbose, alertText)) {
            setbackIfAboveSetbackVL();
            return true;
        }
        return false;
    }

    public final void reward() {
        violations = Math.max(0, violations - decay);
        observedViolations = Math.max(0, observedViolations - decay);
    }

    @Override
    public final void reload(@NotNull ConfigManager configuration) {
        if (names != null) {
            String previous = configName;
            int nameVersion = CheckNames.version(configuration, CheckNames.CONFIG_KEY);
            checkName = names.in(nameVersion);
            configName = configName(checkName, declaredConfigName);
            // The permission nodes carry the config name.
            if (previous != null && !previous.equals(configName)) updatePermissions();
            decay = configuration.getDoubleElse(configName + ".decay", defaultDecay);
            setbackVL = configuration.getDoubleElse(configName + ".setbackvl", defaultSetbackVL);
            displayName = configuration.getStringElse(configName + ".displayname", checkName);
            description = configuration.getStringElse(configName + ".description", defaultDescription);

            if (setbackVL == -1) setbackVL = Double.MAX_VALUE;
        }
        onReload(configuration);
    }

    @Override
    public void onReload(@NotNull ConfigManager config) {}

    public boolean alert(@NotNull Supplier<String> verbose) {
        if (switchedOff || cloudVerboseOnly || stoppedByServer()) return false;
        return player.punishmentManager.handleAlert(player, memoize(Objects.requireNonNull(verbose, "verbose")), this);
    }

    public boolean setbackIfAboveSetbackVL() {
        if (shouldSetback()) {
            return player.getSetbackTeleportUtil().executeViolationSetback(this);
        }
        return false;
    }

    public boolean setbackIfAboveSetbackVLNonSimulating() {
        if (shouldSetback()) {
            player.getSetbackTeleportUtil().executeNonSimulatingSetback();
            return true;
        }
        return false;
    }

    public boolean shouldSetback() {
        return !cloudVerboseOnly
                && !switchedOff
                && !noSetbackPermission
                && !player.isObserveOnly()
                && !rideUntracked()
                && violations + deferredFlags > setbackVL;
    }

    public boolean executeViolationSetback() {
        return !cloudVerboseOnly
                && !switchedOff
                && !noSetbackPermission
                && !rideUntracked()
                && player.getSetbackTeleportUtil().executeViolationSetback(this);
    }

    public String formatOffset(double offset) {
        return offset > 0.001 ? String.format("%.5f", offset) : String.format("%.2E", offset);
    }

    private static @NotNull Supplier<String> constant(String verbose) {
        String value = verbose == null ? "" : verbose;
        return () -> value;
    }

    private static @NotNull Supplier<String> memoize(@NotNull Supplier<String> supplier) {
        return new Supplier<>() {
            private String value;
            private boolean computed;

            @Override
            public synchronized String get() {
                if (!computed) {
                    try {
                        value = supplier.get();
                        if (value == null) value = "";
                    } catch (RuntimeException ignored) {
                        value = "";
                    }
                    computed = true;
                }
                return value;
            }
        };
    }

    private final class DeferredFlag implements FlagOutcome {
        private final byte @Nullable [] verboseData;
        private final @NotNull Supplier<String> verbose;
        private final @NotNull Supplier<String> alertText;
        private final @Nullable Supplier<String> recorded;
        private final @Nullable CloudCause cloud;

        private DeferredFlag(
                byte @Nullable [] verboseData,
                @NotNull Supplier<String> verbose,
                @NotNull Supplier<String> alertText,
                @Nullable Supplier<String> recorded,
                @Nullable CloudCause cloud) {
            this.verboseData = verboseData;
            this.verbose = verbose;
            this.alertText = alertText;
            this.recorded = recorded;
            this.cloud = cloud;
        }

        @Override
        public void commit() {
            deferredFlags--;
            if (!switchedOff && records()) commitFlag(verboseData, verbose, alertText, recorded, cloud);
        }

        @Override
        public void discard() {
            deferredFlags--;
        }
    }

    private record BinaryVerbose(
            byte @NotNull [] data, @NotNull Supplier<String> rendered) {}
}
