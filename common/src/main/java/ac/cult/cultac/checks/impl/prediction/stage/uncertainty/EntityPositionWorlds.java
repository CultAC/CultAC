package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.VerticalAnalyzer;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * The entity colliders Entity#canCollideWith admits for a Java move of the player or of a living ridden vehicle: boats,
 * living shulkers, and the happy ghasts HappyGhast#canBeCollidedWith admits. A boat's move uses
 * AbstractBoat#canCollideWith, which also admits pushable entities. Entity#collide collides with each entity at the one
 * position the client holds it, as its bounding box (EntityGetter#getEntityCollisions, EntityGetter.java:54-69), so
 * each world holds one possible box of each such entity that may lie in the move's region, and no box for an entity
 * the client may hold outside it.
 */
public final class EntityPositionWorlds {
    public static final int MAX_POSITION_SETS = 16;

    private EntityPositionWorlds() {}

    /**
     * The colliders of each world for a move within {@code region}: one empty world when no entity may lie in it, or
     * null where the worlds do not decide the move.
     */
    public static @Nullable List<List<SimpleCollisionBox>> of(
            CultPlayer player, SimulationContext context, Vec3 playerPos, SimpleCollisionBox region) {
        PacketEntity vehicle = context.getVehicle();
        if (player.isBedrockMovement() || vehicle != null && vehicle.isBoat()) return null;
        List<SimpleCollisionBox> dynamicBlocks = new ArrayList<>();
        UnknownCollisionProvider.addDynamicBlockUnknownCollisions(player, context, region, dynamicBlocks);
        if (!dynamicBlocks.isEmpty()) return null;

        CompensatedEntities entities = player.compensatedEntities;
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        PacketEntity rootOfSelf = vehicle != null ? entities.rootOfSelf() : null;
        SimpleCollisionBox envelope = new SimpleCollisionBox();
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        List<List<SimpleCollisionBox>> choices = new ArrayList<>();
        int worlds = 1;
        List<PacketEntity> candidates = entities.unknownCollisionCandidates();
        for (int e = 0, size = candidates.size(); e < size; e++) {
            PacketEntity entity = candidates.get(e);
            if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) {
                if (vehicle == null
                        && entities.cartBoatCollision(entity, envelope, scratch)
                        && envelope.isIntersected(region)) {
                    choices.add(List.of(envelope.copy()));
                }
                continue;
            }
            if (vehicle != null && entities.sharesRootVehicleWithSelf(entity, rootOfSelf)) continue;
            if (!UnknownCollisionProvider.collidesAtPossiblePositions(
                    player, vehicle, playerPos, entity, envelope, scratch)) {
                continue;
            }
            SimpleCollisionBox stepped = boxAfterItsTick(player, vehicle, entity);
            if (!boundingBox(
                            player,
                            entity,
                            stepped != null
                                    ? envelope.set(stepped)
                                    : entity.getPossibleMovementCollisionBoxes(envelope, scratch))
                    .isIntersected(region)) {
                continue;
            }
            List<SimpleCollisionBox> boxes = new ArrayList<>();
            boolean outside = false;
            int count = stepped != null ? 1 : entity.possibleMovementCollisionBoxCandidateCount();
            for (int i = 0; i < count; i++) {
                SimpleCollisionBox box = boundingBox(
                        player,
                        entity,
                        stepped != null
                                ? scratch.set(stepped)
                                : entity.possibleMovementCollisionBoxCandidate(i, scratch));
                if (!box.isIntersected(region)) {
                    outside = true;
                } else if (!containsBox(boxes, box)) {
                    boxes.add(box.copy());
                }
            }
            if (boxes.isEmpty()) continue;
            if (outside) boxes.add(null);
            worlds *= boxes.size();
            if (worlds > MAX_POSITION_SETS) return null;
            choices.add(boxes);
        }

        List<List<SimpleCollisionBox>> result = new ArrayList<>(worlds);
        for (int w = 0; w < worlds; w++) {
            List<SimpleCollisionBox> world = new ArrayList<>(choices.size());
            int digits = w;
            for (int e = 0; e < choices.size(); e++) {
                List<SimpleCollisionBox> boxes = choices.get(e);
                SimpleCollisionBox box = boxes.get(digits % boxes.size());
                digits /= boxes.size();
                if (box != null) world.add(box);
            }
            result.add(world);
        }
        return result;
    }

    /**
     * The entities AbstractBoat#canVehicleCollide may admit: Entity#canBeCollidedWith holds for boats and shulkers,
     * Entity#isPushable for minecarts and, by its state, every living entity but bats and armor stands.
     */
    public static boolean boatMayCollideWith(PacketEntity entity) {
        return entity.isBoat()
                || entity.isMinecart()
                || entity.isLivingEntity()
                        && entity.type != EntityTypeIds.BAT
                        && entity.type != EntityTypeIds.ARMOR_STAND;
    }

    /**
     * Whether EntityGetter#getEntityCollisions finds an entity for the ridden boat in {@code box}. TRUE only for a boat
     * or minecart, which no state of its own keeps from colliding, whose box is certain and lies there both before and
     * after its own tick; UNKNOWN for any other entity that may lie there.
     */
    static DesyncStatus boatMeetsEntity(CultPlayer player, SimpleCollisionBox box) {
        if (player.isBedrockMovement()) return DesyncStatus.FALSE;
        CompensatedEntities entities = player.compensatedEntities;
        PacketEntity rootOfSelf = entities.rootOfSelf();
        // getEntityCollisions inflates the box by 1.0E-7, which isIntersected takes off again.
        SimpleCollisionBox query = box.copy().expand(2.0D * SimpleCollisionBox.COLLISION_EPSILON);
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        DesyncStatus meets = DesyncStatus.FALSE;
        for (PacketEntity entity : entities.entityMap.values()) {
            if (!boatMayCollideWith(entity) || entities.sharesRootVehicleWithSelf(entity, rootOfSelf)) continue;
            if (entities.isUntrackedRider(entity)) {
                SimpleCollisionBox seat = entities.untrackedRiderPushBox(entity);
                if (seat == null || boundingBox(player, entity, seat).isIntersected(query)) {
                    meets = DesyncStatus.UNKNOWN;
                }
                continue;
            }
            Vec3 after = entity.exactPositionAfterClientTick(player);
            boolean certain = (entity.isBoat() || entity.isMinecart())
                    && after != null
                    && entity.hasCertainBox(player.lastTransactionReceived.get());
            boolean inside = false;
            boolean outside = false;
            if (after != null) {
                SimpleCollisionBox stepped =
                        GetBoundingBox.getPacketEntityBoundingBox(player, after.x, after.y, after.z, entity);
                if (boundingBox(player, entity, stepped).isIntersected(query)) inside = true;
                else outside = true;
            }
            for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
                SimpleCollisionBox held = entity.possibleMovementCollisionBoxCandidate(i, scratch);
                if (boundingBox(player, entity, held).isIntersected(query)) inside = true;
                else outside = true;
            }
            if (inside && !outside && certain) return DesyncStatus.TRUE;
            if (inside) meets = DesyncStatus.UNKNOWN;
        }
        return meets;
    }

    /** Whether a player on foot at {@code playerPos} may collide with an entity in {@code region}. */
    public static boolean mayMeetEntity(CultPlayer player, Vec3 playerPos, SimpleCollisionBox region) {
        CompensatedEntities entities = player.compensatedEntities;
        SimpleCollisionBox envelope = new SimpleCollisionBox();
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        for (PacketEntity entity : entities.unknownCollisionCandidates()) {
            if (entities.isUntrackedRider(entity)) {
                if (entities.cartBoatCollision(entity, envelope, scratch) && envelope.isIntersected(region)) return true;
                continue;
            }
            if (UnknownCollisionProvider.collidesAtPossiblePositions(
                            player, null, playerPos, entity, envelope, scratch)
                    && boundingBox(player, entity, entity.getPossibleMovementCollisionBoxes(envelope, scratch))
                            .isIntersected(region)) return true;
        }
        return false;
    }

    /**
     * The position box {@code entity} holds while the ridden root {@code vehicle} moves, when ClientLevel#tickEntities
     * ticks it earlier in the same tick: where that tick's interpolation step leaves it. Null for an entity that ticks
     * later or not at all, or whose step is not exact: it is where the last client tick left it.
     */
    public static @Nullable SimpleCollisionBox boxAfterItsTick(
            CultPlayer player, @Nullable PacketEntity vehicle, PacketEntity entity) {
        if (vehicle == null || player.isBedrockMovement() || entity.getRiding() != null) return null;
        CompensatedEntities entities = player.compensatedEntities;
        if (entities.clientTickOrder(entity) >= entities.clientTickOrder(vehicle) || !entities.takesTick(entity)) {
            return null;
        }
        Vec3 position = entity.exactPositionAfterClientTick(player);
        return position == null
                ? null
                : GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, entity);
    }

    /** Whether {@code box} may stand on an entity that collides with a player on foot at {@code playerPos}. */
    public static boolean mayStandOnEntity(CultPlayer player, Vec3 playerPos, SimpleCollisionBox box) {
        CompensatedEntities entities = player.compensatedEntities;
        SimpleCollisionBox envelope = new SimpleCollisionBox();
        SimpleCollisionBox scratch = new SimpleCollisionBox();
        for (PacketEntity entity : entities.unknownCollisionCandidates()) {
            if (entities.isUntrackedRider(entity)) {
                if (entities.cartBoatCollision(entity, envelope, scratch) && supports(envelope, box)) return true;
                continue;
            }
            if (!UnknownCollisionProvider.collidesAtPossiblePositions(
                    player, null, playerPos, entity, envelope, scratch)) continue;
            for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
                SimpleCollisionBox below =
                        boundingBox(player, entity, entity.possibleMovementCollisionBoxCandidate(i, scratch));
                if (supports(below, box)) return true;
            }
        }
        return false;
    }

    private static boolean supports(SimpleCollisionBox below, SimpleCollisionBox box) {
        return Math.abs(below.maxY - box.minY) <= VerticalAnalyzer.ALLOWED_OFFSET
                && below.minX < box.maxX
                && below.maxX > box.minX
                && below.minZ < box.maxZ
                && below.maxZ > box.minZ;
    }

    /**
     * Raises {@code region}, the move Entity#collide sweeps, to the region whose entities it collides with: up to
     * maxUpStep above the move (26.3, Entity.java:1323), or along the move only for a Java client before 26.3 (26.2,
     * Entity.java:1276). The step collides with the same entities.
     */
    public static SimpleCollisionBox withStepEntities(CultPlayer player, SimpleCollisionBox region) {
        if (player.isBedrockMovement() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            region.maxY += Math.max(0.0D, player.getMaxUpStep());
        }
        return region;
    }

    /** The bounding box of {@code entity} at {@code box}, one of its position boxes. */
    public static SimpleCollisionBox boundingBox(CultPlayer player, PacketEntity entity, SimpleCollisionBox box) {
        return entity instanceof PacketEntityShulker shulker
                ? shulker.boundingBox(box)
                : entity.atScale(player, box, player.compensatedEntities.scaleInSelfTick(entity));
    }

    /** Whether {@code worlds} is the one empty world. */
    public static boolean noEntities(List<List<SimpleCollisionBox>> worlds) {
        return worlds.size() == 1 && worlds.get(0).isEmpty();
    }

    private static boolean containsBox(List<SimpleCollisionBox> boxes, SimpleCollisionBox box) {
        for (int i = 0; i < boxes.size(); i++) {
            SimpleCollisionBox other = boxes.get(i);
            if (other.minX == box.minX
                    && other.minY == box.minY
                    && other.minZ == box.minZ
                    && other.maxX == box.maxX
                    && other.maxY == box.maxY
                    && other.maxZ == box.maxZ) {
                return true;
            }
        }
        return false;
    }
}
