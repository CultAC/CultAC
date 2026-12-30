package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SwimExitBucketTest {
    private static final BlockPos SOURCE = new BlockPos(0, FLOOR_Y + 1, 0);

    // The swimming eye hits the wall. The standing eye starts above it and looks up.
    private static JavaTickFixture click(ClientVersion version, boolean open) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        WithheldBucketWaterTest.plains(f, 0, 0);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, 1), BlockIds.STONE.defaultState());
        f.player.pose = Pose.SWIMMING;
        f.place(new Vec3(0.5, FLOOR_Y + 0.45, 0.69), Vec3.ZERO);
        f.player.swimState.onClientTick(true, open, false);
        if (open) f.player.swimState.onPoseUpdated(Pose.STANDING);
        var inventory = f.player.getInventory();
        inventory.inventory.getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:water_bucket", 1));
        inventory.selectHotbarSlot(0);
        f.player.xRot = 0;
        f.player.yRot = -50;
        f.player.clientFluidShapes.using(Hand.MAIN_HAND, false);
        f.useItem(Hand.MAIN_HAND, 0, -50);
        return f;
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void offhandContinuationLeavesTheWaterInTheBucket(ClientVersion version) throws Exception {
        try (var f = click(version, true)) {
            f.player.clientFluidShapes.using(Hand.OFF_HAND, false);
            assertEquals(BlockIds.AIR.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(SOURCE));
            assertTrue(f.player.getInventory().getHandItem(Hand.MAIN_HAND).is("minecraft:water_bucket"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void successfulUseStillPlacesTheSource(ClientVersion version) throws Exception {
        try (var f = click(version, true)) {
            f.player.clientFluidShapes.swung(Hand.MAIN_HAND);
            assertPlaced(f);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void knownSwimmingPoseNeedsNoConfirmation(ClientVersion version) throws Exception {
        try (var f = click(version, false)) {
            assertPlaced(f);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_3", "V_26_4"})
    void aClientThatKeepsUseSwingsLocalStillPlacesWater(ClientVersion version) throws Exception {
        try (var f = click(version, true)) {
            f.player.clientFluidShapes.clicksEnded();
            assertPlaced(f);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aLaterSwingCannotPlaceWaterAndExcessRiseStillFlags(ClientVersion version) throws Exception {
        try (var f = click(version, true)) {
            f.player.clientFluidShapes.using(Hand.OFF_HAND, false);
            f.player.clientFluidShapes.swung(Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(SOURCE));
            var result = f.tick(new Vec3(0.5, FLOOR_Y + 0.75, 0.69), false);
            JavaTickFixture.assertRejected(result, "VerticalOffset");
        }
    }

    private static void assertPlaced(JavaTickFixture f) {
        assertEquals(BlockIds.WATER.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(SOURCE));
        assertTrue(f.player.getInventory().getHandItem(Hand.MAIN_HAND).is("minecraft:bucket"));
    }
}
