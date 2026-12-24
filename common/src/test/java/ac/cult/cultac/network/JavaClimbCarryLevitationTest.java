package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A levitating player climbs a ladder against its wall. LivingEntity#handleRelativeFrictionAndCalculateMovement leaves
 * 0.2 after the horizontal collision, and LivingEntity#travelInAir moves it towards 0.05 per levitation level by a
 * fifth in place of subtracting gravity.
 */
class JavaClimbCarryLevitationTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double CARRY = (0.2 - 0.08) * 0.98F;
    private static final double LEVITATING_CARRY = (0.2 + (0.05 - 0.2) * 0.2) * 0.98F;
    // Against the north-facing ladder's plate at z = 13/16, well above the floor.
    private static final Vec3 AT_LADDER = new Vec3(0.5, FLOOR_Y + 3, 0.8125 - 0.3);

    @Test
    void aLevitatingClimbIsExactOnEveryTick() throws Exception {
        try (var f = climbing(true)) {
            for (int tick = 2; tick < 8; tick++) {
                PredictionResult result = climbTo(f, tick * LEVITATING_CARRY);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
            }
        }
    }

    @Test
    void aClimbFasterThanLevitationLeavesItIsNotExact() throws Exception {
        try (var f = climbing(true)) {
            PredictionResult result = climbTo(f, LEVITATING_CARRY + 0.2);
            assertFalse(exact(result), describe(result));
        }
    }

    @Test
    void aClimbWithoutLevitationKeepsGravity() throws Exception {
        try (var f = climbing(false)) {
            PredictionResult result = climbTo(f, CARRY + LEVITATING_CARRY);
            assertFalse(exact(result), describe(result));
        }
        try (var f = climbing(false)) {
            PredictionResult result = climbTo(f, 2 * CARRY);
            assertTrue(exact(result), describe(result));
        }
    }

    /** A ladder column and its wall, one climbing tick up from {@link #AT_LADDER}. */
    private static JavaTickFixture climbing(boolean levitating) throws Exception {
        var f = new JavaTickFixture();
        for (int y = FLOOR_Y; y < FLOOR_Y + 10; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.LADDER.defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 1), BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.player.xRot = f.player.lastTickXRot = 0.0F;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
        if (levitating) f.pongThrough(levitation(f));
        double carry = levitating ? LEVITATING_CARRY : CARRY;
        f.place(AT_LADDER, new Vec3(0, carry, 0));
        f.input(FORWARD);
        PredictionResult result = climbTo(f, carry);
        assertTrue(exact(result), "first tick: " + describe(result));
        return f;
    }

    private static PredictionResult climbTo(JavaTickFixture f, double height) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        Vec3 to = AT_LADDER.add(0, height, 0);
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, f.player.xRot, f.player.yRot, false, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    private static int levitation(JavaTickFixture f) {
        var packet = new ClientboundUpdateMobEffect(f.player.entityID, "minecraft:levitation", 0);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onUpdateMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }
}
