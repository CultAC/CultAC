package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Ladder;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.SwimSpaceShift;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Entity#deltaMovement across a sneaking edge. Entity#move moves by the delta Player#maybeBackOffFromEdge shortens,
 * while deltaMovement keeps the delta LivingEntity#travel built, so the next tick starts from velocity the position
 * never showed. On a shortened axis that delta holds the water current Entity#baseTick added and the input of the keys
 * in the client's latest PLAYER_INPUT, which LocalPlayer#sendChanges sends before the tick's position.
 */
public final class SneakEdgeBackoff {
    /** The 0.05 by which Player#maybeBackOffFromEdge shortens a move at a time. */
    public static final double STEP = 0.05D;

    private SneakEdgeBackoff() {}

    /** What a tick's sneaking edge left in Entity#deltaMovement across the realities that carry it. */
    enum Carry {
        /** Every reality reproduces the move only with a delta the edge left whole: deltaMovement is the move's. */
        NOTHING_HIDDEN,
        /** No carry, and at least one reality's back-off is unknown. */
        UNKNOWN,
        /** Carries, but not one for every reality, or not the only delta that reproduces some reality's move. */
        PARTIAL,
        /** One carry for every reality, and the early slowed one the result may have. */
        EVERY;

        boolean found() {
            return this == PARTIAL || this == EVERY;
        }

        /** Whether the carries are the client's deltaMovement, given whether the tick's start was. */
        boolean carriesExactly(boolean exactStart) {
            return exactStart && this == EVERY;
        }

        /** Whether the next-tick velocities hide nothing a sneaking edge's back-off kept in deltaMovement. */
        boolean leavesExact(boolean exactStart, boolean onEdge) {
            if (found()) return carriesExactly(exactStart);
            return !onEdge || exactStart && this == NOTHING_HIDDEN;
        }
    }

    // Compared by identity: a delta Player#maybeBackOffFromEdge left whole that reproduces the move, and a delta whose
    // back-off and collision land elsewhere.
    private static final Vec3 NOT_SHORTENED = new Vec3(0.0D, 0.0D, 0.0D);
    private static final Vec3 ELSEWHERE = new Vec3(0.0D, 0.0D, 0.0D);
    // How one reality reproduces the move: by one carry alone, by a carry or another delta, by a whole delta, with no
    // speed and multiplier the client allows, or unknown.
    private static final int CARRIED = 0;
    private static final int CARRIED_OR_WHOLE = 1;
    private static final int WHOLE = 2;
    private static final int NOT_REPRODUCED = 3;
    private static final int UNKNOWN = 4;
    private static final Vec3 NO_STUCK_SPEED = new Vec3(1.0D, 1.0D, 1.0D);
    private static final int OUTCOME_MASK = 7;
    // The water states in which a reality reproduces the move, above an outcome.
    private static final int STATE_SHIFT = 3;
    private static final int IN_WATER = 1;
    private static final int OUT_OF_WATER = 2;
    private static final boolean[] IN_WATER_ONLY = {true};
    private static final boolean[] DRY_ONLY = {false};
    private static final int MAX_OPEN_WATER_CARRIES = 4;
    private static final boolean[] EITHER_WATER = {true, false};

    /**
     * What Player#maybeBackOffFromEdge takes off this tick's delta on x and z, and the input speed of the candidate it
     * backs off, {@code {x, z, speed, distance}}, for a tick whose {@code start} is the client's deltaMovement:
     * Entity#move moves {@code start} plus that candidate's input plus the shift. A candidate is one speed the client's
     * sprint state allows and one multiplier its item use allows; its input speed is the speed times the multiplier.
     * The candidate is the one whose move, Entity#collide of its backed-off delta, lies nearest {@code end}, and of
     * those equally near, the one with the longest input; {@code distance} is what separates the two. The speed is NaN
     * where the delta moves whole for every candidate. {@code initial} is the tick's starting velocity before collision
     * and step, the delta's y Player#maybeBackOffFromEdge reads. Null when the back-off is outside this model.
     */
    public static double[] backOffShift(
            CultPlayer player,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector initial,
            PredVector start,
            Vec3 end) {
        if (!appliesTo(player)) {
            boolean released = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_6)
                    && !player.isBedrockMovement()
                    && player.packetStateData.clientMovementInputKnown
                    && !player.packetStateData.knownInput.shift();
            // Player#isStayingOnGroundSurface is false without shift: the delta moves whole.
            return released ? whole() : null;
        }
        if (risesWhole(initial, context) || fallsWhole(player, initial, context)) return whole();
        if (!appliesTo(player, start, context)
                || !NO_STUCK_SPEED.equals(context.getLastStuckSpeed())
                // Entity#move applies the multiplier the previous tick's Entity#checkInsideBlocks set.
                || VelocityCandidates.hasUnknownStuckSpeed(lastResult)) {
            return null;
        }
        boolean[] states = waterStates(context);
        double[] shift = backOffShift(player, context, start, end, states[0]);
        // Every water state's travel runs from the one start the shift moves, so the states must share it.
        for (int i = 1; i < states.length && shift != null; i++) {
            double[] other = backOffShift(player, context, start, end, states[i]);
            if (other == null || other[0] != shift[0] || other[1] != shift[1]) return null;
            shift[2] = Math.max(shift[2], other[2]);
            shift[3] = Math.max(shift[3], other[3]);
        }
        return shift;
    }

    private static double[] whole() {
        return new double[] {0.0D, 0.0D, Double.NaN, Double.NaN};
    }

    /** A carried start moved by one candidate's back-off, whose input is the one the tick's move adds to it. */
    public static final class Shifted extends PredVector {
        private final double inputSpeed;

        Shifted(PredVector start, double[] shift) {
            super(new Vec3(start.x + shift[0], start.y, start.z + shift[1]), start, "Sneaking back-off");
            this.inputSpeed = shift[2];
        }

        /** The candidate's speed times its item-use multiplier. */
        public double inputSpeed() {
            return inputSpeed;
        }
    }

    /** {@code start} moved by a {@link #backOffShift} shift. */
    public static PredVector shifted(PredVector start, double[] shift) {
        if (Double.isNaN(shift[2])) {
            return start.withXYZOrSelf(start.x + shift[0], start.y, start.z + shift[1], "Sneaking back-off");
        }
        return new Shifted(start, shift);
    }

    private static double[] backOffShift(
            CultPlayer player, SimulationContext context, PredVector start, Vec3 end, boolean water) {
        ClientItemUseState.Snapshot use = context.getItemUse();
        SimpleCollisionBox box = context.getFromActualPose();
        boolean onGround = context.getWorldData().getLastOnGround() == DesyncStatus.TRUE;
        double[] shift = null;
        double nearest = Double.POSITIVE_INFINITY;
        double longestInput = Double.NEGATIVE_INFINITY;
        float[] speeds = speeds(player, start, context, water);
        float movingSlowlyFactor = movingSlowlyFactor(player, context, water);
        boolean climbs = climbs(context);
        PredVector unclamped = climbs ? beforeClimbClamp(player, context, start) : start;
        for (int u = 0; u < 3; u++) {
            float itemUse = itemUseMultiplier(use, u);
            for (float speed : speeds) {
                Vec3 travelled = delta(player, context, unclamped, water, itemUse, movingSlowlyFactor, speed);
                if (travelled == null) return null;
                Vec3 delta = climbs ? Ladder.handleOnClimbable(player, context, travelled) : travelled;
                // A rising delta moves whole and lifts the client; a move that does not rise keeps the back-off.
                boolean rising = end.y > 0.0D && risingDeltaY(delta, start) > 0.0D;
                Vec3 backedOff = rising ? delta : backOff(player, box, delta, player.getMaxUpStep());
                Vec3 collided = Collisions.collide(player, box, backedOff.x, backedOff.y, backedOff.z, onGround);
                Vec3 moved = positionChange(backedOff, collided);
                double distance = Math.hypot(end.x - moved.x, end.z - moved.z);
                double input = Math.hypot(travelled.x - unclamped.x, travelled.z - unclamped.z);
                if (distance > nearest || distance == nearest && input <= longestInput) continue;
                nearest = distance;
                longestInput = input;
                // Entity#move can record a horizontal collision without calling setPos. For that stationary
                // target the position shift removes the whole attempted move, including the gap to the wall.
                boolean stationaryContact = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                        && end.lengthSqr() == 0.0D
                        && moved.lengthSqr() == 0.0D
                        && (collided.x != 0.0D && !CultMath.equal(backedOff.x, collided.x)
                                || collided.z != 0.0D && !CultMath.equal(backedOff.z, collided.z));
                Vec3 displacement = stationaryContact ? moved : backedOff;
                shift = new double[] {
                    displacement.x - travelled.x + (unclamped.x - start.x),
                    displacement.z - travelled.z + (unclamped.z - start.z),
                    (double) speed * itemUse,
                    distance
                };
            }
        }
        return shift;
    }

    /**
     * Whether {@code start} moved by {@code shift} plus one candidate's input ends at the tick's move, so the client's
     * keys alone reproduce it.
     */
    public static boolean reproducesMove(double[] shift) {
        return !Double.isNaN(shift[2]) && shift[3] <= 1.0E-7D;
    }

    /**
     * Adds to {@code out} the deltaMovement Entity#move leaves after an edge shortened the accepted move, one per
     * reality whose starting velocity reproduces that move with the client's keys: the result itself and every
     * zero-flag reality. Returns whether every one of them, some or none did. A zero-flag reality that no speed and
     * multiplier the client allows moves to the accepted position is not a state the client can be in, so it counts
     * for neither. From an {@code exactStart}, neither does a zero-flag reality that starts from a tick skip: the
     * client's CLIENT_TICK_END proves LocalPlayer#tick ran every tick, so its start is the committed deltaMovement.
     * Nor does one that starts with fewer of Player#causeExtraKnockback's dampings than the tick's proven hits, which
     * each damp deltaMovement before LivingEntity#travel. Each other carried start keeps its best carry by candidate
     * order. The result's own start keeps the result's carry, or, when the result carries nothing or no other start
     * carries, its best other carry. Each start keeps at most one carry, and two when only the result's own start
     * carries. The tick that first reports the shift key adds one more to the result's own start, so the carried
     * states outnumber the larger of two and this tick's starts by at most that one.
     */
    static Carry addDeltaMovements(
            PredictionResult result,
            PredictionResult lastPrediction,
            Vec3 accepted,
            Set<Vec3> out,
            boolean exactStart,
            boolean dryCurrent) {
        // Every reality of a result belongs to the result's player.
        CultPlayer player = result.getPlayer();
        result.setSneakEdgeInWater(null);
        result.setSneakEdgeOpenWater(null);
        if (player == null || !appliesTo(player)) return Carry.UNKNOWN;
        int[] counts = new int[5];
        int own = addDeltaMovement(result, accepted, out, dryCurrent);
        int water = own >>> STATE_SHIFT;
        own &= OUTCOME_MASK;
        if (own == CARRIED) addEarlySlowedDelta(result, accepted, out, dryCurrent, water);
        counts[own == NOT_REPRODUCED ? UNKNOWN : own]++;
        PredVector initial = result.getInitialStartingVel();
        Vec3 start = initial == null ? null : initial.carriedStart();
        Set<Vec3> carry = new HashSet<>(2);
        PredictionResult ownStart = null;
        Vec3 ownStartCarry = null;
        List<Vec3> otherStarts = null;
        List<PredictionResult> otherBest = null;
        List<Vec3> otherCarries = null;
        List<PredictionResult> realities = result.getRealities();
        int minAttackSlows = result.getSimulationContext().getMinAttackSlow();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality == result || reality.getFlagSeverity() != 0.0) continue;
            if (exactStart && reality.getInitialStartingVel().isTickSkip()) continue;
            if (reality.getInitialStartingVel().getAttackSlows() < minAttackSlows) continue;
            carry.clear();
            int outcome = addDeltaMovement(reality, accepted, carry, dryCurrent);
            water |= outcome >>> STATE_SHIFT;
            counts[outcome & OUTCOME_MASK]++;
            if (carry.isEmpty() || out.containsAll(carry)) continue;
            Vec3 realityStart = reality.getInitialStartingVel().carriedStart();
            if (start != null && start.equals(realityStart)) {
                if (JavaMovementEngine.INSTANCE.isBetterCandidate(reality, ownStart)) {
                    ownStart = reality;
                    ownStartCarry = carry.iterator().next();
                }
                continue;
            }
            if (otherStarts == null) {
                otherStarts = new ArrayList<>(4);
                otherBest = new ArrayList<>(4);
                otherCarries = new ArrayList<>(4);
            }
            int index = otherStarts.indexOf(realityStart);
            if (index < 0) {
                otherStarts.add(realityStart);
                otherBest.add(reality);
                otherCarries.add(carry.iterator().next());
            } else if (JavaMovementEngine.INSTANCE.isBetterCandidate(reality, otherBest.get(index))) {
                otherBest.set(index, reality);
                otherCarries.set(index, carry.iterator().next());
            }
        }
        if (otherCarries != null) out.addAll(otherCarries);
        if (ownStartCarry != null && (otherCarries == null || (own != CARRIED && own != CARRIED_OR_WHOLE))) {
            out.add(ownStartCarry);
        }
        // Each carry turns into a next-tick velocity by its own water state's travel friction alone.
        if (water == (IN_WATER | OUT_OF_WATER)) {
            out.clear();
            addOpenWaterCarries(result, lastPrediction, accepted, out, exactStart, dryCurrent);
            return Carry.UNKNOWN;
        }
        boolean others = counts[WHOLE] > 0 || counts[UNKNOWN] > 0;
        if (counts[CARRIED] > 0 || counts[CARRIED_OR_WHOLE] > 0) {
            if (result.getSimulationContext().getWorldData().getInWater() == DesyncStatus.UNKNOWN) {
                result.setSneakEdgeInWater(water == IN_WATER ? DesyncStatus.TRUE : DesyncStatus.FALSE);
            }
            return others || counts[CARRIED_OR_WHOLE] > 0 ? Carry.PARTIAL : Carry.EVERY;
        }
        if (counts[UNKNOWN] == 0) return Carry.NOTHING_HIDDEN;
        addOpenWaterCarries(result, lastPrediction, accepted, out, exactStart, dryCurrent);
        return Carry.UNKNOWN;
    }

    /**
     * The carries of a client that may be in water or out of it, each with the travel friction of its own state, and
     * the next tick's starting velocities they become.
     */
    public record OpenWaterCarries(Set<Vec3> wet, Set<Vec3> dry, Set<Vec3> wetStarts, Set<Vec3> dryStarts) {
        Set<Vec3> nextStarts(boolean inWater) {
            return inWater ? wetStarts : dryStarts;
        }

        public boolean starts(Vec3 velocity) {
            return wetStarts.contains(velocity) || dryStarts.contains(velocity);
        }
    }

    /**
     * Adds the carry in water and the carry out of it beside the candidates a hidden carry leaves open. A start that
     * the last tick carried in one of the two states stays in it.
     */
    private static void addOpenWaterCarries(
            PredictionResult result,
            PredictionResult lastPrediction,
            Vec3 accepted,
            Set<Vec3> out,
            boolean exactStart,
            boolean dryCurrent) {
        SimulationContext context = result.getSimulationContext();
        if (dryCurrent || context == null || context.getWorldData().getInWater() != DesyncStatus.UNKNOWN) return;
        OpenWaterCarries last = lastPrediction == null ? null : lastPrediction.getSneakEdgeOpenWater();
        Set<Vec3> wet = openWaterCarries(IN_WATER_ONLY, result, last, accepted, exactStart);
        Set<Vec3> dry = openWaterCarries(DRY_ONLY, result, last, accepted, exactStart);
        if (wet.isEmpty() && dry.isEmpty()) return;
        result.setSneakEdgeOpenWater(new OpenWaterCarries(wet, dry, new HashSet<>(2), new HashSet<>(2)));
        out.addAll(wet);
        out.addAll(dry);
    }

    private static Set<Vec3> openWaterCarries(
            boolean[] water, PredictionResult result, OpenWaterCarries last, Vec3 accepted, boolean exactStart) {
        Set<Vec3> lastStarts = last == null ? null : last.nextStarts(water[0]);
        Set<Vec3> carries = new HashSet<>(4);
        addOpenWaterCarry(water, result, lastStarts, accepted, carries);
        List<PredictionResult> realities = result.getRealities();
        int minAttackSlows = result.getSimulationContext().getMinAttackSlow();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            if (carries.size() >= MAX_OPEN_WATER_CARRIES) break;
            PredictionResult reality = realities.get(i);
            if (reality == result || reality.getFlagSeverity() != 0.0) continue;
            if (exactStart && reality.getInitialStartingVel().isTickSkip()) continue;
            if (reality.getInitialStartingVel().getAttackSlows() < minAttackSlows) continue;
            addOpenWaterCarry(water, reality, lastStarts, accepted, carries);
        }
        return carries;
    }

    private static void addOpenWaterCarry(
            boolean[] water, PredictionResult result, Set<Vec3> lastStarts, Vec3 accepted, Set<Vec3> carries) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        if (context.usesFallFlyingMovement()
                || !appliesTo(player, result, context)
                || lastStarts != null
                        && !lastStarts.contains(result.getInitialStartingVel().carriedStart())) return;
        addDeltaMovement(player, result, context, accepted, false, false, water, carries);
    }

    private static int addDeltaMovement(PredictionResult result, Vec3 accepted, Set<Vec3> out, boolean dryCurrent) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        if (player == null || context == null) return UNKNOWN;
        if (context.usesFallFlyingMovement()) {
            return dryCurrent ? UNKNOWN : glideCarry(player, result, context, accepted, out);
        }
        if (!appliesTo(player, result, context)) return UNKNOWN;

        return addDeltaMovement(player, result, context, accepted, dryCurrent, false, waterStates(context), out);
    }

    /**
     * Some clients slow by the shift key on the tick that first reports it. An edge that holds that tick's move hides
     * which of the two inputs deltaMovement keeps.
     */
    private static void addEarlySlowedDelta(
            PredictionResult result, Vec3 accepted, Set<Vec3> out, boolean dryCurrent, int water) {
        SimulationContext context = result.getSimulationContext();
        if (context.usesFallFlyingMovement() || context.isLastSneaking() || !context.isSneaking()) return;
        Set<Vec3> early = new HashSet<>(2);
        int outcome = addDeltaMovement(result.getPlayer(), result, context, accepted, dryCurrent, true, waterStates(context), early);
        // Each carry turns into a next-tick velocity by its own water state's travel friction alone.
        if (outcome >>> STATE_SHIFT == water) out.addAll(early);
    }

    // LivingEntity#travelFallFlying stores the glide before Entity#move backs it off. There is
    // no moveRelative input or walking friction. Only keep a glide reproducing the actual move.
    private static int glideCarry(
            CultPlayer player, PredictionResult result, SimulationContext context, Vec3 accepted, Set<Vec3> out) {
        WorldData world = context.getWorldData();
        PredVector start = result.getInitialStartingVel();
        if (start == null || start.isTickSkip() || !context.isSneaking() || player.isFlying
                || context.getVehicle() != null || world.getLastOnGround() != DesyncStatus.TRUE
                || world.maybeInLiquid() || world.getClimbingAtStart() != DesyncStatus.FALSE
                || world.isMightBeInBlock() || !NO_STUCK_SPEED.equals(context.getLastStuckSpeed())
                || result.getValidMovements() == null
                || result.getValidMovements().getPositionOnlyDelta().lengthSqr() > 1.0E-14) return UNKNOWN;
        Vec3 delta = ElytraTransform.getElytraMovement(
                player, start, ReachUtils.getLook(player, context.getXRot(), context.getYRot()),
                context.getYRot(), result.getPossibleGravity(start.y, start.y).get(0));
        if (delta.y > 0.0D) return UNKNOWN;
        Vec3 carry = afterBackOff(player, context, accepted, delta, backOff(
                player, context.getFromActualPose(), delta, player.getMaxUpStep()), false);
        if (carry == ELSEWHERE) return NOT_REPRODUCED;
        if (carry == NOT_SHORTENED) return WHOLE | (OUT_OF_WATER << STATE_SHIFT);
        out.add(carry);
        return CARRIED | (OUT_OF_WATER << STATE_SHIFT);
    }

    /** Entity#isInWater for each state the client may hold this tick: both while the world model allows either. */
    private static boolean[] waterStates(SimulationContext context) {
        DesyncStatus inWater = context.getWorldData().getInWater();
        return inWater == DesyncStatus.UNKNOWN ? EITHER_WATER : inWater == DesyncStatus.TRUE ? IN_WATER_ONLY : DRY_ONLY;
    }

    private static float movingSlowlyFactor(CultPlayer player, SimulationContext context, boolean water) {
        float sneakingSpeed =
                (float) player.compensatedEntities.getSelf().sneakingSpeed.value();
        if (!water) {
            return context.isLastSneaking() ? sneakingSpeed : 1.0F;
        }
        // LocalPlayer#aiStep crouches a shift-holding player unless Entity#updateSwimming, earlier in this tick's
        // baseTick, left the player swimming.
        boolean crouching = context.isLastSneaking() && !context.getWorldData().isSwimming();
        return crouching ? sneakingSpeed : 1.0F;
    }

    /**
     * A bound on the horizontal length of the deltaMovement this tick leaves for the next, from {@code startBound}, one
     * on this tick's start: LivingEntity#travel adds the input of the keys, Player#maybeBackOffFromEdge, collisions and
     * the block speed factor only shorten the delta, and travel's friction scales it. Infinite where anything else may
     * add to it (a water current, an entity push, a velocity packet) or the input is unknown.
     */
    static double nextSpeedBound(PredictionResult result, double startBound) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        if (!(startBound < Double.POSITIVE_INFINITY)
                || player == null
                || context == null
                || !appliesTo(player, result, context)) {
            return Double.POSITIVE_INFINITY;
        }
        WorldData world = context.getWorldData();
        if (world.getInWater() != DesyncStatus.FALSE
                || world.getInLava() != DesyncStatus.FALSE
                || world.getNumPushing() != 0
                || world.getLoadingLevelPushes() != null) {
            return Double.POSITIVE_INFINITY;
        }
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredVector start = realities.get(i).getInitialStartingVel();
            if (start.packetModifiersLength() != 0 || start.isEntityMotion()) return Double.POSITIVE_INFINITY;
        }
        double input = 0.0D;
        if (player.packetStateData.knownInput.strafeImpulse() != 0.0F
                || player.packetStateData.knownInput.forwardImpulse() != 0.0F) {
            float[] speeds = speeds(player, result.getInitialStartingVel(), context, false);
            float movingSlowlyFactor = movingSlowlyFactor(player, context, false);
            ClientItemUseState.Snapshot use = context.getItemUse();
            for (int u = 0; u < 3; u++) {
                for (float speed : speeds) {
                    Vec3 travel = ClientKeyInput.onFootTravelInput(
                            player,
                            context,
                            player.packetStateData.knownInput,
                            itemUseMultiplier(use, u),
                            movingSlowlyFactor,
                            speed);
                    if (travel == null) return Double.POSITIVE_INFINITY;
                    input = Math.max(input, Math.sqrt(travel.x * travel.x + travel.z * travel.z));
                }
            }
        }
        // LivingEntity#travel's friction: the supporting block's on the ground, 0.91 in the air.
        float friction = world.getLastOnGround() == DesyncStatus.TRUE
                ? BlockProperties.getFriction(
                                player, context.getLastTickMainSupportingBlockData(), result.getInitialStartingVel())
                        * 0.91F
                : 0.91F;
        return (startBound + input) * friction;
    }

    /**
     * The horizontal input the reported keys give a player out of water that travels from {@code start}, one per speed
     * and item-use multiplier the client may hold; none when a pose the context does not determine could slow it.
     */
    public static Set<Vec3> travelInputs(CultPlayer player, SimulationContext context, PredVector start) {
        Set<Vec3> inputs = new LinkedHashSet<>();
        float movingSlowlyFactor = movingSlowlyFactor(player, context, false);
        for (float speed : speeds(player, start, context, false)) {
            for (int u = 0; u < 3; u++) {
                Vec3 input = ClientKeyInput.onFootTravelInput(
                        player,
                        context,
                        player.packetStateData.knownInput,
                        itemUseMultiplier(context.getItemUse(), u),
                        movingSlowlyFactor,
                        speed);
                if (input != null) inputs.add(input);
            }
        }
        return inputs;
    }

    /**
     * What the travel of a player without a reported jump adds to x and z of the deltaMovement {@code start} before
     * Player#maybeBackOffFromEdge: the keys' input and the current, one per water state, speed and item-use multiplier
     * the client may hold; none where the tick's state leaves them undecided.
     */
    public static Set<Vec3> travelAdditions(CultPlayer player, SimulationContext context, PredVector start) {
        Set<Vec3> additions = new LinkedHashSet<>();
        for (boolean water : waterStates(context)) {
            float movingSlowlyFactor = movingSlowlyFactor(player, context, water);
            for (float speed : speeds(player, start, context, water)) {
                for (int u = 0; u < 3; u++) {
                    Vec3 delta = delta(
                            player,
                            context,
                            start,
                            water,
                            itemUseMultiplier(context.getItemUse(), u),
                            movingSlowlyFactor,
                            speed);
                    if (delta != null) additions.add(new Vec3(delta.x - start.x, 0.0D, delta.z - start.z));
                }
            }
        }
        return additions;
    }

    /** Whether Player#maybeBackOffFromEdge shortens {@code move} while the reported keys hold shift. */
    public static boolean backsOff(CultPlayer player, SimulationContext context, Vec3 move) {
        if (!appliesTo(player) || !context.isSneaking() || context.getVehicle() != null || player.isFlying) return false;
        Vec3 backedOff = backOff(player, context.getFromActualPose(), move, player.getMaxUpStep());
        return backedOff.x != move.x || backedOff.z != move.z;
    }

    /** The speeds in water, in lava, on the ground or in the air the client's sprint state allows. */
    private static float[] speeds(CultPlayer player, PredVector start, SimulationContext context, boolean water) {
        ClientSprintState.Outcome outcome = context.getSprintOutcome(player, start);
        if (water) return context.getWaterMoveRelativeSpeeds(player, outcome);
        if (context.getWorldData().getInLava() == DesyncStatus.TRUE) {
            return new float[] {context.getMoveRelativeSpeed(player, false, false, true)};
        }
        return context.getWorldData().getLastOnGround() == DesyncStatus.TRUE
                ? context.getGroundMoveRelativeSpeeds(player, outcome)
                : flyingSpeeds(context);
    }

    /**
     * Adds the carry for {@code movingSlowlyFactor} at the speed LivingEntity#getFrictionInfluencedSpeed gives in water,
     * on the ground or in the air, and at LocalPlayer#modifyInput's item-use multiplier, when one speed the client's
     * sprint state allows and one multiplier its item use allows alone reproduce the move with a shortened delta.
     * Where the move fits both the slowed and the unslowed input of a use the client owes, which BrushItem#onUseTick may
     * end unseen, the carry is the slowed one's: an edge that holds the whole move leaves nothing else to tell them
     * apart.
     * Where the client may or may not be in water, only one of the two may reproduce the move. Returns how the client's
     * speeds and multipliers reproduce the move, with the water state that does above {@code STATE_SHIFT}.
     */
    private static int addDeltaMovement(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            Vec3 accepted,
            boolean dryCurrent,
            boolean slowsAtPress,
            boolean[] waterStates,
            Set<Vec3> out) {
        ClientItemUseState.Snapshot use = context.getItemUse();
        Vec3 found = null;
        boolean owedFound = false;
        boolean whole = false;
        boolean tried = false;
        boolean elsewhere = true;
        int reproduced = 0;
        for (boolean inWater : waterStates) {
            float[] speeds = speeds(player, result.getInitialStartingVel(), context, inWater);
            float movingSlowlyFactor = slowsAtPress
                    ? (float) player.compensatedEntities.getSelf().sneakingSpeed.value()
                    : movingSlowlyFactor(player, context, inWater);
            for (int u = 0; u < 3; u++) {
                float itemUse = itemUseMultiplier(use, u);
                if (u > 0 && itemUse == itemUseMultiplier(use, 0) || u > 1 && itemUse == itemUseMultiplier(use, 1)) {
                    continue;
                }
                boolean owed = use.required() && itemUse == use.requiredMultiplier();
                for (float speed : speeds) {
                    Vec3 carry = deltaMovementFrom(
                            player, result, context, accepted, inWater, itemUse, movingSlowlyFactor, speed, dryCurrent);
                    tried = true;
                    if (carry == ELSEWHERE) continue;
                    // After a recent water change the post-move current may belong to the wet world alone.
                    if (!inWater && dryCurrent && context.getWorldData().getInWater() == DesyncStatus.UNKNOWN) {
                        return UNKNOWN;
                    }
                    reproduced |= inWater ? IN_WATER : OUT_OF_WATER;
                    if (reproduced == (IN_WATER | OUT_OF_WATER)) return UNKNOWN;
                    elsewhere = false;
                    if (carry == NOT_SHORTENED) {
                        whole = true;
                        continue;
                    }
                    if (carry == null) continue;
                    if (found != null && !found.equals(carry)) {
                        if (owed == owedFound) return UNKNOWN;
                        // The unslowed input of a use the client owes fits the move too.
                        whole = true;
                        if (owedFound) continue;
                    }
                    found = carry;
                    owedFound = owed;
                }
            }
        }
        int state = reproduced << STATE_SHIFT;
        if (found == null) return (whole ? WHOLE : tried && elsewhere ? NOT_REPRODUCED : UNKNOWN) | state;
        out.add(found);
        return (whole ? CARRIED_OR_WHOLE : CARRIED) | state;
    }

    /**
     * LocalPlayer#modifyInput's item multiplier: the legal one, the required one of a use the client owes, or that of a
     * use it may have started.
     */
    private static float itemUseMultiplier(ClientItemUseState.Snapshot use, int index) {
        return index == 0 ? use.legalMultiplier() : index == 1 ? use.requiredMultiplier() : use.slowestMultiplier();
    }

    /** Player#getFlyingSpeed off the ground for each sprint flag the client may have held during travel. */
    private static float[] flyingSpeeds(SimulationContext context) {
        List<Boolean> sprinting = context.getIsSprinting().getStates();
        float[] speeds = new float[sprinting.size()];
        for (int i = 0; i < speeds.length; i++) speeds[i] = sprinting.get(i) ? 0.025999999F : 0.02F;
        return speeds;
    }

    private static Vec3 deltaMovementFrom(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            Vec3 accepted,
            boolean water,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed,
            boolean dryCurrent) {
        Vec3 delta = delta(
                player, context, result.getInitialStartingVel(), water, itemUseMultiplier, movingSlowlyFactor, speed);
        if (delta == null) return null;
        if (climbs(context)) delta = Ladder.handleOnClimbable(player, context, delta);

        SimpleCollisionBox box = context.getFromActualPose();
        PredVector initial = result.getInitialStartingVel();
        Vec3 backedOff = risingDeltaY(delta, initial) > 0.0D
                ? delta
                : backOff(player, box, delta, player.getMaxUpStep());

        return afterBackOff(player, context, accepted, delta, backedOff, !water && dryCurrent);
    }

    private static Vec3 afterBackOff(
            CultPlayer player,
            SimulationContext context,
            Vec3 accepted,
            Vec3 delta,
            Vec3 backedOff,
            boolean dryCurrent) {
        SimpleCollisionBox box = context.getFromActualPose();
        // Entity#collide steps from Entity#onGround at the move's start, and Entity#move skips setPos for a collided
        // move shorter than 1e-7 that the backoff left.
        boolean onGround = context.getWorldData().getLastOnGround() == DesyncStatus.TRUE;
        Vec3 movement = Collisions.collide(player, box, backedOff.x, backedOff.y, backedOff.z, onGround);
        Vec3 position = positionChange(backedOff, movement);
        if (position.distanceToSqr(accepted) > 1.0E-14) return ELSEWHERE;
        if (backedOff.x == delta.x && backedOff.z == delta.z) return NOT_SHORTENED;

        // LivingEntity#checkFallDamage pushes the original deltaMovement after the move,
        // before Entity#move zeroes collided axes and travel applies ground friction.
        if (dryCurrent && context.getWorldData().getInWater() == DesyncStatus.FALSE) {
            delta = VelocityCandidates.addFluidCurrent(player, context, delta, delta);
        }
        // Entity#restituteMovementAfterCollisions zeroes each collided axis of a player suppressing bounce.
        return new Vec3(
                CultMath.equal(backedOff.x, movement.x) ? delta.x : 0.0D,
                backedOff.y == movement.y ? delta.y : 0.0D,
                CultMath.equal(backedOff.z, movement.z) ? delta.z : 0.0D);
    }

    /** Entity#move's change of position: none for a collided {@code movement} shorter than 1e-7 it shortened. */
    private static Vec3 positionChange(Vec3 backedOff, Vec3 movement) {
        double movementLength = movement.lengthSqr();
        return movementLength > 1.0E-7 || backedOff.lengthSqr() - movementLength < 1.0E-7 ? movement : Vec3.ZERO;
    }

    /**
     * The delta LivingEntity#travel passes to Entity#move from {@code start}, before LivingEntity#handleOnClimbable and
     * Player#maybeBackOffFromEdge; null when the input is unknown or an axis is not finite.
     */
    private static Vec3 delta(
            CultPlayer player,
            SimulationContext context,
            PredVector start,
            boolean water,
            float itemUseMultiplier,
            float movingSlowlyFactor,
            float speed) {
        KnownInput keys = player.packetStateData.knownInput;
        Vec3 input = water && context.getWorldData().isSwimming()
                ? ClientKeyInput.swimmingTravelInput(player, context, keys, itemUseMultiplier, speed)
                : water
                        ? ClientKeyInput.wadingTravelInput(
                                player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed)
                        : ClientKeyInput.onFootTravelInput(
                                player, context, keys, itemUseMultiplier, movingSlowlyFactor, speed);
        if (input == null) return null;
        Vec3 current = current(player, context, start, water);
        double startX = current == null ? start.x : start.x + current.x;
        double startZ = current == null ? start.z : start.z + current.z;
        Vec3 delta = new Vec3(startX + input.x, heldDeltaY(player, context, start, current, water), startZ + input.z);
        if (!Double.isFinite(delta.x) || !Double.isFinite(delta.z)) return null;
        return delta;
    }

    /**
     * Whether Player#maybeBackOffFromEdge leaves the delta from {@code initial} whole for its rise in every water state
     * the client may hold while shift is held.
     */
    public static boolean deltaRises(CultPlayer player, SimulationContext context, PredVector initial) {
        if (!appliesTo(player)) return initial.y > 0.0D;
        for (boolean water : waterStates(context)) {
            Vec3 current = current(player, context, initial, water);
            if (!(heldDeltaY(player, context, initial, current, water) > 0.0D)) return false;
        }
        return true;
    }

    /**
     * Entity#baseTick's updateInWaterStateAndDoFluidPushing adds the water current before LocalPlayer#aiStep. From
     * 26.4 EntityFluidInteraction#applyCurrentsTo adds the touched fluids' one summed impulse.
     */
    private static Vec3 current(CultPlayer player, SimulationContext context, PredVector start, boolean water) {
        if (!water) return null;
        return WaterCurrent.sumsImpulses(player)
                ? summedCurrent(player, context, start)
                : WaterCurrent.calculateWaterCurrent(player, context, context.getStart(), start);
    }

    /**
     * The delta's y from {@code start} and the {@code current} with shift held: LocalPlayer#aiStep's goDownInWater adds
     * -0.04F in water, then LivingEntity#aiStep zeroes a y under 0.003 and runs a held jump, and Player#travel pulls a
     * swimmer's y toward its look. {@code start} holds its tick's threshold and jumpInLiquid without the sink.
     */
    private static double heldDeltaY(
            CultPlayer player, SimulationContext context, PredVector start, Vec3 current, boolean water) {
        double deltaY = current == null ? start.y : start.y + current.y;
        double jump = 0.0D;
        if (water) {
            jump = start.additionOfReason(VelocityTransformer.LIQUID_JUMP_REASON).y;
            deltaY += SwimSpaceShift.carryCutBeforeSink(context, start) - jump + (double) -0.04F;
        }
        if (Math.abs(deltaY) < 0.003D) deltaY = 0.0D;
        deltaY += jump;
        if (water && jumpsInWaterFromGround(player, context)) deltaY += 0.04F;
        return water && context.getWorldData().isSwimming() ? swimPull(player, context, deltaY) : deltaY;
    }

    /**
     * Whether LivingEntity#aiStep runs jumpInLiquid for a player on the ground in water: a held jump takes
     * jumpFromGround there only while Entity#getFluidHeight(WATER) is at most Entity#getFluidJumpThreshold. A player
     * off the ground carries that jump in its starting velocity.
     */
    private static boolean jumpsInWaterFromGround(CultPlayer player, SimulationContext context) {
        ClientVersion version = context.getVersion();
        WorldData world = context.getWorldData();
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && version.isOlderThanOrEquals(ClientVersion.V_26_4_1)
                && context.getVehicle() == null
                // Player#isAffectedByFluids is false in flight.
                && !player.isFlying
                && player.packetStateData.knownInput.jump()
                && world.getLastOnGround() == DesyncStatus.TRUE
                && world.getInLava() == DesyncStatus.FALSE
                && world.isAboveWaterJumpThreshold();
    }

    private static Vec3 summedCurrent(CultPlayer player, SimulationContext context, Vec3 velocity) {
        Vec3 impulse = WaterCurrent.calculateImpulse(player, context, context.getStart());
        return impulse == null ? null : FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse);
    }

    /**
     * Player#maybeBackOffFromEdge leaves a delta whose y is above 0 whole. Out of fluids and off climbables, that y is
     * the initial starting velocity's, a jump's from LivingEntity#jumpFromGround, before Entity#collide steps.
     */
    private static boolean risesWhole(PredVector initial, SimulationContext context) {
        WorldData world = context.getWorldData();
        return initial != null
                && !initial.isKnockback()
                && !initial.isTickSkip()
                && initial.y > 0.0D
                && world.getInWater() == DesyncStatus.FALSE
                && world.getInLava() == DesyncStatus.FALSE
                && world.getClimbingAtStart() == DesyncStatus.FALSE;
    }

    /**
     * Player#maybeBackOffFromEdge leaves the delta of a player off the ground whole when its fallDistance is at least
     * maxUpStep or Player#isAboveGround finds nothing within maxUpStep less its fallDistance below the box. A player
     * that may be in water, which resets the fallDistance, needs nothing within the whole maxUpStep.
     */
    private static boolean fallsWhole(CultPlayer player, PredVector initial, SimulationContext context) {
        WorldData world = context.getWorldData();
        return initial != null
                && !initial.isKnockback()
                && !initial.isTickSkip()
                && world.getLastOnGround() == DesyncStatus.FALSE
                && (world.getInLava() == DesyncStatus.FALSE || inStillLava(player, world))
                && world.getClimbingAtStart() == DesyncStatus.FALSE
                && (world.getInWater() == DesyncStatus.FALSE
                        ? !isAboveGround(player, initial, context)
                        : canFallAtLeast(
                                player,
                                context.getFromActualPose(),
                                new SimpleCollisionBox(),
                                0.0,
                                0.0,
                                player.getMaxUpStep()));
    }

    /**
     * {@code start} without the bound the {@link Ladder} handler put on its x and z: LivingEntity#handleOnClimbable
     * bounds the delta once, after the input.
     */
    private static PredVector beforeClimbClamp(CultPlayer player, SimulationContext context, PredVector start) {
        Vec3 before = start.vectorBeforeFirstReason(Ladder.CLAMP_REASON);
        if (before == start) return start;
        Vec3 clamped = Ladder.handleOnClimbable(player, context, before);
        return start.withXYZOrSelf(
                start.x + before.x - clamped.x, start.y, start.z + before.z - clamped.z, "before climb clamp");
    }

    /**
     * Whether the travel is LivingEntity#travelInLava's alone: no water, which it leaves to travelInWater, no current
     * that moves the player before it and no jumpInLiquid.
     */
    private static boolean inStillLava(CultPlayer player, WorldData world) {
        return world.getInLava() == DesyncStatus.TRUE
                && world.getInWater() == DesyncStatus.FALSE
                && world.getInFlowingLiquid() == DesyncStatus.FALSE
                && !player.packetStateData.knownInput.jump();
    }

    /** Whether LivingEntity#handleOnClimbable bounds the delta, input included, before Entity#move backs it off. */
    private static boolean climbs(SimulationContext context) {
        return Ladder.clampsDeltaMovement(context) == DesyncStatus.TRUE;
    }

    private static boolean appliesTo(CultPlayer player, PredictionResult result, SimulationContext context) {
        return appliesTo(player, result.getInitialStartingVel(), context)
                && result.getValidMovements() != null
                && result.getValidMovements().getPositionOnlyDelta().lengthSqr() <= 1.0E-14;
    }

    private static boolean appliesTo(CultPlayer player, PredVector start, SimulationContext context) {
        WorldData world = context.getWorldData();
        return appliesTo(player)
                && context.isSneaking()
                && context.getVehicle() == null
                && !player.isFlying
                && !context.usesFallFlyingMovement()
                && start != null
                && !start.isTickSkip()
                && !start.isJump()
                // In water the delta's y holds goDownInWater and the movement threshold; risingDeltaY reads it per state.
                && (!(deltaY(start) > 0.0D) || world.getInWater() != DesyncStatus.FALSE)
                && isAboveGround(player, start, context)
                && (world.getInLava() == DesyncStatus.FALSE || inStillLava(player, world))
                && (world.getClimbingAtStart() == DesyncStatus.FALSE || climbs(context))
                && !world.isMightBeInBlock()
                // LivingEntity#checkAutoSpinAttack can reset sprinting after travel when it hits a RemotePlayer.
                && !world.isSpinAttackPlayer();
    }

    /**
     * The y of the delta Player#maybeBackOffFromEdge reads: Entity#move backs off before Entity#collide steps, so a
     * step's rise is not in it.
     */
    private static double deltaY(PredVector start) {
        return start.isBoundedStep() ? start.vectorBeforeFirstReason("step").y : start.y;
    }

    private static boolean appliesTo(CultPlayer player) {
        // 1.21.6 is the earliest checked client with the 1e-7 canFallAtLeast slab and the square-movement correction.
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_6)
                && !player.isBedrockMovement()
                && player.packetStateData.clientMovementInputKnown
                // Player#isStayingOnGroundSurface reads the keys this tick's PLAYER_INPUT sent.
                && player.packetStateData.knownInput.shift();
    }

    /**
     * Player#travel's pull of a swimming player's vertical delta toward its look, after LocalPlayer#aiStep's
     * goDownInWater and before LivingEntity#travelInWater's move.
     */
    public static double swimPull(CultPlayer player, SimulationContext context, double deltaY) {
        double lookY =
                ReachUtils.getLook(player, context.getXRot(), context.getYRot()).getY();
        Vec3 from = context.getStart();
        if (!(lookY <= 0.0D)
                && !player.packetStateData.knownInput.jump()
                && player.compensatedWorld.getFluidLevelAt(
                                CultMath.floor(from.x), CultMath.floor(from.y + 1.0D - 0.1D), CultMath.floor(from.z))
                        == 0.0D) {
            return deltaY;
        }
        double multiplier = lookY < -0.2D ? 0.085D : 0.06D;
        return deltaY + (lookY - deltaY) * multiplier;
    }

    /**
     * Player#isAboveGround at the tick's start box, with the fallDistance Entity#move reads before its checkFallDamage
     * adds this tick's fall.
     */
    private static boolean isAboveGround(CultPlayer player, PredVector start, SimulationContext context) {
        DesyncStatus onGround = context.getWorldData().getLastOnGround();
        if (onGround != DesyncStatus.FALSE) return onGround == DesyncStatus.TRUE;
        float maxDownStep = player.getMaxUpStep();
        double fallDistance =
                JavaFallDistance.beforeMove(player, context, start).fallDistance();
        return fallDistance < maxDownStep
                && !canFallAtLeast(
                        player,
                        context.getFromActualPose(),
                        new SimpleCollisionBox(),
                        0.0,
                        0.0,
                        maxDownStep - fallDistance);
    }

    /**
     * The y of {@code delta}, built from {@code start}, that Player#maybeBackOffFromEdge reads: above 0 it leaves the
     * delta whole. In water it holds LocalPlayer#aiStep's goDownInWater and Player#travel's swim pull, and never a
     * step's rise.
     */
    private static double risingDeltaY(Vec3 delta, PredVector start) {
        return start.isBoundedStep() ? delta.y - start.y + deltaY(start) : delta.y;
    }

    /**
     * The x and z Player#maybeBackOffFromEdge leaves of the delta {@code start} plus one input moves, which Entity#move
     * collides next; null where the back-off is outside this model or leaves the delta whole.
     */
    public static Vec3 backedOffDelta(
            CultPlayer player, SimulationContext context, PredVector start, double deltaX, double deltaZ) {
        if (!appliesTo(player, start, context) || deltaY(start) > 0.0D) return null;
        if (!Double.isFinite(deltaX) || !Double.isFinite(deltaZ)) return null;
        Vec3 delta = new Vec3(deltaX, deltaY(start), deltaZ);
        Vec3 backedOff = backOff(player, context.getFromActualPose(), delta, player.getMaxUpStep());
        return backedOff.x == deltaX && backedOff.z == deltaZ ? null : backedOff;
    }

    /**
     * Player#maybeBackOffFromEdge once its flying, mover, shift and Player#isAboveGround conditions hold. Each loop
     * steps by 0.05 while canFallAtLeast holds; a run of later steps whose probes all lie in one box that cannot fall
     * is passed at once, as canFallAtLeast holds for every box inside one where it holds. The result is the loops'.
     */
    static Vec3 backOff(CultPlayer player, SimpleCollisionBox box, Vec3 delta, float maxDownStep) {
        SimpleCollisionBox probe = new SimpleCollisionBox();
        double deltaX = backOffAxis(player, box, probe, delta.x, true, maxDownStep);
        double deltaZ = backOffAxis(player, box, probe, delta.z, false, maxDownStep);
        if (deltaX == 0.0 || deltaZ == 0.0) return new Vec3(deltaX, delta.y, deltaZ);
        double stepX = Math.signum(deltaX) * STEP;
        double stepZ = Math.signum(deltaZ) * STEP;
        long span = 1;
        boolean grow = true;
        while (true) {
            // The diagonal loop probes both axes until either one is within 0.05 of zero, then zeroes it.
            long steps = Math.min(span - 1, Math.min(stepsAbove(deltaX), stepsAbove(deltaZ)));
            double lastX = stepped(deltaX, steps), lastZ = stepped(deltaZ, steps);
            if (canFallAtLeast(
                    player,
                    box,
                    probe,
                    Math.min(deltaX, lastX),
                    Math.max(deltaX, lastX),
                    Math.min(deltaZ, lastZ),
                    Math.max(deltaZ, lastZ),
                    maxDownStep)) {
                deltaX = Math.abs(lastX) <= STEP ? 0.0 : lastX - stepX;
                deltaZ = Math.abs(lastZ) <= STEP ? 0.0 : lastZ - stepZ;
                if (deltaX == 0.0 || deltaZ == 0.0) return new Vec3(deltaX, delta.y, deltaZ);
                if (lastX == deltaX && lastZ == deltaZ) return new Vec3(deltaX, delta.y, deltaZ);
                grow |= span == 1;
                span = nextSpan(span, grow);
            } else if (steps == 0) {
                return new Vec3(deltaX, delta.y, deltaZ);
            } else {
                grow = false;
                span = (steps + 1) >> 1;
            }
        }
    }

    /** One axis loop of {@link #backOff} from {@code delta}, by runs of its steps as there. */
    private static double backOffAxis(
            CultPlayer player,
            SimpleCollisionBox box,
            SimpleCollisionBox probe,
            double delta,
            boolean x,
            float maxDownStep) {
        if (delta == 0.0) return delta;
        double step = Math.signum(delta) * STEP;
        long span = 1;
        boolean grow = true;
        while (true) {
            long steps = Math.min(span - 1, stepsAbove(delta));
            double last = stepped(delta, steps);
            double low = Math.min(delta, last), high = Math.max(delta, last);
            if (x
                    ? canFallAtLeast(player, box, probe, low, high, 0.0, 0.0, maxDownStep)
                    : canFallAtLeast(player, box, probe, 0.0, 0.0, low, high, maxDownStep)) {
                if (Math.abs(last) <= STEP) return 0.0;
                double next = last - step;
                // Past 2^56 a 0.05 step no longer changes the delta, and the client's loop never ends.
                if (next == delta) return delta;
                delta = next;
                grow |= span == 1;
                span = nextSpan(span, grow);
            } else if (steps == 0) {
                return delta;
            } else {
                grow = false;
                span = (steps + 1) >> 1;
            }
        }
    }

    /**
     * The next run after one that could fall: twice as long while growing, else half the run known to hold a probe
     * that cannot. The caller restarts growth after a single probe that could fall.
     */
    private static long nextSpan(long span, boolean grow) {
        return grow ? Math.min(span << 1, 1L << 62) : span >> 1;
    }

    /** How many of the loop's 0.05 steps {@code delta} takes before it is within 0.05 of zero. */
    static long stepsAbove(double delta) {
        double size = Math.abs(delta);
        long steps = 0;
        while (size > STEP) {
            double next = size - STEP;
            if (next == size) return Long.MAX_VALUE;
            long run = size >= 1.0 ? runInBinade(size, next, Long.MAX_VALUE) : 1;
            steps += run;
            size = run == 1 ? next : size - run * (size - next);
        }
        return steps;
    }

    /** {@code delta} after {@code steps} of the loop's {@code delta -= signum(delta) * 0.05}, each still above 0.05. */
    static double stepped(double delta, long steps) {
        double size = Math.abs(delta);
        while (steps > 0) {
            double next = size - STEP;
            if (next == size) break;
            long run = size >= 1.0 ? runInBinade(size, next, steps) : 1;
            size = run == 1 ? next : size - run * (size - next);
            steps -= run;
        }
        return Math.copySign(size, delta);
    }

    /**
     * How many of at most {@code limit} steps from {@code size} (at least 1.0) end above the bottom of its binade, at
     * least one. There a 0.05 subtraction always removes {@code size - next}: its exact result rounds to a multiple of
     * the same ulp, never from a tie, as 0.05 is an odd multiple of 2^-56. The products and differences below are exact
     * multiples of that ulp. A step reaching the bottom itself may round on the finer ulp below, so it runs alone.
     */
    private static long runInBinade(double size, double next, long limit) {
        double low = Math.scalb(1.0, Math.getExponent(size));
        if (next <= low) return 1;
        double removed = size - next;
        long run = Math.max(1, Math.min(limit, (long) ((size - low) / removed)));
        while (run > 1 && size - run * removed <= low) run--;
        while (run < limit && size - (run + 1) * removed > low) run++;
        return run;
    }

    /**
     * Whether a move along one horizontal axis of at most {@code reach} can end where Player#canFallAtLeast holds: just
     * past one of the supports it leaves, before the next one holds the box.
     */
    public static boolean meetsGap(CultPlayer player, SimpleCollisionBox box, double reach, boolean xAxis) {
        float maxDownStep = player.getMaxUpStep();
        SimpleCollisionBox swept = new SimpleCollisionBox(
                box.minX, box.minY - maxDownStep, box.minZ, box.maxX, box.minY, box.maxZ);
        swept.expandToCoordinate(xAxis ? reach : 0.0D, 0.0D, xAxis ? 0.0D : reach);
        List<SimpleCollisionBox> supports = new ArrayList<>();
        Collisions.getCollisionBoxes(player, swept, supports, false, box.minY);
        SimpleCollisionBox probe = new SimpleCollisionBox();
        for (int i = 0, size = supports.size(); i < size; i++) {
            SimpleCollisionBox support = supports.get(i);
            double left = xAxis
                    ? reach > 0.0D ? support.maxX - box.minX : support.minX - box.maxX
                    : reach > 0.0D ? support.maxZ - box.minZ : support.minZ - box.maxZ;
            if (!(left * reach > 0.0D) || !(Math.abs(left) < Math.abs(reach))) continue;
            if (canFallAtLeast(player, box, probe, xAxis ? left : 0.0D, xAxis ? 0.0D : left, maxDownStep)) return true;
        }
        return false;
    }

    /** Player#canFallAtLeast: nothing collides in the slab {@code minHeight} below the moved box's feet. */
    private static boolean canFallAtLeast(
            CultPlayer player,
            SimpleCollisionBox box,
            SimpleCollisionBox probe,
            double deltaX,
            double deltaZ,
            double minHeight) {
        return canFallAtLeast(player, box, probe, deltaX, deltaX, deltaZ, deltaZ, minHeight);
    }

    /** {@link #canFallAtLeast} for every box between the offsets, the union of their slabs. */
    private static boolean canFallAtLeast(
            CultPlayer player,
            SimpleCollisionBox box,
            SimpleCollisionBox probe,
            double lowX,
            double highX,
            double lowZ,
            double highZ,
            double minHeight) {
        boolean legacy = player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5);
        double inset = legacy ? 0.0 : 1.0E-7;
        double depth = legacy ? (double) 1.0E-5F : 1.0E-7;
        probe.set(
                box.minX + inset + lowX,
                box.minY - minHeight - depth,
                box.minZ + inset + lowZ,
                box.maxX - inset + highX,
                box.minY,
                box.maxZ - inset + highZ);
        return Collisions.isEmpty(player, probe, box.minY);
    }
}
