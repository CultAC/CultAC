package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A player thrown along the ground crosses a skull at the edge of its block in one tick. Entity#collide steps up to the
 * skull's height and never back down, so the step ends over nothing. The collision still changed the vertical move, and
 * Block#updateEntityMovementAfterFallOn leaves no vertical velocity.
 */
class JavaStepOverNothingTest {
    private static final double LEDGE = FLOOR_Y + 1;
    private static final double SKULL = 0.5;
    private static final double THROW = 1.3;
    private static final double START_Z = 0.9;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void theFallStartsAgain(ClientVersion version) throws Exception {
        try (var f = steppedOver(version)) {
            PredictionResult fall = f.tick(next(JavaTickFixture.RESTING_Y), false);
            assertTrue(exact(fall), describe(fall));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aRiseBelowTheStepsHeightFlags(ClientVersion version) throws Exception {
        try (var f = steppedOver(version)) {
            assertRejected(f.tick(next(0.2), false), "VerticalOffset");
        }
    }

    private static Vec3 next(double y) {
        return new Vec3(0.5, LEDGE + SKULL + y, START_Z + THROW + THROW * (0.6F * 0.91F));
    }

    /** A velocity that rises over the skull ends there as well, but claims no ground over nothing. */
    private static JavaTickFixture steppedOver(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(
                new BlockPos(0, FLOOR_Y + 1, 1),
                registry.block("minecraft:skeleton_skull").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.5, LEDGE, START_Z), Vec3.ZERO);
        f.player.onGround = f.player.lastOnGround = true;
        var processor = f.player.checkManager.getSimulationProcessor();
        processor.setLastOnGround(DesyncStatus.TRUE);
        processor.seedStartingVelocities(
                List.of(new Vec3(0.0, JavaTickFixture.RESTING_Y, THROW), new Vec3(0.0, SKULL, THROW)));
        PredictionResult step = f.tick(new Vec3(0.5, LEDGE + SKULL, START_Z + THROW), true);
        assertTrue(exact(step), describe(step));
        assertTrue(
                step.getRealities().stream()
                        .allMatch(reality -> reality.getValidMovements().isCanStep()),
                "only a step ends on the ground");
        return f;
    }
}
