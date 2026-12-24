package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A client sneaking forward-right on a floor's edge, which holds Z, walks along a wall on X and stops 1.6E-4
 * short of it. Entity#collide clips X at the wall. Entity#move skips setPos, so the player stays within
 * LocalPlayer#sendPosition's 2.0E-4 threshold and the client sends only its status, with a horizontal collision.
 */
class JavaSneakWithheldWallContactTest {
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);

    private static final double DX = 323.0;
    private static final double DY = FLOOR_Y + 19.0;
    private static final double DZ = -111.0;
    private static final double Z = 111.28981501507914;
    private static final float YAW = -401.3403625488281F;
    private static final float PITCH = 52.49976348876953F;
    private static final double[] X = {
        -322.6737169906414, -322.67807164771733, -322.6831062934651, -322.6885122130707, -322.6941208482264,
        -322.69984016608527
    };
    // Entity#deltaMovement on Z the client carried into the withheld tick, and the pre-back-off input of these keys
    // at this yaw.
    private static final double CARRIED_Z = 0.049903780695247445;
    private static final double INPUT_Z = 0.04149289955942887;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    @Test
    void theWithheldTickAgainstTheWallIsSneakSlowed() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fixture(client)) {
                approach(f, 0.0D);
                f.statusTick(true, true);
                PredictionResult withheld = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(withheld), client + " withheld: " + describe(withheld));
                f.tickEnd();
                PredictionResult held = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(held), client + " held: " + describe(held));
            }
        }
    }

    @Test
    void rotationOnlyContactWithTheZWallIsSneakSlowed() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fixture(client)) {
                double initialGap = X[5] + DX - 0.3F;
                approach(f, 0.000257505 - initialGap, true);
                rotate(f, YAW - 90.0F, PITCH + 1.0F);
                PredictionResult contact = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(contact), client + " Z contact: " + describe(contact));
                f.tickEnd();
                PredictionResult held = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(held), client + " Z hold: " + describe(held));
            }
        }
    }

    @Test
    void excessMovementAwayFromTheWallStillFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fixture(client)) {
                approach(f, 0.0D);
                f.input(new ServerboundPlayerInput(false, true, true, false, false, true, true));
                assertRejected(f.tick(at(X[5] + 0.09, Z), true), "NoSneakSlow");
            }
        }
    }

    @Test
    void aStatusOnlyClaimWhereTheClientWouldMoveStillFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fixture(client)) {
                approach(f, 0.001D);
                f.statusTick(true, true);
                assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "NoSneakSlow");
            }
        }
    }

    private static JavaTickFixture fixture(ClientVersion client) throws Exception {
        return new JavaTickFixture(
                client == ClientVersion.V_1_21_11 ? ProtocolVersion.V1_21_11 : ProtocolVersion.MODEL, client);
    }

    /** A fixed translation of the approach varies only the distance left to the wall. */
    private static void approach(JavaTickFixture f, double gap) {
        approach(f, gap, false);
    }

    private static void approach(JavaTickFixture f, double gap, boolean zWall) {
        build(f, zWall);
        f.input(new ServerboundPlayerInput(true, false, false, true, false, true, true));
        float yaw = zWall ? YAW - 90.0F : YAW;
        f.player.xRot = yaw;
        f.player.yRot = PITCH;
        rotate(f, yaw, PITCH);
        double z = CARRIED_Z;
        for (int tick = 0; tick < X.length - 1; tick++) z = z / GROUND_FRICTION - INPUT_Z;
        double x = (X[0] + 322.6706077339187) * GROUND_FRICTION;
        f.place(approachPosition(X[0] + gap, zWall), new Vec3(zWall ? z : x, -0.0784000015258789, zWall ? -x : z));
        f.player.isSneaking = true;
        for (int tick = 1; tick < X.length; tick++) {
            PredictionResult along = f.tick(approachPosition(X[tick] + gap, zWall), true);
            assertTrue(exact(along), "along the wall " + tick + ": " + describe(along));
        }
    }

    private static Vec3 approachPosition(double x, boolean zWall) {
        return zWall ? new Vec3(Z + DZ, FLOOR_Y, -(x + DX)) : at(x, Z);
    }

    private static void rotate(JavaTickFixture f, float yaw, float pitch) {
        var packet = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, true, true, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }

    private static Vec3 at(double x, double z) {
        return new Vec3(x + DX, -19.0 + DY, z + DZ);
    }

    /** The full cubes of the grid around the wall, rows z 109..113 from x -325 to -320, translated by (DX, DY, DZ). */
    private static void build(JavaTickFixture f, boolean zWall) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        String[][] layers = {
            // y -20
            {"######", "######", "##..##", "##.###", "######"},
            // y -19
            {"...###", "#..###", "##..##", "##..##", "######"},
            // y -18
            {"....##", "#...##", "#...##", "##...#", "##...#"},
        };
        for (int y = 0; y < layers.length; y++) {
            for (int row = 0; row < 5; row++) {
                for (int col = 0; col < 6; col++) {
                    if (layers[y][row].charAt(col) != '#') continue;
                    int bx = -325 + col + (int) DX;
                    int bz = 109 + row + (int) DZ;
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(zWall ? bz : bx, -20 + y + (int) DY, zWall ? -bx - 1 : bz),
                            BlockIds.STONE.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }
}
