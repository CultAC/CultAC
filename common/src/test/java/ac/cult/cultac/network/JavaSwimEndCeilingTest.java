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
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A swimmer rising out of water that goes, under a ceiling. Player#updatePlayerPose stands it up at the end of the tick
 * that ends the swim, and the standing box meets the ceiling the swimming box clears. The server's flag for the ended
 * swim arrives before the next tick.
 */
class JavaSwimEndCeilingTest {
    private static final double CEILING = FLOOR_Y + 3.0;
    private static final double START = FLOOR_Y + 0.8;
    private static final double HOP = 0.3F;
    /** The highest feet of a standing box under the ceiling. */
    private static final double STANDING = CEILING - (double) 1.8F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theStandingBoxStopsAtTheCeiling(ClientVersion version) throws Exception {
        try (var f = hopped(version)) {
            assertExact(f.tick(new Vec3(0.5, STANDING, 0.5), false));
            // Entity#move zeroes the velocity the ceiling stopped.
            assertExact(f.tick(new Vec3(0.5, STANDING + fall(0.0), 0.5), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void aStopBesideTheCeilingFlags(ClientVersion version) throws Exception {
        for (double off : new double[] {-0.04, 0.04, 0.2}) {
            try (var f = hopped(version)) {
                PredictionResult result = f.tick(new Vec3(0.5, STANDING + off, 0.5), false);
                assertFalse(result.isExempt(), describe(result));
                assertFalse(result.getFlags().isEmpty(), off + " " + describe(result));
            }
        }
    }

    private static JavaTickFixture hopped(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, (int) CEILING, z), BlockIds.STONE.defaultState());
            }
        }
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y, 2));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.pose = Pose.SWIMMING;
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.place(new Vec3(0.5, START, 0.5), new Vec3(0.0, HOP, 0.0));
        f.player.swimState.onClientTick(true, false, false);
        f.player.sprintState.onClientTick(true);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        // The water goes at a time the hop's Entity#updateSwimming may or may not have seen, and is gone after it.
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.AIR.defaultState());
            }
        }
        assertExact(f.tick(new Vec3(0.5, START + HOP, 0.5), false));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.swimState.onServerFlag(false);
        return f;
    }

    /** LivingEntity#travelInAir's gravity and drag. */
    private static double fall(double velocity) {
        return (velocity - 0.08) * (double) 0.98F;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
