package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * LivingEntity#tick runs aiStep for a dying player until LocalPlayer#tickDeath removes it at deathTime 20, so a dead
 * client still travels and sends its moves; none of them reaches the server.
 */
class DeadLocalPlayerTravelTest {
    private static final double X = 0.5;
    private static final double Z = 0.5;
    private static final float YAW = 90.0F;
    private static final float PITCH = 0.0F;
    /** The dying client's y from its teleport answer to its landing on the floor. */
    private static final double[] SLIDE = slide(FLOOR_Y + 0.8);

    /** Gravity from rest, then LivingEntity#handleOnClimbable's -0.15F each tick until the floor. */
    private static double[] slide(double start) {
        List<Double> ys = new ArrayList<>(List.of(start, start + JavaTickFixture.RESTING_Y));
        while (ys.get(ys.size() - 1) > FLOOR_Y) ys.add(Math.max(FLOOR_Y, ys.get(ys.size() - 1) - (double) 0.15F));
        return ys.stream().mapToDouble(Double::doubleValue).toArray();
    }

    @Test
    void everyTickOfADyingPlayersSlideIsPredictedAndHeldFromTheServer() throws Exception {
        try (JavaTickFixture f = dyingInAVine()) {
            for (int tick = 0; tick < SLIDE.length; tick++) {
                PredictionResult before = lastPrediction(f);
                PacketReceiveEvent<ServerboundMovePlayer> move = f.move(at(SLIDE[tick]), tick == SLIDE.length - 1);
                f.tickEnd();
                assertTrue(move.isCancelled(), "tick " + tick + ": a dead player's move reached the server");
                PredictionResult result = lastPrediction(f);
                assertNotSame(before, result, "tick " + tick + " committed no prediction");
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
        }
    }

    @Test
    void aDyingPlayerClimbingTheVineStillFlags() throws Exception {
        try (JavaTickFixture f = dyingInAVine()) {
            f.move(at(SLIDE[0]), false);
            f.tickEnd();
            PredictionResult before = lastPrediction(f);
            PacketReceiveEvent<ServerboundMovePlayer> rise = f.move(at(SLIDE[0] + 0.42), false);
            f.tickEnd();
            assertTrue(rise.isCancelled(), "a dead player's move reached the server");
            assertNotSame(before, lastPrediction(f), "the rise committed no prediction");
            assertRejected(lastPrediction(f), "VerticalOffset");
        }
    }

    /** Killed in a vine column, then placed back above the floor it slides down to. */
    private static JavaTickFixture dyingInAVine() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.VINE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        f.teleport(f.player.sendTrailingTransaction(), at(SLIDE[0]), new RelativeFlag(0), YAW, PITCH, YAW, PITCH);
        var health = new ClientboundSetHealth(0.0F, 17, 9.0F);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_HEALTH, health, false);
        new PacketPlayerRespawn().onSetHealth(event, f.player, health);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static Vec3 at(double y) {
        return new Vec3(X, y, Z);
    }

    private static PredictionResult lastPrediction(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
