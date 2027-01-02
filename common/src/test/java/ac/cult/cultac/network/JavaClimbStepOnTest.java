package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaClimbStepOnTest {
    private static final double CLIMB = (0.2 - 0.08) * 0.98F;
    // Ground friction reads the floor before the slime. The climb is over the 0.1 below which SlimeBlock#stepOn slows.
    private static final double SLIDE = 0.18 * (0.6F * 0.91F);

    @Test
    void wallClimbPrecedesSlimeStep() throws Exception {
        PredictionResult climb = slide(true, 0.0);
        assertTrue(exact(climb), describe(climb));
    }

    @Test
    void pastTheCarriedSlideFlags() throws Exception {
        PredictionResult faster = slide(true, 0.06);
        assertFalse(exact(faster), describe(faster));
    }

    @Test
    void withoutTheLadderTheSlideMustSlow() throws Exception {
        PredictionResult walk = slide(false, 0.0);
        assertFalse(exact(walk), describe(walk));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theClimbEndsWithTheWallContact(ClientVersion version) throws Exception {
        try (var f = fixture(version, true)) {
            Vec3 at = climb(f);
            double rise = CLIMB;
            double z = SLIDE * (0.8F * 0.91F);
            for (int tick = 0; tick < 2; tick++) {
                rise = (rise - 0.08) * 0.98F;
                at = at.add(0, rise, z);
                z *= 0.91F;
                PredictionResult fall = f.tick(at, false);
                assertTrue(exact(fall), tick + " " + describe(fall));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void climbingOnFasterFlags(ClientVersion version) throws Exception {
        try (var f = fixture(version, true)) {
            Vec3 at = climb(f);
            PredictionResult climb = f.tick(at.add(0, CLIMB + 0.03, SLIDE * (0.8F * 0.91F)), false);
            assertFalse(exact(climb), describe(climb));
        }
    }

    @Test
    void keysAlongATouchedWallClimbTheLadderBehindIt() throws Exception {
        PredictionResult climb = keysAlongTheWall(0.0);
        assertTrue(exact(climb), describe(climb));
    }

    @Test
    void pastTheSlideOfThoseKeysFlags() throws Exception {
        PredictionResult faster = keysAlongTheWall(0.06);
        assertFalse(exact(faster), describe(faster));
    }

    /** The body touches the wall from the start, so only the keys push into it. */
    private static PredictionResult keysAlongTheWall(double extra) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11, true)) {
            f.place(new Vec3(1.0 - 0.3F, FLOOR_Y, 0.9), new Vec3(0, -0.08 * 0.98F, 0.07));
            f.player.xRot = -48.0F;
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            double z = 0.07 + 0.098 * Math.cos(Math.toRadians(48.0));
            Vec3 end = new Vec3(1.0 - 0.3F, FLOOR_Y, 0.9 + z);
            PredictionResult walk = f.tick(end, true);
            assertTrue(exact(walk), describe(walk));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            return f.tick(end.add(0, CLIMB, z * (0.6F * 0.91F) + extra), false);
        }
    }

    private static PredictionResult slide(boolean ladder, double extra) throws Exception {
        try (var f = fixture(ClientVersion.V_26_2, ladder)) {
            Vec3 end = reachWall(f);
            return f.tick(end.add(0, ladder ? CLIMB : 0.0, SLIDE + extra), !ladder);
        }
    }

    private static Vec3 climb(JavaTickFixture f) throws Exception {
        Vec3 at = reachWall(f).add(0, CLIMB, SLIDE);
        PredictionResult climb = f.tick(at, false);
        assertTrue(exact(climb), describe(climb));
        return at;
    }

    /** The collision starts the climb after travel into the ladder. */
    private static Vec3 reachWall(JavaTickFixture f) throws Exception {
        f.place(new Vec3(0.68, FLOOR_Y, 0.95), new Vec3(0.05, -0.08 * 0.98F, 0.18));
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        Vec3 end = new Vec3(1.0 - 0.3F, FLOOR_Y, 1.13);
        PredictionResult first = f.tick(end, true);
        assertTrue(exact(first), describe(first));
        return end;
    }

    private static JavaTickFixture fixture(ClientVersion version, boolean ladder) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var world = f.player.compensatedWorld;
        world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 1), BlockIds.SLIME_BLOCK.defaultState());
        for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
            world.updateBlock(new BlockPos(1, y, 1), BlockIds.STONE.defaultState());
            world.updateBlock(new BlockPos(0, y, 2), BlockIds.STONE.defaultState());
            if (ladder) world.updateBlock(new BlockPos(0, y, 1), BlockIds.LADDER.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        return f;
    }
}
