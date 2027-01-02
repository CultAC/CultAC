package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsD;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#shouldStopSwimSprinting keeps a swimmer's sprint without forward impulse while shift is held. Before
 * 1.21.9 KeyMapping#releaseAll leaves an active toggle sneak down through a screen, so a swimmer sinking with toggle
 * sneak opens and closes the inventory with the sprint flag still set and no movement key held.
 */
class InventoryBSwimSneakTest {
    private static final double NO_SHIFT_DELTA = -0.16506865793466569;
    private static final double NOT_SWIMMING_DELTA = -0.13999999910593033;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 1.5, 0.5);

    /** Sinking with sneak held, no forward key: vanilla keeps the sprint, so the close shows no movement. */
    @Test
    void closingWhileSinkingWithSneakHeldDoesNotFlag() throws Exception {
        try (var f = sinkingSwimmer(ClientVersion.V_1_21_7, true, -0.20166865711659193)) {
            assertEquals(0, closeViolations(f));
        }
    }

    /** From 1.21.9 ToggleKeyMapping#release turns the toggle off as a screen opens. */
    @Test
    void closingWithSneakHeldThroughTheScreenFlagsFromTheVersionThatReleasesIt() throws Exception {
        try (var f = sinkingSwimmer(ClientVersion.V_1_21_9, true, -0.20166865711659193)) {
            assertEquals(1, closeViolations(f));
        }
    }

    /** Without shift and off the ground the stop check ends the sprint, so a sprint still set needed forward impulse. */
    @Test
    void closingWithASprintTheStopCheckEndsFlags() throws Exception {
        try (var f = sinkingSwimmer(ClientVersion.V_1_21_7, false, NO_SHIFT_DELTA)) {
            assertEquals(1, closeViolations(f));
        }
    }

    /** A sprinter in water who is not swimming takes shouldStopRunSprinting, which shift does not keep. */
    @Test
    void closingWithShiftHeldWhileNotSwimmingFlags() throws Exception {
        try (var f = inWater(ClientVersion.V_1_21_7, false, true, NOT_SWIMMING_DELTA)) {
            assertEquals(1, closeViolations(f));
        }
    }

    private static JavaTickFixture sinkingSwimmer(ClientVersion version, boolean shift, double deltaY)
            throws Exception {
        return inWater(version, true, shift, deltaY);
    }

    private static JavaTickFixture inWater(ClientVersion version, boolean swimming, boolean shift, double deltaY)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.water(new BlockPos(-1, FLOOR_Y, -1), new BlockPos(1, FLOOR_Y + 4, 1));
        f.player.pose = swimming ? Pose.SWIMMING : Pose.STANDING;
        f.player.swimState.onServerFlag(swimming);
        f.player.isSprinting = true;
        f.player.sprintState.onServerFlag(true);
        f.player.xRot = 0;
        f.player.yRot = 60;
        f.place(START, new Vec3(0, -0.1, 0));
        f.input(new ServerboundPlayerInput(false, false, false, false, false, shift, false));
        PredictionResult result = f.tick(START.add(0, deltaY, 0), false);
        assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
        assertEquals(swimming, result.getSimulationContext().getWorldData().isSwimming());
        assertTrue(f.player.isClientSprinting());
        return f;
    }

    private static double closeViolations(JavaTickFixture f) {
        f.player.openWindow.onClientOpenOrCloseWindow(true);
        var close = new ServerboundContainerClose(0);
        var check = f.player.checkManager.getListener(MultiActionsD.class);
        check.onContainerClose(
                new PacketReceiveEvent<>(
                        f.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.CONTAINER_CLOSE, close),
                f.player,
                close);
        return check.getViolations();
    }
}
