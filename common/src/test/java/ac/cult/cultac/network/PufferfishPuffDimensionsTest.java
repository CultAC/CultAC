package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.blockplace.ClientEntityQueries;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pufferfish#getDefaultDimensions scales the type's 0.7 by 0.7 by Pufferfish#getScale of its PUFF_STATE (0.5, 0.7,
 * then 1.0), and Pufferfish#onSyncedDataUpdated refreshes the box when PUFF_STATE arrives. BlockItem#canPlace asks
 * EntityGetter#isUnobstructed against that box.
 */
class PufferfishPuffDimensionsTest {
    private static final int FISH_ID = 201291;
    // A half-puffed pufferfish flopping beside a pillaring player.
    private static final Vec3 FISH_AT = new Vec3(-54.627, 67.2904, 9972.3071);
    private static final Vec3 PLAYER_AT = new Vec3(-54.7, 68.1661, 9971.3);
    private static final VoxelShape PLACED = Shapes.block().move(-55, 67, 9971);

    @Test
    void puffStateScalesTheBox() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11)) {
            var entities = f.player.compensatedEntities;
            entities.addEntity(FISH_ID, EntityTypeIds.PUFFERFISH, FISH_AT, 0, 0, 0);
            assertBox(entities.getEntity(FISH_ID).getPossibleMovementCollisionBoxes(), 0.35F);
            puff(f, 1);
            assertBox(entities.getEntity(FISH_ID).getPossibleMovementCollisionBoxes(), 0.49F);
            puff(f, 2);
            assertBox(entities.getEntity(FISH_ID).getPossibleMovementCollisionBoxes(), 0.7F);
            puff(f, 0);
            assertBox(entities.getEntity(FISH_ID).getPossibleMovementCollisionBoxes(), 0.35F);
        }
    }

    @Test
    void aHalfPuffedPufferfishBesideTheCellLetsTheBlockBePlaced() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11)) {
            standBesideTheCell(f);
            f.player.compensatedEntities.addEntity(FISH_ID, EntityTypeIds.PUFFERFISH, FISH_AT, 0, 0, 0);
            puff(f, 1);
            assertTrue(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    @Test
    void aFullyPuffedPufferfishThereStillObstructsThePlacement() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11)) {
            standBesideTheCell(f);
            f.player.compensatedEntities.addEntity(FISH_ID, EntityTypeIds.PUFFERFISH, FISH_AT, 0, 0, 0);
            puff(f, 2);
            assertFalse(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    @Test
    void aDeflatedPufferfishInsideTheCellStillObstructsThePlacement() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11)) {
            standBesideTheCell(f);
            f.player.compensatedEntities.addEntity(
                    FISH_ID, EntityTypeIds.PUFFERFISH, new Vec3(-54.5, 67.0, 9971.9), 0, 0, 0);
            puff(f, 0);
            assertFalse(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    private static void standBesideTheCell(RecordReceiveFixture f) {
        f.player.gamemode = GameMode.SURVIVAL;
        f.player.boundingBox.set(
                PLAYER_AT.x - 0.3, PLAYER_AT.y, PLAYER_AT.z - 0.3, PLAYER_AT.x + 0.3, PLAYER_AT.y + 1.8, PLAYER_AT.z + 0.3);
    }

    private static void puff(RecordReceiveFixture f, int state) {
        f.player.compensatedEntities.updateEntityMetadata(
                FISH_ID,
                List.of(
                        new EntityMetadata.Entry(9, 3.0F, ByteBuffer.allocate(0)),
                        new EntityMetadata.Entry(
                                WatchableIndexUtil.PUFFERFISH_PUFF_STATE, state, ByteBuffer.allocate(0))));
    }

    private static void assertBox(SimpleCollisionBox box, float size) {
        assertEquals(FISH_AT.x - size / 2.0, box.minX, 1e-6);
        assertEquals(FISH_AT.x + size / 2.0, box.maxX, 1e-6);
        assertEquals(FISH_AT.z - size / 2.0, box.minZ, 1e-6);
        assertEquals(FISH_AT.z + size / 2.0, box.maxZ, 1e-6);
        assertEquals(FISH_AT.y, box.minY, 1e-6);
        assertEquals(FISH_AT.y + size, box.maxY, 1e-6);
    }
}
