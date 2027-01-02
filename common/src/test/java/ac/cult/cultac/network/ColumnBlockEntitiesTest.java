package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import java.util.List;
import org.junit.jupiter.api.Test;

class ColumnBlockEntitiesTest {
    @Test
    void aLandingColumnAppliesItsBlockEntitiesAndKeepsNone() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            var world = f.player.compensatedWorld;
            var position = new BlockPos(8 * 16 + 3, 65, 8 * 16 + 5);
            PalettedSection states = PalettedSection.blocks();
            states.getAndSet(CachedChunk.index(3, 65 & 15, 5), DataTables.defaults().registry().block("minecraft:oak_sign").defaultState());
            CachedSection[] sections = new CachedSection[16];
            sections[(65 - world.getMinHeight()) >> 4] = CachedSection.received(states, 1, 0);
            var tag = (NbtValue.Compound) CanonicalSnbt.parse("{is_waxed:1b}");
            int proof = f.player.sendTrailingTransaction();
            var column = new CachedChunk(
                    sections, proof, List.of(new BlockEntityUpdate(position, "minecraft:sign", tag)), (int[][]) null);
            var held = CachedChunk.class.getDeclaredField("blockEntities");
            held.setAccessible(true);

            world.addToCache(column, "minecraft:overworld", proof, 8, 8);
            assertEquals(1, ((List<?>) held.get(column)).size());
            assertNull(world.storedClientBlockEntityData(position));

            f.pongThrough(proof);
            f.pongThrough(f.player.sendTrailingTransaction());
            assertTrue(world.storedClientBlockEntityData(position).data().get("is_waxed").getAsBoolean());
            assertEquals(List.of(), held.get(column));
        }
    }
}
