package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UnknownCollisionProvider;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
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
    private static final double STEP = 0.05D;
    // Bounds the 0.05 probe loop; a larger shortened delta keeps the engine's candidates.
    private static final double MAX_PROBED_AXIS = 1.0D;

    private SneakEdgeBackoff() {}

    /** Player#maybeBackOffFromEdge for the replay's SELF move, after stuck scaling and before Entity#collide. */
    public static Vec3 travelMovement(CultPlayer player, PredictionResult result, Vec3 delta) {
        SimulationContext context = result.getSimulationContext();
        if (context.getVehicle() != null
                || player.isFlying
                || delta.y > 0
                || !context.isSneaking()
                || !isAboveGround(player, result, context)) return delta;
        return backOff(player, context.getFromActualPose(), delta, player.getMaxUpStep());
    }

    /**
     * The deltaMovement Entity#move leaves after an edge shortened the accepted move, or null when no zero-flag
     * reality's starting velocity reproduces that move with the client's keys, or several reproduce it differently.
     */
    static Vec3 deltaMovement(PredictionResult result, Vec3 accepted) {
        // Every reality of a result belongs to the result's player.
        CultPlayer player = result.getPlayer();
        if (player == null || !appliesTo(player)) return null;
        Vec3 found = deltaMovementFrom(result, accepted);
        List<PredictionResult> realities = result.getRealities();
        for (int i = 0, size = realities == null ? 0 : realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality == result || reality.getFlagSeverity() != 0.0) continue;
            Vec3 other = deltaMovementFrom(reality, accepted);
            if (other == null) continue;
            if (found != null && !found.equals(other)) return null;
            found = other;
        }
        return found;
    }

    private static Vec3 summedCurrent(CultPlayer player, SimulationContext context, Vec3 velocity) {
        Vec3 impulse = WaterCurrent.calculateImpulse(player, context, context.getStart());
        return impulse == null ? null : FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse);
    }

    private static Vec3 deltaMovementFrom(PredictionResult result, Vec3 accepted) {
        CultPlayer player = result.getPlayer();
        SimulationContext context = result.getSimulationContext();
        if (player == null || context == null || !appliesTo(player, result, context)) return null;

        float sneakingSpeed =
                (float) player.compensatedEntities.getSelf().sneakingSpeed.value();
        if (!context.getWorldData().isInWater()) {
            return deltaMovementFrom(
                    player, result, context, accepted, context.isLastSneaking() ? sneakingSpeed : 1.0F);
        }
        // LocalPlayer#aiStep crouches a shift-holding player unless Entity#updateSwimming, earlier in this tick's
        // baseTick, left the player swimming.
        boolean crouching = context.isLastSneaking() && !context.getWorldData().isSwimming();
        return deltaMovementFrom(player, result, context, accepted, crouching ? sneakingSpeed : 1.0F);
    }

    /**
     * The carry for {@code movingSlowlyFactor} at the speed LivingEntity#getFrictionInfluencedSpeed gives in water, on
     * the ground or in the air, kept when one speed the client's sprint state allows alone reproduces the move.
     */
    private static Vec3 deltaMovementFrom(
            CultPlayer player,
            PredictionResult result,
            SimulationContext context,
            Vec3 accepted,
            float movingSlowlyFactor) {
        boolean water = context.getWorldData().isInWater();
        if (water) {
            float speed = context.getMoveRelativeSpeed(player, true, true, false);
            return deltaMovementFrom(player, result, context, accepted, movingSlowlyFactor, speed);
        }
        Vec3 found = null;
        ClientSprintState.Outcome outcome = context.getSprintOutcome(player, result.getInitialStartingVel());
        float[] speeds = context.getWorldData().getLastOnGround() == DesyncStatus.TRUE
                ? context.getGroundMoveRelativeSpeeds(player, outcome)
                : flyingSpeeds(context);
        for (float speed : speeds) {
            Vec3 carry = deltaMovementFrom(player, result, context, accepted, movingSlowlyFactor, speed);
            if (carry == null) continue;
            if (found != null && !found.equals(carry)) return null;
            found = carry;
        }
        return found;
    }

    /**
     * The horizontal input the reported keys give a player out of water that travels from {@code start}, one per speed,
     * slow factor and item-use multiplier the client may hold.
     */
    public static Set<Vec3> travelInputs(CultPlayer player, SimulationContext context, PredVector start) {
        Set<Vec3> inputs = new LinkedHashSet<>();
        float[] speeds = context.getWorldData().getLastOnGround() == DesyncStatus.TRUE
                ? context.getGroundMoveRelativeSpeeds(player, context.getSprintOutcome(player, start))
                : flyingSpeeds(context);
        for (float slow : ClientKeyInput.movingSlowlyFactors(player, context)) {
            for (float itemUse : context.getItemUse().multipliers()) {
                for (float speed : speeds) {
                    inputs.add(ClientKeyInput.travelInput(
                            player, context, player.packetStateData.knownInput, itemUse, slow, speed));
                }
            }
        }
        return inputs;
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
            float movingSlowlyFactor,
            float speed) {
        boolean water = context.getWorldData().isInWater();
        PredVector start = result.getInitialStartingVel();
        Vec3 input = ClientKeyInput.travelInput(
                player, context, player.packetStateData.knownInput, 1.0F, movingSlowlyFactor, speed);
        if (input == null) return null;
        // Entity#baseTick's updateInWaterStateAndDoFluidPushing adds the water current before LocalPlayer#aiStep.
        // From 26.4 EntityFluidInteraction#applyCurrentsTo adds the touched fluids' one summed impulse.
        Vec3 current = !water
                ? null
                : !player.isBedrockMovement() && context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4)
                        ? summedCurrent(player, context, start)
                        : WaterCurrent.calculateWaterCurrent(player, context, context.getStart(), start);
        double startX = current == null ? start.x : start.x + current.x;
        double startY = current == null ? start.y : start.y + current.y;
        double startZ = current == null ? start.z : start.z + current.z;
        // LocalPlayer#aiStep's goDownInWater adds -0.04F while shift is held in water, before travel.
        double deltaY = water ? startY + (double) -0.04F : startY;
        if (water && context.getWorldData().isSwimming()) deltaY = swimPull(player, context, deltaY);
        Vec3 delta = new Vec3(startX + input.x, deltaY, startZ + input.z);
        if (!(Math.abs(delta.x) <= MAX_PROBED_AXIS) || !(Math.abs(delta.z) <= MAX_PROBED_AXIS)) return null;

        SimpleCollisionBox box = context.getFromActualPose();
        Vec3 backedOff = backOff(player, box, delta, player.getMaxUpStep());
        if (backedOff.x == delta.x && backedOff.z == delta.z) return null;

        // Entity#collide steps from Entity#onGround at the move's start, and Entity#move skips setPos for a collided
        // move shorter than 1e-7 that the backoff left.
        boolean onGround = context.getWorldData().getLastOnGround() == DesyncStatus.TRUE;
        Vec3 movement = Collisions.collide(player, box, backedOff.x, backedOff.y, backedOff.z, onGround);
        double movementLength = movement.lengthSqr();
        boolean moved = movementLength > 1.0E-7 || backedOff.lengthSqr() - movementLength < 1.0E-7;
        Vec3 position = moved ? movement : Vec3.ZERO;
        if (position.distanceToSqr(accepted) > 1.0E-14) return null;

        // Entity#restituteMovementAfterCollisions zeroes each collided axis of a player suppressing bounce.
        return new Vec3(
                CultMath.equal(backedOff.x, movement.x) ? delta.x : 0.0D,
                backedOff.y == movement.y ? delta.y : 0.0D,
                CultMath.equal(backedOff.z, movement.z) ? delta.z : 0.0D);
    }

    private static boolean appliesTo(CultPlayer player, PredictionResult result, SimulationContext context) {
        PredVector start = result.getInitialStartingVel();
        WorldData world = context.getWorldData();
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && !player.isBedrockMovement()
                && player.packetStateData.clientMovementInputKnown
                // Player#isStayingOnGroundSurface reads the keys this tick's PLAYER_INPUT sent.
                && player.packetStateData.knownInput.shift()
                && context.isSneaking()
                && context.getVehicle() == null
                && !player.isFlying
                && !context.usesFallFlyingMovement()
                && start != null
                && !start.isJump()
                && !start.isKnockback()
                && !(start.y > 0.0D)
                && isAboveGround(player, result, context)
                && !world.isInLava()
                && world.getClimbingAtStart() == DesyncStatus.FALSE
                && !world.isMightBeInBlock()
                && context.getMaxAttackSlow() == 0
                // LivingEntity#checkAutoSpinAttack can reset sprinting after travel when it hits a RemotePlayer.
                && !world.isSpinAttackPlayer()
                // LivingEntity#travelInWater moves by moveRelative(0.02F) when no water_movement_efficiency raises it.
                && (!world.isInWater() || context.getWaterMovementEfficiency() == 0.0F)
                && !IsUsingItem.isUsingItem(player)
                && result.getValidMovements() != null
                && result.getValidMovements().getPositionOnlyDelta().lengthSqr() <= 1.0E-14;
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
    private static double swimPull(CultPlayer player, SimulationContext context, double deltaY) {
        double lookY =
                ReachUtils.getLook(player, context.getXRot(), context.getYRot()).getY();
        Vec3 from = context.getStart();
        if (!(lookY <= 0.0D)
                && !ClientKeyInput.jumping(player)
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
    private static boolean isAboveGround(CultPlayer player, PredictionResult result, SimulationContext context) {
        DesyncStatus onGround = context.getWorldData().getLastOnGround();
        if (onGround != DesyncStatus.FALSE) return onGround == DesyncStatus.TRUE;
        double fallDistance = JavaFallDistance.beforeMove(player, context, result.getInitialStartingVel())
                .fallDistance();
        return groundWithinStep(player, context.getFromActualPose(), fallDistance);
    }

    /**
     * Player#isAboveGround off the ground: a fall distance under maxUpStep, with ground within the rest of maxUpStep
     * below {@code box}.
     */
    public static boolean groundWithinStep(CultPlayer player, SimpleCollisionBox box, double fallDistance) {
        float maxDownStep = player.getMaxUpStep();
        // Entity.fallDistance is a float through 1.21.4, where canFallAtLeast takes the float difference.
        double minHeight = player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)
                ? (double) (maxDownStep - (float) fallDistance)
                : maxDownStep - fallDistance;
        return fallDistance < maxDownStep && !canFallAtLeast(player, box, new SimpleCollisionBox(), 0.0, 0.0, minHeight);
    }

    /**
     * How far a move along X ({@code axis} 0) or Z (2) toward {@code far} can go and still stand on ground, which
     * Player#maybeBackOffFromEdge keeps and backs off past; NaN when the whole move stands or the start does not.
     */
    public static double supportedTo(
            CultPlayer player, SimpleCollisionBox box, int axis, double far, float maxDownStep) {
        SimpleCollisionBox probe = new SimpleCollisionBox();
        if (canFallAtLeast(player, box, probe, 0.0, 0.0, maxDownStep)
                || !canFallAtLeast(player, box, probe, axis == 0 ? far : 0.0, axis == 2 ? far : 0.0, maxDownStep))
            return Double.NaN;
        double supported = 0.0;
        double unsupported = far;
        for (int i = 0; i < 40; i++) {
            double middle = (supported + unsupported) * 0.5;
            if (canFallAtLeast(player, box, probe, axis == 0 ? middle : 0.0, axis == 2 ? middle : 0.0, maxDownStep))
                unsupported = middle;
            else supported = middle;
        }
        return supported;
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

    /** Player#canFallAtLeast: the pre-1.21.5 slab uses full X/Z and a float 1e-5 Y margin. */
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
        boolean modern = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5);
        double horizontalMargin = modern ? 1.0E-7 : 0.0;
        double verticalMargin = modern ? 1.0E-7 : (double) 1.0E-5F;
        probe.set(
                box.minX + horizontalMargin + lowX,
                box.minY - minHeight - verticalMargin,
                box.minZ + horizontalMargin + lowZ,
                box.maxX - horizontalMargin + highX,
                box.minY,
                box.maxZ - horizontalMargin + highZ);
        // CollisionGetter#noCollision counts the entity shapes EntityGetter#getEntityCollisions gives the player.
        return Collisions.isEmpty(player, probe, box.minY)
                && !UnknownCollisionProvider.hasEntityCollision(player, Collisions.feet(box), probe);
    }
}
