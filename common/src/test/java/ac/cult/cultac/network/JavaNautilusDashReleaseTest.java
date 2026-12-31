package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A 26.3 client dashes a saddled nautilus under water. ClientLevel#tickNonPassenger finishes AbstractNautilus#tick,
 * whose tail runs the dash cooldown down, before tickPassenger runs the rider's LocalPlayer#aiStep. The rider's release
 * therefore reads the cooldown its own client tick left, and AbstractNautilus#tickRidden dashes on the next root tick.
 */
class JavaNautilusDashReleaseTest {
    private static final int VEHICLE = 100;
    /** AbstractNautilus#executeRidersJump's dash cooldown. */
    private static final int DASH_COOLDOWN = 40;

    private static final ServerboundPlayerInput IDLE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** The nautilus at rest a block over the floor, under water. */
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y + 1, 0.5);
    /**
     * AbstractNautilus#executeRidersJump in water for a tapped release:
     * PlayerRideableJumping#getPlayerJumpPendingScale's 0.4F, the controller looking along +z, movement_speed 1.0 and
     * water's block speed factor 1.0.
     */
    private static final double DASH = 1.2F * 0.4F;

    /**
     * The tail of the tick before the release leaves the cooldown at 1, and the release tick's own tail spends it
     * before the rider releases. The rider's charge was reset during the cooldown, which still dashes at 0.4F.
     */
    @Test
    void aReleaseOnTheFirstReadyTickDashesOnTheNextTick() throws Exception {
        try (var f = mounted()) {
            Drift drift = dashed(f);
            for (int tick = 2; tick < DASH_COOLDOWN; tick++) {
                assertVehicleExact(f.rideTick(drift.next(), false), tick);
            }
            assertEquals(1, nautilus(f).dashCooldown, "the tick before the release left the cooldown at 1");

            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertVehicleExact(f.rideTick(drift.next(), false), DASH_COOLDOWN);
            drift.dash();
            assertVehicleExact(f.rideTick(drift.next(), false), DASH_COOLDOWN + 1);
            assertVehicleExact(f.rideTick(drift.next(), false), DASH_COOLDOWN + 2);
        }
    }

    /** The timer rejects the end of one tick of that ride, from the first release to the second dash. */
    @Test
    void theDashIsReadyAsManyClientTicksAfterADashWithARejectedOne() throws Exception {
        for (int rejected : new int[] {0, 1, 2, 20, DASH_COOLDOWN - 1, DASH_COOLDOWN, DASH_COOLDOWN + 1}) {
            try (var f = mounted()) {
                Drift drift = new Drift();
                for (int tick = 0; tick <= DASH_COOLDOWN + 2; tick++) {
                    if (tick == 0 || tick == DASH_COOLDOWN) f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
                    if (tick == 1 || tick == DASH_COOLDOWN + 1) drift.dash();
                    Vec3 to = drift.next();
                    if (tick == rejected) f.rejectedTickEnd(() -> f.rideTick(to, false));
                    else f.rideTick(to, false);
                    // The fixture runs the ticks faster than a client.
                    if (tick == 1) f.passDashTime(nautilus(f), 10_000_000_000L);
                    PredictionResult result =
                            f.player.checkManager.getSimulationProcessor().getLastPrediction();
                    assertTrue(exact(result), "rejected " + rejected + ", tick " + tick + ": " + describe(result));
                }
            }
        }
    }

    /** A tick earlier, the release tick's tail leaves the cooldown at 1 and AbstractNautilus#onPlayerJump drops it. */
    @Test
    void aReleaseBeforeTheCooldownIsSpentIsLost() throws Exception {
        try (var f = mounted()) {
            Drift drift = dashed(f);
            for (int tick = 2; tick < DASH_COOLDOWN - 1; tick++) {
                assertVehicleExact(f.rideTick(drift.next(), false), tick);
            }

            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertVehicleExact(f.rideTick(drift.next(), false), DASH_COOLDOWN - 1);
            assertEquals(0.0F, nautilus(f).pendingJumpScale, "a release with the cooldown at 1 armed a dash");
            assertVehicleExact(f.rideTick(drift.next(), false), DASH_COOLDOWN);
        }
    }

    /**
     * A second release sent on the dash tick reads the cooldown the dash just set, so the next tick does not dash
     * again. LocalPlayer#aiStep would not even send it.
     */
    @Test
    void aReleaseOnTheDashTickIsLost() throws Exception {
        try (var f = mounted()) {
            Drift drift = new Drift();
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertVehicleExact(f.rideTick(drift.next(), false), 0);

            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            drift.dash();
            assertVehicleExact(f.rideTick(drift.next(), false), 1);
            assertEquals(0.0F, nautilus(f).pendingJumpScale, "a release on the dash tick armed a second dash");
            assertVehicleExact(f.rideTick(drift.next(), false), 2);
        }
    }

    /**
     * The client reads a correction ticks after its nautilus dashed. AbstractNautilus#tickRidden took the pending jump
     * in a tick whose move the server never got, so the nautilus goes on with the correction's velocity alone.
     */
    @Test
    void aDashInAWithheldTickIsSpent() throws Exception {
        for (int withheld = 1; withheld <= 3; withheld++) {
            try (var f = mounted()) {
                Drift drift = new Drift();
                SetBackData correction = releasedAndCorrected(f, drift);
                drift.dash();
                for (int tick = 0; tick < withheld; tick++) withheldTick(f, drift);
                Drift corrected = answer(f, correction);
                for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(corrected.next(), false), tick);
                assertEquals(0.0, f.player.checkManager.getListener(VehicleOffset.class).violations);
            }
        }
    }

    /** VehicleTimer rejects the move of the dash's tick. */
    @Test
    void aDashInAMoveTheVehicleTimerRejectsIsSpent() throws Exception {
        try (var f = mounted()) {
            answerCorrections(f);
            Drift drift = new Drift();
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertVehicleExact(f.rideTick(drift.next(), false), 0);
            drift.dash();
            VehicleTimer timer = f.player.checkManager.getCheck(VehicleTimer.class);
            timer.setEnabled(true);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
            withheldTick(f, drift);
            timer.setEnabled(false);
            if (!f.player.getSetbackTeleportUtil().isPendingSetback()) {
                f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
            }
            assertCoastsOnFrom(f, f.player.getSetbackTeleportUtil().getRequiredSetBack());
        }
    }

    /** TimerCheck lets the move of the dash's tick through and rejects the tick's end. */
    @Test
    void aDashInATickWhoseEndTheTimerRejectsIsSpent() throws Exception {
        try (var f = mounted()) {
            Drift drift = new Drift();
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertVehicleExact(f.rideTick(drift.next(), false), 0);
            drift.dash();
            Vec3 dashed = drift.next();
            f.rejectedTickEnd(() -> assertVehicleExact(f.rideTick(dashed, false), 1));
            assertCoastsOnFrom(f, correct(f));
        }
    }

    private static void assertCoastsOnFrom(JavaTickFixture f, SetBackData correction) {
        Drift corrected = answer(f, correction);
        for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(corrected.next(), false), tick);
        assertEquals(0.0, f.player.checkManager.getListener(VehicleOffset.class).violations);
    }

    /** A spent dash arms no second one: AbstractNautilus#onPlayerJump drops a release during the cooldown. */
    @Test
    void aReleaseAfterAWithheldDashIsLost() throws Exception {
        try (var f = mounted()) {
            Drift drift = new Drift();
            SetBackData correction = releasedAndCorrected(f, drift);
            drift.dash();
            withheldTick(f, drift);
            assertEquals(DASH_COOLDOWN - 1, nautilus(f).dashCooldown);
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            withheldTick(f, drift);
            assertEquals(0.0, nautilus(f).pendingJumpScale, "a release during the cooldown armed a second dash");
            Drift corrected = answer(f, correction);
            corrected.dash();
            f.rideTick(corrected.next(), false);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "a second dash passed");
        }
    }

    /** A release in the last tick before the client reads the correction dashes in the first tick after it. */
    @Test
    void aReleaseInAWithheldTickDashesAfterTheAnswer() throws Exception {
        try (var f = mounted()) {
            Drift drift = new Drift();
            assertVehicleExact(f.rideTick(drift.next(), false), 0);
            SetBackData correction = correct(f);
            withheldTick(f, drift);
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            withheldTick(f, drift);
            Drift corrected = answer(f, correction);
            corrected.dash();
            for (int tick = 0; tick < 3; tick++) assertVehicleExact(f.rideTick(corrected.next(), false), tick);
            assertEquals(0.0, f.player.checkManager.getListener(VehicleOffset.class).violations);
        }
    }

    /** A release in an accepted tick, and a correction before the tick that dashes. */
    private static SetBackData releasedAndCorrected(JavaTickFixture f, Drift drift) {
        f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
        assertVehicleExact(f.rideTick(drift.next(), false), 0);
        return correct(f);
    }

    private static void answerCorrections(JavaTickFixture f) {
        f.player.getSetbackTeleportUtil().vehicleTeleports().clearVehicleTeleports();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.fixture.registrar.register(routes -> {
            routes.send(ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) ->
                    new PacketServerTeleport().onMoveVehicle(event, player, packet));
            routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) ->
                    player.packetEntityReplication.onSetEntityMotion(event, player, packet));
        });
    }

    /** A correction that ticks nothing, as a timer check sends it. */
    private static SetBackData correct(JavaTickFixture f) {
        answerCorrections(f);
        f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "no correction is pending");
        return f.player.getSetbackTeleportUtil().getRequiredSetBack();
    }

    /** A tick before the client reads the correction. */
    private static void withheldTick(JavaTickFixture f, Drift drift) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        assertTrue(f.moveVehicle(drift.next(), 0, 0, false).isCancelled());
        f.tickEnd();
    }

    /** ClientPacketListener#handleMoveVehicle and #handleSetEntityMotion. */
    private static Drift answer(JavaTickFixture f, SetBackData correction) {
        f.pongThrough(f.player.lastTransactionSent.get());
        Vec3 at = correction.getTeleportData().getLocation();
        f.moveVehicle(at, 0, 0, false);
        assertTrue(correction.isComplete(), "the answer was not accepted");
        return new Drift(at, correction.getVelocity());
    }

    /** A tapped release on tick 0 and the dash it arms on tick 1; the drift after the dash. */
    private static Drift dashed(JavaTickFixture f) {
        Drift drift = new Drift();
        f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
        assertVehicleExact(f.rideTick(drift.next(), false), 0);
        drift.dash();
        assertVehicleExact(f.rideTick(drift.next(), false), 1);
        assertEquals(DASH_COOLDOWN - 1, nautilus(f).dashCooldown, "the dash tick's tail did not run its cooldown");
        return drift;
    }

    /** AbstractNautilus#travelInWater with no ridden input: no gravity, the move, then the 0.9 drag. */
    private static final class Drift {
        private Vec3 at;
        private Vec3 velocity;

        Drift() {
            this(SEAT, Vec3.ZERO);
        }

        Drift(Vec3 at, Vec3 velocity) {
            this.at = at;
            this.velocity = velocity;
        }

        /** AbstractNautilus#tickRidden adds the dash before the tick's move. */
        void dash() {
            velocity = velocity.add(0, 0, DASH);
        }

        /** The tick's end position. */
        Vec3 next() {
            at = at.add(velocity);
            velocity = velocity.scale(0.9);
            return at;
        }
    }

    /** The player seated on a saddled nautilus at rest in deep water, looking along +z with no keys held. */
    private static JavaTickFixture mounted() throws Exception {
        var f = new JavaTickFixture();
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y + 3, 9));
        f.player.xRot = f.player.lastTickXRot = 0.0F;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
        f.place(SEAT.add(0, 1, 0), Vec3.ZERO);
        f.player.compensatedEntities.addEntity(
                VEHICLE, EntityTypes.defaults().byKey("minecraft:nautilus").id(), SEAT, 0, 0, 0);
        PacketEntityNautilus nautilus = nautilus(f);
        nautilus.hasSaddle = true;
        nautilus.isTame = true;
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(IDLE);
        f.player.boatData.useNextInputForBoatTick();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return f;
    }

    private static PacketEntityNautilus nautilus(JavaTickFixture f) {
        return (PacketEntityNautilus) f.player.compensatedEntities.getEntity(VEHICLE);
    }
}
