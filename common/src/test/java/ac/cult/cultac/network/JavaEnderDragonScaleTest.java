package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** EnderDragon#sanitizeScale returns 1, so the scale attribute never resizes a dragon. */
class JavaEnderDragonScaleTest {
    @Test
    void theScaleAttributeLeavesADragonsSizeAlone() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(
                    100, EntityTypeIds.ENDER_DRAGON, new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), 0, 0, 0);
            PacketEntity dragon = f.player.compensatedEntities.getEntity(100);
            var box = dragon.getPossibleMovementCollisionBoxes();
            for (float scale : new float[] {2.0F, 0.5F}) {
                dragon.onScale(scale);
                dragon.refreshDimensions(f.player);
                var scaled = dragon.getPossibleMovementCollisionBoxes();
                assertEquals(1.0F, dragon.scale);
                assertEquals(box.maxX - box.minX, scaled.maxX - scaled.minX);
                assertEquals(box.maxY - box.minY, scaled.maxY - scaled.minY);
            }
        }
    }
}
