package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client in leather boots jumps with its body inside a powder snow block its feet are not in. Entity#baseTick
 * copies the previous tick's Entity#isInPowderSnow into wasInPowderSnow, and
 * LivingEntity#handleRelativeFrictionAndCalculateMovement sets deltaMovement y to 0.2 after a jumping move while it is
 * set and PowderSnowBlock#canEntityWalkOnPowderSnow holds, so the next tick rises (0.2 - 0.08) * 0.98.
 */
class JavaPowderSnowClimbCarryTest {
    private static final ServerboundPlayerInput IDLE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    // The body reaches 0.05 into the powder snow block at x 1; the feet stay in the air block at x 0.
    private static final double IN_SNOW_X = 0.75;
    private static final double CLEAR_OF_SNOW_X = 0.5;
    private static final double JUMP_Y = 0.42F;
    private static final double CLIMB_CARRY = (0.2 - 0.08) * 0.98F;
    private static final double FALL_CARRY = (JUMP_Y - 0.08) * 0.98F;

    @Test
    void aJumpInsidePowderSnowInLeatherBootsCarriesTheClimb() throws Exception {
        try (JavaTickFixture f = beside(IN_SNOW_X, true)) {
            PredictionResult jumped = jump(f, IN_SNOW_X);
            assertTrue(exact(jumped), describe(jumped));
            PredictionResult carried = rise(f, IN_SNOW_X, CLIMB_CARRY);
            assertTrue(exact(carried), describe(carried));
        }
    }

    @Test
    void theClimbCarryNeedsLeatherBootsAndPowderSnowContact() throws Exception {
        try (JavaTickFixture f = beside(IN_SNOW_X, false)) {
            jump(f, IN_SNOW_X);
            PredictionResult carried = rise(f, IN_SNOW_X, CLIMB_CARRY);
            assertFalse(exact(carried), describe(carried));
        }
        try (JavaTickFixture f = beside(IN_SNOW_X, false)) {
            jump(f, IN_SNOW_X);
            PredictionResult fell = rise(f, IN_SNOW_X, FALL_CARRY);
            assertTrue(exact(fell), describe(fell));
        }
        try (JavaTickFixture f = beside(CLEAR_OF_SNOW_X, true)) {
            jump(f, CLEAR_OF_SNOW_X);
            PredictionResult carried = rise(f, CLEAR_OF_SNOW_X, CLIMB_CARRY);
            assertFalse(exact(carried), describe(carried));
        }
    }

    @Test
    void theClimbCarryDoesNotAllowAFasterRise() throws Exception {
        try (JavaTickFixture f = beside(IN_SNOW_X, true)) {
            jump(f, IN_SNOW_X);
            PredictionResult faster = rise(f, IN_SNOW_X, JUMP_Y);
            assertFalse(exact(faster), describe(faster));
        }
    }

    /** Stands on the floor at {@code x} beside a powder snow block, one idle tick, then holds jump. */
    private static JavaTickFixture beside(double x, boolean leatherBoots) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.POWDER_SNOW.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        if (leatherBoots) {
            f.player
                    .getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.SLOT_BOOTS, new SimItemStack(ItemTypes.LEATHER_BOOTS, 1, Components.EMPTY));
        }
        f.place(new Vec3(x, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(IDLE);
        PredictionResult idle = f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
        assertTrue(exact(idle), describe(idle));
        f.input(JUMP);
        return f;
    }

    private static PredictionResult jump(JavaTickFixture f, double x) {
        return f.tick(new Vec3(x, FLOOR_Y + JUMP_Y, 0.5), false);
    }

    private static PredictionResult rise(JavaTickFixture f, double x, double rise) {
        return f.tick(new Vec3(x, FLOOR_Y + JUMP_Y + rise, 0.5), false);
    }
}
