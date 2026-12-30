package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderSize;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** A move through a wall of the world border flags where every border the client can hold has that wall. */
class WorldBorderPhaseTest {
    private static final Vec3 INSIDE = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.6);
    private static final Vec3 OUTSIDE = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.8);

    /** After 170 ticks a lerp of 0.0125 a side and tick has its wall at 8, one started 40 ticks later at 9. */
    @Test
    void aWallOnlyTheEarliestStartHasIsNoPhase() throws Exception {
        assertEquals(0, lerped(10.0, 400L, 170, 40), "the client can still hold the wall at 9");
    }

    @Test
    void aMoveThroughTheWallOfEveryStartFlags() throws Exception {
        assertEquals(1, lerped(10.0, 400L, 170, 0), "one start");
        assertEquals(1, lerped(10.0, 400L, 180, 10), "both starts have their wall at 8");
    }

    /** The lerp ends after 160 ticks for the earliest start and after 180 for the latest. */
    @Test
    void theLastWallStopsAMoveOnceEveryStartHasReachedIt() throws Exception {
        assertEquals(0, lerped(16.0, 160L, 165, 20), "the latest start still runs");
        assertEquals(1, lerped(16.0, 160L, 185, 20), "every start has ended");
    }

    @Test
    void aSizePacketTheClientHasNotAnsweredLeavesEitherWallOpen() throws Exception {
        assertEquals(0, resized(18.0, 16.0, false));
        assertEquals(1, resized(18.0, 16.0, true));
    }

    @Test
    void aMoveThroughTheWallOfABorderAtRestFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            initialize(f, 16.0);
            assertEquals(1, phases(f));
        }
    }

    private static int lerped(double size, long duration, int ticks, int receiptTicks) throws Exception {
        try (var f = new JavaTickFixture()) {
            initialize(f, 20.0);
            var packet = new ClientboundSetBorderLerpSize(20.0, size, duration);
            f.player
                    .checkManager
                    .getWorldBorder()
                    .onSetBorderLerpSize(
                            new PacketSendEvent<>(
                                    f.fixture.user,
                                    ConnectionPhase.PLAY,
                                    ClientboundPackets.SET_BORDER_LERP_SIZE,
                                    packet,
                                    false),
                            f.player,
                            packet);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < receiptTicks; tick++) f.tickEnd();
            settle(f);
            for (int tick = receiptTicks; tick < ticks; tick++) f.tickEnd();
            return phases(f);
        }
    }

    private static int resized(double from, double to, boolean answered) throws Exception {
        try (var f = new JavaTickFixture()) {
            initialize(f, from);
            var packet = new ClientboundSetBorderSize(to);
            f.player
                    .checkManager
                    .getWorldBorder()
                    .onSetBorderSize(
                            new PacketSendEvent<>(
                                    f.fixture.user,
                                    ConnectionPhase.PLAY,
                                    ClientboundPackets.SET_BORDER_SIZE,
                                    packet,
                                    false),
                            f.player,
                            packet);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
            if (answered) f.pongThrough(f.player.lastTransactionSent.get());
            return phases(f);
        }
    }

    private static void initialize(JavaTickFixture f, double size) {
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        var packet = new ClientboundInitializeBorder(0.0, 0.0, size, size, 0L, 29_999_984);
        f.player
                .checkManager
                .getWorldBorder()
                .onInitializeBorder(
                        new PacketSendEvent<>(
                                f.fixture.user,
                                ConnectionPhase.PLAY,
                                ClientboundPackets.INITIALIZE_BORDER,
                                packet,
                                false),
                        f.player,
                        packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        settle(f);
    }

    private static void settle(JavaTickFixture f) {
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The Phase flags of a move through the wall at 8, judged by a check no other one's setback silences. */
    private static int phases(JavaTickFixture f) {
        f.place(INSIDE, Vec3.ZERO);
        f.tick(INSIDE, true);
        f.place(INSIDE, Vec3.ZERO);
        var phase = new RecordingPhase(f.player);
        phase.move(INSIDE);
        phase.move(OUTSIDE);
        return phase.flags;
    }

    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        private void move(Vec3 to) {
            var move = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, true, false, true, false);
            onMovePlayer(
                    new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, move),
                    player,
                    move);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
