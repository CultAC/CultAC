package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.multiactions.MultiActionsD;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * From 1.21.9 the client releases every key mapping, toggled ones included, when a screen opens, so a swimmer still
 * holding only sneak at an inventory close is not a vanilla input.
 */
class InventoryBSwimSneakTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 1.5, 0.5);

    @Test
    void closingWhileSwimmingWithOnlySneakHeldFlags() throws Exception {
        try (var f = inWater(true, true, -0.20166865711659193)) {
            assertEquals(1, closeViolations(f));
        }
    }

    private static JavaTickFixture inWater(boolean swimming, boolean shift, double deltaY) throws Exception {
        var f = new JavaTickFixture();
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
