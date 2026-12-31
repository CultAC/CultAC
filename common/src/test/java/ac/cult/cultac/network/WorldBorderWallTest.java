package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderCenter;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderSize;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/** Entity#collide stops a player at the wall of the border the client holds, which its answer to the packet dates. */
class WorldBorderWallTest {
    private static final Vec3 START = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 7.6);

    @Test
    void aSizePacketMovesTheWallWithItsAnswer() throws Exception {
        assertTrue(resized(1.4, 1.1, false), "stopped at the old wall");
        assertFalse(resized(1.4, 0.1, false), "stopped at the new wall before the answer");
        assertTrue(resized(1.4, 0.1, true), "stopped at the new wall");
        assertFalse(resized(1.4, 1.1, true), "stopped at the old wall after the answer");
        assertFalse(resized(1.4, 0.6, true), "stopped at neither wall");
    }

    @Test
    void aCenterPacketMovesTheWallWithItsAnswer() throws Exception {
        assertTrue(moved(1.4, 1.1, false), "stopped at the old wall");
        assertFalse(moved(1.4, 0.1, false), "stopped at the new wall before the answer");
        assertTrue(moved(1.4, 0.1, true), "stopped at the new wall");
        assertFalse(moved(1.4, 1.1, true), "stopped at the old wall after the answer");
    }

    /** After 170 ticks a lerp of 0.0125 a side and tick has its wall at 8, one started 40 ticks later at 9. */
    @Test
    void aLerpStartsWithItsAnswer() throws Exception {
        assertTrue(lerped(1.4, 0.1, 0), "answered at once");
        assertFalse(lerped(1.4, 1.1, 0), "past the wall");
        assertTrue(lerped(1.4, 1.1, 40), "answered 40 ticks later");
        assertFalse(lerped(1.4, 0.1, 40), "short of the wall");
    }

    private static boolean resized(double carried, double moved, boolean answered) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
            initialize(f, 18.0);
            settle(f);
            int before = f.player.lastTransactionSent.get();
            var packet = new ClientboundSetBorderSize(16.0);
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
            f.pongThrough(answered ? f.player.lastTransactionSent.get() : before);
            return carry(f, carried, moved);
        }
    }

    private static boolean moved(double carried, double moved, boolean answered) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
            initialize(f, 18.0);
            settle(f);
            int before = f.player.lastTransactionSent.get();
            var packet = new ClientboundSetBorderCenter(0.0, -1.0);
            f.player
                    .checkManager
                    .getWorldBorder()
                    .onSetBorderCenter(
                            new PacketSendEvent<>(
                                    f.fixture.user,
                                    ConnectionPhase.PLAY,
                                    ClientboundPackets.SET_BORDER_CENTER,
                                    packet,
                                    false),
                            f.player,
                            packet);
            f.pongThrough(answered ? f.player.lastTransactionSent.get() : before);
            return carry(f, carried, moved);
        }
    }

    private static boolean lerped(double carried, double moved, int receiptTicks) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
            initialize(f, 20.0);
            settle(f);
            int before = f.player.lastTransactionSent.get();
            var packet = new ClientboundSetBorderLerpSize(20.0, 10.0, 400L);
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
            f.pongThrough(before);
            for (int tick = 0; tick < receiptTicks; tick++) f.tickEnd();
            settle(f);
            for (int tick = receiptTicks; tick < 170; tick++) f.tickEnd();
            return carry(f, carried, moved);
        }
    }

    /** Whether the prediction accepts {@code moved} to the south from a player carried {@code carried} that way. */
    private static boolean carry(JavaTickFixture f, double carried, double moved) {
        f.place(START, Vec3.ZERO);
        f.tick(START, true);
        f.place(START, new Vec3(0.0, 0.0, carried));
        PredictionResult result = f.tick(START.add(0.0, 0.0, moved), true);
        return JavaTickFixture.exact(result);
    }

    private static void settle(JavaTickFixture f) {
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void initialize(JavaTickFixture f, double size) {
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
    }

    @Disabled("Not ported: 99a1c57e")
    @Test
    void aSizePacketTheClientHasNotAnsweredLeavesTheOldWall() throws Exception {
        assertTrue(resized(1.4, 1.1, false), "stopped at the old wall");
        assertTrue(resized(1.4, 0.1, false), "stopped at the new wall");
        assertFalse(resized(1.4, 0.6, false), "stopped at neither wall");
        assertFalse(resized(1.4, 1.1, true), "stopped at the old wall after the answer");
        assertTrue(resized(1.4, 0.1, true), "stopped at the one wall left");
    }

    @Disabled("Not ported: 99a1c57e")
    @Test
    void aCenterPacketTheClientHasNotAnsweredLeavesTheOldWall() throws Exception {
        assertTrue(moved(1.4, 1.1, false), "stopped at the old wall");
        assertTrue(moved(1.4, 0.1, false), "stopped at the new wall");
        assertFalse(moved(1.4, 0.6, false), "stopped at neither wall");
        assertFalse(moved(1.4, 1.1, true), "stopped at the old wall after the answer");
    }

    /** The wall of a lerp from 20 to 10 is at 8 after 170 of 400 ticks. The center packet changes nothing. */
    @Test
    void aPacketDuringALerpLeavesNoWallTheClientHasPassed() throws Exception {
        assertTrue(recentered(20.0, 10.0, 400L, 1.4, 0.1), "stopped at the wall of the present size");
        assertFalse(recentered(20.0, 10.0, 400L, 1.4, 1.1), "stopped at a wall the lerp has left");
        assertFalse(recentered(20.0, 10.0, 400L, 2.4, 2.1), "stopped at the wall the lerp began with");
        assertFalse(recentered(1000.0, 10.0, 4000L, 1.4, 0.1), "stopped at a wall the lerp has yet to reach");
    }

    /** The other sizes of the lerp are still to come while the client has not answered the center packet. */
    @Test
    void aPacketDuringAGrowingLerpLeavesTheWallsStillToCome() throws Exception {
        assertTrue(recentered(16.0, 24.0, 1600L, 1.4, 1.1), "stopped at the wall of the present size");
        assertFalse(recentered(16.0, 24.0, 1600L, 1.4, 0.1), "stopped at the wall the lerp began with");
    }

    /** A client before 1.21.11 runs the lerp on its clock, here a millionth of the way in. */
    @Test
    void aPacketDuringAClockLerpLeavesNoWallItHasYetToReach() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            assertFalse(recentered(f, 1000.0, 10.0, 1_000_000_000L, 1.4, 0.1));
        }
    }

    /** Both walls of a border around (0, 0.5) are at 9 for a size over 16 and up to 17. */
    @Disabled("Not ported: 99a1c57e")
    @Test
    void aCornerStopsBothAxesAtTheWallsOfOneSize() throws Exception {
        assertTrue(cornered(1.4, 0.0), "east wall");
        assertTrue(cornered(0.0, 1.4), "south wall");
        assertTrue(cornered(1.4, 1.4), "both walls");
    }

    /**
     * The client handled the lerp later than the engine and has not handled the center packet: its walls are at 9 on both
     * axes. The border moved to (0, -1) shares the east wall alone.
     */
    @Disabled("Not ported: f26f98db")
    @Test
    void theCornerOfTheBorderBeforeACenterPacketStopsBothAxes() throws Exception {
        assertTrue(cornerOfMoved(9.0, 9.0, false), "corner of the old border");
        assertTrue(cornerOfMoved(9.0, 8.0, false), "corner of the new border");
        assertFalse(cornerOfMoved(9.0, 9.0, true), "corner of the old border after the answer");
        assertTrue(cornerOfMoved(9.0, 8.0, true), "corner of the one border left");
    }

    /** A lerp of 0.1 a tick as in {@link #cornered}, then a center packet; the box ends at {@code east}, {@code south}. */
    private static boolean cornerOfMoved(double east, double south, boolean answered) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
            initialize(f, 20.0);
            settle(f);
            lerp(f, 20.0, 10.0, 100L);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            settle(f);
            for (int tick = 20; tick < 44; tick++) f.tickEnd();
            center(f, 0.0, -1.0);
            answer(f, answered);
            Vec3 start = new Vec3(7.6, JavaTickFixture.FLOOR_Y, 7.6);
            f.place(start, Vec3.ZERO);
            f.tick(start, true);
            f.place(start, new Vec3(1.4, 0.0, 1.4));
            return JavaTickFixture.exact(f.tick(new Vec3(east - 0.3F, JavaTickFixture.FLOOR_Y, south - 0.3F), true));
        }
    }

    private static boolean recentered(double from, double to, long ticks, double carried, double moved)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            return recentered(f, from, to, ticks, carried, moved);
        }
    }

    private static boolean recentered(
            JavaTickFixture f, double from, double to, long duration, double carried, double moved) {
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        initialize(f, from);
        settle(f);
        lerp(f, from, to, duration);
        f.pongThrough(f.player.lastTransactionSent.get());
        settle(f);
        for (int tick = 0; tick < 170; tick++) f.tickEnd();
        center(f, 0.0, 0.0);
        answer(f, false);
        return carry(f, carried, moved);
    }

    /** A lerp of 0.1 a tick whose two pings are answered 20 ticks apart, 24 ticks after the second answer. */
    private static boolean cornered(double east, double south) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
            initialize(f, 20.0);
            center(f, 0.0, 0.5);
            settle(f);
            lerp(f, 20.0, 10.0, 100L);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            settle(f);
            for (int tick = 20; tick < 44; tick++) f.tickEnd();
            Vec3 start = new Vec3(8.6, JavaTickFixture.FLOOR_Y, 8.6);
            f.place(start, Vec3.ZERO);
            f.tick(start, true);
            f.place(start, new Vec3(east, 0.0, south));
            Vec3 end = start.add(east == 0.0 ? 0.0 : 0.1, 0.0, south == 0.0 ? 0.0 : 0.1);
            return JavaTickFixture.exact(f.tick(end, true));
        }
    }

    private static void lerp(JavaTickFixture f, double from, double to, long ticks) {
        var packet = new ClientboundSetBorderLerpSize(from, to, ticks);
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
    }

    private static void center(JavaTickFixture f, double x, double z) {
        var packet = new ClientboundSetBorderCenter(x, z);
        f.player
                .checkManager
                .getWorldBorder()
                .onSetBorderCenter(
                        new PacketSendEvent<>(
                                f.fixture.user,
                                ConnectionPhase.PLAY,
                                ClientboundPackets.SET_BORDER_CENTER,
                                packet,
                                false),
                        f.player,
                        packet);
    }

    /** Answers the ping before the last border packet, and the one after it when {@code answered}. */
    private static void answer(JavaTickFixture f, boolean answered) {
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.sendTransaction();
        if (answered) f.pongThrough(f.player.lastTransactionSent.get());
    }
}
