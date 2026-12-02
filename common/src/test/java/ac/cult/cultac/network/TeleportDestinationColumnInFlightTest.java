package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.runner.TeleportGroundHold;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client teleported into a column it has not been sent yet. LivingEntity#travel falls in air there, yet a client that
 * kept the destination's terrain stands on it until the column arrives, and on the accept tick a client can keep the
 * onGround it held before the teleport. Holding still there raises no ground or vertical flag, and the server still
 * receives onGround=false; any other move is judged as before.
 */
class TeleportDestinationColumnInFlightTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, FLOOR_Y, 0.5);
    /** A destination in a column the fixture never loads. */
    private static final Vec3 FAR = new Vec3(8 * 16 + 0.5, FLOOR_Y, 8 * 16 + 0.5);
    /** A destination above the fixture's loaded floor. */
    private static final Vec3 ABOVE_FLOOR = new Vec3(2.5, FLOOR_Y + 3, 2.5);

    @Test
    void holdingStillOnGroundWhileTheColumnIsInFlightRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            for (int tick = 0; tick < 3; tick++) {
                Move move = move(f, FAR, true);
                assertHeld(f, move, "tick " + tick);
            }
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    /** LocalPlayer#sendPosition sends no position while the player holds still: a tick end alone, or a Rot. */
    @Test
    void holdingStillWithoutAPositionWhileTheColumnIsInFlightRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.tickEnd();
            assertNoPositionHeld(f, "tick end");
            var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, true, false, false, true);
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, rot);
            f.listener.onMovePlayer(event, f.player, rot);
            f.tickEnd();
            assertNoPositionHeld(f, "rot");
            assertFalse(event.getPacket().onGround(), "the server received the claimed ground");
            f.tickEnd();
            assertNoPositionHeld(f, "second tick end");
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    @Test
    void theColumnArrivingWithItsFloorUnderAStandingClientRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, true);
            applyColumn(f, FAR, true);
            for (int tick = 0; tick < 2; tick++) {
                Move move = move(f, FAR, true);
                assertTrue(JavaTickFixture.exact(move.result()), "tick " + tick + " " + describe(move.result()));
                assertFalse(move.result().isGroundHeld(), "tick " + tick);
                assertTrue(move.event().getPacket().onGround(), "tick " + tick + ": the floor's ground was rewritten");
            }
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    @Test
    void theSameClaimAfterTheColumnArrivesOverAirFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, true);
            applyColumn(f, FAR, false);
            assertRejected(move(f, FAR, true).result(), "GroundSpoof");
        }
    }

    @Test
    void aHorizontalMoveBeyondTheClientsReachInTheWindowFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            Move move = move(f, FAR.add(0.5, 0, 0), true);
            assertFalse(move.result().getFlags().isEmpty(), describe(move.result()));
            assertTrue(
                    move.result().getFlags().stream()
                            .anyMatch(flag -> flag.getCheck().getCheckName().equals("Strafe")
                                    || flag.getCheck().getCheckName().equals("Speed")),
                    describe(move.result()));
        }
    }

    /** Rising above the destination in a column not in the world is not a hold; the correction resends the column. */
    @Test
    void aMoveThatRisesInTheWindowIsNotHeld() throws Exception {
        try (var f = teleportedTo(FAR)) {
            PredictionResult result = move(f, FAR.add(0, 0.1, 0), true).result();
            assertFalse(result.isGroundHeld(), describe(result));
            assertTrue(result.hasFlag(VerticalOffset.class), describe(result));
        }
    }

    /** The accept tick's zero move keeps the onGround held before the teleport; the server receives the ground false. */
    @Test
    void theAcceptTicksZeroMoveWithTheEarlierGroundRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            assertHeld(f, move(f, ABOVE_FLOOR, true), "accept tick");
            PredictionResult fall = move(f, ABOVE_FLOOR.add(0, JavaTickFixture.RESTING_Y, 0), false)
                    .result();
            assertTrue(fall.getFlags().isEmpty(), describe(fall));
        }
    }

    /** ClientPacketListener#handleMovePlayer sets the packet's delta movement, which the accept tick's travel moves by. */
    @Test
    void theAcceptTicksZeroMoveAfterATeleportCarryingAFallFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            settle(f);
            f.teleport(
                    f.player.sendTrailingTransaction(),
                    ABOVE_FLOOR,
                    new Vec3(0, -0.6, 0),
                    new RelativeFlag(0),
                    0,
                    0,
                    0,
                    0);
            PredictionResult result = move(f, ABOVE_FLOOR, true).result();
            assertFalse(result.isGroundHeld(), describe(result));
            assertRejected(result, "VerticalOffset");
        }
    }

    /** A correction's bundle sets the client's onGround, so its accept tick keeps no ground from before it. */
    @Test
    void theAcceptTickOfACorrectionIsNotHeld() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            PredictionResult accept = move(f, ABOVE_FLOOR, false).result();
            assertTrue(JavaTickFixture.exact(accept), describe(accept));
            assertRejected(move(f, ABOVE_FLOOR.add(3, JavaTickFixture.RESTING_Y, 0), false).result(), "Strafe");
            TeleportData correction = f.player.getSetbackTeleportUtil().pendingTeleports.stream()
                    .filter(teleport -> teleport.getSentOnGround() != null)
                    .findFirst()
                    .orElseThrow();
            acceptPending(f);
            PredictionResult result = move(f, correction.getLocation(), true).result();
            assertFalse(result.isGroundHeld(), describe(result));
            assertRejected(result, "GroundSpoof");
        }
    }

    @Test
    void aSecondZeroMoveClaimingGroundInALoadedColumnFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            move(f, ABOVE_FLOOR, true);
            assertRejected(move(f, ABOVE_FLOOR, true).result(), "GroundSpoof");
        }
    }

    @Test
    void holdingLongerThanTheWindowFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            for (int tick = 0; tick < TeleportGroundHold.MAX_TICKS; tick++) {
                assertHeld(f, move(f, FAR, true), "tick " + tick);
            }
            assertRejected(move(f, FAR, true).result(), "GroundSpoof");
        }
    }

    private static void assertHeld(JavaTickFixture f, Move move, String tick) {
        PredictionResult result = move.result();
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.isGroundHeld(), tick + " " + describe(result));
        assertFalse(move.event().getPacket().onGround(), tick + ": the server received the claimed ground");
        assertEquals(
                DesyncStatus.FALSE,
                f.player.checkManager.getSimulationProcessor().getLastOnGround(),
                tick);
        assertEquals(0, f.player.checkManager.getNoFallPseudo().violations, tick);
        assertEquals(0, f.player.checkManager.getVerticalOffset().violations, tick);
    }

    private static void assertNoPositionHeld(JavaTickFixture f, String tick) {
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.isGroundHeld(), tick + " " + describe(result));
        assertEquals(0, f.player.checkManager.getNoFallPseudo().violations, tick);
        assertEquals(0, f.player.checkManager.getVerticalOffset().violations, tick);
    }

    /** A client standing on the floor at the origin, its ground sent. */
    private static void settle(JavaTickFixture f) {
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(ORIGIN, Vec3.ZERO);
        f.tick(ORIGIN, true);
    }

    private static JavaTickFixture teleportedTo(Vec3 target) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        settle(f);
        f.teleport(target, new RelativeFlag(0));
        return f;
    }

    /** ClientPacketListener#handleMovePlayer answers each pending teleport, in order, with the position it took. */
    private static void acceptPending(JavaTickFixture f) {
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 at = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(f.player.getSetbackTeleportUtil().pendingTeleports.peek() != pending, "not accepted: " + at);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The column under {@code at}, with or without a stone floor, applied and then proven by a later answered ping. */
    private static void applyColumn(JavaTickFixture f, Vec3 at, boolean floor) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        if (floor) {
            int floorY = FLOOR_Y - 1;
            PalettedSection states = PalettedSection.blocks();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    states.getAndSet(CachedChunk.index(x, floorY & 15, z), BlockIds.STONE.defaultState());
                }
            }
            sections[(floorY - world.getMinHeight()) >> 4] = CachedSection.received(states, 16 * 16, 0);
        }
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(
                new CachedChunk(sections, proof),
                "minecraft:overworld",
                proof,
                (int) Math.floor(at.x) >> 4,
                (int) Math.floor(at.z) >> 4);
        f.pongThrough(proof);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static Move move(JavaTickFixture f, Vec3 to, boolean onGround) {
        PacketReceiveEvent<ServerboundMovePlayer> event = f.move(to, onGround);
        f.tickEnd();
        return new Move(f.player.checkManager.getSimulationProcessor().getLastPrediction(), event);
    }

    private record Move(PredictionResult result, PacketReceiveEvent<ServerboundMovePlayer> event) {}
}
