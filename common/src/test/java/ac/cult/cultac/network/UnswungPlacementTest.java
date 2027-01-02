package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.breaking.PositionBreakA;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import org.junit.jupiter.api.Test;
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

    /** A look sent after the swing predicts the use again. */
    @Test
    void aPredictionRepeatedAfterTheSwingKeepsThePlacement() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var world = f.player.compensatedWorld;
            world.updateBlock(FLOOR, DataTables.defaults().registry().block("minecraft:stone").defaultState());
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:dirt", 3));
            f.useItemOn(FLOOR, Direction.UP);
            f.swing();
            f.player.useSwing.placed(CELL, world.clientWireSequence());
            f.tickEnd();
            assertFalse(world.mayRefuseUnlitCrops());
        }
    }

    /** The eye is above the lower slab and below the top of both. */
    @ParameterizedTest
    @CsvSource({"false, 0", "true, 1"})
    void aDigOfASlabWhoseSecondHalfTheClientRefusedMayHitItsTop(boolean swings, int flags) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var slab = DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
            BlockPos head = CELL.above();
            f.player.compensatedWorld.updateBlock(head, slab);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone_slab", 3));
            f.useItemOn(head, Direction.UP);
            assertNotEquals(slab, f.player.compensatedWorld.getBlockStateIdAt(head));
            if (swings) f.swing();
            f.tickEnd();

            var check = f.player.checkManager.getCheck(PositionBreakA.class);
            check.setEnabled(true);
            f.dig(PlayerAction.START_DESTROY_BLOCK, head, Direction.UP);
            assertEquals(flags, check.violations);
        }
    }
}
