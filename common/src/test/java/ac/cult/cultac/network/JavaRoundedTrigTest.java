package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.math.OptifineFastMath;
import ac.cult.cultac.utils.math.TrigHandler;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import org.junit.jupiter.api.Test;

/** Mth#sin and Mth#cos round their table index, mirror negative angles and pin the quadrants from 26.4. */
class JavaRoundedTrigTest {
    private static final float RADIANS = (float) Math.PI / 180F;
    private static final int CAMEL = 91;

    @Test
    void aTwentySixFourClientReadsTheRoundedTable() {
        ClientVersion version = ClientVersion.V_26_4;
        assertBits(-0x1.1c2a8cp-1F, VanillaMath.sin(version, -33.713F * RADIANS));
        assertBits(0x1.a9e73cp-1F, VanillaMath.cos(version, -33.713F * RADIANS));
        assertBits(0x1.f27adp-2F, VanillaMath.sin(version, 29.13F * RADIANS));
        assertBits(0x1.bf3d68p-1F, VanillaMath.cos(version, 29.13F * RADIANS));
        assertBits(0x1.921fb6p-13F, VanillaMath.sin(version, 0.01F * RADIANS));
        assertBits(0x1.6a09e6p-1F, VanillaMath.cos(version, -45.0F * RADIANS));
        assertBits(0.0F, VanillaMath.cos(version, 90.0F * RADIANS));
        assertBits(0.0F, VanillaMath.sin(version, 180.0F * RADIANS));
        assertBits(-0.0F, VanillaMath.sin(version, -180.0F * RADIANS));
        assertBits(0.0F, VanillaMath.sin(version, -0.0F));
        assertBits(-0.0F, VanillaMath.sin(version, Float.NaN));
    }

    @Test
    void olderClientsKeepTheTruncatedTable() {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            assertBits(-0x1.1c2a8cp-1F, VanillaMath.sin(version, -33.713F * RADIANS));
            assertBits(0x1.a9e042p-1F, VanillaMath.cos(version, -33.713F * RADIANS));
            assertBits(0x1.f264dcp-2F, VanillaMath.sin(version, 29.13F * RADIANS));
            assertBits(0x1.bf4386p-1F, VanillaMath.cos(version, 29.13F * RADIANS));
            assertBits(0x1.921fb6p-14F, VanillaMath.sin(version, 0.01F * RADIANS));
            assertBits(0x1.6a0104p-1F, VanillaMath.cos(version, -45.0F * RADIANS));
            assertBits(0x1.1a6264p-53F, VanillaMath.cos(version, 90.0F * RADIANS));
            assertBits(0x1.1a6264p-53F, VanillaMath.sin(version, 180.0F * RADIANS));
            assertBits(0x1.1a6264p-53F, VanillaMath.sin(version, -180.0F * RADIANS));
        }
    }

    @Test
    void theVanillaProfileFollowsTheClientAndTheFastProfileDoesNot() {
        float angle = 29.13F * RADIANS;
        TrigHandler rounded = trig(ClientVersion.V_26_4), truncated = trig(ClientVersion.V_26_3);
        assertTrue(rounded.roundsMth());
        assertFalse(truncated.roundsMth());
        assertBits(0x1.f27adp-2F, rounded.clientSin(angle));
        assertBits(0x1.bf3d68p-1F, rounded.clientCos(angle));
        assertBits(0x1.f264dcp-2F, truncated.clientSin(angle));
        assertBits(0x1.bf4386p-1F, truncated.clientCos(angle));
        rounded.toggleShitMath();
        truncated.toggleShitMath();
        assertBits(OptifineFastMath.sin(angle), rounded.clientSin(angle));
        assertBits(OptifineFastMath.cos(angle), rounded.clientCos(angle));
        assertBits(truncated.clientSin(angle), rounded.clientSin(angle));
        assertBits(truncated.clientCos(angle), rounded.clientCos(angle));
    }

    @Test
    void aRotatedVectorTurnsThroughTheClientsOwnTable() {
        // Vec3#xRot: (x, y cos + z sin, z cos - y sin). Vec3#yRot: (x cos + z sin, y, z cos - x sin).
        Vec3 forward = new Vec3(0, 0, 1);
        assertEquals(new Vec3(0, 0x1.f27adp-2F, 0x1.bf3d68p-1F), forward.xRot(29.13F * RADIANS, true));
        assertEquals(new Vec3(0, 0x1.f264dcp-2F, 0x1.bf4386p-1F), forward.xRot(29.13F * RADIANS, false));
        assertEquals(new Vec3(-0x1.1c2a8cp-1F, 0, 0x1.a9e73cp-1F), forward.yRot(-33.713F * RADIANS, true));
        assertEquals(new Vec3(-0x1.1c2a8cp-1F, 0, 0x1.a9e042p-1F), forward.yRot(-33.713F * RADIANS, false));
    }

    @Test
    void aTeleportRotatesItsDeltaThroughTheClientsOwnTable() {
        // PositionMoveRotation#calculateAbsolute: deltaMovement.xRot(pitch change).yRot(yaw change).
        Vec3 velocity = new Vec3(0.1, 0.2, 0.3);
        float pitch = (float) Math.toRadians(29.13F), yaw = (float) Math.toRadians(-33.713F);
        var flags = new RelativeFlag(RelativeFlag.ROTATE_DELTA.getMask()
                | RelativeFlag.DELTA_X.getMask()
                | RelativeFlag.DELTA_Y.getMask()
                | RelativeFlag.DELTA_Z.getMask());
        var teleport = new TeleportData(Vec3.ZERO, flags, Vec3.ZERO, 0, 0, -33.713F, 29.13F, 0.0F, 0.0F);
        assertEquals(velocity.xRot(pitch, false).yRot(yaw, false), teleport.applyToVelocity(velocity));
        teleport.setRoundedMth(true);
        assertEquals(velocity.xRot(pitch, true).yRot(yaw, true), teleport.applyToVelocity(velocity));
        assertEquals(
                velocity.xRot(pitch, true).yRot(yaw, true),
                teleport.copyWithLocation(Vec3.ZERO).applyToVelocity(velocity));
        assertNotEquals(velocity.xRot(pitch, true).yRot(yaw, true), velocity.xRot(pitch, false).yRot(yaw, false));
    }

    @Test
    void aRiderIsSeatedByTheClientsOwnTable() throws Exception {
        // Camel#getPassengerAttachmentPoint: (0, height, 0.5).yRot(-yaw) at yaw 33.713.
        Vec3 seat = camelSeat(ClientVersion.V_26_4);
        assertEquals(0.5D + 0.5D * -0x1.1c2a8cp-1F, seat.x);
        assertEquals(0.5D + 0.5D * 0x1.a9e73cp-1F, seat.z);
        Vec3 older = camelSeat(ClientVersion.V_26_3);
        assertEquals(0.5D + 0.5D * -0x1.1c2a8cp-1F, older.x);
        assertEquals(0.5D + 0.5D * 0x1.a9e042p-1F, older.z);
    }

    private static Vec3 camelSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, version)) {
            f.player.compensatedEntities.addEntity(CAMEL, EntityTypeIds.CAMEL, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
            var camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
            camel.interpYaw = camel.packetYaw = camel.clientPhysicalYaw = 33.713F;
            var box = new SimpleCollisionBox(0.0, FLOOR_Y, 0.0, 1.0, FLOOR_Y + 1.0, 1.0);
            return BoundingBoxSize.getRidingOffsetFromVehicle(
                    camel, f.player.compensatedEntities.getSelf(), f.player, box, 0, 1);
        }
    }

    private static TrigHandler trig(ClientVersion version) {
        CultPlayer player = mock(CultPlayer.class);
        when(player.getClientVersion()).thenReturn(version);
        return new TrigHandler(player);
    }

    private static void assertBits(float expected, float actual) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual), expected + " vs " + actual);
    }
}
