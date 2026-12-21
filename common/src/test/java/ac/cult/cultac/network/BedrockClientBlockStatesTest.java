package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A Bedrock client holds the stand-in block its Geyser session sends, as an older Java client holds Via's. */
class BedrockClientBlockStatesTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();

    @Test
    void theWorldHoldsTheStandInTheSessionSends() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            int wool = REGISTRY.block("minecraft:gray_wool_slab").defaultState();
            int andesite = REGISTRY.block("minecraft:andesite_slab").defaultState();
            f.player.bedrockState = new BedrockPlayerState(UUID.randomUUID());
            var replacements = new Int2IntOpenHashMap();
            replacements.defaultReturnValue(-1);
            replacements.put(wool, andesite);
            f.player.bedrockState.clientBlockStates(replacements);

            assertTrue(ViaClientBlockShapeMappings.replacesBlockStates(f.player));
            BlockPos position = new BlockPos(0, FLOOR_Y, 0);
            f.player.compensatedWorld.updateBlock(position, wool);
            assertEquals(andesite, f.player.compensatedWorld.getBlockStateIdAt(position));
            int stone = REGISTRY.block("minecraft:stone").defaultState();
            assertEquals(stone, ViaClientBlockShapeMappings.clientBlockStateId(f.player, stone));
        }
    }

    @Test
    void aSessionNotYetKnownReplacesNothingAndIsAskedAgain() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            f.player.bedrockState = new BedrockPlayerState(UUID.randomUUID());
            int wool = REGISTRY.block("minecraft:gray_wool_slab").defaultState();
            assertFalse(ViaClientBlockShapeMappings.replacesBlockStates(f.player));
            assertEquals(wool, ViaClientBlockShapeMappings.clientBlockStateId(f.player, wool));
            assertNull(f.player.bedrockState.clientBlockStates());
        }
    }
}
