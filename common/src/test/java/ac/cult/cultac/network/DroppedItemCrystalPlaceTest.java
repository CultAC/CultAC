package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.latency.ClientItemPositions;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * EndCrystalItem#useOn fails while Level#getEntities finds any entity, a dropped item included, in the two blocks above
 * its support. The client moves an ItemEntity itself, so a place near one is left to the server's stack.
 */
class DroppedItemCrystalPlaceTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos SUPPORT = new BlockPos(0, FLOOR_Y - 1, 2);

    @Test
    void aCrystalPlaceOverADroppedItemKeepsTheStack() throws Exception {
        assertEquals(1, crystalsAfterPlace(new Vec3(0.5, FLOOR_Y, 2.5)));
    }

    @Test
    void aCrystalPlaceWithTheItemBeyondItsDriftUsesTheCrystal() throws Exception {
        assertEquals(0, crystalsAfterPlace(new Vec3(0.5 + 1 + ClientItemPositions.DRIFT, FLOOR_Y, 2.5)));
    }

    @Test
    void aCrystalPlaceWithNoItemUsesTheCrystal() throws Exception {
        assertEquals(0, crystalsAfterPlace(null));
    }

    private static int crystalsAfterPlace(Vec3 item) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:end_crystal"));
            f.place(STAND, Vec3.ZERO);
            f.player.compensatedWorld.updateBlock(SUPPORT, BlockIds.OBSIDIAN.defaultState());
            if (item != null) f.addEntity(9001, "minecraft:item", item);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            f.useItemOn(SUPPORT, Direction.UP);
            return f.player.getInventory().getHandItem(Hand.MAIN_HAND).count();
        }
    }
}
