package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Zombie, Piglin and Zoglin are no AgeableMob: each has a DATA_BABY_ID and baby dimensions of its own. */
class JavaBabyMonsterBoxTest {
    private static final int MOB = 100;

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, zombie, 16, 0.3, 0.975",
        "V_1_21_11, husk, 16, 0.3, 0.975",
        "V_1_21_11, drowned, 16, 0.3, 0.975",
        "V_1_21_11, zombie_villager, 16, 0.3, 0.975",
        "V_1_21_11, zombified_piglin, 16, 0.3, 0.975",
        "V_1_21_11, piglin, 17, 0.3, 0.975",
        "V_1_21_11, zoglin, 16, 0.6982422, 0.7",
        "V_26_2, zombie, 16, 0.49, 0.98",
        "V_26_2, husk, 16, 0.49, 0.98",
        "V_26_2, piglin, 17, 0.49, 0.98",
        "V_26_2, zoglin, 16, 0.75, 0.85",
    })
    void aBabyTakesItsOwnBox(ClientVersion version, String type, int index, float width, float height)
            throws Exception {
        try (var f = new JavaTickFixture(
                version == ClientVersion.V_26_2 ? ProtocolVersion.V26_2 : ProtocolVersion.V1_21_11, version)) {
            f.addEntity(MOB, "minecraft:" + type, new Vec3(0.5, FLOOR_Y, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            var mob = f.player.compensatedEntities.getEntity(MOB);
            SimpleCollisionBox adult = mob.getPossibleMovementCollisionBoxes().copy();
            f.player.compensatedEntities.updateEntityMetadata(
                    MOB, List.of(new EntityMetadata.Entry(index, true, ByteBuffer.allocate(0))));
            assertTrue(mob.isBaby);
            var baby = mob.getPossibleMovementCollisionBoxes();
            assertEquals(width, baby.maxX - baby.minX, 1.0E-6);
            assertEquals(height, baby.maxY - baby.minY, 1.0E-6);
            f.player.compensatedEntities.updateEntityMetadata(
                    MOB, List.of(new EntityMetadata.Entry(index, false, ByteBuffer.allocate(0))));
            assertEquals(adult.maxY, mob.getPossibleMovementCollisionBoxes().maxY, 1.0E-6);
        }
    }
}
