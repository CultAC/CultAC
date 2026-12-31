package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.FarBreak;
import ac.cult.cultac.checks.impl.scaffolding.FarPlace;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Player#isWithinBlockInteractionRange: a survival client's eye reaches 4.5 blocks to the block it uses or digs. */
class BlockReachTest {
    private static final BlockPos STONE = new BlockPos(5, FLOOR_Y + 1, 0);

    @ParameterizedTest
    @CsvSource({"4.45, 0", "4.7, 1"})
    void aPlacementPastTheRangeFlags(double distance, int violations) throws Exception {
        try (var f = at(distance)) {
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.useItemOn(STONE, Direction.WEST);
            assertEquals(
                    violations, f.player.checkManager.getCheck(FarPlace.class).getViolations());
        }
    }

    @ParameterizedTest
    @CsvSource({"4.45, 0", "4.7, 1"})
    void aDigPastTheRangeFlags(double distance, int violations) throws Exception {
        try (var f = at(distance)) {
            f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.WEST);
            assertEquals(
                    violations, f.player.checkManager.getCheck(FarBreak.class).getViolations());
        }
    }

    /** A player whose eye is {@code distance} blocks west of the stone. */
    private static JavaTickFixture at(double distance) throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(STONE, BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 position = new Vec3(STONE.getX() - distance, FLOOR_Y, 0.5);
        f.place(position, Vec3.ZERO);
        f.tick(position, true);
        return f;
    }
}
