package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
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
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheCenter;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheRadius;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Disabled;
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

    /** The hold excuses the fall a missing floor would give, not a velocity off that floor. */
    @Test
    void aVerticalVelocityIgnoredWhileTheColumnIsInFlightFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.pongThrough(f.velocity(new Vec3(0, 0.4, 0)));
            move(f, FAR, true);
            assertTrue(f.player.checkManager.getKnockbackHandler().violations > 0);
        }
    }

    @Test
    void aZeroVelocityWhileTheColumnIsInFlightIsTaken() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.pongThrough(f.velocity(Vec3.ZERO));
            assertHeld(f, move(f, FAR, true), "held");
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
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

    /**
     * The held claim keeps the onGround the client stood on before the teleport, so the next tick's LivingEntity#travel
     * walks from rest with ground acceleration and leaves the ground friction's velocity for the tick after it.
     */
    @Test
    void theTickAfterAHeldClaimStartsFromTheGroundKeptThroughTheTeleport() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            assertHeld(f, move(f, ABOVE_FLOOR, true), "accept tick");
            f.input(FORWARD);
            Vec3 walked = ABOVE_FLOOR.add(0, RESTING_Y, GROUND_WALK);
            PredictionResult walk = move(f, walked, false).result();
            assertTrue(walk.getFlags().isEmpty(), "walk " + describe(walk));
            Vec3 carried = walked.add(0, (RESTING_Y - 0.08) * (double) 0.98F, GROUND_WALK_CARRY + AIR_WALK);
            PredictionResult fall = move(f, carried, false).result();
            assertTrue(fall.getFlags().isEmpty(), "fall " + describe(fall));
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    @Test
    void aSecondGroundWalkAfterAHeldClaimFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            assertHeld(f, move(f, ABOVE_FLOOR, true), "accept tick");
            f.input(FORWARD);
            Vec3 walked = ABOVE_FLOOR.add(0, RESTING_Y, GROUND_WALK);
            assertTrue(move(f, walked, false).result().getFlags().isEmpty());
            Vec3 again = walked.add(0, (RESTING_Y - 0.08) * (double) 0.98F, GROUND_WALK_CARRY + GROUND_WALK);
            assertRejected(move(f, again, false).result(), "Strafe");
        }
    }

    @Test
    void aGroundWalkAfterAClaimWithoutTheGroundBeforeTheTeleportFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
            Vec3 high = ORIGIN.add(0, 10, 0);
            f.place(high, Vec3.ZERO);
            f.tick(high.add(0, RESTING_Y, 0), false);
            assertEquals(DesyncStatus.FALSE, f.player.checkManager.getSimulationProcessor().getLastOnGround());
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            f.input(FORWARD);
            assertRejected(move(f, ABOVE_FLOOR.add(0, RESTING_Y, GROUND_WALK), false).result(), "Strafe");
        }
    }

    /**
     * A held claim that also walks is no stationary landing: the next tick starts in the air, so a second ground walk
     * or a jump flags.
     */
    @Test
    void aGroundWalkAfterAHeldClaimThatWalkedFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            f.input(FORWARD);
            Vec3 walkedClaim = ABOVE_FLOOR.add(0, 0, GROUND_WALK);
            move(f, walkedClaim, true);
            PredictionResult walk = move(f, walkedClaim.add(0, RESTING_Y, GROUND_WALK_CARRY + GROUND_WALK), false)
                    .result();
            assertFalse(walk.getFlags().isEmpty(), describe(walk));
        }
        try (var f = teleportedTo(ABOVE_FLOOR)) {
            f.input(FORWARD);
            Vec3 walkedClaim = ABOVE_FLOOR.add(0, 0, GROUND_WALK);
            move(f, walkedClaim, true);
            f.input(JUMP);
            PredictionResult jump = move(f, walkedClaim.add(0, JUMP_POWER, GROUND_WALK_CARRY), false).result();
            assertFalse(jump.getFlags().isEmpty(), describe(jump));
        }
    }

    /** A client older than the 1.21.11 sources the ground kept through the teleport is read from starts in the air. */
    @Test
    void anOlderClientsWalkAfterAHeldClaimFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            settle(f);
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            f.input(FORWARD);
            PredictionResult walk = move(f, ABOVE_FLOOR.add(0, RESTING_Y, GROUND_WALK), false).result();
            assertFalse(walk.getFlags().isEmpty(), describe(walk));
        }
    }

    /**
     * A 1.21.11 client with Speed II teleported 0.372 above a floor: it claims the ground it stood on, walks forward with
     * ground acceleration, falls with the ground friction's carry, lands and lets go of the key.
     */
    @Test
    void aRecordedLandingAfterAHeldClaimRaisesNoSimulationOffset() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            settle(f);
            f.player.compensatedEntities.updateAttributes(
                    f.player.entityID,
                    List.of(new AttributeSnapshot(
                            "minecraft:movement_speed",
                            0.10000000149011612,
                            List.of(new AttributeModifier(
                                    "minecraft:effect.speed", 0.4, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)))));
            Vec3 destination = new Vec3(2.2544846857535, FLOOR_Y + 0.37209401187684, 2.939711891242);
            f.teleport(f.player.sendTrailingTransaction(), destination, new RelativeFlag(0), 0, 0, 410.40884F, 14.549993F);
            f.player.xRot = 410.40884F;
            f.player.yRot = 17.249989F;
            assertHeld(f, move(f, destination, true), "accept tick");
            f.input(FORWARD);
            f.player.xRot = 411.45883F;
            f.player.yRot = 19.049988F;
            Vec3 at = destination;
            Vec3[] moves = {
                new Vec3(-0.10730593282596601, -0.07840000152587834, 0.08549430809125624),
                new Vec3(-0.0739184646955664, -0.15523200451660557, 0.05889336989912408),
                new Vec3(-0.0825952233786893, -0.13846200583435575, 0.06580644041241612),
            };
            for (int tick = 0; tick < moves.length; tick++) {
                at = at.add(moves[tick]);
                if (tick == 2) at = new Vec3(at.x, FLOOR_Y, at.z);
                PredictionResult result = move(f, at, tick == 2).result();
                assertTrue(result.getOffset() <= 1e-5, "tick " + tick + " " + describe(result));
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
            f.input(NO_KEYS);
            at = at.add(-0.07516165544075193, 0, 0.0598838625010103);
            PredictionResult stop = move(f, at, true).result();
            assertTrue(stop.getOffset() <= 1e-5, "release " + describe(stop));
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    /**
     * A 1.21.11 client with Speed II eating a golden apple on ground inside two cobwebs is teleported into the air. The
     * held claim keeps its onGround and the webs' Entity#stuckSpeedMultiplier, so the next tick walks back from rest
     * with ground speed scaled by 0.25 and falls by 0.05 of one tick of gravity; Entity#move clears the multiplier, so
     * the tick after it moves unscaled.
     */
    @Test
    void aRecordedTickAfterAHeldClaimKeepsTheStuckSpeedHeldBeforeTheTeleport() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 destination = heldAfterStandingInWebs(f);
            f.input(BACK_SPRINT);
            f.player.xRot = -753.19287109375F;
            f.player.yRot = 7.90708065032959F;
            Vec3 stuck = destination.add(-0.0037552516897, -0.00392000013471, -0.005740879727);
            PredictionResult walk = move(f, stuck, false).result();
            assertTrue(walk.getOffset() <= 1e-5, "stuck walk " + describe(walk));
            assertTrue(walk.getFlags().isEmpty(), "stuck walk " + describe(walk));

            f.player.xRot = -798.2974853515625F;
            f.player.yRot = 20.413951873779297F;
            Vec3 unstuck = stuck.add(-0.0038384711367598356, -0.07840000152587834, -7.953236572575406E-4);
            PredictionResult fall = move(f, unstuck, false).result();
            assertTrue(fall.getOffset() <= 1e-5, "unstuck fall " + describe(fall));
            assertTrue(fall.getFlags().isEmpty(), "unstuck fall " + describe(fall));
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    /** A full-speed ground walk after a held claim made in cobwebs moves four times what the kept multiplier allows. */
    @Test
    void anUnscaledWalkAfterAHeldClaimFromCobwebsFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Vec3 destination = heldAfterStandingInWebs(f);
            f.input(BACK_SPRINT);
            f.player.xRot = -753.19287109375F;
            f.player.yRot = 7.90708065032959F;
            Vec3 unscaled = destination.add(-0.0037552516897 * 4, -0.00392000013471 * 20, -0.005740879727 * 4);
            assertFalse(move(f, unscaled, false).result().getFlags().isEmpty());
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
            for (int tick = 0; tick < TeleportGroundHold.MAX_KEPT_FLOOR_TICKS; tick++) {
                assertHeld(f, move(f, FAR, true), "tick " + tick);
            }
            assertRejected(move(f, FAR, true).result(), "GroundSpoof");
        }
    }

    /** One client tick of LivingEntity#travel on stone from rest with one input key held, not sprinting. */
    private static final double GROUND_WALK = (double) 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));

    /** The horizontal velocity a ground walk tick on stone leaves for the next tick. */
    private static final double GROUND_WALK_CARRY = GROUND_WALK * (double) (0.6F * 0.91F);

    /** One client tick of Player#getFlyingSpeed's air acceleration with one input key held, not sprinting. */
    private static final double AIR_WALK = (double) 0.98F * 0.02F;

    /** A destination on the corner of four columns. */
    private static final Vec3 CORNER = new Vec3(8 * 16, FLOOR_Y, 8 * 16);

    /** A destination whose box rests on the last row of blocks of the column west of it. */
    private static final Vec3 EDGE = new Vec3(8 * 16 + 0.29, FLOOR_Y, 8 * 16 + 8.5);

    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    private static final ServerboundPlayerInput BACK_SPRINT =
            new ServerboundPlayerInput(false, true, false, false, false, false, true);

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

    /**
     * The cache center the server sends before the column is in flight too: a client that has handled the column has
     * handled the center, and its chunk cache holds the column beyond the last proven center's range.
     */
    @Test
    void standingOnASentColumnBeyondTheProvenCacheCenterRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            CompensatedWorld world = f.player.compensatedWorld;
            world.initializeClientChunkCache(2);
            assertTrue(world.maxViewChunkX() < chunk(FAR.x), "the destination is inside the proven view");
            f.player.latencyUtils.addRealTimeTask(
                    f.player.sendTrailingTransaction(),
                    () -> world.clientChunkCacheCenter(chunk(FAR.x), chunk(FAR.z)));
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
    void aGroundWalkOverAColumnTheServerNeverSentPassesAtTheWalkingSpeedAlone() throws Exception {
        for (double speed : new double[] {1.0, 1.02}) {
            try (var f = teleportedTo(FAR)) {
                move(f, FAR, false);
                assertHeld(f, move(f, FAR, true), "standing");
                f.input(FORWARD);
                PredictionResult walking =
                        move(f, FAR.add(0, 0, speed * GROUND_WALK), true).result();
                assertEquals(speed == 1.0, walking.getFlags().isEmpty(), speed + " " + describe(walking));
            }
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

    /** A destination whose box ends 0.05 short of the column east of it. */
    private static final Vec3 BESIDE_BORDER = new Vec3(8 * 16 - 0.35, FLOOR_Y, 8 * 16 + 8.5);

    /**
     * BlockCollisions skips a column ClientChunkCache#getChunk does not hold, so a client that has not handled the
     * column east of it walks into that column's wall; standing beside it first shows nothing about that column.
     */
    @Test
    void walkingIntoTheWallOfAColumnSentAfterTheLandingRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(BESIDE_BORDER)) {
            sendColumn(f, 7, 8, (x, z) -> true);
            move(f, BESIDE_BORDER, false);
            assertTrue(move(f, BESIDE_BORDER, true).result().getFlags().isEmpty());
            sendColumnWithWall(f, 8, 8);
            PredictionResult standing = move(f, BESIDE_BORDER, true).result();
            assertTrue(standing.getFlags().isEmpty(), describe(standing));
            f.input(LEFT);
            PredictionResult walk = move(f, BESIDE_BORDER.add(GROUND_WALK, 0, 0), true).result();
            assertTrue(walk.getFlags().isEmpty(), describe(walk));
        }
    }

    /** Landing on a column shows nothing about a column sent after it. */
    @Test
    void walkingIntoTheWallOfAColumnSentAfterTheOneLandedOnRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(BESIDE_BORDER)) {
            sendColumn(f, 7, 8, (x, z) -> true);
            sendColumnWithWall(f, 8, 8);
            move(f, BESIDE_BORDER, false);
            assertTrue(move(f, BESIDE_BORDER, true).result().getFlags().isEmpty());
            f.input(LEFT);
            PredictionResult walk = move(f, BESIDE_BORDER.add(GROUND_WALK, 0, 0), true).result();
            assertTrue(walk.getFlags().isEmpty(), describe(walk));
        }
    }

    /** A client handles chunk packets in order: landing on a column shows it holds the wall's column sent before. */
    @Test
    void walkingThroughTheWallOfAColumnSentBeforeTheOneLandedOnFlags() throws Exception {
        try (var f = teleportedTo(BESIDE_BORDER)) {
            sendColumnWithWall(f, 8, 8);
            sendColumn(f, 7, 8, (x, z) -> true);
            move(f, BESIDE_BORDER, false);
            assertTrue(move(f, BESIDE_BORDER, true).result().getFlags().isEmpty());
            f.input(LEFT);
            PredictionResult walk = move(f, BESIDE_BORDER.add(GROUND_WALK, 0, 0), true).result();
            assertFalse(walk.getFlags().isEmpty(), describe(walk));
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

    /**
     * A client that stood on the sent column holds it until its unload, as it handles packets in order: past the window
     * it keeps standing on that floor, with movement packets and on ticks that send none, before and after the proof.
     */
    @Test
    void aSentColumnStoodOnIsStoodOnAfterTheWindow() throws Exception {
        try (var f = teleportedTo(FAR)) {
            int proof = sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            for (int tick = 1; tick <= TeleportGroundHold.MAX_TICKS + 3; tick++) {
                PredictionResult result = move(f, FAR, true).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
            for (int tick = 0; tick < 3; tick++) {
                f.tickEnd();
                PredictionResult idle = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(idle.getFlags().isEmpty(), "idle tick " + tick + " " + describe(idle));
            }
            assertEquals(0, f.player.checkManager.getNoFallPseudo().violations);
            assertEquals(0, f.player.checkManager.getVerticalOffset().violations);
            prove(f, proof);
            PredictionResult proven = move(f, FAR, true).result();
            assertTrue(proven.getFlags().isEmpty(), describe(proven));
        }
    }

    /** Past the window, a client that stood on the sent floor still collides with it while its proof is in flight. */
    @Test
    void fallingIntoASentFloorStoodOnFlagsAfterTheWindow() throws Exception {
        try (var f = teleportedTo(FAR)) {
            sendColumn(f, chunk(FAR.x), chunk(FAR.z), (x, z) -> true);
            move(f, FAR, false);
            for (int tick = 1; tick <= TeleportGroundHold.MAX_TICKS; tick++) {
                PredictionResult result = move(f, FAR, true).result();
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
            }
            PredictionResult fall = move(f, FAR.add(0, fall(1), 0), false).result();
            assertFalse(fall.getFlags().isEmpty(), describe(fall));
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

    /**
     * A destination 0.3 above a cobweb's top in the column the fixture never loads: the third tick of a fall enters
     * it.
     */
    private static final Vec3 ABOVE_WEB = new Vec3(8 * 16 + 0.5, FLOOR_Y + 1.3, 8 * 16 + 0.5);

    /**
     * Entity#makeStuckInBlock for WebBlock#entityInside; LivingEntity#aiStep resolves it in applyEffectsFromBlocks
     * after the tick's move, so the move after the one that enters the web takes it.
     */
    private static final Vec3 WEB_STUCK = new Vec3(0.25, 0.05F, 0.25);

    @Test
    void fallingIntoACobwebOfAColumnProvenAfterTheMoveThatEntersItRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, true);
            Vec3 entered = fallIntoWeb(f);
            prove(f, proof);
            Vec3 stuck = entered.add(0, stuckFall(fall(3) - fall(2)), 0);
            PredictionResult first = move(f, stuck, false).result();
            assertTrue(first.getFlags().isEmpty() && first.getOffset() <= 1.0E-5, describe(first));
            PredictionResult second = move(f, stuck.add(0, stuckFall(0.0D), 0), false).result();
            assertTrue(second.getFlags().isEmpty() && second.getOffset() <= 1.0E-5, describe(second));
        }
    }

    @Test
    void fallingOnThroughACobwebOfAColumnProvenAfterItsSlowdownFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, true);
            Vec3 entered = fallIntoWeb(f);
            prove(f, proof);
            Vec3 stuck = entered.add(0, stuckFall(fall(3) - fall(2)), 0);
            PredictionResult first = move(f, stuck, false).result();
            assertTrue(first.getFlags().isEmpty(), describe(first));
            PredictionResult through = move(f, stuck.add(0, (0.0D - 0.08D) * (double) 0.98F, 0), false).result();
            assertFalse(through.getFlags().isEmpty(), describe(through));
        }
    }

    @Test
    void theCobwebSlowdownInAProvenColumnOfAirFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, false);
            Vec3 entered = fallIntoWeb(f);
            prove(f, proof);
            PredictionResult stuck = move(f, entered.add(0, stuckFall(fall(3) - fall(2)), 0), false).result();
            assertFalse(stuck.getFlags().isEmpty(), describe(stuck));
        }
    }

    @Test
    void theCobwebSlowdownFromAColumnSentAfterTheMoveThatEntersItFlags() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            sendColumnWithWeb(f, false);
            Vec3 entered = fallIntoWeb(f);
            prove(f, sendColumnWithWeb(f, true));
            PredictionResult stuck = move(f, entered.add(0, stuckFall(fall(3) - fall(2)), 0), false).result();
            assertFalse(stuck.getFlags().isEmpty(), describe(stuck));
        }
    }

    @Test
    void theSameFallPastTheCobwebOfAColumnProvenAfterTheMoveThatEntersItRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, true);
            fallIntoWeb(f);
            prove(f, proof);
            PredictionResult free = move(f, ABOVE_WEB.add(0, fall(4), 0), false).result();
            assertTrue(free.getFlags().isEmpty(), describe(free));
        }
    }

    @Test
    void sprintingIntoACobwebOfAColumnProvenAfterTheMoveThatEntersItRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(ABOVE_WEB)) {
            int proof = sendColumnWithWeb(f, true);
            PredictionResult accept = move(f, ABOVE_WEB, false).result();
            assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
            f.command(PlayerCommandAction.START_SPRINTING);
            float yaw = -90.0F;
            f.player.xRot = yaw;
            Vec3 input = ClientMoveInput.of(f, SPRINT_FORWARD, 1.0F, 0.025999999F, yaw);
            Vec3 position = ABOVE_WEB;
            Vec3 velocity = new Vec3(0.0D, (0.0D - 0.08D) * (double) 0.98F, 0.0D);
            for (int tick = 1; tick <= 5; tick++) {
                if (tick == 4) prove(f, proof);
                f.input(SPRINT_FORWARD);
                Vec3 move = velocity.add(input.x, 0.0D, input.z);
                boolean stuck = tick >= 4;
                if (stuck) move = move.multiply(WEB_STUCK);
                position = position.add(move);
                PredictionResult result = move(f, position, false).result();
                assertTrue(
                        result.getFlags().isEmpty() && result.getOffset() <= 1.0E-5,
                        "tick " + tick + " " + describe(result));
                Vec3 kept = stuck ? Vec3.ZERO : move;
                velocity = new Vec3(
                        kept.x * (double) 0.91F, (kept.y - 0.08D) * (double) 0.98F, kept.z * (double) 0.91F);
            }
        }
    }

    private static final ServerboundPlayerInput SPRINT_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);

    /** The accept tick, then three ticks of fall from rest; the third ends inside the web. Returns where it ends. */
    private static Vec3 fallIntoWeb(JavaTickFixture f) {
        PredictionResult accept = move(f, ABOVE_WEB, false).result();
        assertTrue(accept.getFlags().isEmpty(), "accept tick " + describe(accept));
        for (int tick = 1; tick <= 3; tick++) {
            PredictionResult result = move(f, ABOVE_WEB.add(0, fall(tick), 0), false).result();
            assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
        }
        return ABOVE_WEB.add(0, fall(3), 0);
    }

    /** The move LivingEntity#travel makes from vertical velocity {@code velocity} while stuck in a web. */
    private static double stuckFall(double velocity) {
        return (velocity - 0.08D) * (double) 0.98F * WEB_STUCK.y;
    }

    /**
     * The column under {@link #ABOVE_WEB}, sent behind its own proof ping and not yet answered, with a cobweb in the
     * block one level under the destination's feet when {@code web}, else air; its proof transaction.
     */
    private static int sendColumnWithWeb(JavaTickFixture f, boolean web) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        if (web) {
            PalettedSection states = PalettedSection.blocks();
            states.getAndSet(CachedChunk.index(0, FLOOR_Y & 15, 0), BlockIds.COBWEB.defaultState());
            sections[(FLOOR_Y - world.getMinHeight()) >> 4] = CachedSection.received(states, 1, 0);
        }
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(
                new CachedChunk(sections, proof), "minecraft:overworld", proof, chunk(ABOVE_WEB.x), chunk(ABOVE_WEB.z));
        return proof;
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
     * {@link #sendColumn} with a stone floor under every local x, z and a stone wall two blocks high from
     * {@link JavaTickFixture#FLOOR_Y} along local x = 0.
     */
    private static int sendColumnWithWall(JavaTickFixture f, int chunkX, int chunkZ) {
        CompensatedWorld world = f.player.compensatedWorld;
        CachedSection[] sections = new CachedSection[16];
        PalettedSection[] states = new PalettedSection[sections.length];
        int[] counts = new int[sections.length];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = FLOOR_Y - 1; y <= (x == 0 ? FLOOR_Y + 1 : FLOOR_Y - 1); y++) {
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

    /**
     * A 1.21.11 client with Speed II stands on ground inside two cobwebs eating a golden apple, is teleported into the
     * air and makes the held claim. Returns the destination.
     */
    private static Vec3 heldAfterStandingInWebs(JavaTickFixture f) {
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:movement_speed",
                        0.10000000149011612,
                        List.of(new AttributeModifier(
                                "minecraft:effect.speed", 0.4, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)))));
        for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(3, y, 1), BlockIds.COBWEB.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        Vec3 inWebs = new Vec3(3.300000011921, FLOOR_Y, 1.568040564342);
        f.place(inWebs, Vec3.ZERO);
        f.player.xRot = -728.4010009765625F;
        f.player.yRot = -4.289340496063232F;
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult standing = move(f, inWebs, true).result();
            assertTrue(standing.getFlags().isEmpty(), "standing " + describe(standing));
        }
        var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, food);
        f.player.clientItemUse.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);

        Vec3 destination = new Vec3(2.6303781920424, FLOOR_Y + 3.08459271341495, 7.264537456787);
        f.teleport(f.player.sendTrailingTransaction(), destination, new RelativeFlag(0), 0, 0, 0, 0);
        f.player.xRot = -732.1707153320312F;
        f.player.yRot = -1.495251178741455F;
        assertHeld(f, move(f, destination, true), "accept tick");
        return destination;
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

    /** A fall ends at a floor's height only where its speed reaches it. */
    @Test
    void aFallFasterThanGravityOntoUnsentTerrainFlags() throws Exception {
        Vec3 above = FAR.add(0, 1, 0);
        try (var f = teleportedTo(above)) {
            move(f, above, false);
            PredictionResult landing = move(f, FAR, true).result();
            assertFalse(landing.getFlags().isEmpty(), describe(landing));
        }
    }

    /** The columns under a client that walks on kept terrain are sent and later proven, in and after the window. */
    
    @Test
    void walkingOnKeptTerrainWhileItsColumnIsSentAndProvenRaisesNoFlag() throws Exception {
        for (Vec3 from : new Vec3[] {FAR, CORNER.add(0.5, 0, -0.5)}) {
            for (int sent = 1; sent <= TeleportGroundHold.MAX_TICKS + 3; sent++) {
                for (int inFlight = 0; inFlight <= 3; inFlight++) {
                    for (boolean again : new boolean[] {false, true}) {
                        String when = from + " sent at " + sent + " proven after " + inFlight + " again " + again;
                        walkWhileTheColumnsArrive(from, sent, inFlight, again, when);
                    }
                }
            }
        }
    }

    /** Walks along +z from standing on kept terrain; with {@code again}, a teleport to {@code from} is accepted first. */
    private static void walkWhileTheColumnsArrive(Vec3 from, int sent, int inFlight, boolean again, String when)
            throws Exception {
        try (var f = teleportedTo(from)) {
            standOnKeptTerrain(f, from);
            if (again) {
                f.teleport(from, new RelativeFlag(0));
                standOnKeptTerrain(f, from);
            }
            f.input(FORWARD);
            Vec3 at = from;
            double speed = 0.0D;
            int proof = 0;
            for (int tick = 1; tick <= sent + inFlight + 4; tick++) {
                if (tick == sent) proof = sendFloorsAround(f, from, true);
                if (tick == sent + inFlight) prove(f, proof);
                speed = speed * GROUND_DRAG + GROUND_WALK;
                at = at.add(0, 0, speed);
                PredictionResult walk = move(f, at, true).result();
                assertTrue(walk.getFlags().isEmpty(), when + " tick " + tick + " " + describe(walk));
            }
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations, when);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), when);
        }
    }

    private static void standOnKeptTerrain(JavaTickFixture f, Vec3 at) {
        assertTrue(move(f, at, false).result().getFlags().isEmpty(), "accept tick");
        assertHeld(f, move(f, at, true), "standing");
    }

    /** Sends the column under {@code at} and the next one along +z; the later one's proof transaction. */
    private static int sendFloorsAround(JavaTickFixture f, Vec3 at, boolean floor) {
        sendColumn(f, chunk(at.x), chunk(at.z), (x, z) -> floor);
        return sendColumn(f, chunk(at.x), chunk(at.z) + 1, (x, z) -> floor);
    }

    private static final double GROUND_DRAG = 0.6F * 0.91F;

    @Test
    void shrinkBeforeCenterDropsTheFloorSevenChunksAway() throws Exception {
        PredictionResult fall = fallAfterResize(7, false);
        assertTrue(JavaTickFixture.exact(fall), describe(fall));
    }

    @Test
    void shrinkKeepsTheInclusiveBoundaryAndTheRecenteredFloor() throws Exception {
        assertRejected(fallAfterResize(6, false), "VerticalOffset");
        assertRejected(fallAfterResize(7, true), "VerticalOffset");
    }

    private static PredictionResult fallAfterResize(int distance, boolean centerFirst) throws Exception {
        try (var f = new JavaTickFixture()) {
            settle(f);
            Vec3 target = new Vec3(0.5, FLOOR_Y, (6 + distance) * 16 + 0.5);
            f.player.compensatedWorld.initializeClientChunkCache(8);
            center(f, 0, 6);
            f.pongThrough(f.player.lastTransactionSent.get());
            applyColumn(f, target, true);
            f.teleport(target, new RelativeFlag(0));
            if (centerFirst) center(f, 0, 6 + distance);
            radius(f, 3);
            if (!centerFirst) center(f, 0, 6 + distance);
            f.pongThrough(f.player.lastTransactionSent.get());
            move(f, target, true);
            return move(f, target.add(0, RESTING_Y, 0), false).result();
        }
    }

    private static void center(JavaTickFixture f, int x, int z) {
        var packet = new ClientboundSetChunkCacheCenter(x, z);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_CHUNK_CACHE_CENTER, packet, false);
        new BasePacketWorldReader().onChunkCacheCenter(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static void radius(JavaTickFixture f, int radius) {
        var packet = new ClientboundSetChunkCacheRadius(radius);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_CHUNK_CACHE_RADIUS, packet, false);
        new BasePacketWorldReader().onChunkCacheRadius(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    /** Teleported a block above the terrain it kept, a client falls onto it and stands there until the column is sent. */
    @Test
    void landingOnKeptTerrainBelowTheDestinationRaisesNoFlag() throws Exception {
        Vec3 above = FAR.add(0, 1, 0);
        try (var f = teleportedTo(above)) {
            assertTrue(move(f, above, false).result().getFlags().isEmpty(), "accept tick");
            assertHeld(f, fallTo(f, above, FAR), "landing");
            for (int tick = 0; tick < 2 * TeleportGroundHold.MAX_TICKS; tick++) {
                assertHeld(f, move(f, FAR, true), "standing " + tick);
            }
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    /** A jump from the kept floor may land on it again, but on nothing above the teleport's destination. */
    @Test
    void aJumpFromKeptTerrainLandingAboveTheDestinationFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            assertHeld(f, move(f, FAR, true), "standing");
            f.input(JUMP);
            double y = FAR.y;
            double speed = JUMP_POWER;
            while (speed > 0.0D || y + speed > FAR.y + 1) {
                y += speed;
                PredictionResult jump = move(f, new Vec3(FAR.x, y, FAR.z), false).result();
                assertTrue(jump.getFlags().isEmpty(), "jump to " + y + " " + describe(jump));
                speed = (speed - 0.08D) * (double) 0.98F;
            }
            Move landing = move(f, FAR.add(0, 1, 0), true);
            assertFalse(landing.result().getFlags().isEmpty(), describe(landing.result()));
            assertFalse(landing.result().isKeptFloorWorld(), describe(landing.result()));
        }
    }

    /**
     * ServerGamePacketListenerImpl#handleMovePlayer resets the fall distance on a rise, so a jump from a claimed floor
     * in the middle of a deep fall would cancel its damage.
     */
    @Test
    void aLandingOnUnsentTerrainBelowASafeFallFlags() throws Exception {
        for (int depth : new int[] {3, 4, 6}) {
            Vec3 above = FAR.add(0, depth, 0);
            try (var f = teleportedTo(above)) {
                move(f, above, false);
                PredictionResult landing = fallTo(f, above, FAR).result();
                assertEquals(depth <= 3, landing.isKeptFloorWorld(), depth + " " + describe(landing));
                assertEquals(depth <= 3, landing.getFlags().isEmpty(), depth + " " + describe(landing));
            }
        }
    }

    /**
     * A teleport leaves the server's fall distance as it is (Entity#teleportSetPosition), so a client put back where its
     * tick started, or teleported on the spot, keeps the fall a jump from a claimed floor would cancel.
     */
    @Test
    void aLandingOnUnsentTerrainAfterATeleportDuringAFallFlags() throws Exception {
        Vec3 high = FAR.add(0, 12, 0);
        try (var f = teleportedTo(high)) {
            move(f, high, false);
            double y = fallFor(f, high, 12);
            Vec3 at = new Vec3(FAR.x, y, FAR.z);
            f.teleport(at, new RelativeFlag(0));
            move(f, at, false);
            PredictionResult landing =
                    fallTo(f, at, new Vec3(FAR.x, Math.floor(y - 1), FAR.z)).result();
            assertFalse(landing.isKeptFloorWorld(), describe(landing));
            assertFalse(landing.getFlags().isEmpty(), describe(landing));
        }
    }

    /** The same teleport during a fall without damage leaves the landing alone. */
    @Test
    void aLandingOnUnsentTerrainAfterATeleportDuringAShortFallRaisesNoFlag() throws Exception {
        Vec3 high = FAR.add(0, 2, 0);
        try (var f = teleportedTo(high)) {
            move(f, high, false);
            Vec3 at = new Vec3(FAR.x, fallFor(f, high, 4), FAR.z);
            f.teleport(at, new RelativeFlag(0));
            move(f, at, false);
            assertHeld(f, fallTo(f, at, FAR), "landing");
        }
    }

    /**
     * The server drops the moves it receives between sending a teleport and its acceptance
     * (ServerGamePacketListenerImpl#updateAwaitingTeleport), so a landing forwarded just before the teleport came
     * by may not have ended the fall there.
     */
    @Test
    void aLandingOnUnsentTerrainAfterATeleportRightAfterALongFallsEndFlags() throws Exception {
        Vec3 high = ORIGIN.add(0, 8, 0);
        Vec3 above = FAR.add(0, 1, 0);
        for (int pings : new int[] {0, 100}) {
            try (var f = teleportedTo(high)) {
                move(f, high, false);
                fallTo(f, high, ORIGIN);
                for (int ping = 0; ping < pings; ping++) f.pongThrough(f.player.sendTrailingTransaction());
                f.teleport(above, new RelativeFlag(0));
                // The client may take its time to accept: only the pings before the teleport count.
                for (int ping = 0; ping < 100; ping++) f.player.sendTrailingTransaction();
                move(f, above, false);
                PredictionResult landing = fallTo(f, above, FAR).result();
                assertEquals(pings > 0, landing.isKeptFloorWorld(), pings + " " + describe(landing));
                assertEquals(pings > 0, landing.getFlags().isEmpty(), pings + " " + describe(landing));
            }
        }
    }

    /** A correction neither lengthens the window nor lowers the floors a client may claim. */
    @Test
    void aCorrectionDoesNotReopenTheKeptFloor() throws Exception {
        try (var f = teleportedTo(FAR)) {
            for (int tick = 0; tick < TeleportGroundHold.MAX_KEPT_FLOOR_TICKS; tick++) {
                assertHeld(f, move(f, FAR, true), "tick " + tick);
            }
            f.player.getSetbackTeleportUtil()
                    .javaTeleports()
                    .addSentCorrection(
                            FAR, Vec3.ZERO, f.player.sendTrailingTransaction(), new RelativeFlag(0), 1000, false);
            acceptPending(f);
            for (int tick = 0; tick < 2 * TeleportGroundHold.MAX_TICKS; tick++) {
                PredictionResult standing = move(f, FAR, true).result();
                assertFalse(standing.isKeptFloorWorld(), "tick " + tick + " " + describe(standing));
            }
        }
    }

    /**
     * The server has no ground where a client stands on terrain only it holds, so no setback returns there: here the
     * column under the client's middle is sent, with air, and the one beside it under the edge of its box is not.
     */
    @Test
    void aKeptFloorIsNoSafePosition() throws Exception {
        Vec3 floor = new Vec3(8 * 16 + 0.1, FLOOR_Y, 8 * 16 + 0.5);
        Vec3 above = floor.add(0, 1, 0);
        try (var f = new JavaTickFixture()) {
            settle(f);
            prove(f, sendColumn(f, 8, 8, (x, z) -> false));
            f.teleport(above, new RelativeFlag(0));
            move(f, above, false);
            assertHeld(f, fallTo(f, above, floor), "landing");
            for (int tick = 0; tick < 3; tick++) {
                f.pongThrough(f.player.sendTrailingTransaction());
                assertHeld(f, move(f, floor, true), "standing " + tick);
            }
            var safe = f.player.getSetbackTeleportUtil().safePosition();
            assertTrue(safe == null || safe.getPos().y != floor.y, String.valueOf(safe));
        }
    }

    @Test
    void aGlideOverUnsentTerrainIsNotHeld() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            f.player.isGliding = true;
            f.input(FORWARD);
            Move glide = move(f, FAR.add(0, 0, GROUND_WALK), true);
            assertFalse(glide.result().isKeptFloorWorld(), describe(glide.result()));
        }
    }

    /** A client that kept the destination's terrain from an earlier visit walks on it before the server sends it. */
    @Test
    void walkingOnKeptTerrainBeforeItsColumnIsSentRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            assertHeld(f, move(f, FAR, true), "standing");
            f.input(FORWARD);
            Vec3 first = FAR.add(0, 0, GROUND_WALK);
            assertHeld(f, move(f, first, true), "first step");
            assertHeld(f, move(f, first.add(0, 0, GROUND_WALK + GROUND_WALK_CARRY), true), "second step");
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    /**
     * A second teleport leaves the onGround of a client standing on kept terrain alone, so its next LivingEntity#travel
     * is a ground sprint; Entity#move gives that zero vertical move onGround=false, so the one after it is an air sprint
     * onto the kept floor.
     */
    @Test
    void aSprintOnKeptTerrainThroughASecondTeleportRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.input(SPRINT_FORWARD);
            f.command(PlayerCommandAction.START_SPRINTING);
            Vec3 at = FAR.add(0, 0, GROUND_SPRINT);
            assertTrue(move(f, at, false).result().getFlags().isEmpty(), "accept tick");
            double speed = GROUND_SPRINT * GROUND_DRAG + AIR_SPRINT;
            assertHeld(f, move(f, at.add(0, 0, speed), true), "landing");

            f.teleport(FAR, new RelativeFlag(0));
            at = FAR.add(0, 0, GROUND_SPRINT);
            PredictionResult ground = move(f, at, false).result();
            assertTrue(ground.getFlags().isEmpty(), "ground sprint " + describe(ground));
            speed = GROUND_SPRINT * GROUND_DRAG + AIR_SPRINT;
            at = at.add(0, 0, speed);
            assertHeld(f, move(f, at, true), "air sprint onto the floor");
            speed = speed * AIR_DRAG + GROUND_SPRINT;
            at = at.add(0, 0, speed);
            assertHeld(f, move(f, at, true), "first step");
            speed = speed * GROUND_DRAG + GROUND_SPRINT;
            at = at.add(0, 0, speed);
            assertHeld(f, move(f, at, true), "second step");
            speed = speed * GROUND_DRAG + GROUND_SPRINT + 0.2F;
            f.input(new ServerboundPlayerInput(true, false, false, false, true, false, true));
            PredictionResult jump = move(f, at.add(0, JUMP_POWER, speed), false).result();
            assertTrue(jump.getFlags().isEmpty(), "jump " + describe(jump));
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "a setback was sent");
        }
    }

    @Test
    void aSprintFasterThanTheGroundAllowsThroughASecondTeleportFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            assertHeld(f, move(f, FAR, true), "standing");
            f.teleport(FAR, new RelativeFlag(0));
            f.input(SPRINT_FORWARD);
            f.command(PlayerCommandAction.START_SPRINTING);
            PredictionResult ground =
                    move(f, FAR.add(0, 0, 1.2 * GROUND_SPRINT), false).result();
            assertFalse(ground.getFlags().isEmpty(), describe(ground));
        }
    }

    /** A second teleport after a tick in the air: the client falls on its kept floor, then walks and jumps from it. */
    @Test
    void landingOnKeptTerrainAfterTwoTeleportsInTheAirRaisesNoFlag() throws Exception {
        try (var f = teleportedTo(FAR)) {
            f.input(FORWARD);
            assertTrue(move(f, FAR.add(0, 0, GROUND_WALK), false).result().getFlags().isEmpty(), "first accept tick");
            f.teleport(FAR, new RelativeFlag(0));
            Vec3 at = FAR.add(0, 0, AIR_WALK);
            assertTrue(move(f, at, false).result().getFlags().isEmpty(), "second accept tick");
            double speed = AIR_WALK * AIR_DRAG + AIR_WALK;
            at = at.add(0, 0, speed);
            assertHeld(f, move(f, at, true), "landing");
            speed = speed * AIR_DRAG + GROUND_WALK;
            f.input(new ServerboundPlayerInput(true, false, false, false, true, false, false));
            PredictionResult jump = move(f, at.add(0, JUMP_POWER, speed), false).result();
            assertTrue(jump.getFlags().isEmpty(), "jump " + describe(jump));
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    @Test
    void walkingOnAfterTheArrivedColumnHoldsNoFloorFlags() throws Exception {
        for (int sent : new int[] {1, 3, TeleportGroundHold.MAX_TICKS + 3}) {
            try (var f = teleportedTo(FAR)) {
                standOnKeptTerrain(f, FAR);
                double speed = walkUntil(f, sent);
                sendFloorsAround(f, FAR, false);
                PredictionResult last = walkOn(f, speed * GROUND_DRAG + GROUND_WALK);
                PredictionResult next = walkOn(f, (speed * GROUND_DRAG + GROUND_WALK) * GROUND_DRAG + GROUND_WALK);
                assertFalse(last.getFlags().isEmpty() && next.getFlags().isEmpty(), sent + " " + describe(next));
            }
        }
    }

    @Test
    void aWalkFasterThanTheGroundAllowsWhileItsColumnArrivesFlags() throws Exception {
        for (int sent : new int[] {1, 3, TeleportGroundHold.MAX_TICKS + 3}) {
            try (var f = teleportedTo(FAR)) {
                standOnKeptTerrain(f, FAR);
                double speed = walkUntil(f, sent);
                sendFloorsAround(f, FAR, true);
                PredictionResult fast = walkOn(f, speed * GROUND_DRAG + 1.6 * GROUND_WALK);
                assertFalse(fast.getFlags().isEmpty(), sent + " " + describe(fast));
            }
        }
    }

    @Test
    void aWalkFasterThanTheGroundAllowsOnUnsentTerrainFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            assertHeld(f, move(f, FAR, true), "standing");
            f.input(FORWARD);
            PredictionResult walking =
                    move(f, FAR.add(0, 0, 1.4 * GROUND_WALK), true).result();
            assertFalse(walking.getFlags().isEmpty(), describe(walking));
            assertFalse(walking.isGroundHeld(), describe(walking));
        }
    }

    @Test
    void aGroundWalkOnUnsentTerrainWithoutAGroundClaimBeforeItFlags() throws Exception {
        try (var f = teleportedTo(FAR)) {
            move(f, FAR, false);
            f.input(FORWARD);
            PredictionResult walking =
                    move(f, FAR.add(0, 0, GROUND_WALK), true).result();
            assertFalse(walking.getFlags().isEmpty(), describe(walking));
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

    /** Falls from rest at {@code from}, then claims the ground at {@code floor} on the tick the fall reaches it. */
    private static Move fallTo(JavaTickFixture f, Vec3 from, Vec3 floor) {
        double y = from.y;
        double speed = (0.0D - 0.08D) * (double) 0.98F;
        while (y + speed > floor.y) {
            y += speed;
            PredictionResult fall = move(f, new Vec3(from.x, y, from.z), false).result();
            assertTrue(fall.getFlags().isEmpty(), "fall to " + y + " " + describe(fall));
            speed = (speed - 0.08D) * (double) 0.98F;
        }
        return move(f, floor, true);
    }

    /** Falls from rest for {@code ticks} ticks; where it ends. */
    private static double fallFor(JavaTickFixture f, Vec3 from, int ticks) {
        double y = from.y;
        double speed = 0.0D;
        for (int tick = 0; tick < ticks; tick++) {
            speed = (speed - 0.08D) * (double) 0.98F;
            y += speed;
            PredictionResult fall = move(f, new Vec3(from.x, y, from.z), false).result();
            assertTrue(fall.getFlags().isEmpty(), "fall " + tick + " " + describe(fall));
        }
        return y;
    }

    private static final double GROUND_SPRINT = 0.98F * 0.1F * 1.3F;

    private static final double AIR_DRAG = 0.91F;

    private static final double AIR_SPRINT = 0.98F * 0.025999999F;

    /** Walks along +z on kept terrain for the ticks before {@code tick}; the speed of the last one. */
    private static double walkUntil(JavaTickFixture f, int tick) {
        f.input(FORWARD);
        double speed = 0.0D;
        for (int i = 1; i < tick; i++) {
            speed = speed * GROUND_DRAG + GROUND_WALK;
            PredictionResult walk = walkOn(f, speed);
            assertTrue(walk.getFlags().isEmpty(), "tick " + i + " " + describe(walk));
        }
        return speed;
    }

    private static PredictionResult walkOn(JavaTickFixture f, double speed) {
        return move(f, new Vec3(f.player.x, f.player.y, f.player.z + speed), true)
                .result();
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

    /** A destination in a second column the fixture never loads, two columns east of {@link #FAR}. */
    private static final Vec3 FAR_EAST = new Vec3(10 * 16 + 0.5, FLOOR_Y, 8 * 16 + 0.5);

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

    /** A destination whose box reaches 0.05 into the column east of it. */
    private static final Vec3 ACROSS_BORDER = new Vec3(8 * 16 - 0.25, FLOOR_Y, 8 * 16 + 8.5);

    /** LivingEntity#travel leaves a client on a floor one tick of gravity, however long it stood there. */
    @Test
    void walkingOffAKeptLedgeFallsFromRest() throws Exception {
        for (int stood : new int[] {1, 2, 4, 8}) {
            try (var f = teleportedTo(FAR)) {
                assertTrue(move(f, FAR, false).result().getFlags().isEmpty(), "accept tick");
                for (int tick = 0; tick < stood; tick++) assertHeld(f, move(f, FAR, true), "standing " + tick);
                for (int tick = 1; tick <= 3; tick++) {
                    PredictionResult fall = move(f, FAR.add(0, fall(tick), 0), false).result();
                    assertTrue(
                            fall.getFlags().isEmpty() && fall.getOffset() <= 1.0E-5,
                            "fall " + tick + " after " + stood + " " + describe(fall));
                }
            }
        }
    }
}
