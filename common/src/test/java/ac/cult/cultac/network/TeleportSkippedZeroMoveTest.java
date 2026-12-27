package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A client that skips the first zero-vector Entity#move after its bounding box changes. After a teleport that sets no
 * velocity, its first tick keeps the onGround and the stuck speed multiplier from before the teleport, and the next tick
 * starts from them: it walks with ground acceleration, or spends the multiplier on its first fall. Both that tick and
 * the vanilla one raise no flag; anything further still flags, and so does the same after a correction.
 */
class TeleportSkippedZeroMoveTest {
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 ABOVE_FLOOR = new Vec3(2.5, FLOOR_Y + 3, 2.5);
    private static final Vec3 FURTHER = new Vec3(3.5, FLOOR_Y + 3, 4.5);
    // WebBlock#entityInside: makeStuckInBlock(state, new Vec3(0.25, 0.05F, 0.25)).
    private static final double COBWEB_Y = 0.05F;
    // LpVec3 round-trip at scale one for one web-slowed fall.
    private static final double MOTION_Y = Math.round((1.0 + RESTING_Y * COBWEB_Y) * 16383.0) / 16383.0 - 1.0;
    private static final double FALL_2 = (RESTING_Y - 0.08) * (double) 0.98F;
    private static final double GROUND_WALK = (double) 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    private static final double GROUND_WALK_CARRY = GROUND_WALK * (double) (0.6F * 0.91F);
    private static final double AIR_WALK = (double) 0.98F * 0.02F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final double JUMP_POWER = 0.42F;

    /**
     * Standing in a cobweb, teleported into the air with no velocity, the client holds still claiming the
     * ground it stood on, then falls the web's share of one tick's gravity, then the whole fall from rest.
     */
    @Test
    void aCobwebsMultiplierSpentOneTickLateAfterATeleportRaisesNoFlag() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, true), "accept tick");
            Vec3 at = ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0);
            assertClean(move(f, at, false), "late multiplier");
            at = at.add(0, RESTING_Y, 0);
            assertClean(move(f, at, false), "fall from rest");
            at = at.add(0, FALL_2, 0);
            assertClean(move(f, at, false), "second fall tick");
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    /** The accept tick claims no ground; the multiplier is still spent one tick late. */
    @Test
    void aLateMultiplierAfterAnAcceptTickWithoutAGroundClaimRaisesNoFlag() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            Vec3 at = ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0);
            assertClean(move(f, at, false), "late multiplier");
            assertClean(move(f, at.add(0, RESTING_Y, 0), false), "fall from rest");
        }
    }

    @Test
    void theVanillaFallAfterATeleportOutOfACobwebRaisesNoFlag() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            Vec3 at = ABOVE_FLOOR.add(0, RESTING_Y, 0);
            assertClean(move(f, at, false), "fall from rest");
            assertClean(move(f, at.add(0, FALL_2, 0), false), "second fall tick");
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void confirmedMotionAfterLeavingAWebCarriesThroughAir(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        try (var f = inCobweb(protocol, client)) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.pongThrough(f.velocity(new Vec3(0, MOTION_Y, 0)));
            Vec3 at = ABOVE_FLOOR.add(0, MOTION_Y, 0);
            assertClean(move(f, at, false), "motion");
            assertClean(move(f, at.add(0, (MOTION_Y - 0.08) * 0.98F, 0), false), "motion carry");
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    @Test
    void droppingTheConfirmedMotionOnTheFollowingFallFlags() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.pongThrough(f.velocity(new Vec3(0, MOTION_Y, 0)));
            Vec3 at = ABOVE_FLOOR.add(0, MOTION_Y, 0);
            assertClean(move(f, at, false), "motion");
            var dropped = move(f, at.add(0, RESTING_Y, 0), false);
            assertTrue(dropped.hasEffectiveFlags(), describe(dropped));
            assertEquals(-MOTION_Y * 0.98F, dropped.getOffset(), 1e-10);
        }
    }

    @Test
    void aKeptMultiplierScalesConfirmedMotionAndClearsItsCarry() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, true), "held ground");
            double motion = -4096.0 / 16383.0;
            f.pongThrough(f.velocity(new Vec3(0, motion, 0)));
            Vec3 at = ABOVE_FLOOR.add(0, motion * COBWEB_Y, 0);
            assertClean(move(f, at, false), "scaled motion");
            assertClean(move(f, at.add(0, RESTING_Y, 0), false), "fall from rest");
        }
    }

    @Test
    void aSecondLateMultiplierFlags() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            Vec3 at = ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0);
            assertClean(move(f, at, false), "late multiplier");
            assertFlags(move(f, at.add(0, RESTING_Y * COBWEB_Y, 0), false), "second late multiplier");
        }
    }

    /** A walk from rest, a piston move, or both spend the old web even with zero starting velocity. */
    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "true,true"})
    void movingOnTheAcceptTickSpendsTheWeb(boolean walk, boolean piston) throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            try (var f = inCobweb(ProtocolVersion.MODEL, ClientVersion.V_26_3);
                    var ignored = JavaTickFixture.observeOnly()) {
                if (piston) {
                    var registry = DataTables.defaults().registry();
                    int state = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "west");
                    var base = new BlockPos(4, FLOOR_Y + 3, 0);
                    f.player.compensatedWorld.updateBlock(base, state);
                    JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), state);
                    // Run the first half before the teleport so no shove remains on the fall tick.
                    assertClean(f.tick(STANDING, true), "first pass");
                }
                Vec3 target = new Vec3(3.125, FLOOR_Y + 3, 0.5);
                f.teleport(target, new RelativeFlag(0));
                if (walk) f.input(FORWARD);
                // The west face ends at X=3. PistonMovingBlockEntity adds .01 clearance.
                double shove = piston ? -(0.125 + 0.3F + 0.01) : 0;
                Vec3 at = target.add(shove, 0, walk ? GROUND_WALK * 0.25 : 0);
                var accept = f.tick(at, false);
                assertClean(accept, "accept tick");
                assertEquals(shove, accept.getPositionOnlyDelta().x, 1e-10);
                if (walk) f.input(NO_KEYS);
                var fall = f.tick(at.add(0, late ? RESTING_Y * COBWEB_Y : RESTING_Y, 0), false);
                if (late) {
                    JavaTickFixture.assertRejected(fall, "VerticalOffset");
                    assertEquals(-RESTING_Y * (1 - COBWEB_Y), fall.getOffset(), 1e-10);
                } else {
                    assertClean(fall, "fall from rest");
                }
            }
        }
    }

    @Test
    void walkingIntoAnotherWebOnTheAcceptTickSlowsTheFall() throws Exception {
        try (var f = inCobweb(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            int web = DataTables.defaults().registry().block("minecraft:cobweb").defaultState();
            f.player.compensatedWorld.updateBlock(new BlockPos(2, FLOOR_Y + 3, 2), web);
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            f.input(FORWARD);
            Vec3 at = ABOVE_FLOOR.add(0, 0, GROUND_WALK * 0.25);
            assertClean(f.tick(at, false), "walk");
            f.input(NO_KEYS);
            assertClean(f.tick(at.add(0, RESTING_Y * COBWEB_Y, 0), false), "new web");
        }
    }

    /** A teleport that leaves the client moving gives its first tick a move that spends the multiplier. */
    @Test
    void aLateMultiplierAfterATeleportThatSetsVelocityFlags() throws Exception {
        try (var f = inCobweb()) {
            Vec3 delta = new Vec3(0, -0.5, 0);
            f.teleport(f.player.sendTrailingTransaction(), ABOVE_FLOOR, delta, new RelativeFlag(0), 0, 0, 0, 0);
            Vec3 at = ABOVE_FLOOR.add(0, -0.5 * COBWEB_Y, 0);
            assertClean(move(f, at, false), "accept tick");
            assertFlags(move(f, at.add(0, RESTING_Y * COBWEB_Y, 0), false), "late multiplier");
        }
    }

    @Test
    void aLateMultiplierAfterACorrectionFlags() throws Exception {
        try (var f = inCobweb()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, false);
            assertTrue(f.player.getSetbackTeleportUtil().executeViolationSetback());
            TeleportData correction = acceptPending(f);
            Vec3 at = correction.getLocation();
            PredictionResult accept = move(f, at, false);
            assertFlags(move(f, at.add(0, RESTING_Y * COBWEB_Y, 0), false), "late multiplier " + describe(accept));
        }
    }

    @Test
    void anOlderClientsLateMultiplierFlags() throws Exception {
        try (var f = inCobweb(ProtocolVersion.V1_21_9, ClientVersion.V_1_21_9)) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, false);
            assertFlags(move(f, ABOVE_FLOOR.add(0, RESTING_Y * COBWEB_Y, 0), false), "late multiplier");
        }
    }

    /**
     * The server teleports the client again before the tick after its held ground claim. That
     * teleport leaves the kept onGround alone, so its accept tick walks from rest with ground acceleration.
     */
    @Test
    void aGroundWalkAfterASecondTeleportFollowingAHeldClaimRaisesNoFlag() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, true), "accept tick");
            f.teleport(FURTHER, new RelativeFlag(0));
            f.input(FORWARD);
            Vec3 walked = FURTHER.add(0, 0, GROUND_WALK);
            assertClean(move(f, walked, false), "walk");
            assertClean(move(f, walked.add(0, RESTING_Y, GROUND_WALK_CARRY + AIR_WALK), false), "carried walk");
            assertEquals(0, f.player.checkManager.getOffsetHandler().violations);
        }
    }

    /**
     * The client claims the ground it stood on, the server teleports it to the same spot again, and its accept tick
     * walks forward from rest with ground acceleration at a turned yaw.
     */
    @Test
    void aTurnedWalkAfterASecondTeleportFollowingAHeldClaimRaisesNoSimulationOffset() throws Exception {
        try (var f = onFloor()) {
            Vec3 destination = new Vec3(2.5, FLOOR_Y + 9, 2.5);
            float yaw = 30.0F;
            f.player.xRot = yaw;
            f.teleport(f.player.sendTrailingTransaction(), destination, new RelativeFlag(0), yaw, 0, yaw, 0);
            assertClean(move(f, destination, true), "accept tick");
            f.teleport(f.player.sendTrailingTransaction(), destination, new RelativeFlag(0), yaw, 0, yaw, 0);
            f.input(FORWARD);
            float speed = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
            Vec3 walked = destination.add(ClientMoveInput.of(f, FORWARD, 1.0F, speed, yaw));
            assertClean(move(f, walked, false), "walk");
        }
    }

    /** The tick after the held claim jumps from the ground kept through the teleport. */
    @Test
    void aJumpAfterAHeldClaimRaisesNoFlag() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, true), "accept tick");
            f.input(JUMP);
            Vec3 jumped = ABOVE_FLOOR.add(0, JUMP_POWER, 0);
            assertClean(move(f, jumped, false), "jump");
            f.input(NO_KEYS);
            assertClean(move(f, jumped.add(0, (JUMP_POWER - 0.08) * (double) 0.98F, 0), false), "rise");
        }
    }

    @Test
    void aJumpAfterASecondHeldClaimWithoutTheGroundBeforeFlags() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.teleport(FURTHER, new RelativeFlag(0));
            move(f, FURTHER, true);
            f.input(JUMP);
            assertFlags(move(f, FURTHER.add(0, JUMP_POWER, 0), false), "jump");
        }
    }

    @Test
    void aSecondGroundWalkAfterASecondTeleportFollowingAHeldClaimFlags() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            f.teleport(FURTHER, new RelativeFlag(0));
            f.input(FORWARD);
            Vec3 walked = FURTHER.add(0, 0, GROUND_WALK);
            assertClean(move(f, walked, false), "walk");
            assertFlags(move(f, walked.add(0, RESTING_Y, GROUND_WALK_CARRY + GROUND_WALK), false), "second walk");
        }
    }

    /** Without the held claim the client left the ground on the accept tick, so the second teleport keeps none. */
    @Test
    void aGroundWalkAfterASecondTeleportFollowingNoGroundClaimFlags() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            assertClean(move(f, ABOVE_FLOOR, false), "accept tick");
            f.teleport(FURTHER, new RelativeFlag(0));
            f.input(FORWARD);
            assertFlags(move(f, FURTHER.add(0, 0, GROUND_WALK), false), "walk");
        }
    }

    @Test
    void aGroundWalkAfterACorrectionFollowingAHeldClaimFlags() throws Exception {
        try (var f = onFloor()) {
            f.teleport(ABOVE_FLOOR, new RelativeFlag(0));
            move(f, ABOVE_FLOOR, true);
            assertTrue(f.player.getSetbackTeleportUtil().executeViolationSetback());
            TeleportData correction = acceptPending(f);
            assertEquals(Boolean.FALSE, correction.getSentOnGround(), "the correction sent ground");
            f.input(FORWARD);
            assertFlags(move(f, correction.getLocation().add(0, 0, GROUND_WALK), false), "walk");
        }
    }

    private static JavaTickFixture onFloor() throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(STANDING, Vec3.ZERO);
        f.tick(STANDING, true);
        return f;
    }

    private static JavaTickFixture inCobweb() throws Exception {
        return inCobweb(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    /** A client standing on the floor inside a cobweb, its last tick's move scaled by the web. */
    private static JavaTickFixture inCobweb(ProtocolVersion protocol, ClientVersion client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(protocol, client);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        int cobweb = DataTables.defaults().registry().block("minecraft:cobweb").defaultState();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), cobweb);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STANDING, new Vec3(0, RESTING_Y, 0));
        f.tick(STANDING, true);
        f.tick(STANDING, true);
        f.tick(STANDING, true);
        return f;
    }

    /** ClientPacketListener#handleMovePlayer answers each pending teleport, in order; the last one answered. */
    private static TeleportData acceptPending(JavaTickFixture f) {
        TeleportData pending;
        TeleportData last = null;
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
            last = pending;
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        return last;
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean onGround) {
        f.move(to, onGround);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void assertClean(PredictionResult result, String tick) {
        assertFalse(result.isExempt(), tick + " " + describe(result));
        assertTrue(result.getFlags().isEmpty(), tick + " " + describe(result));
        assertTrue(result.getOffset() <= 1e-5, tick + " " + describe(result));
    }

    private static void assertFlags(PredictionResult result, String tick) {
        assertFalse(result.getFlags().isEmpty(), tick + " " + describe(result));
    }
}
