package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * The client applies a tick lerp of the border in the bundle task of its flush ping, so its MovingBorderExtent starts
 * on the client tick the engine's lerp does, however many client ticks later the next ping is answered, and its
 * collision reads the size before the last update: one of two consecutive sizes of the lerp.
 */
class WorldBorderLerpReceiptTest {
    @Test
    void aLerpHandledOnEitherTickDecidesPositionsAwayFromItsEdge() throws Exception {
        for (int receiptTicks : new int[] {0, 1}) {
            try (var f = new JavaTickFixture()) {
                f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
                initialize(f, 1600.0);
                lerp(f, 1600.0, 600.0, 2000L, receiptTicks);
                for (int tick = 0; tick < 1000; tick++) f.tickEnd();
                PacketWorldBorder border = f.player.checkManager.getWorldBorder();
                double edge = border.getCurrentDiameter() / 2.0;
                assertEquals(
                        DesyncStatus.TRUE,
                        border.isInsideCloseToBorder(0.0, edge - 1.0, 1.0, 1.0),
                        "receiptTicks " + receiptTicks);
                assertEquals(DesyncStatus.FALSE, border.isInsideCloseToBorder(0.0, edge - 100.0, 1.0, 1.0));
                assertEquals(DesyncStatus.FALSE, border.isInsideCloseToBorder(0.0, edge + 150.0, 1.0, 1.0));
                // Twice the reach from the edge lies among the distances the client's possible sizes give.
                assertEquals(DesyncStatus.UNKNOWN, border.isInsideCloseToBorder(0.0, edge - 2.1, 1.0, 1.0));
            }
        }
    }

    /**
     * Shrinking by 0.0125 a tick from 10, the south edge is 7.9 to 7.875 for every client that started the lerp
     * on either tick, and getCollisionShape ceils it to 8: a player carried 0.2 towards it from 7.6 stops at 7.7.
     */
    @Test
    void aPlayerMovingIntoAShrinkingBorderHandledOnEitherTickStopsAtIt() throws Exception {
        for (int receiptTicks : new int[] {0, 1}) {
            try (var f = new JavaTickFixture()) {
                shrinkTo(f, receiptTicks);
                Vec3 start = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.6);
                f.place(start, Vec3.ZERO);
                f.tick(start, true);
                f.place(start, new Vec3(0.0, 0.0, 0.2));
                PredictionResult result = f.tick(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.7), true);
                assertTrue(
                        JavaTickFixture.exact(result),
                        "receiptTicks " + receiptTicks + " " + JavaTickFixture.describe(result));
            }
        }
    }

    @Test
    void aPlayerCannotMoveThroughAShrinkingBorderHandledOnEitherTick() throws Exception {
        for (int receiptTicks : new int[] {0, 1}) {
            try (var f = new JavaTickFixture()) {
                shrinkTo(f, receiptTicks);
                Vec3 start = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.6);
                f.place(start, Vec3.ZERO);
                f.tick(start, true);
                f.place(start, new Vec3(0.0, 0.0, 0.2));
                PredictionResult result = f.tick(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.8), true);
                assertFalse(
                        JavaTickFixture.exact(result),
                        "receiptTicks " + receiptTicks + " " + JavaTickFixture.describe(result));
            }
        }
    }

    private static void shrinkTo(JavaTickFixture f, int receiptTicks) {
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        initialize(f, 20.0);
        lerp(f, 20.0, 10.0, 400L, receiptTicks);
        for (int tick = receiptTicks; tick < 170; tick++) f.tickEnd();
    }

    private static void initialize(JavaTickFixture f, double size) {
        var packet = new ClientboundInitializeBorder(0.0, 0.0, size, size, 0L, 29_999_984);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** Sends a lerp, answers the ping before it, then the ping after it {@code receiptTicks} client ticks later. */
    private static void lerp(JavaTickFixture f, double from, double to, long length, int receiptTicks) {
        var packet = new ClientboundSetBorderLerpSize(from, to, length);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_BORDER_LERP_SIZE, packet, false);
        f.player.checkManager.getWorldBorder().onSetBorderLerpSize(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < receiptTicks; tick++) f.tickEnd();
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
