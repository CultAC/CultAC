package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** AbstractChestedHorse#babyDimensions is half the adult's in every version; from 26.1 a baby horse's is 0.7 of it. */
class JavaBabyChestedHorseBoxTest {
    private static final int MOB = 100;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_1", "V_26_2", "V_26_4"})
    void aBabyChestedHorseIsHalfTheAdult(ClientVersion version) throws Exception {
        assertBaby(version, "minecraft:donkey", 0.5F);
        assertBaby(version, "minecraft:mule", 0.5F);
        assertBaby(version, "minecraft:llama", 0.5F);
        assertBaby(version, "minecraft:trader_llama", 0.5F);
        assertBaby(version, "minecraft:horse", version.isOlderThan(ClientVersion.V_26_1) ? 0.5F : 0.7F);
    }

    private static void assertBaby(ClientVersion version, String type, float scale) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var entities = f.player.compensatedEntities;
            f.addEntity(MOB, type, new Vec3(0.5, FLOOR_Y, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            var mob = entities.getEntity(MOB);
            var adult = mob.getPossibleMovementCollisionBoxes().copy();
            entities.updateEntityMetadata(
                    MOB,
                    List.of(new EntityMetadata.Entry(
                            WatchableIndexUtil.babyIndex(mob.type), true, ByteBuffer.allocate(0))));
            assertTrue(mob.isBaby);
            var baby = mob.getPossibleMovementCollisionBoxes();
            assertEquals((adult.maxX - adult.minX) * scale, baby.maxX - baby.minX, 1.0E-6);
            assertEquals((adult.maxY - adult.minY) * scale, baby.maxY - baby.minY, 1.0E-6);
        }
    }
}
