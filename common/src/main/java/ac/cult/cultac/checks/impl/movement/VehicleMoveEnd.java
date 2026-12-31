package ac.cult.cultac.checks.impl.movement;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Where the collision of a locally controlled vehicle's own Entity#move ends it. */
final class VehicleMoveEnd {
    /** Entity#collide holds a box up to SimpleCollisionBox.COLLISION_EPSILON inside a collider. */
    private static final double NEARER = SimpleCollisionBox.COLLISION_EPSILON / 2.0D;

    private VehicleMoveEnd() {}

    /**
     * The end of {@code result}'s own move when {@code reported} lies in a block that end is clear of, else null.
     * Entity#collide stops a box at the face of a block it was clear of.
     */
    static @Nullable Vec3 beforeCollider(
            CultPlayer player, PacketEntity vehicle, PredictionResult result, Vec3 reported) {
        if (player.isBedrockMovement()
                || result.isTeleport()
                || !player.checkManager.getCheck(VehicleOffset.class).shouldModifyPackets()) return null;
        SimulationContext context = result.getSimulationContext();
        // ServerboundMoveVehiclePacket#fromEntity reports the target of the server's path while the vehicle follows one.
        Vec3 end = reportsPathTarget(vehicle, reported)
                ? vehicle.newPacketLocation.targetPosition()
                : context.getStart()
                        .add(result.getAcceptedClosestToTarget().multiply(context.getLastStuckSpeed()));
        if (end.distanceToSqr(reported) == 0.0D) return null;
        SimpleCollisionBox box = boxAt(context, reported);
        CompensatedWorld world = player.compensatedWorld;
        viewLevelOf(result, world);
        try {
            return entersCollider(player, vehicle, context, box, end) ? end : null;
        } finally {
            world.hideKeptFloor();
            world.setInFlightView(false);
            world.setClientOnlyView(false);
            world.setRestView(false);
            world.setServerStateView(false);
        }
    }

    /** Shows the blocks the accepted move was predicted with. */
    private static void viewLevelOf(PredictionResult result, CompensatedWorld world) {
        world.setInFlightView(result.isInFlightWorld());
        if (result.isKeptFloorWorld())
            world.showKeptFloor((int) result.getSimulationContext().getEnd().y);
        world.setClientOnlyView(result.isClientOnlyWorld() || result.isClientLevelEnd());
        world.setRestView(result.isClientRestWorld());
        world.setServerStateView(result.isServerStateWorld());
    }

    private static boolean entersCollider(
            CultPlayer player, PacketEntity vehicle, SimulationContext context, SimpleCollisionBox box, Vec3 end) {
        List<SimpleCollisionBox> colliders = new ArrayList<>();
        Collisions.getCollisionBoxes(
                player, box, colliders, false, context.getStart().y, JavaCollisionState.of(player, vehicle, 0));
        if (colliders.isEmpty()) return false;
        SimpleCollisionBox own = boxAt(context, end);
        List<SimpleCollisionBox> parts = new ArrayList<>();
        box.expand(NEARER);
        PacketWorldBorder border = player.checkManager.getWorldBorder();
        for (int i = 0, size = colliders.size(); i < size; i++) {
            SimpleCollisionBox collider = colliders.get(i);
            if (collider.minY == Double.NEGATIVE_INFINITY
                    && (border.holdsClockLerp() || !border.everyBorderHasWall(collider))) continue;
            if (!collider.isIntersected(box) || isMovingBlock(player, collider)) continue;
            parts.clear();
            collider.downCast(parts);
            for (int j = 0, count = parts.size(); j < count; j++) {
                SimpleCollisionBox part = parts.get(j);
                if (part.isIntersected(box) && !part.isIntersected(own)) return true;
            }
        }
        return false;
    }

    private static boolean reportsPathTarget(PacketEntity vehicle, Vec3 reported) {
        var path = vehicle.newPacketLocation;
        return path != null
                && path.hasActiveInterpolationTarget()
                && reported.distanceToSqr(path.targetPosition()) < 1.0E-12D;
    }

    /** Whether a piston moves a block where {@code collider} is: PistonMovingBlockEntity can leave an entity inside. */
    private static boolean isMovingBlock(CultPlayer player, SimpleCollisionBox collider) {
        if (collider.minY == Double.NEGATIVE_INFINITY) return false;
        for (int x = (int) Math.floor(collider.minX); x <= (int) Math.floor(collider.maxX); x++)
            for (int y = (int) Math.floor(collider.minY); y <= (int) Math.floor(collider.maxY); y++)
                for (int z = (int) Math.floor(collider.minZ); z <= (int) Math.floor(collider.maxZ); z++)
                    if (BlockIds.is(player.compensatedWorld.getBlockStateIdAt(x, y, z), BlockIds.MOVING_PISTON))
                        return true;
        return false;
    }

    /** The box Entity#move moved: a camel's in the pose it travelled in. */
    private static SimpleCollisionBox boxAt(SimulationContext context, Vec3 at) {
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                at.x, at.y, at.z, context.getMaxWidth(), context.getMaxHeight());
    }
}
