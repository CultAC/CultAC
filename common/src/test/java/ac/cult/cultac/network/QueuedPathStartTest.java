package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * SteppedInterpolationHandler, from 26.3, queues one step for a move of a living entity that stands, wherever that is.
 * Over x = 0 or z = 0 the middle of a box rounds to another place than the one the box was built from.
 */
class QueuedPathStartTest {
    private static final int PLACES = 200;

    /** Placed by its rider's move or a snap before the server moves it. */
    @ParameterizedTest
    @CsvSource({"V_26_3, pig", "V_26_3, horse", "V_26_3, cow", "V_26_4, pig", "V_26_4, horse", "V_26_4, cow"})
    void aPlacedEntityFollowsOneStep(ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var entity = spawn(f, 100, type, new Vec3(0.5, FLOOR_Y, 0.5));
            for (int i = -PLACES; i <= PLACES; i++) {
                Vec3 at = place(i);
                entity.setPositionRaw(
                        GetBoundingBox.getPacketEntityBoundingBox(f.player, at.x, at.y, at.z, entity), 0, 0);
                assertOneStep(f, entity, at);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V_26_3, pig", "V_26_3, horse", "V_26_3, cow", "V_26_4, pig", "V_26_4, horse", "V_26_4, cow"})
    void aSpawnedEntityFollowsOneStep(ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            for (int i = -PLACES; i <= PLACES; i++) {
                assertOneStep(f, spawn(f, 1000 + i, type, place(i)), place(i));
            }
        }
    }

    private static Vec3 place(int i) {
        return new Vec3(i * 0.0037, FLOOR_Y, i * 0.0061);
    }

    private static PacketEntity spawn(JavaTickFixture f, int id, String type, Vec3 at) {
        f.addEntity(id, "minecraft:" + type, at);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f.player.compensatedEntities.getEntity(id);
    }

    private static void assertOneStep(JavaTickFixture f, PacketEntity entity, Vec3 at) {
        assertEquals(0, entity.newPacketLocation.remainingPathTicks(), "standing at " + at);
        Vec3 to = at.add(0.25, 0, 0.25);
        entity.onPositionPath(EntityPositionPath.linear(to), true, true, 0, 0, f.player);
        assertEquals(3, entity.newPacketLocation.remainingPathTicks(), "moved from " + at);
        // A new target gives a 26.4 path three ticks whatever it still held, so a step too many shows in its place.
        Vec3 next = entity.newPacketLocation.nextSteppedTransform().position();
        assertEquals(0, next.distanceTo(at.lerp(to, 1.0F / 3.0F)), 1.0E-9, "first step from " + at);
    }
}
