package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client walks out of a cobweb into flowing water beside its source. Entity#move zeroes deltaMovement for the
 * cobweb's stuck-speed multiplier, then LivingEntity#checkFallDamage pushes the client, out of water before the move,
 * by the current at its post-move box. The source drains before the next tick, which starts in still water and in the
 * cobweb, and carries that push after LivingEntity#travelInAir's drag.
 */
class JavaStuckWaterEntryCurrentTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final BlockPos COBWEB = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockPos FLOWING = new BlockPos(0, FLOOR_Y, 1);
    private static final BlockPos SOURCE = new BlockPos(-1, FLOOR_Y, 1);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.69);
    private static final double STUCK = 0.25D;
    private static final double CURRENT = 0.014D;
    private static final double DRAG = 0.6F * 0.91F;

    @Test
    void theCurrentAfterTheStuckResetCarriesIntoTheNextTick() throws Exception {
        try (var f = fixture()) {
            PredictionResult swim = walkIn(f, 0.0D);
            assertTrue(exact(swim), describe(swim));
        }
    }

    /** A client that moves the carried current's worth again needs more input than the water gives. */
    @Test
    void aSecondCarriedCurrentIsSpeed() throws Exception {
        try (var f = fixture()) {
            assertRejected(walkIn(f, CURRENT * DRAG * STUCK), "Speed");
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(COBWEB, BlockIds.COBWEB.defaultState());
        int water = BlockIds.WATER.defaultState();
        f.player.compensatedWorld.updateBlock(SOURCE, water);
        f.player.compensatedWorld.updateBlock(FLOWING, DataTables.defaults().registry().with(water, "level", "1"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        return f;
    }

    /** Stands in the cobweb, walks into the water, then walks on moving {@code extraX} more; the last prediction. */
    private static PredictionResult walkIn(JavaTickFixture f, double extraX) {
        f.place(START, new Vec3(0.0, RESTING_Y, 0.0));
        f.input(NONE);
        PredictionResult stand = f.tick(START, true);
        assertTrue(exact(stand), describe(stand));

        f.input(FORWARD);
        float groundSpeed = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
        Vec3 walk = ClientMoveInput.of(f, FORWARD, 1.0F, groundSpeed, 0.0F);
        Vec3 entered = START.add(walk.x * STUCK, 0.0, walk.z * STUCK);
        PredictionResult entry = f.tick(entered, true);
        assertTrue(exact(entry), describe(entry));

        f.player.compensatedWorld.updateBlock(SOURCE, BlockIds.AIR.defaultState());
        Vec3 swim = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
        double carriedX = CURRENT * DRAG;
        Vec3 swam = entered.add((carriedX + swim.x) * STUCK + extraX, 0.0, swim.z * STUCK);
        return f.tick(swam, true);
    }
}
