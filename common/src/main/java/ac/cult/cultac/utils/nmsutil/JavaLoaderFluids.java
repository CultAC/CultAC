package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.CultPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * The fluid currents a mod loader's own Entity patches leave out, and the eye they start a swim on. The loader is the
 * one the client claims by its brand or its registered channels, and no packet it sends unasked tells its build. So a
 * claimed loader is simulated as one of two builds, the vanilla one and the one without the current, the way
 * {@link ac.cult.cultac.utils.math.TrigHandler} holds one of two trig tables: the build the player's last telling
 * movement followed runs first, and the other only when that one fails. A client runs one build for its whole session,
 * so the first accepted movement only one build explains ends the choice, as a build the client reported would.
 */
public final class JavaLoaderFluids {
    private final CultPlayer player;
    /** Whether the build being simulated is the claimed loader's without the current. */
    private boolean withoutCurrent;
    /** The build of the last accepted movement only one build explained: the player's, until one says otherwise. */
    private boolean preferredWithoutCurrent;
    /** Whether a current the two builds disagree on was computed since {@link #watch}. */
    private boolean decided;
    /** Whether the client's build is the one without the current; null while neither a report nor a move named it. */
    private Boolean known;
    /** Whether the second swim start rule the client may follow is the one being simulated. */
    private boolean otherSwimStart;
    /** Whether the client followed its second swim start rule when only one of the two explained its movement. */
    private boolean preferredOtherSwimStart;
    /** Whether the two rules started a different swim since {@link #selectSwimStart}. */
    private boolean swimStartOpen;

    public JavaLoaderFluids(CultPlayer player) {
        this.player = player;
    }

    /**
     * Whether LivingEntity#checkFallDamage's fluid refresh may have added no current. NeoForge 21.10.31 through
     * 21.11.x passes false to updateInWaterStateAndDoWaterCurrentPushing there, which still refreshes the water contact
     * (protocols 773 and 774; 26.1 calls vanilla's updateFluidInteraction again).
     */
    public boolean mayRefreshWithoutCurrent() {
        if (mayApplyNoCurrent()) return true;
        ClientVersion version = player.getClientVersion();
        return (version == ClientVersion.V_1_21_9 || version == ClientVersion.V_1_21_11)
                && !player.isBedrockMovement()
                && claims(ClientClassification.Type.NEOFORGE);
    }

    /**
     * Whether Entity#updateFluidInteraction may have added no current at all. Forge 26.3 before 66.0.5 replaces the
     * water and lava pushes with EntityFluidInteraction#applyCurrentTo(Entity), which reads accumulators kept per
     * FluidType that no vanilla fluid has; its trackers still record the contact.
     */
    public boolean mayApplyNoCurrent() {
        return player.getClientVersion() == ClientVersion.V_26_3
                && !player.isBedrockMovement()
                && claims(ClientClassification.Type.FORGE);
    }

    /**
     * Whether LivingEntity#checkFallDamage's water push may add lava's current too. Forge 1.21.11's
     * Entity#updateFluidHeightAndDoFluidPushing pushes by every fluid the entity touches, whichever tag it is asked for.
     */
    public boolean mayPushByLavaAfterMove() {
        return player.getClientVersion() == ClientVersion.V_1_21_11
                && !player.isBedrockMovement()
                && claims(ClientClassification.Type.FORGE);
    }

    /** What Entity#updateSwimming starts the swim of a sprinting player on. */
    private enum SwimStart {
        /** LocalPlayer#isUnderWater, the eye of the baseTick before, and water at Entity#blockPosition. */
        OLDER_EYE,
        /** That eye, or the one the same baseTick just sampled, and water at the feet. */
        EITHER_EYE,
        /** Either eye, without a test of the fluid at Entity#blockPosition. */
        EITHER_EYE_OVER_ANY_FEET,
        /** The newly sampled eye alone, and water at the feet. */
        SAMPLED_EYE;

        boolean starts(boolean olderEye, boolean sampledEye, boolean waterAtFeet) {
            return switch (this) {
                case OLDER_EYE -> olderEye && waterAtFeet;
                case EITHER_EYE -> (olderEye || sampledEye) && waterAtFeet;
                case EITHER_EYE_OVER_ANY_FEET -> olderEye || sampledEye;
                case SAMPLED_EYE -> sampledEye && waterAtFeet;
            };
        }
    }

    /**
     * The rule the client may start a swim by, or with {@code other} the second one it may, where what it reports
     * leaves its loader or its build open.
     */
    private SwimStart swimStart(boolean other) {
        ClientVersion version = player.getClientVersion();
        if (player.isBedrockMovement()
                || version.isOlderThan(ClientVersion.V_1_21)
                || version.isNewerThanOrEquals(ClientVersion.V_26_4)) return SwimStart.OLDER_EYE;
        ClientClassification.Type loader = brandLoader();
        if (loader == null) {
            loader = channelLoader();
            if (loader == null || !other) return SwimStart.OLDER_EYE;
        }
        if (loader == ClientClassification.Type.FORGE) return SwimStart.EITHER_EYE_OVER_ANY_FEET;
        // Two builds with different rules share protocol 773.
        return version.isOlderThan(ClientVersion.V_1_21_9) || version == ClientVersion.V_1_21_9 && !other
                ? SwimStart.EITHER_EYE
                : SwimStart.SAMPLED_EYE;
    }

    /**
     * Whether Entity#updateSwimming starts a swim through 26.3, by the simulated one of the rules the client may follow.
     * Mod loaders patch canStartSwimming into it, which reads the eye vanilla reads from 26.4.
     */
    public boolean startsSwim(boolean olderEye, boolean sampledEye, boolean waterAtFeet) {
        boolean starts = swimStart(otherSwimStart).starts(olderEye, sampledEye, waterAtFeet);
        swimStartOpen |= starts != swimStart(!otherSwimStart).starts(olderEye, sampledEye, waterAtFeet);
        return starts;
    }

    /** {@link #startsSwim} by any rule the client may follow. */
    public boolean mayStartSwim(boolean olderEye, boolean sampledEye, boolean waterAtFeet) {
        return swimStart(false).starts(olderEye, sampledEye, waterAtFeet)
                || swimStart(true).starts(olderEye, sampledEye, waterAtFeet);
    }

    /** {@link #startsSwim} by every rule the client may follow. */
    public boolean mustStartSwim(boolean olderEye, boolean sampledEye, boolean waterAtFeet) {
        return swimStart(false).starts(olderEye, sampledEye, waterAtFeet)
                && swimStart(true).starts(olderEye, sampledEye, waterAtFeet);
    }

    /** Whether the eye a baseTick just sampled may start the swim. */
    public boolean mayStartSwimOnSampledEye() {
        return mayStartSwim(false, true, true);
    }

    /**
     * Forge 26.1's EntityFluidInteraction#isInFluid tests all recorded fluid types, even at zero height.
     * 26.1.2 shares its protocol but requires a positive height. Either can carry a swim out of the water
     * until the first dry updateSwimming distinguishes their movement.
     */
    public boolean continuesDrySwim() {
        if (player.getClientVersion() != ClientVersion.V_26_1
                || !player.swimState.canContinueDry()
                || brandLoader() != ClientClassification.Type.FORGE) return false;
        swimStartOpen = true;
        return otherSwimStart;
    }

    /** Simulates the client's first swim start rule, or its second one with {@code other}. */
    public void selectSwimStart(boolean other) {
        otherSwimStart = other;
        swimStartOpen = false;
    }

    /** Whether the client's two rules started a different swim since {@link #selectSwimStart}. */
    public boolean swimStartOpen() {
        return swimStartOpen;
    }

    public boolean prefersOtherSwimStart() {
        return preferredOtherSwimStart;
    }

    /** Keeps the swim start rule an accepted movement followed. */
    public void preferSwimStart(boolean other) {
        preferredOtherSwimStart = other;
    }

    private boolean claims(ClientClassification.Type loader) {
        return brandLoader() == loader || channelLoader() == loader;
    }

    private ClientClassification.@Nullable Type channelLoader() {
        return loader(player.pluginChannelManager.getChannelType());
    }

    private ClientClassification.@Nullable Type brandLoader() {
        ClientBrand brand = player.checkManager.getCheck(ClientBrand.class);
        return brand != null && brand.isHasBrand() ? loader(brand.getBrandType()) : null;
    }

    private static ClientClassification.@Nullable Type loader(ClientClassification.Type type) {
        return type == ClientClassification.Type.FORGE || type == ClientClassification.Type.NEOFORGE ? type : null;
    }

    /** Whether the claimed loader may be either build: no version it reported names one. */
    public boolean buildsApart() {
        return known == null && mayRefreshWithoutCurrent();
    }

    /**
     * Takes {@code withoutCurrent} as the client's build for the rest of its session, or null to tell the builds apart
     * by movement again.
     */
    public void know(Boolean withoutCurrent) {
        known = withoutCurrent;
        if (withoutCurrent != null) this.withoutCurrent = preferredWithoutCurrent = withoutCurrent;
    }

    /** The client's build once known, else null. */
    public Boolean known() {
        return known;
    }

    /** Whether the simulated build leaves out a current Entity#updateFluidInteraction would add to any entity. */
    boolean omitsCurrent() {
        if (!mayApplyNoCurrent()) return false;
        decided = true;
        return withoutCurrent;
    }

    /** Whether the simulated build leaves out the current LivingEntity#checkFallDamage's refresh would add. */
    boolean omitsRefreshCurrent() {
        if (!mayRefreshWithoutCurrent()) return false;
        decided = true;
        return withoutCurrent;
    }

    /** Simulates the build {@code withoutCurrent} names until {@link #restore} gets the returned one back. */
    public boolean select(boolean withoutCurrent) {
        boolean previous = this.withoutCurrent;
        this.withoutCurrent = known != null ? known : withoutCurrent;
        return previous;
    }

    public void restore(boolean previous) {
        withoutCurrent = known != null ? known : previous;
    }

    public boolean simulatesWithoutCurrent() {
        return withoutCurrent;
    }

    public boolean prefersWithoutCurrent() {
        return known != null ? known : preferredWithoutCurrent;
    }

    /** Keeps the build an accepted movement followed; everything outside a prediction simulates it from here on. */
    public void prefer(boolean withoutCurrent) {
        preferredWithoutCurrent = withoutCurrent;
    }

    /** Starts watching for a current the two builds disagree on. */
    public void watch() {
        decided = false;
    }

    /** Whether the builds may have moved apart since {@link #watch}. */
    public boolean decided() {
        return decided;
    }
}
