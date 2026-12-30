package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * BlockItem#useOn returns Item#use when its placement fails and the item can be eaten. CropBlock#canSurvive fails below
 * light level 8, which only the client knows, so a click on farmland with a carrot either plants it and swings, or
 * starts to eat it in the same use_item_on without a swing.
 */
class JavaCropRefusedInTheDarkTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos FARMLAND = new BlockPos(1, FLOOR_Y - 1, 0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final float EATING = 0.2F;

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true"})
    void aLaterRefusedUseCannotCarryTheEarlierMeal(boolean restored, boolean onBlock) throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            if (restored) {
                var crop = ItemUtil.modelItems().stack("minecraft:potato", 1);
                f.player.getInventory().applySlotCorrection(
                        new InventoryPackets.Slot(0, 1, Inventory.HOTBAR_OFFSET, crop),
                        f.player.blockActionReconciler.stacksUsed());
                f.tickEnd();
            }
            ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 20));
            assertEquals(20, f.player.food);
            ItemUseTestSupport.setOffhand(f.player, ItemUtil.modelItems().stack("minecraft:bread", 1));
            if (onBlock) f.useItemOn(Hand.OFF_HAND, FARMLAND, Direction.UP);
            else f.useItem(Hand.OFF_HAND, 0, 0);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    @Test
    void aFollowingDirectMealStillRequiresSlowdown() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            f.releaseUsingItem();
            ItemUseTestSupport.setOffhand(f.player, ItemUtil.modelItems().stack("minecraft:bread", 1));
            ItemUseTestSupport.useOffhand(f.player, 2);
            assertTrue(f.player.clientItemUse.hasObligation());
            assertTrue(ItemUseTestSupport.walkingFlagsNoSlow(f.player));
        }
    }

    private static JavaTickFixture click(String item, int food, int count) throws Exception {
        return click(ClientVersion.V_26_3, Hand.MAIN_HAND, item, food, count);
    }

    private static JavaTickFixture click(ClientVersion version, Hand hand, String item, int food, int count)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedWorld.updateBlock(
                FARMLAND,
                DataTables.defaults().registry().block("minecraft:farmland").defaultState());
        f.place(START, Vec3.ZERO);
        f.player.food = food;
        var stack = ItemUtil.modelItems().stack(item, count);
        if (hand == Hand.MAIN_HAND) f.player.getInventory().inventory.setHeldItem(stack);
        else ItemUseTestSupport.setOffhand(f.player, stack);
        f.player.compensatedWorld.advanceClientPredictionSequence(1);
        var click = new ServerboundUseItemOn(
                hand, FARMLAND, Direction.UP, new Vec3d(0.4, 0.9375, 0.35), false, false, 1);
        PlaceHandler.handleQueuedUseItemOn(f.player, click);
        return f;
    }

    private static double input(JavaTickFixture f, float multiplier) {
        return ClientMoveInput.of(f, FORWARD, multiplier, 0.1F, 0.0F).z;
    }
}
