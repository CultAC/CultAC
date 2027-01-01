package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A crouched client stands on a flower pot in a field of them, whose collision boxes are 10/16 apart. A slow step to the
 * side leaves its pot before the box reaches the next one, so Player#maybeBackOffFromEdge holds that axis, while a
 * step of 0.05 further lands on both. The other axis shows the keys and deltaMovement keeps the held one.
 */
class JavaSneakEdgeNarrowGapTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, false);
    private static final float YAW = 25.0F;
    private static final float GROUND_SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double TOP = FLOOR_Y + 1.375;
    // A pot spans 5/16 to 11/16 of its block: the box leaves the one at x = 0 after 0.01 and meets the next after 0.035.
    private static final double START_X = 11.0 / 16.0 + 0.3 - 0.01;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theHeldAxisReleasesIntoTheNextStep(ClientVersion version) throws Exception {
        try (var f = stand(version)) {
            Vec3 input = input(f);
            assertTrue(input.x > 0.01 && input.x < 0.035, "x " + input.x);
            Vec3 held = f.player.packetStateData.clientSidePosition.add(0.0, 0.0, input.z);
            PredictionResult press = f.tick(held, true);
            assertTrue(exact(press), "press " + describe(press));

            Vec3 next = ClientMoveInput.of(f, SNEAK_LEFT, 0.3F, GROUND_SPEED, YAW);
            Vec3 delta = new Vec3(input.x * GROUND_FRICTION + next.x, 0.0, input.z * GROUND_FRICTION + next.z);
            PredictionResult release = f.tick(held.add(delta.x, 0.0, delta.z), true);
            assertTrue(exact(release), "release " + describe(release));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void anUnslowedStepBesideTheGapStillFlags(ClientVersion version) throws Exception {
        try (var f = stand(version)) {
            Vec3 input = input(f);
            Vec3 held = f.player.packetStateData.clientSidePosition.add(0.0, 0.0, input.z / 0.3F);
            assertFalse(f.tick(held, true).getFlags().isEmpty());
        }
    }

    private static Vec3 input(JavaTickFixture f) {
        f.input(SNEAK_LEFT);
        return ClientMoveInput.of(f, SNEAK_LEFT, 0.3F, GROUND_SPEED, YAW);
    }

    private static JavaTickFixture stand(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        int pot = DataTables.defaults().registry().block("minecraft:flower_pot").defaultState();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 1, z), pot);
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        Vec3 start = new Vec3(START_X, TOP, 0.5);
        f.place(start, new Vec3(0, -0.0784000015258789, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.input(SHIFT);
        PredictionResult still = f.tick(start, true);
        assertTrue(exact(still), "still " + describe(still));
        // A client that stands still and looks around sends its rotation without a position.
        for (int tick = 0; tick < 2; tick++) {
            f.player.xRot = YAW - 2 + tick;
            var look = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, 0.0F, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, look), f.player, look);
            f.tickEnd();
        }
        f.player.xRot = YAW;
        return f;
    }
}
