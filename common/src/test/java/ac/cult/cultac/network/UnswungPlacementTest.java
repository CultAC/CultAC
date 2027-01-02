package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Until 26.2 Minecraft#startUseItem swings right after every use that placed a block. A client that saw an entity in the
 * cell placed nothing and sends no swing, and its next dig meets the block behind that cell.
 */
class UnswungPlacementTest {
    private static final BlockPos FLOOR = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final BlockPos CELL = new BlockPos(0, FLOOR_Y, 2);

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false, false",
        "V_1_21_11, true, true",
        "V_26_2, false, false",
        "V_26_2, true, true",
        "V_26_3, false, true",
    })
    void onlyASwungPlacementHidesTheBlockBehindIt(ClientVersion version, boolean swings, boolean hidden)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var world = f.player.compensatedWorld;
            world.updateBlock(FLOOR, DataTables.defaults().registry().block("minecraft:stone").defaultState());
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:dirt", 3));
            f.useItemOn(FLOOR, Direction.UP);
            if (swings) f.swing();
            f.tickEnd();

            var visibility = f.player.checkManager.getListener(ClientVisibilityProcessor.class);
            assertEquals(hidden, visibility.blockFaceHidden(FLOOR, Direction.UP));

            world.handlePredictionConfirmation(1);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(false, world.mayRefuseUnlitCrops(), "The answer settles the cell");
        }
    }
}
