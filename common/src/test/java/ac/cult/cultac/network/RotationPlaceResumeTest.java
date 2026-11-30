package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.data.HitData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import org.junit.jupiter.api.Test;

/**
 * The use-ons of a player looking straight up at a block beside its feet: the ray of every look misses. A use-on check
 * that flagged holds the next use-on for its tick's look; one that runs again missed the use-ons in between.
 */
class RotationPlaceResumeTest {
    private static final Vec3 FEET = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final BlockPos TARGET = new BlockPos(2, JavaTickFixture.FLOOR_Y, 0);

    @Test
    void aUseOnCheckThatRunsAgainJudgesItsNextUseOnByThatUseOnsTick() throws Exception {
        assertFalse(secondUseOnHeld(true));
    }

    @Test
    void aUseOnCheckThatKeepsRunningHoldsTheUseOnAfterAFlagForItsTicksLook() throws Exception {
        assertTrue(secondUseOnHeld(false));
    }

    private static boolean secondUseOnHeld(boolean stopsInBetween) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            RotationPlace check = f.player.checkManager.getCheck(RotationPlace.class);
            f.player.checkManager.skipUnheld(true);
            check.hold(true, true);
            f.player.compensatedWorld.updateBlock(TARGET, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(FEET, Vec3.ZERO);
            f.player.xRot = f.player.lastTickXRot = 0;
            f.player.yRot = f.player.lastTickYRot = -90;

            BlockPlace first = useOn(f);
            check.onBlockPlace(first);
            assertFalse(first.isCancelled());
            check.onPostFlyingBlockPlace(first);
            assertEquals(1, check.getViolations());

            if (stopsInBetween) {
                check.hold(false, true);
                check.hold(true, true);
            }
            BlockPlace second = useOn(f);
            check.onBlockPlace(second);
            assertEquals(1, check.getViolations());
            boolean held = f.player.user.getCultConnection().forwardHold().gating(second);
            check.onPostFlyingBlockPlace(second);
            assertEquals(2, check.getViolations());
            assertFalse(f.player.user.getCultConnection().forwardHold().gating(second));
            return held;
        }
    }

    private static BlockPlace useOn(JavaTickFixture f) {
        int state = f.player.compensatedWorld.getBlockStateIdAt(TARGET);
        return new BlockPlace(
                f.player,
                Hand.MAIN_HAND,
                TARGET,
                Direction.UP,
                OfflineCultTestBootstrap.item("minecraft:stone"),
                new HitData(TARGET, new Vector3dm(0.5, 1, 0.5), Direction.UP, state));
    }
}
