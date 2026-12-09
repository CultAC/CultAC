package ac.cult.cultac.checks.impl.prediction;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.checks.HorizontalAnalyzer;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UncertaintyHelper;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.IntSupplier;
import lombok.*;

@Data
@RequiredArgsConstructor
public class PredictionResult {
    private static final MathContext THREE_DIGITS = new MathContext(3);

    final CultPlayer player;
    final PredVector initialStartingVel;
    final SimulationContext simulationContext;
    final Vec3 target;
    final TeleportData setBackData;
    final List<PredictionResult> realities;
    final List<PredictionResult> anyReality;
    SimpleCollisionBox realitiesExtent = null;

    // Computed upon compute()
    CollideAxisData collideAxisData;
    ValidMovements validMovements;

    /** The move whose exact-effects inside-block pass built the committed Java carry; null before that commit. */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    JavaFallDistance.Moved javaCommittedMove;

    /**
     * AbstractBoat#lastYd as the travel's block pass left it for a 26.4 client's boat, set by the Java commit; null
     * where that pass wrote none.
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    Double javaBoatLastYd;

    /** Whether the committed next-tick velocities are the deltaMovement a sneaking edge's back-off left. */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    boolean sneakEdgeCarried;

    /** Whether the committed next-tick velocities hide nothing a sneaking edge's back-off kept in deltaMovement. */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    boolean sneakEdgeExact;

    /**
     * When the committed next-tick velocities may hide a sneaking edge's back-off, a bound on the horizontal length of
     * the client's deltaMovement at the next tick's start; infinite when unknown.
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    double sneakEdgeSpeedBound = Double.POSITIVE_INFINITY;

    /**
     * The Entity#isInWater whose travel friction applies to the sneaking edge's carries when they reproduce the move in
     * one water state only; null otherwise.
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    DesyncStatus sneakEdgeInWater;

    List<Flag> flags = List.of();
    double flagSeverity = 0; // Cache for performance and to allow exempting

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private double selectionOffset = Double.NaN;
    // The last legacy-like vector and the closest, target and radius bits it was built from.
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private Vec3 legacyLikeVector, legacyLikeClosest, legacyLikeTarget;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private long legacyLikeRadius;

    private Boolean cachedAnyRealityControlsVerticalMovement;
    private Boolean cachedAnyRealityDidTickSkipGravity;

    /** VanillaStepProof's source-proven step for this result; one handleResult pass reads it from two checks. */
    @EqualsAndHashCode.Exclude
    Boolean sourceProvenStep;

    @Getter
    @Setter
    boolean isExempt = false;

    @Setter
    boolean isTeleport = false;

    @Getter
    @Setter
    ItemUseTickResult itemUseResult;

    ItemUseBurstResult itemUseBurstResult;

    // Filled by the existing horizontal input classifier, without another collision query.
    float sneakingInputMultiplier = 1F;

    @Getter
    @Setter
    boolean profileVerboseLog = false;

    @Getter
    @Setter
    int identifier;

    /** Whether showing this result's identifier builds its Cult Log: a check that shows it flagged the result. */
    @Getter
    @Setter
    @EqualsAndHashCode.Exclude
    boolean logOffered;

    /**
     * Builds the Cult Log and returns its identifier, or 0 off the thread that predicted this result. Set only while the
     * prediction's listeners run and nothing has shown the identifier yet.
     */
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private IntSupplier logWhenShown;

    @Getter
    @Setter
    Boolean desiredOnGround = null;

    /** Whether the position the client sent rises though the accepted move does not. */
    @Getter
    @Setter
    boolean unmovedRise;

    /** Whether the tick is a zero move holding the ground the client stood on at a teleport's destination. */
    @Getter
    @Setter
    boolean groundHeld;

    /** Whether the tick was predicted with the columns the server sent whose proofs are in flight. */
    @Getter
    @Setter
    boolean inFlightWorld;

    /** Whether the tick was predicted with the block states only the client holds, which the server does not have. */
    @Getter
    @Setter
    boolean clientOnlyWorld;

    /** Whether the tick was predicted with the one block only the client holds that it rests on. */
    @Getter
    @Setter
    boolean clientRestWorld;

    /** Whether the tick was predicted with the server's states at the positions of the predictions it has not ended. */
    @Getter
    @Setter
    boolean serverStateWorld;

    @Setter
    Object profileResult;

    @Setter
    Vec3 profilePredictionVector;

    /** Lets the first text that shows the identifier, until {@link #closeLog}, build the Cult Log with {@code log}. */
    public void buildLogWhenShown(IntSupplier log) {
        logWhenShown = log;
    }

    /** The prediction's listeners are done: text rendered from now on shows 0 unless a log was built. */
    public void closeLog() {
        logWhenShown = null;
    }

    /**
     * The Cult Log identifier, for text that shows it to someone. Text rendered while the prediction's listeners run
     * builds the log here, so a log exists only for an identifier that something showed; otherwise 0.
     */
    public int shownIdentifier() {
        IntSupplier log = logWhenShown;
        if (identifier == 0 && log != null) {
            int built = log.getAsInt();
            if (built != 0) {
                identifier = built;
                logWhenShown = null;
            }
        }
        return identifier;
    }

    /**
     * A compact verbose of this result for the player's observer: the offset, the per-axis difference (predicted minus
     * reported), the reality among several, and the Cult Log identifier once one exists. Never builds a log.
     */
    public String recordedVerbose() {
        Vec3 predicted = getLegacyLikePredictionVector();
        Vec3 diff = predicted.subtract(getTarget());
        StringBuilder text = new StringBuilder(64)
                .append(compact(predicted.distanceTo(getTarget())))
                .append(' ')
                .append(compact(diff.x))
                .append(',')
                .append(compact(diff.y))
                .append(',')
                .append(compact(diff.z));
        int reality = realities == null ? -1 : realities.indexOf(this);
        if (reality >= 0 && realities.size() > 1)
            text.append(" r").append(reality).append('/').append(realities.size());
        if (identifier != 0) text.append(" #").append(identifier);
        return text.toString();
    }

    /** {@code value} to three significant digits, in plain notation unless it is tiny. */
    static String compact(double value) {
        if (!Double.isFinite(value)) return Double.toString(value);
        if (value == 0) return "0";
        BigDecimal rounded = new BigDecimal(value).round(THREE_DIGITS).stripTrailingZeros();
        return Math.abs(value) >= 1.0E-3 ? rounded.toPlainString() : rounded.toString();
    }

    public <T> T getProfileResult(Class<T> type) {
        return type.isInstance(profileResult) ? type.cast(profileResult) : null;
    }

    public void exempt() {
        isExempt = true;
        flagSeverity = 0;
    }

    public void addFlag(Check check, StringReturner message, double flagSeverity) {
        if (!MovementProfiles.forPlayer(player).shouldRunPseudoCheck(check.getClass())) {
            return;
        }
        this.flagSeverity += flagSeverity;
        if (flags.isEmpty()) flags = new ArrayList<>(2);
        flags.add(new Flag(check, message, flagSeverity));
    }

    /** Drops the flags of {@code check} and their severity, leaving every other flag on this result. */
    public void removeFlags(Class<? extends Check> check) {
        if (getFlag(check) == null) {
            return;
        }
        List<Flag> kept = new ArrayList<>(flags.size());
        double severity = 0.0D;
        for (Flag flag : flags) {
            if (flag.getCheck().getClass() != check) {
                kept.add(flag);
                severity += flag.getSeverity();
            }
        }
        flags = kept;
        if (!isExempt) {
            flagSeverity = severity;
        }
    }

    public boolean hasFlag(Class<? extends Check> check) {
        return getFlag(check) != null;
    }

    public Flag getFlag(Class<? extends Check> check) {
        for (Flag flag : flags) {
            if (flag.getCheck().getClass() == check) {
                return flag;
            }
        }
        return null;
    }

    public double getOffset() {
        Vec3 predicted = getLegacyLikePredictionVector();
        return predicted.distanceTo(getTarget());
    }

    /** {@link #getOffset()} read once during candidate selection, after the candidate's movement is final. */
    public double selectionOffset() {
        if (Double.isNaN(selectionOffset)) selectionOffset = getOffset();
        return selectionOffset;
    }

    public Vec3 getAcceptedClosestToTarget() {
        if (profilePredictionVector != null) {
            return profilePredictionVector;
        }
        return validMovements == null ? Vec3.ZERO : validMovements.getClosestToTarget();
    }

    public Vec3 getPositionOnlyDelta() {
        return validMovements == null ? Vec3.ZERO : validMovements.getPositionOnlyDelta();
    }

    public boolean hasEffectiveFlags() {
        return !isExempt && flagSeverity > 0.0D;
    }

    public boolean anyRealityControlsVerticalMovement() {
        if (cachedAnyRealityControlsVerticalMovement != null) {
            return cachedAnyRealityControlsVerticalMovement;
        }

        boolean result = false;
        for (int i = 0, size = realities.size(); i < size; i++) {
            if (realities.get(i).getValidMovements().isControlsVerticalMovement()) {
                result = true;
                break;
            }
        }
        cachedAnyRealityControlsVerticalMovement = result;
        return result;
    }

    public boolean anyRealityDidTickSkipGravity() {
        if (cachedAnyRealityDidTickSkipGravity != null) {
            return cachedAnyRealityDidTickSkipGravity;
        }

        boolean result = false;
        for (int i = 0, size = realities.size(); i < size; i++) {
            if (realities.get(i).getValidMovements().isDidTickSkipGravity()) {
                result = true;
                break;
            }
        }
        cachedAnyRealityDidTickSkipGravity = result;
        return result;
    }

    public int getEffectiveFlagCount() {
        return hasEffectiveFlags() ? flags.size() : 0;
    }

    public Vec3 getLegacyLikePredictionVector() {
        if (profilePredictionVector != null) {
            return profilePredictionVector;
        }
        Vec3 closest = getAcceptedClosestToTarget();
        if (closest == null) {
            return UncertaintyHelper.handleCircularInput(
                    new PredVector(closest), getTarget(), getHorizontalInputRadius());
        }
        Vec3 target = getTarget();
        double radius = getHorizontalInputRadius();
        long radiusBits = Double.doubleToRawLongBits(radius);
        if (legacyLikeVector != null
                && closest == legacyLikeClosest
                && target == legacyLikeTarget
                && radiusBits == legacyLikeRadius) return legacyLikeVector;
        Vec3 vector = UncertaintyHelper.handleCircularInput(new PredVector(closest), target, radius);
        legacyLikeClosest = closest;
        legacyLikeTarget = target;
        legacyLikeRadius = radiusBits;
        legacyLikeVector = vector;
        return vector;
    }

    /** Radius of the circular horizontal input allowance around the closest movement. */
    public double getHorizontalInputRadius() {
        return getSimulationContext().getHorizontalInputRadius(player, initialStartingVel);
    }

    public Vec3 getInputVectorAndVerticals() {
        Vec3 closest = getAcceptedClosestToTarget();
        Vec3 diff = getTarget().subtract(closest);
        Vec3 minimumInputRequired = HorizontalAnalyzer.getBestTheoreticalPlayerInput(
                diff, getSimulationContext().getXRot(), getSimulationContext().getVersion());
        return new Vec3(minimumInputRequired.x, closest.y, minimumInputRequired.z);
    }

    public boolean isBetterThan(PredictionResult other) {
        if (other == null) return true; // by default, we are better than nothing
        // Count flag severity
        return flagSeverity < other.flagSeverity;
    }

    @AllArgsConstructor
    @Getter
    public static class Flag {
        Check check;
        StringReturner verbose;
        double severity;

        @Override
        public String toString() {
            return "Flag{" + "check=" + check + ", verbose=" + verbose.getString() + ", severity=" + severity + '}';
        }
    }

    public DesyncStatus getIsFalling() {
        if (initialStartingVel.isTickSkip() || validMovements.getCollisionIgnoredMaxStartingVelExtents() == null)
            return DesyncStatus.UNKNOWN;
        DesyncStatus falling =
                DesyncStatus.fromBoolean(validMovements.getCollisionIgnoredMaxStartingVelExtents().minY <= 0);
        if (falling.determineOptimistically() && validMovements.getCollisionIgnoredMaxStartingVelExtents().maxY > 0) {
            falling = DesyncStatus.UNKNOWN;
        }
        return falling;
    }

    /** LivingEntity#getEffectiveGravity for every stored deltaMovement with a y in this range. */
    public List<Double> getPossibleGravity(double minVelocityY, double maxVelocityY) {
        if (!getSimulationContext().getEntities().getEntityInControl().hasGravity) {
            return Collections.singletonList(0.0);
        }

        boolean hasSlowFalling = getSimulationContext().getEntities().getSlowFallingAmplifier() != null;

        double gravity = getSimulationContext().getEntities().getEntityInControl().gravity;
        if (!hasSlowFalling) {
            return Collections.singletonList(gravity);
        } else if (initialStartingVel.isTickSkip() || (minVelocityY <= 0.0D && maxVelocityY > 0.0D)) {
            return Arrays.asList(Math.min(gravity, 0.01D), gravity);
        } else {
            return Collections.singletonList(maxVelocityY <= 0.0D ? Math.min(gravity, 0.01D) : gravity);
        }
    }

    @Override
    public String toString() {
        return "PredictionResult{" + "player=" + player.getName() + ", initialStartingVel="
                + initialStartingVel + ", simulationContext="
                + simulationContext + ", target="
                + target + ", setBackData="
                + setBackData + ", collideAxisData="
                + collideAxisData + ", validMovements="
                + validMovements + ", flags="
                + flags + ", flagSeverity="
                + flagSeverity + ", isExempt="
                + isExempt + ", isTeleport="
                + isTeleport + '}';
    }
}
