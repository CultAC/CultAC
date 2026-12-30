package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderI;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#startDestroyBlock judges the block it read before its own predicted break: a block it breaks at
 * once leaves isDestroying unset, so Minecraft#startUseItem may use the same tick's hit result after it.
 */
class PacketOrderIInstantBreakTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos DUG = new BlockPos(2, FLOOR_Y, 1);
    private static final BlockPos BESIDE = new BlockPos(2, FLOOR_Y, 0);

    @Test
    void aUseAfterAStartThatBreaksSeagrassAtOnceDoesNotFlag() throws Exception {
        try (var f = new JavaTickFixture()) {
            int seagrass = DataTables.defaults()
                    .registry()
                    .block("minecraft:seagrass")
                    .defaultState();
            PacketOrderI check = startThenUseBothHands(f, seagrass);
            assertEquals(0, check.getViolations());
        }
    }

    @Test
    void aUseAfterAStartOnObsidianFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            PacketOrderI check = startThenUseBothHands(f, BlockIds.OBSIDIAN.defaultState());
            assertEquals(4, check.getViolations());
        }
    }

    @Test
    void aUseAfterAStartThatBreaksTallSeagrassAtOnceDoesNotFlag() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedWorld.updateBlock(
                    DUG.above(), state("minecraft:tall_seagrass", "upper"));
            PacketOrderI check = startThenUseBothHands(f, state("minecraft:tall_seagrass", "lower"));
            assertEquals(0, check.getViolations());
        }
    }

    @Test
    void aUseAfterAStartOnWaterFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            int water = DataTables.defaults().registry().block("minecraft:water").defaultState();
            PacketOrderI check = startThenUseBothHands(f, water);
            assertEquals(4, check.getViolations());
        }
    }

    @Test
    void aUseAfterAStartOnObsidianThatFollowsAnInstantBreakFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            int seagrass = DataTables.defaults()
                    .registry()
                    .block("minecraft:seagrass")
                    .defaultState();
            f.player.compensatedWorld.updateBlock(DUG, seagrass);
            f.player.compensatedWorld.updateBlock(BESIDE, BlockIds.OBSIDIAN.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(STAND, Vec3.ZERO);
            PacketOrderI check = f.player.checkManager.getListener(PacketOrderI.class);
            f.tick(STAND, true);
            f.dig(PlayerAction.START_DESTROY_BLOCK, DUG, Direction.SOUTH);
            f.dig(PlayerAction.START_DESTROY_BLOCK, BESIDE, Direction.SOUTH);
            f.useItemOn(Hand.MAIN_HAND, BESIDE, Direction.SOUTH);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertEquals(2, check.getViolations());
        }
    }

    private static int state(String block, String half) {
        var registry = DataTables.defaults().registry();
        return registry.with(registry.block(block).defaultState(), "half", half);
    }

    /** Minecraft#startAttack's START, then Minecraft#startUseItem's use-on and use for each hand in one tick. */
    private static PacketOrderI startThenUseBothHands(JavaTickFixture f, int state) {
        f.player.compensatedWorld.updateBlock(DUG, state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STAND, Vec3.ZERO);
        PacketOrderI check = f.player.checkManager.getListener(PacketOrderI.class);
        f.tick(STAND, true);
        f.dig(PlayerAction.START_DESTROY_BLOCK, DUG, Direction.SOUTH);
        f.useItemOn(Hand.MAIN_HAND, DUG, Direction.SOUTH);
        f.useItem(Hand.MAIN_HAND, 0, 0);
        f.useItemOn(Hand.OFF_HAND, DUG, Direction.SOUTH);
        f.useItem(Hand.OFF_HAND, 0, 0);
        return check;
    }
}
