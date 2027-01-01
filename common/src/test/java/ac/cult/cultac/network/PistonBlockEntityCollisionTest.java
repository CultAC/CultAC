package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PistonBlockEntityCollisionTest {
    @Test
    void sweptBoxesKeepPushOrderAndOnlyIntersectingBoxesEscape() throws Exception {
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var world = fixture.player.compensatedWorld;
            world.ensureValidationChunkLoaded(0, 0);
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
            var base = new BlockPos(3, 64, 4);
            world.updateBlock(base, piston);
            int stone = registry.block("minecraft:stone").defaultState();
            world.updateBlock(new BlockPos(4, 64, 4), stone);
            world.updateBlock(new BlockPos(5, 64, 4), stone);
            world.pistons.handleBlockEvent(base, registry.blockIndex(piston), 0, 5, 1);

            var hits = new ArrayList<SimpleCollisionBox>();
            var query = new SimpleCollisionBox(5.5, 64, 4, 7, 65, 5);
            world.pistons.addDynamicBlockCollisionUncertaintyBoxes(query, hits);
            assertEquals(2, hits.size());
            assertEquals(5, hits.getFirst().minX);
            assertEquals(7, hits.getFirst().maxX);
            assertEquals(4, hits.getLast().minX);
            assertEquals(6, hits.getLast().maxX);

            hits.getFirst().offset(10, 0, 0);
            query.minX = 6 - SimpleCollisionBox.COLLISION_EPSILON / 2;
            world.pistons.addDynamicBlockCollisionUncertaintyBoxes(query, hits);
            assertEquals(3, hits.size());
            assertEquals(15, hits.getFirst().minX);
            assertEquals(5, hits.getLast().minX);
        }
    }

    @Test
    void orderedBlockEntityPacketReloadsTheExistingPistonAndExactProgress() throws Exception {
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var world = fixture.player.compensatedWorld;
            world.ensureValidationChunkLoaded(0, 0);
            var pos = new BlockPos(4, 64, 4);
            int moving = DataTables.defaults()
                    .registry()
                    .block("minecraft:moving_piston")
                    .defaultState();
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
            var base = new BlockPos(3, 64, 4);
            world.updateBlock(base, piston);
            world.pistons.handleBlockEvent(base, registry.blockIndex(piston), 0, 5, 1);
            assertEquals(
                    "minecraft:moving_piston",
                    registry.block(world.getBlockStateIdAt(pos)).key());
            var tag = new NbtValue.Compound(Map.of(
                    "blockState", new NbtValue.Compound(Map.of("id", new NbtValue.Text("minecraft:stone"))),
                    "facing", new NbtValue.Numeric(NbtValue.Kind.INT, 5),
                    "progress", new NbtValue.Numeric(NbtValue.Kind.FLOAT, .375F),
                    "extending", new NbtValue.Numeric(NbtValue.Kind.BYTE, (byte) 1),
                    "source", new NbtValue.Numeric(NbtValue.Kind.BYTE, (byte) 0)));
            world.applyClientBlockEntityData(
                    "minecraft:overworld", new WorldPackets.BlockEntityUpdate(pos, "minecraft:piston", tag));
            // Original PistonMovingBlockEntity.loadAdditional loads .375 directly;
            // getCollisionShape shifts the unit stone by progress - 1 along EAST.
            assertEquals(
                    List.of(new Box(-.625, 0, 0, .375, 1, 1)),
                    NativeBlockCollisionHelper.getCollisionShape(fixture.player, moving, 4, 64, 4)
                            .boxes());
        }
    }
}
