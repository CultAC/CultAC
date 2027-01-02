package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Sizes that differ between clients (EntityType, AgeableMob BABY_DIMENSIONS) or follow an entity's synced data. */
class MobSizeTest {
    private static final int MOB = 71;
    private static final Vec3 AT = new Vec3(2.5, FLOOR_Y, 2.5);

    private static PacketEntity add(JavaTickFixture f, String type) {
        f.player.compensatedEntities.addEntity(
                MOB, EntityTypes.defaults().byKey("minecraft:" + type).id(), AT, 0, 0, 0);
        return f.player.compensatedEntities.getEntity(MOB);
    }

    private static void assertSize(ClientVersion version, String type, boolean baby, float width, float height)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PacketEntity mob = add(f, type);
            mob.isBaby = baby;
            assertEquals(width, BoundingBoxSize.getWidth(f.player, mob), 1e-6F, version + " " + type);
            assertEquals(height, BoundingBoxSize.getHeight(f.player, mob), 1e-6F, version + " " + type);
        }
    }

    @Test
    void aBeeShrankIn26Dot2() throws Exception {
        assertSize(ClientVersion.V_1_21_11, "bee", false, 0.7F, 0.6F);
        assertSize(ClientVersion.V_26_1, "bee", false, 0.7F, 0.6F);
        assertSize(ClientVersion.V_26_2, "bee", false, 0.55F, 0.5F);
    }

    @Test
    void aBabyFoxGrewIn26Dot1() throws Exception {
        assertSize(ClientVersion.V_1_21_11, "fox", true, 0.3F, 0.35F);
        assertSize(ClientVersion.V_26_1, "fox", true, 0.36F, 0.42F);
        assertSize(ClientVersion.V_26_2, "fox", true, 0.36F, 0.42F);
    }

    @Test
    void aBabySquidShrankIn26Dot2() throws Exception {
        for (String squid : List.of("squid", "glow_squid")) {
            assertSize(ClientVersion.V_26_1, squid, true, 0.5F, 0.63F);
            assertSize(ClientVersion.V_26_2, squid, true, 0.5F, 0.5F);
        }
    }

    /** Salmon.Variant#boundingBoxScale. */
    @Test
    void aSalmonIsScaledByItsVariant() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_3)) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                PacketEntity salmon = add(f, "salmon");
                assertEquals(0.7F, width(salmon), 1e-6);
                float[] scales = {0.5F, 1.0F, 1.5F};
                for (int variant = 0; variant < scales.length; variant++) {
                    f.player.compensatedEntities.updateEntityMetadata(
                            MOB,
                            List.of(new EntityMetadata.Entry(
                                    WatchableIndexUtil.SALMON_TYPE, variant, ByteBuffer.allocate(0))));
                    assertEquals(0.7F * scales[variant], width(salmon), 1e-6, version + " " + variant);
                }
            }
        }
    }

    private static double width(PacketEntity entity) {
        var box = entity.getPossibleMovementCollisionBoxes();
        return box.maxX - box.minX;
    }
}
