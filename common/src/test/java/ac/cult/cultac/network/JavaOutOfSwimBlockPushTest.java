package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaSwimFlagEchoTest.SNEAK_INPUT;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.SWIM_INPUT;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.command;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.crouched;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.echoedSprint;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.settle;
import static ac.cult.cultac.network.JavaSwimFlagEchoTest.walk;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Water reaches the feet of a swimmer whose low box was dry. A client that ended its swim before it applied the water
 * crouches, and a block another player places at its head lies in the crouched box, over the swimming one.
 * LocalPlayer#moveTowardsClosestSpace sets 0.1 away from that block, and the crouch, which no longer fits, slows no input.
 */
class JavaOutOfSwimBlockPushTest {
    private static final BlockPos FEET = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockPos HEAD = new BlockPos(0, FLOOR_Y + 1, 1);
    /** The corner nearest the block's east side is the last LocalPlayer#aiStep pushes. */
    private static final double PUSHED = 0.1 - SWIM_INPUT;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aBlockInTheCrouchedBoxPushesAClientOutOfItsSwim(ClientVersion version) throws Exception {
        try (var f = outOfSwim(version)) {
            block(f);
            PredictionResult pushed = walk(f, -PUSHED);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    /** Player#updatePlayerPose finds no room for the crouch under the block, so the low box ends the push. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theBlockPushesOneTickAlone(ClientVersion version) throws Exception {
        try (var f = outOfSwim(version)) {
            block(f);
            walk(f, -PUSHED);
            PredictionResult carried = walk(f, -(PUSHED * 0.8F - SWIM_INPUT));
            assertTrue(exact(carried), describe(carried));
        }
        try (var f = outOfSwim(version)) {
            block(f);
            walk(f, -PUSHED);
            assertRejected(walk(f, -0.1 - SWIM_INPUT), "Speed");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theSamePushWithoutTheBlockFlags(ClientVersion version) throws Exception {
        try (var f = outOfSwim(version)) {
            assertRejected(walk(f, -PUSHED), "Speed");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aFasterPushFlags(ClientVersion version) throws Exception {
        try (var f = outOfSwim(version)) {
            block(f);
            assertRejected(walk(f, -PUSHED - 0.07), "Speed");
        }
    }

    /** The low box of a swim that certainly holds lies under the block. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theBlockPushesNoSwimmer(ClientVersion version) throws Exception {
        try (var f = crouched(version, true)) {
            f.water(FEET, FEET);
            echoedSprint(f, 0.0);
            block(f);
            assertRejected(walk(f, -PUSHED), "Speed");
        }
    }

    private static JavaTickFixture outOfSwim(ClientVersion version) throws Exception {
        var f = crouched(version, true);
        double speed = echoedSprint(f, 0.0) * 0.9F + SNEAK_INPUT;
        f.player.compensatedWorld.updateBlock(FEET, BlockIds.WATER.defaultState());
        command(f, PlayerCommandAction.STOP_SPRINTING);
        PredictionResult end = walk(f, speed);
        assertTrue(end.getFlags().isEmpty(), "end " + describe(end));
        settle(f);
        return f;
    }

    private static void block(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(HEAD, BlockIds.STONE.defaultState());
        settle(f);
    }
}
