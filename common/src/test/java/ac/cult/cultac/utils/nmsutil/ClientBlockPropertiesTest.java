package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import org.junit.jupiter.api.Test;

/** The block classifications common reads, for the blocks 26.4 added. */
class ClientBlockPropertiesTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();

    private static int state(String key) {
        return REGISTRY.block("minecraft:" + key).defaultState();
    }

    @Test
    void theNewSlabsStairsAndWallsAreClassifiedByTheirFamilies() {
        for (String material :
                new String[] {"snow_brick", "packed_ice_brick", "calcite", "polished_calcite", "polished_calcite_brick"
                }) {
            assertTrue(ClientBlockProperties.isSlab(state(material + "_slab")), material);
            assertTrue(ClientBlockProperties.isWall(state(material + "_wall")), material);
            assertTrue(ClientBlockProperties.isConnectingBlock(state(material + "_wall")), material);
            assertTrue(ClientBlockProperties.isConnectingBlock(state(material + "_stairs")), material);
            assertFalse(ClientBlockProperties.isConnectingBlock(state(material + "_slab")), material);
        }
    }

    /** IcicleBlock is a SpeleothemBlock: SpeleothemBlock#updateShape changes its thickness with its column. */
    @Test
    void anIcicleChangesShapeWithItsNeighboursLikePointedDripstone() {
        for (int id = 0; id < REGISTRY.stateCount(); id++) {
            String key = REGISTRY.block(id).key();
            if (key.equals("minecraft:icicle") || key.equals("minecraft:pointed_dripstone")) {
                assertTrue(ClientBlockProperties.isConnectingBlock(id), REGISTRY.serialize(id));
            }
        }
    }

    @Test
    void theNewFullBlocksAndTheCrystalAreNoConnectingBlocks() {
        for (String block : new String[] {
            "snow_bricks",
            "packed_ice_bricks",
            "chiseled_packed_ice",
            "brittle_ice",
            "ice_crystal",
            "calcite_pillar",
            "polished_calcite",
            "polished_calcite_bricks",
            "chiseled_soulshale"
        }) {
            assertFalse(ClientBlockProperties.isConnectingBlock(state(block)), block);
            assertFalse(ClientBlockProperties.isSlab(state(block)), block);
            assertFalse(ClientBlockProperties.isWall(state(block)), block);
        }
        assertEquals(0.98F, REGISTRY.facts(state("brittle_ice")).friction());
        assertEquals(0.6F, REGISTRY.facts(state("packed_ice_bricks")).friction());
    }
}
