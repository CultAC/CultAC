package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.scaffolding.AirLiquidPlace;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * MushroomBlock#canSurvive reads the light before 26.4, which only the client knows. A client that refused the mushroom
 * shows the block the server puts there at once, and its next dig and click meet that one.
 */
class JavaMushroomRefusedInTheLightTest {
    private static final BlockPos FLOOR = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final BlockPos CELL = new BlockPos(0, FLOOR_Y, 2);

    @ParameterizedTest
    @CsvSource({"V_1_21_11, brown_mushroom, 0", "V_26_3, brown_mushroom, 0", "V_1_21_11, slime_block, 1"})
    void aClickOnTheServersBlockHidesNothing(ClientVersion version, String item, int flags) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            var world = f.player.compensatedWorld;
            world.updateBlock(FLOOR, registry.block("minecraft:stone").defaultState());
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:" + item, 3));
            f.useItemOn(FLOOR, Direction.UP);
            f.swing();
            f.tickEnd();
            assertEquals(registry.block("minecraft:" + item).defaultState(), world.getBlockStateIdAt(CELL));

            world.handleServerBlockUpdate(CELL, registry.block("minecraft:cocoa").defaultState(), 0);
            List<SimpleCollisionBox> cocoa = new ArrayList<>();
            ClientBlockShapes.visual(
                            f.player, registry.block("minecraft:cocoa").defaultState(), CELL.x(), CELL.y(), CELL.z())
                    .downCast(cocoa);
            var outline = f.player.checkManager.getListener(ClientVisibilityProcessor.class).outlineBoxes(CELL);
            assertEquals(
                    flags == 0,
                    outline.stream().anyMatch(box -> box.maxY == cocoa.getFirst().maxY),
                    "A dig is judged by the outline of either block");
            f.dig(PlayerAction.START_DESTROY_BLOCK, CELL, Direction.NORTH);
            f.tickEnd();
            world.handlePredictionConfirmation(1);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(flags == 0, world.mayRefuseUnlitCrops(), "The break outlasts the answer to the use");

            var visibility = f.player.checkManager.getCheck(PlaceVisibility.class);
            var support = f.player.checkManager.getCheck(AirLiquidPlace.class);
            visibility.setEnabled(true);
            support.setEnabled(true);
            f.useItemOn(CELL, Direction.NORTH);
            assertEquals(0, visibility.violations);
            assertEquals(flags, support.violations);
        }
    }
}
