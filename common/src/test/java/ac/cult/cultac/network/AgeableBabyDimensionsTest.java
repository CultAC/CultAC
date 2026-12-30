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
 * AgeableMob#onSyncedDataUpdated refreshes an entity's dimensions when DATA_BABY_ID arrives, so a hoglin spawned and
 * then marked a baby takes Hoglin's 0.75 by 0.85 baby dimensions from 26.2. BlockItem#canPlace asks
 * EntityGetter#isUnobstructed against that box.
 */
class AgeableBabyDimensionsTest {
    private static final int HOGLIN_ID = 22569;
    // A baby hoglin's server position after its jump beside a bridging player: entity_position_sync, then two
    // move_entity_pos deltas of 1/4096 block.
    private static final Vec3 HOGLIN_AT = new Vec3(
            -38.4996495450219 + (63 + 49) / 4096.0,
            32.41999998688698 + (3056 + 44) / 4096.0,
            27.625 + (72 + 255) / 4096.0);
    private static final Vec3 PLAYER_AT = new Vec3(-37.01496436896986, 35.24918707874468, 26.800104989265694);
    private static final VoxelShape PLACED = Shapes.block().move(-38, 33, 27);

    @Test
    void babyDataAfterSpawnShrinksTheBox() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            var entities = f.player.compensatedEntities;
            entities.addEntity(HOGLIN_ID, EntityTypeIds.HOGLIN, HOGLIN_AT, 0, 0, 0);
            assertBox(entities.getEntity(HOGLIN_ID).getPossibleMovementCollisionBoxes(), 1.3964844F, 1.4F);
            baby(f, true);
            assertBox(entities.getEntity(HOGLIN_ID).getPossibleMovementCollisionBoxes(), 0.75F, 0.85F);
            baby(f, false);
            assertBox(entities.getEntity(HOGLIN_ID).getPossibleMovementCollisionBoxes(), 1.3964844F, 1.4F);
        }
    }

    @Test
    void aBabyHoglinBesideTheBlockLetsItBePlaced() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            standAtRecordedPosition(f);
            f.player.compensatedEntities.addEntity(HOGLIN_ID, EntityTypeIds.HOGLIN, HOGLIN_AT, 0, 0, 0);
            baby(f, true);
            assertTrue(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    @Test
    void anAdultHoglinThereStillObstructsThePlacement() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            standAtRecordedPosition(f);
            f.player.compensatedEntities.addEntity(HOGLIN_ID, EntityTypeIds.HOGLIN, HOGLIN_AT, 0, 0, 0);
            baby(f, false);
            assertFalse(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    @Test
    void aBabyHoglinInsideTheCellStillObstructsThePlacement() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3)) {
            standAtRecordedPosition(f);
            f.player.compensatedEntities.addEntity(HOGLIN_ID, EntityTypeIds.HOGLIN, new Vec3(-37.5, 33, 27.5), 0, 0, 0);
            baby(f, true);
            assertFalse(new ClientEntityQueries(f.player).isUnobstructed(PLACED));
        }
    }

    private static void standAtRecordedPosition(RecordReceiveFixture f) {
        f.player.gamemode = GameMode.SURVIVAL;
        f.player.boundingBox.set(
                PLAYER_AT.x - 0.3, PLAYER_AT.y, PLAYER_AT.z - 0.3, PLAYER_AT.x + 0.3, PLAYER_AT.y + 1.8, PLAYER_AT.z + 0.3);
    }

    private static void baby(RecordReceiveFixture f, boolean baby) {
        f.player.compensatedEntities.updateEntityMetadata(
                HOGLIN_ID,
                List.of(
                        new EntityMetadata.Entry(9, 2.0F, ByteBuffer.allocate(0)),
                        new EntityMetadata.Entry(WatchableIndexUtil.AGEABLE_BABY, baby, ByteBuffer.allocate(0))));
    }

    private static void assertBox(SimpleCollisionBox box, float width, float height) {
        assertEquals(HOGLIN_AT.x - width / 2.0, box.minX, 1e-9);
        assertEquals(HOGLIN_AT.x + width / 2.0, box.maxX, 1e-9);
        assertEquals(HOGLIN_AT.z - width / 2.0, box.minZ, 1e-9);
        assertEquals(HOGLIN_AT.z + width / 2.0, box.maxZ, 1e-9);
        assertEquals(HOGLIN_AT.y, box.minY, 1e-9);
        assertEquals(HOGLIN_AT.y + height, box.maxY, 1e-9);
    }
}
