package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Entity tracking and interpolation match the code they replace: tickClientEntities' root order against the
 * copy-filter-sort, ReachInterpolationData's kept movement bounds against a fresh computation, the target position
 * against the exact feet it was built from or else the copied target box, step queue copies, and fromProtocol against
 * its stream. Random streams of spawns, relative moves, position syncs, teleports, passengers, removals, partly
 * answered transactions, client ticks, tick order resets and level clears drive two fixtures: the reference always
 * takes the sort.
 */
class EntityTrackingParityTest {
    private static int sortedRoots;

    @Test
    void everyInterpolationWriteRenewsTheKeptBounds() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_26_3, ClientVersion.V_1_21_4)) {
            try (var f = new JavaTickFixture()) {
                CultPlayer player = f.player;
                JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", version);
                CompensatedEntities entities = player.compensatedEntities;
                int[] types = {EntityTypeIds.ZOMBIE, EntityTypeIds.OAK_BOAT, EntityTypeIds.ARMOR_STAND};
                for (int t = 0; t < types.length; t++)
                    entities.addEntity(10 + t, types[t], new Vec3(t * 2 + 0.5, 64, 2.5), 0, 0, 0);
                Random random = new Random(version.ordinal());
                for (int run = 0; run < 60; run++) {
                    PacketEntity entity = entities.getEntity(10 + random.nextInt(types.length));
                    SimpleCollisionBox start = box(player, entity, random);
                    Vec3 target = feet(box(player, entity, random));
                    float yaw = entity.clientPhysicalYaw, pitch = entity.clientPhysicalPitch;
                    var data = new ReachInterpolationData(
                            player, start, target.x, target.y, target.z, yaw, pitch, yaw, pitch, entity);
                    String where = version + " " + entity.type + " run " + run;
                    checkKeptBounds(data, where);
                    for (int op = 0; op < 40; op++) {
                        mutate(player, entity, data, random);
                        checkKeptBounds(data, where + " op " + op);
                    }
                }
            }
        }
    }

    private static SimpleCollisionBox box(CultPlayer player, PacketEntity entity, Random random) {
        return GetBoundingBox.getPacketEntityBoundingBox(
                player, coordinate(random, -4), 64 + coordinate(random, 0), coordinate(random, -4), entity);
    }

    // Half the coordinates have no short binary fraction, so box arithmetic rounds.
    private static double coordinate(Random random, double offset) {
        return offset + (random.nextBoolean() ? random.nextInt(65) / 8.0 : random.nextDouble() * 8);
    }

    private static Vec3 feet(SimpleCollisionBox box) {
        return new Vec3((box.minX + box.maxX) / 2.0D, box.minY, (box.minZ + box.maxZ) / 2.0D);
    }

    /** One call of a public ReachInterpolationData method that writes its state. */
    private static void mutate(CultPlayer player, PacketEntity entity, ReachInterpolationData data, Random random) {
        float yaw = random.nextInt(360) - 180;
        float pitch = random.nextInt(60) - 30;
        Vec3 movement =
                new Vec3(random.nextInt(9) / 8.0 - 0.5, random.nextInt(5) / 8.0 - 0.25, random.nextInt(9) / 8.0 - 0.5);
        switch (random.nextInt(11)) {
            case 0 -> {
                if (!data.usesSteppedInterpolation()) return;
                EntityPositionPath path = random.nextBoolean()
                        ? EntityPositionPath.linear(feet(box(player, entity, random)))
                        : new EntityPositionPath(
                                feet(box(player, entity, random)),
                                List.of(
                                        new EntityPositionPath.Step(feet(box(player, entity, random)), 1),
                                        new EntityPositionPath.Step(feet(box(player, entity, random)), 2)));
                if (random.nextBoolean())
                    data.setPhysicalBeforePathAppend(path, yaw, pitch, feet(box(player, entity, random)), yaw, pitch);
                data.appendPath(path, yaw, pitch);
            }
            case 1 -> data.setExactMovementLocation(box(player, entity, random));
            case 2 -> data.shiftTargetIfCollisionFree(player, movement);
            case 3 -> data.shiftRootVehicleTargetIfCollisionFree(player, entity, movement);
            case 4 -> data.shiftTargetRotationByPhysical(yaw, pitch);
            case 5 -> data.setExactRotation(yaw, pitch);
            case 6 -> data.setCurrentAndTargetRotation(yaw, pitch);
            case 7 -> data.updatePossibleStartingLocation(box(player, entity, random));
            case 8 -> data.tickMovement(random.nextBoolean());
            case 9 -> {
                if (!data.usesSteppedInterpolation()) return;
                data.setPhysicalBeforePathAppend(
                        EntityPositionPath.linear(feet(box(player, entity, random))),
                        yaw,
                        pitch,
                        feet(box(player, entity, random)),
                        yaw,
                        pitch);
            }
            default ->
                checkKeptBounds(data.copyAdvancedForClientTick(random.nextBoolean()), "copy");
        }
    }

    private static void checkKeptBounds(ReachInterpolationData data, String where) {
        ReachInterpolationData fresh = fresh(data);
        String kept = bits(data.getPossibleMovementLocationCombined(new SimpleCollisionBox()));
        assertEquals(bits(fresh.getPossibleMovementLocationCombined(new SimpleCollisionBox())), kept, where);
        assertEquals(kept, bits(data.getPossibleMovementLocationCombined(new SimpleCollisionBox())), where);
    }

    @Test
    void selfTiedWithAnEntityTicksAfterIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedEntities entities = f.player.compensatedEntities;
            for (int id = 10; id < 14; id++)
                entities.addEntity(id, EntityTypeIds.ZOMBIE, new Vec3(id - 10, 64, 2), 0, 0, 0);
            entities.resetClientTickOrder();
            entities.appendSelfToClientTickOrder();
            assertEquals(1L, entities.getSelf().getClientTickOrder());
            List<PacketEntity> roots = rootsInAddOrder(entities);
            assertNotNull(roots);
            assertEquals(sortedRoots(entities), roots);
            assertSame(entities.getSelf(), roots.get(1));
        }
    }

    @Test
    void theAddOrderIsRecheckedAfterEveryMapWrite() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedEntities entities = f.player.compensatedEntities;
            for (int id = 10; id < 14; id++)
                entities.addEntity(id, EntityTypeIds.ZOMBIE, new Vec3(id - 10, 64, 2), 0, 0, 0);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            PacketEntity kept = entities.getEntity(11);
            entities.entityMap.put(11, new PacketEntity(EntityTypeIds.PIG, 40));
            assertNull(rootsInAddOrder(entities));
            assertNull(rootsInAddOrder(entities));
            entities.entityMap.put(11, kept);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            entities.removeEntity(12);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            entities.addEntity(12, EntityTypeIds.PIG, new Vec3(3, 64, 5), 0, 0, 0);
            entities.addEntity(13, EntityTypeIds.PIG, new Vec3(4, 64, 5), 0, 0, 0);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            entities.removeEntity(99);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            entities.clearEntityMap();
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
            entities.addEntity(20, EntityTypeIds.PIG, new Vec3(1, 64, 4), 0, 0, 0);
            assertEquals(sortedRoots(entities), rootsInAddOrder(entities));
        }
    }

    private static double coordinate(Random random) {
        return switch (random.nextInt(6)) {
            case 0 -> -0.0D;
            case 1 -> random.nextInt(2_000_000) - 1_000_000;
            case 2 -> Double.longBitsToDouble(random.nextLong());
            default -> random.nextDouble() * 200 - 100;
        };
    }

    /** CompensatedEntities#tickClientEntities' roots before the add order. */
    private static List<PacketEntity> sortedRoots(CompensatedEntities entities) {
        var roots = new ArrayList<>(entities.entityMap.values());
        roots.add(entities.getSelf());
        roots.removeIf(entity -> entity.getRiding() != null || !entities.isTicking(entity));
        roots.sort(Comparator.comparingLong(PacketEntity::getClientTickOrder));
        return roots;
    }

    private static String bits(Vec3 v) {
        if (v == null) return "null";
        return Long.toHexString(Double.doubleToRawLongBits(v.x)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(v.y)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(v.z));
    }

    private static String bits(SimpleCollisionBox box) {
        return "[" + Long.toHexString(Double.doubleToRawLongBits(box.minX)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(box.minY)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(box.minZ)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(box.maxX)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(box.maxY)) + ","
                + Long.toHexString(Double.doubleToRawLongBits(box.maxZ)) + "," + box.isFullBlock() + "]";
    }

    @SuppressWarnings("unchecked")
    private static List<PacketEntity> rootsInAddOrder(CompensatedEntities entities) throws Exception {
        Method method = CompensatedEntities.class.getDeclaredMethod("rootsInAddOrder");
        method.setAccessible(true);
        return (List<PacketEntity>) method.invoke(entities);
    }

    /** A copy of data that computes its movement bounds from the same inputs at its first read. */
    private static ReachInterpolationData fresh(ReachInterpolationData data) {
        ReachInterpolationData copy = data.copy();
        try {
            Field field = ReachInterpolationData.class.getDeclaredField("boundsValid");
            field.setAccessible(true);
            field.setBoolean(copy, false);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return copy;
    }

    private static Object field(ReachInterpolationData data, String name) throws Exception {
        Field field = ReachInterpolationData.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(data);
    }
}
