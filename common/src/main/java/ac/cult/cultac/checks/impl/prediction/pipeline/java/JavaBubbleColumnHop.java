package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.ReportedKeyInput;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.blockplace.ClientEntityQueries;
import ac.cult.cultac.utils.data.CollideAxisData.CollideResult;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;

/** LivingEntity#jumpOutOfFluid runs after water drag, before the column callbacks of applyEffectsFromBlocks. */
final class JavaBubbleColumnHop {
    private JavaBubbleColumnHop() {}

    static boolean hitsWall(
            CultPlayer player, PredictionResult result, JavaInsideBlockEffects.Scan scan, Vec3 velocity, boolean probeHop) {
        var context = result.getSimulationContext();
        var world = context.getWorldData();
        if (scan == null
                || !probeHop && (!scan.callbacks() || !world.getBubbleColumn().hasBubbleColumn())
                || context.getVehicle() == null && player.isFlying
                || world.getInWater() != DesyncStatus.TRUE
                || !result.getCollideAxisData().couldCollideHorizontally()) return false;
        if (context.getVehicle() != null) {
            // MovementModifiers tries both rises where the float is uncertain.
            return hopsOutOfFluid(context.getVehicle())
                    && world.isCanFloatWhileRidden() == world.isCouldFloatWhileRidden()
                    && hitsWall(
                            result,
                            scan,
                            velocity,
                            result.getValidMovements().getClosestTrace().preCollisionMovement());
        }
        if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4)
                && !context.getKeys().jump()
                && !world.isSwimming()) return false;

        // Reconstruct a movement the wall actually shortened by Mth.equal's threshold.
        var inputs = ReportedKeyInput.liquidTravelInputs(player, context, result.getInitialStartingVel());
        // LocalPlayer#aiStep cannot crouch where even that pose doesn't fit. In water
        // Entity#isVisuallyCrawling is false, so modifyInput uses the same keys as a swimmer.
        Vec3 start = context.getStart();
        if (inputs == null
                && !player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, start.x, start.y, start.z))
            inputs = ReportedKeyInput.swimmingTravelInputs(player, result);
        if (inputs == null) return false;
        var trace = result.getValidMovements().getClosestTrace();
        Vec3 stuck = trace.position().collisionStuckSpeedMultiplier(context);
        for (Vec3 input : inputs) {
            if (hitsWall(result, scan, velocity, trace.preCollisionMovement().add(input.multiply(stuck)))) return true;
        }
        return false;
    }

    /** AbstractNautilus#travelInWater, HappyGhast#travel and AbstractBoat never run LivingEntity#jumpOutOfFluid. */
    private static boolean hopsOutOfFluid(PacketEntity vehicle) {
        return !EntityTypeUtil.isBoat(vehicle.type)
                && !(vehicle instanceof PacketEntityNautilus)
                && !(vehicle instanceof PacketEntityHappyGhast);
    }

    private static boolean hitsWall(
            PredictionResult result, JavaInsideBlockEffects.Scan scan, Vec3 velocity, Vec3 attempted) {
        var axes = result.getCollideAxisData();
        return velocity.x == 0 && clipped(axes.getX(), attempted.x, scan.movement().x)
                || velocity.z == 0 && clipped(axes.getZ(), attempted.z, scan.movement().z);
    }

    private static boolean clipped(CollideResult axis, double attempted, double moved) {
        return axis.isLikelyCollide()
                && Math.abs(axis.getResult() - moved) <= 1.0E-7
                && axis.getSide() * (attempted - moved) >= 1.0E-5F;
    }

    enum Probe { FREE, POSSIBLE_ENTITY, ENTITY, BLOCK_OR_LIQUID }

    /** Entity#isFree translates the end box in the travel pose, including the post-drag horizontal delta. */
    static Probe probe(CultPlayer player, PredictionResult result, JavaInsideBlockEffects.Scan scan, Vec3 velocity) {
        var context = result.getSimulationContext();
        double dy = velocity.y + 0.6F - scan.end().y + context.getStart().y;
        var box = scan.to().copy().offset(velocity.x, dy, velocity.z);
        // BlockCollisions skips absent chunks and ClientChunkCache supplies empty cells for liquid reads.
        if (!Collisions.isEmpty(player, box, scan.end().y)) return Probe.BLOCK_OR_LIQUID;
        var entities = new ClientEntityQueries(player);
        boolean entity = entities.hasPlayerTravelCollision(box);
        if (entity && entities.mustHavePlayerTravelCollision(box)) return Probe.ENTITY;

        // LevelReader#containsAnyLiquid used exclusive ceil before findBlocksIn's inclusive floor.
        if (context.getVersion().isOlderThan(ClientVersion.V_26_3)) {
            box.maxX = Math.nextDown(box.maxX);
            box.maxY = Math.nextDown(box.maxY);
            box.maxZ = Math.nextDown(box.maxZ);
        }
        if (Collisions.hasState(player, box, (state, x, y, z) -> !ClientFluidQueries.modelFluid(state).isEmpty()))
            return Probe.BLOCK_OR_LIQUID;
        return entity ? Probe.POSSIBLE_ENTITY : Probe.FREE;
    }
}
