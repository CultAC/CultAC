package ac.cult.cultac.checks.impl.movement;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPositionWorlds;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.ArrayList;
import java.util.List;

/**
 * Whether Entity#collide gathers any collider for a locally controlled vehicle's move. Entity#collectCollidersIgnoringWorldBorder
 * adds the entity colliders of Level#getEntityCollisions, the world border's shape whenever
 * WorldBorder#isInsideCloseToBorder holds for {@code box.expandTowards(movement)}, and every block shape that
 * intersects that box; Shapes#collide returns 0 for an axis distance under 1.0E-7 whenever that list is not empty.
 */
final class VehicleColliderGather {
    // Entity#move sets the position only after a collided move longer than this.
    private static final double SHORTEST_CUT_MOVE_SQUARED = 1.0E-7D;

    private VehicleColliderGather() {}

    /**
     * TRUE when Entity#collide gathers a collider for every pre-collision movement in {@code movements}, FALSE when it
     * gathers none for any of them, UNKNOWN otherwise. Where the client {@link #mayLeaveBorderOut}, a border gather
     * counts only where {@link PacketWorldBorder#leavesRoundedBox} agrees.
     */
    static DesyncStatus gathers(CultPlayer player, PredictionResult result, SimpleCollisionBox movements) {
        boolean mayLeaveOut = mayLeaveBorderOut(player, result);
        Vec3 start = result.getSimulationContext().getStart();
        SimpleCollisionBox box = result.getSimulationContext().getFromActualPose();
        SimpleCollisionBox reach = box.copy()
                .expandToCoordinate(movements.minX, movements.minY, movements.minZ)
                .expandToCoordinate(movements.maxX, movements.maxY, movements.maxZ);
        // Every movement's expanded box contains the box expanded by the distance all of them share on each axis.
        double sharedX = shared(movements.minX, movements.maxX);
        double sharedY = shared(movements.minY, movements.maxY);
        double sharedZ = shared(movements.minZ, movements.maxZ);
        SimpleCollisionBox certain = box.copy().expandToCoordinate(sharedX, sharedY, sharedZ);
        PacketWorldBorder worldBorder = player.checkManager.getWorldBorder();
        DesyncStatus border = border(player, result, movements);
        if (border == DesyncStatus.TRUE
                && mayLeaveOut
                && worldBorder.leavesRoundedBox(box, certain, reach, box.copy().offset(result.getTarget()))
                        != DesyncStatus.TRUE) {
            border = DesyncStatus.UNKNOWN;
        }
        if (border == DesyncStatus.TRUE) return DesyncStatus.TRUE;

        boolean otherBlocks = mayHoldOtherBlocks(player, reach);
        if (!otherBlocks && hasBlockCollider(player, certain, start.y)) return DesyncStatus.TRUE;
        if (border == DesyncStatus.FALSE
                && !otherBlocks
                && !hasBlockCollider(player, reach, start.y)
                && !mayGatherEntity(player, result, reach)) {
            return DesyncStatus.FALSE;
        }
        return DesyncStatus.UNKNOWN;
    }

    /**
     * Whether the vehicle's border gather is read from the border's rounded box as well
     * ({@link PacketWorldBorder#leavesRoundedBox}).
     */
    private static boolean mayLeaveBorderOut(CultPlayer player, PredictionResult result) {
        PacketEntity vehicle = result.getSimulationContext().getVehicle();
        return vehicle != null
                && vehicle.isBoat()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /** Whether Entity#collide gathers the border for every movement in {@code movements}, for none, or either. */
    private static DesyncStatus border(CultPlayer player, PredictionResult result, SimpleCollisionBox movements) {
        Vec3 start = result.getSimulationContext().getStart();
        SimpleCollisionBox box = result.getSimulationContext().getFromActualPose();
        return player.checkManager
                .getWorldBorder()
                .isInsideCloseToBorder(start.x, start.z, bbMax(box, 0.0D, 0.0D, 0.0D, 0.0D), bbMax(box, movements));
    }

    /**
     * {@link #border} for a client that {@link #mayLeaveBorderOut} and collects no block the engine is sure of, else
     * FALSE.
     */
    static DesyncStatus borderAlone(CultPlayer player, PredictionResult result, SimpleCollisionBox movements) {
        if (!mayLeaveBorderOut(player, result)) return DesyncStatus.FALSE;
        DesyncStatus border = border(player, result, movements);
        if (border == DesyncStatus.FALSE) return DesyncStatus.FALSE;
        SimpleCollisionBox certain = result.getSimulationContext()
                .getFromActualPose()
                .copy()
                .expandToCoordinate(
                        shared(movements.minX, movements.maxX),
                        shared(movements.minY, movements.maxY),
                        shared(movements.minZ, movements.maxZ));
        double bottom = result.getSimulationContext().getStart().y;
        return hasBlockCollider(player, certain, bottom) ? DesyncStatus.FALSE : border;
    }

    /**
     * The largest WorldBorder#isInsideCloseToBorder bbMax of {@code box.expandTowards(x, 0, z)} for x and z at these
     * ends; AABB#getXsize and getZsize grow with the distance on either side.
     */
    private static double bbMax(SimpleCollisionBox box, double minX, double maxX, double minZ, double maxZ) {
        double xSize = Math.max(sizeTowards(box.minX, box.maxX, minX), sizeTowards(box.minX, box.maxX, maxX));
        double zSize = Math.max(sizeTowards(box.minZ, box.maxZ, minZ), sizeTowards(box.minZ, box.maxZ, maxZ));
        return Math.max(Math.max(xSize, zSize), 1.0D);
    }

    /** The largest bbMax of any movement in {@code movements}. */
    private static double bbMax(SimpleCollisionBox box, SimpleCollisionBox movements) {
        return bbMax(box, movements.minX, movements.maxX, movements.minZ, movements.maxZ);
    }

    /** The distance every movement from {@code min} to {@code max} on one axis moves at least, signed; 0 if none. */
    private static double shared(double min, double max) {
        return min > 0.0D ? min : max < 0.0D ? max : 0.0D;
    }

    /** AABB#expandTowards then getXsize, or getZsize, along one horizontal axis. */
    private static double sizeTowards(double min, double max, double distance) {
        return distance < 0.0D ? max - (min + distance) : (max + distance) - min;
    }

    /** Whether a block shape the engine knows strictly intersects {@code query}, as BlockCollisions gathers it. */
    private static boolean hasBlockCollider(CultPlayer player, SimpleCollisionBox query, double entityBottom) {
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        int listMark = pool.markLists();
        try {
            List<SimpleCollisionBox> colliders = pool.list();
            Collisions.getCollisionBoxes(player, query, colliders, false, entityBottom, pool);
            for (int i = 0, size = colliders.size(); i < size; i++) {
                // The border planes span every height; block shapes never do.
                if (colliders.get(i).minY != Double.NEGATIVE_INFINITY) return true;
            }
            return false;
        } finally {
            pool.releaseLists(listMark);
            pool.release(mark);
        }
    }

    /** Whether a block in {@code query} has a change the client has not confirmed, or lies in an unloaded chunk. */
    private static boolean mayHoldOtherBlocks(CultPlayer player, SimpleCollisionBox query) {
        CompensatedWorld world = player.compensatedWorld;
        if (world.hasRecentClientCollisionChanges(query)) return true;
        List<SimpleCollisionBox> dynamic = new ArrayList<>();
        world.addDynamicBlockCollisionUncertaintyBoxes(query, dynamic);
        if (!dynamic.isEmpty()) return true;
        int minX = (int) Math.floor(query.minX) - 1;
        int minY = (int) Math.floor(query.minY) - 1;
        int minZ = (int) Math.floor(query.minZ) - 1;
        int maxX = (int) Math.floor(query.maxX) + 1;
        int maxY = (int) Math.floor(query.maxY) + 1;
        int maxZ = (int) Math.floor(query.maxZ) + 1;
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) return true;
            }
        }
        if (!world.hasPendingBlockPredictions()) return false;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (world.hasPendingBlockPrediction(new BlockPos(x, y, z))) return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether Entity#collide may stop the ridden boat's descent on top of an entity AbstractBoat#canVehicleCollide
     * admits. Shapes#collide meets it on the y axis first, at the ridden boat's starting x and z.
     */
    static boolean mayLandOnEntity(CultPlayer player, PredictionResult result) {
        double landing = result.getTarget().y;
        for (PredictionResult reality : result.getRealities()) {
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (valid.minY < Math.min(landing, 0.0D)) return mayStopAtEntity(player, result, false);
        }
        return false;
    }

    /** {@link #mayLandOnEntity} for a rise that ends under such an entity, which leaves the boat no vertical speed. */
    static boolean mayRiseToEntity(CultPlayer player, PredictionResult result) {
        double rise = result.getTarget().y;
        if (rise < 0.0D) return false;
        for (PredictionResult reality : result.getRealities()) {
            SimpleCollisionBox valid = reality.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
            if (valid.maxY > rise) return mayStopAtEntity(player, result, true);
        }
        return false;
    }

    private static boolean mayStopAtEntity(CultPlayer player, PredictionResult result, boolean above) {
        double stop = result.getTarget().y;
        boolean still = result.getTarget().lengthSqr() == 0.0D;
        CompensatedEntities entities = player.compensatedEntities;
        SimpleCollisionBox box = result.getSimulationContext().getFromActualPose();
        PacketEntity vehicle = result.getSimulationContext().getVehicle();
        PacketEntity rootOfSelf = entities.rootOfSelf();
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        for (PacketEntity entity : entities.entityMap.values()) {
            if (!EntityPositionWorlds.boatMayCollideWith(entity)
                    || entities.sharesRootVehicleWithSelf(entity, rootOfSelf)) continue;
            if (entities.isUntrackedRider(entity)) {
                for (SimpleCollisionBox seat : seats(player, vehicle, entity)) {
                    if (stops(EntityPositionWorlds.boundingBox(player, entity, seat), box, stop, still, above)) {
                        return true;
                    }
                }
                continue;
            }
            // An entity that ticks before the ridden boat has stepped when the boat moves.
            SimpleCollisionBox stepped = EntityPositionWorlds.boxAfterItsTick(player, vehicle, entity);
            int count = stepped != null ? 1 : entity.possibleMovementCollisionBoxCandidateCount();
            for (int i = 0; i < count; i++) {
                SimpleCollisionBox other = EntityPositionWorlds.boundingBox(
                        player,
                        entity,
                        stepped != null
                                ? scratch.set(stepped)
                                : entity.possibleMovementCollisionBoxCandidate(i, scratch));
                if (stops(other, box, stop, still, above)) return true;
            }
        }
        return false;
    }

    /** Where untracked {@code rider} may sit while {@code vehicle} moves: Entity#rideTick seats it in its root's tick. */
    private static List<SimpleCollisionBox> seats(CultPlayer player, PacketEntity vehicle, PacketEntity rider) {
        if (rider.heldSeat != null) return List.of(rider.heldSeat.box().copy());
        PacketEntity root = rider;
        for (int hops = 0; root.getRiding() != null; hops++) {
            // A riding cycle has no root and is never ticked.
            if (hops > player.compensatedEntities.entityMap.size()) return List.of();
            root = root.getRiding();
        }
        // The seat follows the centre and the feet of the box that holds every place of the root.
        SimpleCollisionBox seat = player.compensatedEntities.currentMovementBox(rider);
        SimpleCollisionBox all = root.getPossibleMovementCollisionBoxes();
        SimpleCollisionBox stepped = EntityPositionWorlds.boxAfterItsTick(player, vehicle, root);
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        List<SimpleCollisionBox> seats = new ArrayList<>();
        for (int i = 0, count = stepped != null ? 1 : root.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
            SimpleCollisionBox at = stepped != null ? stepped : root.possibleMovementCollisionBoxCandidate(i, scratch);
            seats.add(seat.copy()
                    .offset(
                            (at.minX + at.maxX - all.minX - all.maxX) / 2.0D,
                            at.minY - all.minY,
                            (at.minZ + at.maxZ - all.minZ - all.maxZ) / 2.0D));
        }
        return seats;
    }

    /**
     * Whether the top of {@code other} ends the descent of {@code box}, or its bottom the rise, after {@code stop}.
     * Entity#move leaves the position alone when that cut move is at most 1.0E-7 long squared, so a boat that did not
     * move may be that far from it.
     */
    private static boolean stops(
            SimpleCollisionBox other, SimpleCollisionBox box, double stop, boolean still, boolean above) {
        double epsilon = SimpleCollisionBox.COLLISION_EPSILON;
        double distance = above ? other.minY - box.maxY : other.maxY - box.minY;
        return other.maxX - epsilon > box.minX
                && other.minX + epsilon < box.maxX
                && other.maxZ - epsilon > box.minZ
                && other.minZ + epsilon < box.maxZ
                && (above ? distance > -epsilon : distance < epsilon)
                && (Math.abs(distance - stop) < epsilon || still && distance * distance <= SHORTEST_CUT_MOVE_SQUARED);
    }

    /**
     * Whether a bubble column lies within a block of the vehicle's box: AbstractBoat#tickBubbleColumn and
     * BubbleColumnBlock#entityInside change the vertical deltaMovement after Entity#move.
     */
    static boolean nearBubbleColumn(CultPlayer player, PredictionResult result) {
        SimpleCollisionBox box =
                result.getSimulationContext().getFromActualPose().expand(1.0D);
        for (int x = (int) Math.floor(box.minX); x <= (int) Math.floor(box.maxX); x++) {
            for (int y = (int) Math.floor(box.minY); y <= (int) Math.floor(box.maxY); y++) {
                for (int z = (int) Math.floor(box.minZ); z <= (int) Math.floor(box.maxZ); z++) {
                    if (BlockIds.is(player.compensatedWorld.getBlockStateIdAt(x, y, z), BlockIds.BUBBLE_COLUMN)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Whether an entity's possible box comes near {@code reach} raised by the vehicle's step height, the box
     * Level#getEntityCollisions searches; the vehicle's own passengers are never gathered.
     */
    private static boolean mayGatherEntity(CultPlayer player, PredictionResult result, SimpleCollisionBox reach) {
        CompensatedEntities entities = player.compensatedEntities;
        SimpleCollisionBox query = reach.copy()
                .expandToCoordinate(0.0D, result.getInitialStartingVel().maxUpStep(player), 0.0D);
        PacketEntity rootOfSelf = entities.rootOfSelf();
        SimpleCollisionBox entityBox = new SimpleCollisionBox();
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        for (PacketEntity entity : entities.entityMap.values()) {
            if (entities.isUntrackedRider(entity)) continue;
            if (entities.sharesRootVehicleWithSelf(entity, rootOfSelf)) continue;
            SimpleCollisionBox possible =
                    entity.toBoundingBox(player, entity.getPossibleCollisionBoxes(entityBox, scratch));
            if (possible.expand(2.0D).isIntersected(query)) return true;
        }
        return false;
    }
}
