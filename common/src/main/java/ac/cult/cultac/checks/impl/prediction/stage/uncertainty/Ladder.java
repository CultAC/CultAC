package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.runner.ExplosionHandler;
import ac.cult.cultac.checks.impl.prediction.runner.KnockbackHandler;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Friction;
import java.util.List;

public class Ladder implements UncertaintyHandler {
    /** The reason of the vector LivingEntity#handleOnClimbable leaves, whose last vector is the one it clamped. */
    public static final String CLAMP_REASON = "ladder";

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !mayCarryClimb(lastResult)
                && (!context.getWorldData().getClimbingAtStart().determineOptimistically()
                        || context.usesFallFlyingMovement()
                        || context.getWorldData().mustBeInLiquid());
    }

    private static boolean mayCarryClimb(PredictionResult lastResult) {
        return lastResult != null
                && !lastResult.isJavaClimbBoost()
                && lastResult.getSimulationContext().getWorldData().getClimbing().determineOptimistically()
                && !lastResult.getSimulationContext().usesFallFlyingMovement();
    }

    /** The shove a trace holds beside its travel is an Entity#move of its own, which handleOnClimbable never sees. */
    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            MovementTrace trace,
            Vec3 end) {
        Vec3 shove = trace.collisionBaseOffset();
        PredVector moved = trace.position();
        if (shove.lengthSqr() <= 1.0E-14) {
            return trace.withPosition(handleUncertainty(player, valid, result, context, lastResult, moved, end));
        }
        PredVector travel = moved.with(moved.subtract(shove), "climb without the shove");
        PredVector climbed =
                handleUncertainty(player, valid, result, context, lastResult, travel, end.subtract(shove));
        return climbed == travel ? trace : trace.withPosition(climbed.add(shove, "climb with the shove"));
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start,
            Vec3 end) {
        // TODO: Stop people in lava from climbing ladders
        // LivingEntity#jumpOutOfFluid replaces the y a climb left before it.
        if (mayCarryClimb(lastResult) && !start.hasReason(MovementModifiers.FLUID_HOP_REASON)) {
            double maximumPossibleY = start.y;
            double minimumPossibleY = start.y;

            // Ladders restrict the player's movement to 0.15 horizontally
            // They set 0.2 to the end of the tick's velocity, before applying gravity or the levitation that replaces it
            // There is an edge case when having slow falling for the first tick
            for (boolean falling : lastResult.getIsFalling().getStates()) {
                double grav = player.compensatedEntities.getEntityInControl().gravity;
                if (falling && lastResult.getSimulationContext().getSlowFallingAmplifier() != null)
                    grav = Math.min(grav, 0.01D);
                if (!player.compensatedEntities.getEntityInControl().hasGravity) grav = 0;

                WorldData last = lastResult.getSimulationContext().getWorldData();
                // AbstractNautilus#travelInWater replaces LivingEntity#travelInWater and its climbing 0.2.
                if (last.getInWater().determineOptimistically()
                        && !(lastResult.getSimulationContext().getVehicle() instanceof PacketEntityNautilus)) {
                    // LivingEntity#travelInWater applies fluid gravity before the next tick's sprint command.
                    SimulationContext previous = lastResult.getSimulationContext();
                    DesyncStatus sprint = previous.getVehicle() == null
                            ? previous.getIsSprinting()
                            : DesyncStatus.fromBoolean(player.isSprinting);
                    Vec3 climb = start.withY(0.2D * 0.8F);
                    List<Boolean> states = sprint.getStates();
                    for (int i = 0; i < states.size(); i++) {
                        double y = states.get(i) || grav == 0
                                ? climb.y
                                : Friction.applyFluidGravity(grav, falling, climb).y;
                        double carried = startingClimb(player, start, y);
                        maximumPossibleY = Math.max(maximumPossibleY, carried);
                        minimumPossibleY = Math.min(minimumPossibleY, carried);
                    }
                }
                if (!last.mustBeInLiquid()) {
                    Integer levitation = lastResult.getSimulationContext().getLevitationAmplifier();
                    double climb = Friction.applyAirGravity(levitation, 0.2D, grav);
                    double carried = startingClimb(player, start, climb * 0.98F);
                    maximumPossibleY = Math.max(maximumPossibleY, carried);
                    minimumPossibleY = Math.min(minimumPossibleY, carried);
                }
            }

            double bestY = CultMath.clamp(end.y, minimumPossibleY, maximumPossibleY);
            // Entity#move sets onGround only when a downward move clips. Selecting zero
            // from the climb range before collision loses that clip and the fall BedBlock#bounceUp reverses.
            if (bestY == 0.0D && start.y < 0.0D && context.isOnGround() && context.getVehicle() == null) {
                bestY = start.y;
            }
            // MCP-Reborn LivingEntity#travelInWater does not call handleOnClimbable,
            // so water movement can retain flowing-current horizontal speed while
            // still using the climbable vertical boost.
            start = start.withY(bestY, "ladder carry");
        }

        // handleOnClimbable is a current air-travel operation. In particular,
        // the first ladder tick after gliding clamps even though the previous
        // elytra tick could not have produced a post-move ladder boost.
        DesyncStatus clamps = clampsDeltaMovement(context);
        if (clamps == DesyncStatus.FALSE) return start;

        Vec3 clamped = handleOnClimbable(player, context, start);
        double clampedX = clamped.x;
        double clampedY = clamped.y;
        double clampedZ = clamped.z;
        if (clamps.isDesync()) {
            clampedX = CultMath.clamp(end.x, Math.min(start.x, clampedX), Math.max(start.x, clampedX));
            clampedY = CultMath.clamp(end.y, Math.min(start.y, clampedY), Math.max(start.y, clampedY));
            clampedZ = CultMath.clamp(end.z, Math.min(start.z, clampedZ), Math.max(start.z, clampedZ));
        }
        return start.withXYZ(clampedX, clampedY, clampedZ, CLAMP_REASON);
    }

    /**
     * The y of {@code start} when the last tick left the climb's {@code carriedY}: this tick's packets act on it, then
     * LivingEntity#aiStep adds the jumpInLiquid that {@code start} holds.
     */
    private static double startingClimb(CultPlayer player, PredVector start, double carriedY) {
        return afterPacketsThisTick(player, start, carriedY)
                + start.additionOfReason(VelocityTransformer.LIQUID_JUMP_REASON).y;
    }

    /**
     * The y of {@code start} when the last tick left {@code carriedY}: ClientPacketListener handles this tick's
     * set_entity_motion, which replaces deltaMovement, and explode, which adds to it, in order after that tick.
     */
    private static double afterPacketsThisTick(CultPlayer player, PredVector start, double carriedY) {
        KnockbackHandler knockback = player.checkManager.getKnockbackHandler();
        ExplosionHandler explosion = player.checkManager.getExplosionHandler();
        List<TransactionVel> packets = start.getPacketModifiers();
        for (int i = 0; i < packets.size(); i++) {
            TransactionVel packet = packets.get(i);
            if (packet != knockback.firstBread
                    && packet != knockback.secondBread
                    && packet != explosion.firstBread
                    && packet != explosion.secondBread) continue;
            carriedY = packet.isVelocity() ? packet.getVel().y : carriedY + packet.getVel().y;
        }
        return carriedY;
    }

    /**
     * Whether the travel of {@code context} runs LivingEntity#handleOnClimbable on a climbable start:
     * LivingEntity#travelInAir does, LivingEntity#travelInFluid and the LivingEntity#travelFallFlying glide do not.
     */
    public static DesyncStatus clampsDeltaMovement(SimulationContext context) {
        WorldData world = context.getWorldData();
        if (!world.getClimbingAtStart().determineOptimistically()
                || context.usesFallFlyingMovement()
                || world.mustBeInLiquid()) return DesyncStatus.FALSE;
        return world.getClimbingAtStart().isDesync() || world.maybeInLiquid()
                ? DesyncStatus.UNKNOWN
                : DesyncStatus.TRUE;
    }

    /** LivingEntity#handleOnClimbable's deltaMovement for {@code delta} on a climbable at the start of {@code context}. */
    public static Vec3 handleOnClimbable(CultPlayer player, SimulationContext context, Vec3 delta) {
        double clampedX = CultMath.clamp(delta.x, -0.15F, 0.15F);
        double clampedZ = CultMath.clamp(delta.z, -0.15F, 0.15F);
        double clampedY = Math.max(delta.y, -0.15F);
        Vec3 from = context.getTravelStart();
        // Only a Player suppresses sliding down, not the vehicle its rider sneaks on.
        if (clampedY < 0
                && context.getVehicle() == null
                && context.isSneaking()
                && !BlockIds.is(
                        player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(from.x, from.y, from.z)),
                        BlockIds.SCAFFOLDING)) {
            clampedY = 0;
        }
        return new Vec3(clampedX, clampedY, clampedZ);
    }
}
