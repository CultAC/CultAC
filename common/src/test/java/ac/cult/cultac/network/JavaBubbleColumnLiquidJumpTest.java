package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A rise through an upward bubble column under water with jump held. Entity#onInsideBubbleColumn caps the velocity
 * Entity#applyEffectsFromBlocks stores after travel at 0.7, and the next tick's LivingEntity#jumpInLiquid adds its
 * 0.04F on top of that cap before travel moves the player.
 */
class JavaBubbleColumnLiquidJumpTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final double CAPPED = 0.7;
    private static final double JUMPED = CAPPED + 0.04F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theLiquidJumpRisesPastTheColumnsCap(ClientVersion version) throws Exception {
        try (var f = column(version)) {
            f.input(JUMP);
            Vec3 at = new Vec3(0.5, FLOOR_Y + 2, 0.5);
            for (int tick = 0; tick < 3; tick++) {
                at = at.add(0, JUMPED, 0);
                PredictionResult result = f.tick(at, false);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aRiseAboveTheJumpedCapFlags(ClientVersion version) throws Exception {
        try (var f = column(version)) {
            f.input(JUMP);
            Vec3 at = new Vec3(0.5, FLOOR_Y + 2, 0.5).add(0, JUMPED, 0);
            assertTrue(exact(f.tick(at, false)));
            assertRejected(f.tick(at.add(0, JUMPED + 0.01, 0), false), "VerticalOffset");
        }
    }

    /** A one-block upward column from the floor, the player in it with the column's capped velocity. */
    private static JavaTickFixture column(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        int up = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
        for (int y = FLOOR_Y; y < FLOOR_Y + 16; y++) f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), up);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.5, FLOOR_Y + 2, 0.5), new Vec3(0, CAPPED, 0));
        return f;
    }
}
