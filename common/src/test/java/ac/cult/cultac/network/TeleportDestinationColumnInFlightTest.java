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
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import java.util.function.BiPredicate;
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
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final double JUMP_POWER = 0.42F;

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

    /** LivingEntity#jumpFromGround from the floor the client stood on through the hold, once its column arrives. */
    @Test
    void jumpingOnceTheColumnArrivesWithItsFloorRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            assertHeld(f, move(f, FAR, true), "held");
            applyColumn(f, FAR, true);
            f.input(JUMP);
            PredictionResult jump = move(f, FAR.add(0, JUMP_POWER, 0), false).result();
            assertTrue(JavaTickFixture.exact(jump), describe(jump));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    @Test
    void jumpingOnceTheColumnArrivesOverAirFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            assertHeld(f, move(f, FAR, true), "held");
            applyColumn(f, FAR, false);
            f.input(JUMP);
            PredictionResult jump = move(f, FAR.add(0, JUMP_POWER, 0), false).result();
            assertRejected(jump, "VerticalOffset");
        }
    }

    /** A correction's bundle sets the client's onGround, so the tick after it starts from that ground. */
    @Test
    void jumpingAfterACorrectionOffTheGroundOntoAFloorFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            assertHeld(f, move(f, FAR, true), "held");
            f.player.getSetbackTeleportUtil()
                    .javaTeleports()
                    .addSentCorrection(
                            ORIGIN, Vec3.ZERO, f.player.sendTrailingTransaction(), new RelativeFlag(0), 1000, false);
            acceptPending(f);
            f.input(JUMP);
            PredictionResult jump = move(f, ORIGIN.add(0, JUMP_POWER, 0), false).result();
            assertRejected(jump, "VerticalOffset");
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

    /** One client tick of LivingEntity#travel on stone from rest with one input key held, not sprinting. */
    private static final double GROUND_WALK = (double) 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** The horizontal velocity a ground walk tick on stone leaves for the next tick. */
    private static final double GROUND_WALK_CARRY = GROUND_WALK * (double) (0.6F * 0.91F);
    /** A destination on the corner of four columns. */
    private static final Vec3 CORNER = new Vec3(8 * 16, FLOOR_Y, 8 * 16);
    /** A destination whose box rests on the last row of blocks of the column west of it. */
    private static final Vec3 EDGE = new Vec3(8 * 16 + 0.29, FLOOR_Y, 8 * 16 + 8.5);

    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);

    /**
     * The client handles the destination column the server sent with the teleport before its proof is answered: it
     * falls onto the column's floor, claims the ground it lands on and walks with ground acceleration.
     */
    @Test
    void standingAndWalkingOnASentColumnBeforeItsProofRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            assertLandsAndWalks(f, FAR, FORWARD, new Vec3(0, 0, GROUND_WALK));
        }
    }

    @Test
    void walkingOnFourColumnsWhereOnlySomeAreProvenRaisesNoFlag() throws Exception {
        try (var f = new JavaTickFixture()) {
            settle(f);
            prove(f, sendColumn(f, 7, 7, (x, z) -> false));
            prove(f, sendColumn(f, 7, 8, (x, z) -> false));
            f.teleport(CORNER, new RelativeFlag(0));
            sendColumn(f, 8, 7, (x, z) -> true);
            sendColumn(f, 8, 8, (x, z) -> true);
            assertLandsAndWalks(f, CORNER, FORWARD, new Vec3(0, 0, GROUND_WALK));
        }
    }

    @Test
    void aGroundWalkOverAColumnTheServerNeverSentFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            assertGroundWalkFlags(f);
        }
    }

    @Test
    void aGroundWalkOverASentColumnWithAirUnderTheBoxFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> false);
            assertGroundWalkFlags(f);
        }
    }

    /** Entity#collide resolves Y first, so the first step still lands on the floor's edge; the next is over air. */
    @Test
    void walkingPastTheSentFloorsEdgeIntoAirFlags() throws Exception {
        try (var f = teleportedTo(EDGE)) {
            sendColumn(f, 7, 8, (x, z) -> x == 15);
            sendColumn(f, 8, 8, (x, z) -> false);
            assertLandsAndWalks(f, EDGE, LEFT, new Vec3(GROUND_WALK, 0, 0));
            double second = GROUND_WALK_CARRY + GROUND_WALK;
            Vec3 past = EDGE.add(GROUND_WALK + second, 0, 0);
            PredictionResult overAir = move(f, past, true).result();
            assertFalse(overAir.isInFlightWorld() && !overAir.isGroundHeld(), describe(overAir));
            Vec3 further = past.add(second * (double) (0.6F * 0.91F) + GROUND_WALK, 0, 0);
            PredictionResult result = move(f, further, true).result();
            assertFalse(result.getFlags().isEmpty(), describe(result));
            assertFalse(result.isGroundHeld(), describe(result));
        }
    }

    @Test
    void aMoveBeyondTheClientsReachOnASentColumnFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            assertTrue(move(f, FAR, true).result().getFlags().isEmpty());
            f.input(FORWARD);
            PredictionResult result = move(f, FAR.add(0, 0, 2 * GROUND_WALK), true).result();
            assertTrue(
                    result.getFlags().stream()
                            .anyMatch(flag -> flag.getCheck().getCheckName().equals("Strafe")
                                    || flag.getCheck().getCheckName().equals("Speed")),
                    describe(result));
        }
    }

    /** A client that landed on the sent floor holds that column: LivingEntity#travel's fall collides with it. */
    @Test
    void fallingIntoASentFloorAfterLandingOnItFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            PredictionResult landing = move(f, FAR, true).result();
            assertTrue(landing.getFlags().isEmpty(), describe(landing));
            assertTrue(landing.isInFlightWorld(), describe(landing));
            PredictionResult fall = move(f, FAR.add(0, fall(1), 0), false).result();
            assertFalse(fall.getFlags().isEmpty(), describe(fall));
        }
    }

    @Test
    void theSameFallOverASentColumnOfAirRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> false);
            move(f, FAR, false);
            for (int tick = 1; tick <= 4; tick++) {
                PredictionResult result = move(f, FAR.add(0, fall(tick), 0), false).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
        }
    }

    /**
     * The accept tick's zero move keeps the onGround held before the teleport while the destination's floor is in
     * flight; a client that has not handled the column falls through it from rest.
     */
    @Test
    void fallingThroughASentFloorAfterTheAcceptTicksEarlierGroundRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            assertHeld(f, move(f, FAR, true), "accept tick");
            for (int tick = 1; tick <= 3; tick++) {
                PredictionResult result = move(f, FAR.add(0, fall(tick), 0), false).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
        }
    }

    /** A client that stands on the sent floor after the accept tick's earlier ground holds the column it falls into. */
    @Test
    void fallingIntoASentFloorAfterTheAcceptTicksEarlierGroundAndALandingFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            assertHeld(f, move(f, FAR, true), "accept tick");
            PredictionResult landing = move(f, FAR, true).result();
            assertTrue(landing.getFlags().isEmpty(), describe(landing));
            assertTrue(landing.isInFlightWorld(), describe(landing));
            PredictionResult fall = move(f, FAR.add(0, fall(1), 0), false).result();
            assertFalse(fall.getFlags().isEmpty(), describe(fall));
        }
    }

    @Test
    void aSlowFallThroughASentFloorAfterTheAcceptTicksEarlierGroundFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            assertHeld(f, move(f, FAR, true), "accept tick");
            PredictionResult fall = move(f, FAR.add(0, fall(1) / 2, 0), false).result();
            assertTrue(fall.hasFlag(VerticalOffset.class), describe(fall));
        }
    }

    /** A destination in a second column the fixture never loads, two columns east of {@link #FAR}. */
    private static final Vec3 FAR_EAST = new Vec3(10 * 16 + 0.5, FLOOR_Y, 8 * 16 + 0.5);

    /**
     * A client that landed on a sent column, so the sent columns are predicted first, and is teleported again into a
     * second sent column: the accept tick's earlier ground shows nothing about the second column.
     */
    @Test
    void fallingThroughASecondSentFloorAfterTheAcceptTicksEarlierGroundRaisesNoFlag() throws Exception {
        try (var f = landedOnASentColumnThenTeleportedTo(FAR_EAST)) {
            PredictionResult accept = move(f, FAR_EAST, true).result();
            assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
            for (int tick = 1; tick <= 3; tick++) {
                PredictionResult result = move(f, FAR_EAST.add(0, fall(tick), 0), false).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
        }
    }

    @Test
    void fallingIntoASecondSentFloorAfterTheAcceptTicksEarlierGroundAndALandingFlags() throws Exception {
        try (var f = landedOnASentColumnThenTeleportedTo(FAR_EAST)) {
            PredictionResult accept = move(f, FAR_EAST, true).result();
            assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
            PredictionResult landing = move(f, FAR_EAST, true).result();
            assertTrue(landing.getFlags().isEmpty(), describe(landing));
            assertTrue(landing.isInFlightWorld(), describe(landing));
            PredictionResult fall = move(f, FAR_EAST.add(0, fall(1), 0), false).result();
            assertFalse(fall.getFlags().isEmpty(), describe(fall));
        }
    }

    /**
     * Teleported to {@link #FAR}, landed on its sent column in the sent world, then teleported to {@code target} with
     * its column sent behind an unanswered proof.
     */
    private static JavaTickFixture landedOnASentColumnThenTeleportedTo(Vec3 target) throws Exception {
        JavaTickFixture f = teleportedTo(FAR);
        sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
        move(f, FAR, false);
        PredictionResult landing = move(f, FAR, true).result();
        assertTrue(landing.getFlags().isEmpty(), describe(landing));
        assertTrue(landing.isInFlightWorld(), describe(landing));
        f.teleport(target, new RelativeFlag(0));
        sendColumn(f, chunk(target.x), chunk(target.z), (x, z) -> true);
        return f;
    }

    /**
     * A column sent again after the client landed on the first: the client stands there where the engine's world holds
     * no floor, so it holds a floor sent for the column, and LivingEntity#travel's fall collides with it.
     */
    @Test
    void fallingIntoAResentFloorAfterStandingOnItFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            assertTrue(move(f, FAR, true).result().getFlags().isEmpty());
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            PredictionResult standing = move(f, FAR, true).result();
            assertTrue(standing.getFlags().isEmpty(), describe(standing));
            assertTrue(standing.isInFlightWorld(), describe(standing));
            PredictionResult fall = move(f, FAR.add(0, fall(1), 0), false).result();
            assertFalse(fall.getFlags().isEmpty(), describe(fall));
        }
    }

    @Test
    void theSameFallOverAResentColumnOfAirRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            assertTrue(move(f, FAR, true).result().getFlags().isEmpty());
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> false);
            for (int tick = 1; tick <= 3; tick++) {
                PredictionResult result = move(f, FAR.add(0, fall(tick), 0), false).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
        }
    }

    /** A destination whose box reaches 0.05 into the column east of it. */
    private static final Vec3 ACROSS_BORDER = new Vec3(8 * 16 - 0.25, FLOOR_Y, 8 * 16 + 8.5);

    /**
     * BlockCollisions skips a column ClientChunkCache#getChunk does not hold, so a client that has not handled the
     * column east of it jumps the full height under that column's ceiling; standing under it first shows nothing about
     * that column.
     */
    @Test
    void jumpingUnderTheCeilingOfAColumnSentAfterTheLandingRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ACROSS_BORDER)) {
            sendColumn(f, 7, 8, (x, z) -> true);
            move(f, ACROSS_BORDER, false);
            assertTrue(move(f, ACROSS_BORDER, true).result().getFlags().isEmpty());
            sendColumnWithCeiling(f, 8, 8);
            PredictionResult standing = move(f, ACROSS_BORDER, true).result();
            assertTrue(standing.getFlags().isEmpty(), describe(standing));
            f.input(JUMP);
            PredictionResult jump = move(f, ACROSS_BORDER.add(0, JUMP_POWER, 0), false).result();
            assertTrue(jump.getFlags().isEmpty(), describe(jump));
        }
    }

    /** Landing on a column shows nothing about a column sent after it. */
    @Test
    void jumpingUnderTheCeilingOfAColumnSentAfterTheOneLandedOnRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ACROSS_BORDER)) {
            sendColumn(f, 7, 8, (x, z) -> true);
            sendColumnWithCeiling(f, 8, 8);
            move(f, ACROSS_BORDER, false);
            assertTrue(move(f, ACROSS_BORDER, true).result().getFlags().isEmpty());
            f.input(JUMP);
            PredictionResult jump = move(f, ACROSS_BORDER.add(0, JUMP_POWER, 0), false).result();
            assertTrue(jump.getFlags().isEmpty(), describe(jump));
        }
    }

    /** A client handles chunk packets in order: landing on a column shows it holds the ceiling's column sent before. */
    @Test
    void jumpingThroughTheCeilingOfAColumnSentBeforeTheOneLandedOnFlags() throws Exception {
        try (var f = teleportedTo(ACROSS_BORDER)) {
            sendColumnWithCeiling(f, 8, 8);
            sendColumn(f, 7, 8, (x, z) -> true);
            move(f, ACROSS_BORDER, false);
            assertTrue(move(f, ACROSS_BORDER, true).result().getFlags().isEmpty());
            f.input(JUMP);
            PredictionResult jump = move(f, ACROSS_BORDER.add(0, JUMP_POWER, 0), false).result();
            assertFalse(jump.getFlags().isEmpty(), describe(jump));
        }
    }

    /** The distance LivingEntity#travel falls from rest in {@code ticks} ticks of air. */
    private static double fall(int ticks) {
        double velocity = 0.0D, distance = 0.0D;
        for (int tick = 0; tick < ticks; tick++) {
            velocity = (velocity - 0.08D) * (double) 0.98F;
            distance += velocity;
        }
        return distance;
    }

    @Test
    void theSentColumnIsNotStoodOnAfterTheWindow() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            for (int tick = 1; tick < TeleportGroundHold.MAX_TICKS; tick++) {
                PredictionResult result = move(f, FAR, true).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
                assertTrue(result.isInFlightWorld(), "tick " + tick + " " + describe(result));
            }
            PredictionResult after = move(f, FAR, true).result();
            assertFalse(after.isInFlightWorld(), describe(after));
            assertRejected(after, "GroundSpoof");
        }
    }

    /** Every column under the box is proven, so a sent column beside it is not stood on. */
    @Test
    void aSentColumnBesideTheProvenColumnsUnderTheBoxIsNotStoodOn() throws Exception {
        try (var f = new JavaTickFixture()) {
            settle(f);
            prove(f, sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> false));
            f.teleport(FAR, new RelativeFlag(0));
            sendColumn(f, chunk(FAR.x) + 1, chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            PredictionResult result = move(f, FAR, true).result();
            assertFalse(result.isInFlightWorld(), describe(result));
            assertRejected(result, "GroundSpoof");
        }
    }

    @Test
    void aSentColumnLeavesTheInFlightViewAtItsProof() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld world = f.player.compensatedWorld;
            int proof = sendColumn(f, 8, 8, (x, z) -> true);
            assertTrue(world.hasInFlightColumn(8, 8));
            f.pongThrough(proof);
            assertFalse(world.hasInFlightColumn(8, 8));
            assertTrue(world.isChunkLoaded(8, 8));
        }
    }

    @Test
    void aSentColumnLeavesTheInFlightViewWhenItsUnloadIsSent() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld world = f.player.compensatedWorld;
            sendColumn(f, 8, 8, (x, z) -> true);
            world.removeChunkLater(8, 8, f.player.sendTrailingTransaction());
            assertFalse(world.hasInFlightColumn(8, 8));
        }
    }

    @Test
    void aSentColumnLeavesTheInFlightViewWithItsLevel() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld world = f.player.compensatedWorld;
            sendColumn(f, 8, 8, (x, z) -> true);
            world.clearChunksForDimension(world.getVisibleDimension());
            assertFalse(world.hasInFlightColumn(8, 8));
            sendColumn(f, 8, 8, (x, z) -> true);
            world.onClientLogin();
            assertFalse(world.hasInFlightColumn(8, 8));
            sendColumn(f, 8, 8, (x, z) -> true);
            world.setUnresolvedDimension("minecraft:the_nether");
            assertFalse(world.hasInFlightColumn(8, 8));
        }
    }

    @Test
    void theInFlightViewShowsAResendNewerThanTheStoredColumn() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld world = f.player.compensatedWorld;
            prove(f, sendColumn(f, 8, 8, (x, z) -> false));
            CachedChunk stored = world.getChunk(8, 8);
            int first = sendColumn(f, 8, 8, (x, z) -> true);
            CachedChunk firstResend = sentChunk(f, 8, 8);
            sendColumn(f, 8, 8, (x, z) -> x == 0);
            CachedChunk secondResend = sentChunk(f, 8, 8);
            assertTrue(firstResend != secondResend);
            assertTrue(world.getChunk(8, 8) == stored);
            f.pongThrough(first);
            assertTrue(world.hasInFlightColumn(8, 8), "the later resend landed with the earlier proof");
            assertTrue(sentChunk(f, 8, 8) == secondResend);
            assertTrue(world.getChunk(8, 8) != secondResend);
        }
    }

    /** The column the in-flight view shows at the chunk position. */
    private static CachedChunk sentChunk(JavaTickFixture f, int chunkX, int chunkZ) {
        CompensatedWorld world = f.player.compensatedWorld;
        world.setInFlightView(true);
        try {
            return world.getChunk(chunkX, chunkZ);
        } finally {
            world.setInFlightView(false);
        }
    }

    /**
     * The first tick after the accept moves by the teleport's zeroed velocity; the second falls onto the sent floor and
     * claims its ground; the third walks from rest with ground acceleration by {@code walk}.
     */
    private static void assertLandsAndWalks(JavaTickFixture f, Vec3 at, ServerboundPlayerInput keys, Vec3 walk) {
        PredictionResult accept = move(f, at, false).result();
        assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
        Move landing = move(f, at, true);
        assertTrue(landing.result().getFlags().isEmpty(), "landing " + describe(landing.result()));
        assertFalse(landing.result().isGroundHeld(), "landing " + describe(landing.result()));
        assertTrue(landing.result().isInFlightWorld(), "landing " + describe(landing.result()));
        assertTrue(landing.event().getPacket().onGround(), "landing: the floor's ground was rewritten");
        assertEquals(DesyncStatus.TRUE, f.player.checkManager.getSimulationProcessor().getLastOnGround());
        f.input(keys);
        PredictionResult walking = move(f, at.add(walk), true).result();
        assertTrue(walking.getFlags().isEmpty(), "walk " + describe(walking));
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
    }

    /** A ground claim at the destination and a walk with ground acceleration where the engine's worlds hold air. */
    private static void assertGroundWalkFlags(JavaTickFixture f) {
        move(f, FAR, false);
        PredictionResult claim = move(f, FAR, true).result();
        assertFalse(claim.isInFlightWorld() && claim.getFlags().isEmpty() && !claim.isGroundHeld(), describe(claim));
        f.input(FORWARD);
        PredictionResult walking = move(f, FAR.add(0, 0, GROUND_WALK), true).result();
        assertFalse(walking.getFlags().isEmpty(), describe(walking));
        assertFalse(walking.isGroundHeld(), describe(walking));
    }

    private static int chunk(double coordinate) {
        return (int) Math.floor(coordinate) >> 4;
    }

    /**
     * A column sent behind its own proof ping, not yet answered, with a stone floor under the level {@link
     * JavaTickFixture#FLOOR_Y} at each local x, z {@code floor} accepts; its proof transaction.
     */
    private static int sendColumn(JavaTickFixture f, int chunkX, int chunkZ, BiPredicate<Integer, Integer> floor) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        int floorY = FLOOR_Y - 1;
        PalettedSection states = PalettedSection.blocks();
        int count = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if (!floor.test(x, z)) continue;
                states.getAndSet(CachedChunk.index(x, floorY & 15, z), BlockIds.STONE.defaultState());
                count++;
            }
        }
        if (count > 0) sections[(floorY - world.getMinHeight()) >> 4] = CachedSection.received(states, count, 0);
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(new CachedChunk(sections, proof), "minecraft:overworld", proof, chunkX, chunkZ);
        return proof;
    }

    /**
     * {@link #sendColumn} with a stone floor under every local x, z and a stone ceiling two blocks above
     * {@link JavaTickFixture#FLOOR_Y} along local x = 0.
     */
    private static int sendColumnWithCeiling(JavaTickFixture f, int chunkX, int chunkZ) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        PalettedSection[] states = new PalettedSection[sections.length];
        int[] counts = new int[sections.length];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y : x == 0 ? new int[] {FLOOR_Y - 1, FLOOR_Y + 2} : new int[] {FLOOR_Y - 1}) {
                    int index = (y - world.getMinHeight()) >> 4;
                    if (states[index] == null) states[index] = PalettedSection.blocks();
                    states[index].getAndSet(CachedChunk.index(x, y & 15, z), BlockIds.STONE.defaultState());
                    counts[index]++;
                }
            }
        }
        for (int i = 0; i < sections.length; i++) {
            if (counts[i] > 0) sections[i] = CachedSection.received(states[i], counts[i], 0);
        }
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(new CachedChunk(sections, proof), "minecraft:overworld", proof, chunkX, chunkZ);
        return proof;
    }

    /** The client answers {@code proof} and a later ping. */
    private static void prove(JavaTickFixture f, int proof) {
        f.pongThrough(proof);
        f.pongThrough(f.player.sendTrailingTransaction());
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
