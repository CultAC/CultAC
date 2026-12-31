package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.UntrackedRiderInterpolation;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** ClientLevel#tickEntities order: an entity ticking before the player pushes this travel, one after it the next. */
class JavaEntityPushTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 10, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final Vec3 TOUCHING = new Vec3(0.5, FLOOR_Y + 9, 1.0);
    /** Entity#push from {@link #TOUCHING}, 0.5 along Z: more than airborne input reaches. */
    private static final double PUSH = -0.05 * 0.5 / Math.sqrt(0.5);

    private static final double FIRST_FALL = fall(0);
    private static final double SECOND_FALL = fall(FIRST_FALL);
    private static final Vec3 CONTACT = START.add(0, FIRST_FALL, 0);
    private static final Vec3 AWAY = new Vec3(4.5, FLOOR_Y, 4.5);
    /** A zombie whose top stays below the player's contact box while a slime seated on it reaches into it. */
    private static final Vec3 BELOW_TOUCHING = TOUCHING.add(0, -1.5, 0);

    private static final int RIDER = 101;
    /** Out of reach of the player's contact box until its first interpolation step lands it on {@link #TOUCHING}. */
    private static final Vec3 STEPPING_FROM = TOUCHING.add(0, 0, 0.4);
    /** Three interpolation steps of -0.4 each. */
    private static final double STEPPING_DZ = -1.2;

    /** An interaction below and beside the player at contact. */
    private static final Vec3 INTERACTION_FROM_CONTACT = new Vec3(0.2, -1.25, 0.5);
    /** The update_attributes scale of the slime riding that interaction. */
    private static final double INTERACTION_SLIME_SCALE = 1.3;
    /** Entity#push on the player from the slime at {@link #INTERACTION_FROM_CONTACT}. */
    private static final double INTERACTION_PUSH_X = -push(INTERACTION_FROM_CONTACT.x, INTERACTION_FROM_CONTACT.z);
    private static final double INTERACTION_PUSH_Z = -push(INTERACTION_FROM_CONTACT.z, INTERACTION_FROM_CONTACT.x);

    @Test
    void anEntityTickingAfterThePlayerDoesNotPushItOnFirstContact() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, PUSH), false);

            assertFalse(exact(contact), describe(contact));
            WorldData world = contact.getSimulationContext().getWorldData();
            assertEquals(1, world.getNumCollidingTickingAfterPlayer());
            assertEquals(0, world.getNumPushing());
        }
    }

    @Test
    void anEntityTickingAfterThePlayerPushesItTheNextTick() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);

            assertExact(f.tick(START.add(0, FIRST_FALL, 0), false));
            assertExact(f.tick(START.add(0, FIRST_FALL + SECOND_FALL, PUSH), false));
        }
    }

    /** LivingEntity#aiStep runs the interpolation step before pushEntities: the push comes from where it stepped to. */
    @Test
    void anEntityTickingAfterThePlayerPushesFromWhereItsInterpolationStepLeftIt() throws Exception {
        try (var f = falling()) {
            PacketEntity entity = entity(f, 100, STEPPING_FROM);
            entity.onBundleFirstTransaction(true, true, 0, 0, STEPPING_DZ, f.player);
            entity.onSecondTransaction();

            PredictionResult first = f.tick(START.add(0, FIRST_FALL, 0), false);
            assertExact(first);
            assertEquals(0, first.getSimulationContext().getWorldData().getNumPushing());
            assertExact(f.tick(START.add(0, FIRST_FALL + SECOND_FALL, PUSH), false));
        }
    }

    /** A player that stands still sends no movement in the tick a pusher steps up to it, whatever its end's fate. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPusherThatArrivesInATickWithoutAMovementPushesTheNext(ClientVersion version) throws Exception {
        for (boolean rejected : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
                f.place(at, GROUNDED);
                f.input(NONE);
                PacketEntity pusher = entity(f, 100, at.add(0, 0, 0.9));
                assertExact(f.tick(at, true));
                f.tickEnd();
                pusher.onBundleFirstTransaction(true, true, 0, 0, STEPPING_DZ, f.player);
                pusher.onSecondTransaction();

                if (rejected) rejectedTickEnd(f);
                else f.tickEnd();
                PredictionResult pushed = f.tick(at.add(0, 0, PUSH), true);
                assertTrue(exact(pushed), "rejected " + rejected + ": " + describe(pushed));
            }
        }
    }

    private static void rejectedTickEnd(JavaTickFixture f) throws Exception {
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        int ticks = f.player.packetStateData.acceptedClientTick;
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        f.tickEnd();
        timer.setEnabled(false);
        f.resetTimerBalances();
        assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
    }

    @Test
    void anEntityTickingBeforeThePlayerPushesItOnFirstContact() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    /** Its tick steps it into the player and pushes, all ahead of LocalPlayer#tick's travel. */
    @Test
    void anEntityTickingBeforeThePlayerPushesFromWhereItsInterpolationStepLeavesIt() throws Exception {
        try (var f = falling()) {
            stepping(f, STEPPING_FROM, STEPPING_DZ);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    @Test
    void anEntityThatStepsAwayBeforeThePlayerTicksDoesNotPushIt() throws Exception {
        try (var f = falling()) {
            stepping(f, TOUCHING, -STEPPING_DZ);

            PredictionResult pushed = f.tick(START.add(0, FIRST_FALL, PUSH), false);
            assertFalse(exact(pushed), describe(pushed));
        }
    }

    /** An entity ticking before the player at {@code from}, with a packet answered that moves it by {@code dz}. */
    private static void stepping(JavaTickFixture f, Vec3 from, double dz) {
        PacketEntity entity = entity(f, 100, from);
        entity.setClientTickOrder(-1L);
        entity.onBundleFirstTransaction(true, true, 0, 0, dz, f.player);
        entity.onSecondTransaction();
    }

    /** AABB spans a negative height below the position, and LivingEntity#pushEntities pushes from that box. */
    @Test
    void aSlimeOfNegativeSizePushesFromBelowItsPosition() throws Exception {
        try (var f = falling()) {
            // Size -4 spans 2.08 down to 0.5 above the player's feet; above its position it would miss the player.
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.SLIME, TOUCHING.add(0, 3.5, 0), 0, 0, 0);
            f.player.compensatedEntities.updateEntityMetadata(
                    100, List.of(new EntityMetadata.Entry(18, -4, ByteBuffer.allocate(0))));
            f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    @Test
    void aTeleportKeepingHorizontalVelocityKeepsTheCarriedPush() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);
            Vec3 contact = START.add(0, FIRST_FALL, 0);
            assertExact(f.tick(contact, false));

            f.teleport(contact, keep(RelativeFlag.DELTA_X, RelativeFlag.DELTA_Y, RelativeFlag.DELTA_Z));

            assertExact(f.tick(contact.add(0, SECOND_FALL, PUSH), false));
        }
    }

    @Test
    void aTeleportReplacingVelocityDropsTheCarriedPush() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);
            Vec3 contact = START.add(0, FIRST_FALL, 0);
            assertExact(f.tick(contact, false));

            f.teleport(contact, new RelativeFlag(0));

            PredictionResult after = f.tick(contact.add(0, 0, PUSH), false);
            assertFalse(exact(after), describe(after));
            assertEquals(0, after.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    @Test
    void aTeleportKeepingOnlyXDeltaDropsTheCarriedPushOnZ() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);
            Vec3 contact = START.add(0, FIRST_FALL, 0);
            assertExact(f.tick(contact, false));

            f.teleport(contact, keep(RelativeFlag.DELTA_X, RelativeFlag.DELTA_Y));

            PredictionResult after = f.tick(contact.add(0, SECOND_FALL, PUSH), false);
            assertEquals(1, after.getSimulationContext().getWorldData().getNumPushing());
            assertFalse(exact(after), describe(after));
        }
    }

    @Test
    void aRotatedCarriedPushReachesNoFurtherThanOnePushDiagonally() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);
            Vec3 contact = START.add(0, FIRST_FALL, 0);
            assertExact(f.tick(contact, false));

            RelativeFlag both = keep(RelativeFlag.DELTA_X, RelativeFlag.DELTA_Z, RelativeFlag.ROTATE_DELTA);
            f.teleport(f.player.sendTrailingTransaction(), contact, both, 0, -45);

            // Inside one push per axis, as a box would allow, but past one push of length sqrt(2)*0.05 on the diagonal.
            double diagonal = 0.07;
            PredictionResult after = f.tick(contact.add(diagonal, 0, diagonal), false);
            assertEquals(1, after.getSimulationContext().getWorldData().getNumPushing());
            assertFalse(exact(after), describe(after));
        }
    }

    @Test
    void aNearlyFlatTransformKeepsTheCarriedPushWithinOnePush() throws Exception {
        try (var f = falling()) {
            RelativeFlag flat = keep(RelativeFlag.DELTA_X, RelativeFlag.DELTA_Z, RelativeFlag.ROTATE_DELTA);
            f.teleport(f.player.sendTrailingTransaction(), CONTACT, flat, 0, 45);
            f.teleport(f.player.sendTrailingTransaction(), CONTACT, flat, 45, 0, 45, 89);
            f.teleport(f.player.sendTrailingTransaction(), CONTACT, flat, 45, 89, 45, 0);
            f.teleport(f.player.sendTrailingTransaction(), CONTACT, flat, 45, 0, 45, 89);
            f.teleport(f.player.sendTrailingTransaction(), CONTACT, flat, 45, 89, 45, 0);

            CarriedPush map = f.player.checkManager.getSimulationProcessor().getCarriedPush();
            Vec3 x = new Vec3(map.xx(), map.xy(), map.xz());
            Vec3 z = new Vec3(map.zx(), map.zy(), map.zz());
            double xLength = x.dot(x);
            double zLength = z.dot(z);
            double determinant = xLength * zLength - x.dot(z) * x.dot(z);
            assertTrue(determinant > 0 && determinant <= 1.0E-12 * xLength * zLength && zLength > xLength);

            // The columns are independent, so h * z comes only from the push (0, h), longer than one push.
            double radius = EntityPush.maxHorizontalImpulse(1);
            Vec3 target = z.scale(radius * Math.sqrt((xLength + zLength) / zLength));
            Vec3 pushed = map.push(new PredVector(Vec3.ZERO), target, radius);
            assertTrue(pushed.distanceTo(target) > 1.0E-9, pushed + " reaches " + target);
        }
    }

    @Test
    void aReplacementVelocityDropsTheCarriedPush() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING);
            Vec3 contact = START.add(0, FIRST_FALL, 0);
            assertExact(f.tick(contact, false));

            f.pongThrough(f.velocity(Vec3.ZERO));

            PredictionResult after = f.tick(contact.add(0, 0, PUSH), false);
            assertEquals(1, after.getSimulationContext().getWorldData().getNumPushing());
            assertFalse(exact(after), describe(after));
        }
    }

    @Test
    void thePlayersOwnPassengerDoesNotPushIt() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING).mount(f.player.compensatedEntities.getSelf());

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);
            assertEquals(0, contact.getSimulationContext().getWorldData().getNumColliding());
            PredictionResult next = f.tick(START.add(0, FIRST_FALL + SECOND_FALL, PUSH), false);
            assertFalse(exact(next), describe(next));
        }
    }

    /** Entity#push moves no entity that isVehicle: a player carrying a passenger takes no pushes. */
    @Test
    void aPlayerCarryingAPassengerIsNotPushed() throws Exception {
        try (var f = falling()) {
            carry(f, true);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, PUSH), false);

            assertFalse(exact(contact), describe(contact));
            assertEquals(0, contact.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /** Some clients take the push with a name tag on them, others do not. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlayerCarryingOnlyATextDisplayMayBePushed(boolean pushed) throws Exception {
        try (var f = falling()) {
            carry(f, EntityTypeIds.TEXT_DISPLAY, true);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, pushed ? PUSH : 0), false));
        }
    }

    @Test
    void aPlayerCarryingATextDisplayIsNotPushedFurtherThanAContactReaches() throws Exception {
        try (var f = falling()) {
            carry(f, EntityTypeIds.TEXT_DISPLAY, true);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 3 * PUSH), false);

            assertFalse(exact(contact), describe(contact));
        }
    }

    @Test
    void aPlayerCarryingATextDisplayAloneIsNotPushed() throws Exception {
        try (var f = falling()) {
            carry(f, EntityTypeIds.TEXT_DISPLAY, true);

            PredictionResult alone = f.tick(START.add(0, FIRST_FALL, PUSH), false);

            assertFalse(exact(alone), describe(alone));
        }
    }

    @Test
    void aPlayerCarryingATextDisplayAndAnotherPassengerIsNotPushed() throws Exception {
        try (var f = falling()) {
            f.player.compensatedEntities.addEntity(101, EntityTypeIds.TEXT_DISPLAY, AWAY, 0, 0, 0);
            entity(f, 100, AWAY);
            f.setPassengers(f.player.entityID, List.of(101, 100));
            f.pongThrough(f.player.lastTransactionSent.get());
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, PUSH), false);

            assertFalse(exact(contact), describe(contact));
        }
    }

    /** Before its ping is answered the client may not have read the set_passengers: it may still be pushed. */
    @Test
    void anUnansweredPassengerKeepsThePush() throws Exception {
        try (var f = falling()) {
            carry(f, false);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    /** The client may not have read the set_passengers yet: it may also still be unpushed. */
    @Test
    void anUnansweredPassengerAlsoLeavesThePlayerUnpushed() throws Exception {
        try (var f = falling()) {
            carry(f, false);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, 0), false));
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and re-seats the passengers in one packet handler:
     * a re-sent list leaves the player a vehicle on every tick, before and after the client reads it.
     */
    @Test
    void aResentPassengerListKeepsThePlayerUnpushed() throws Exception {
        try (var f = falling()) {
            carry(f, true);
            f.setPassengers(f.player.entityID, List.of(100));
            assertUnanswered(f);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);

            assertExact(contact);
            assertEquals(0, contact.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /** ClientLevel#addEntity discards the entity holding the id, which leaves the player without that passenger. */
    @Test
    void aRespawnOfThePassengerBeforeAResentListKeepsThePush() throws Exception {
        try (var f = falling()) {
            carry(f, true);
            f.addEntity(100, "minecraft:zombie", AWAY);
            f.setPassengers(f.player.entityID, List.of(100));
            assertUnanswered(f);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    /** A removal sent without a ping settles at the next one: the client ejects the passenger on receipt. */
    @Test
    void aRemovalOfThePassengerWithoutAPingKeepsThePush() throws Exception {
        try (var f = falling()) {
            carry(f, true);
            f.fixture.connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.CONFIGURATION);
            removeEntity(f, 100);
            f.fixture.connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY);
            assertFalse(f.player.compensatedEntities.selfCertainlyUnpushable());
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    /** Entity#setRemoved stops the discarded passenger riding the player. */
    @Test
    void aRemovedPassengerLeavesThePlayerPushable() throws Exception {
        try (var f = falling()) {
            carry(f, true);
            f.player.compensatedEntities.removeEntity(100);
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    @Test
    void aRiderOutsideTheOwnRidingTreePushesFromItsSeatNotItsLastPosition() throws Exception {
        try (var f = falling()) {
            PacketEntity vehicle = entity(f, 100, new Vec3(4.5, FLOOR_Y, 4.5));
            vehicle.setClientTickOrder(-1L);
            entity(f, 101, TOUCHING).mount(vehicle);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);

            assertEquals(0, contact.getSimulationContext().getWorldData().getNumPushing());
            assertExact(contact);
        }
    }

    /**
     * Entity#rideTick runs LivingEntity#tick before Entity#positionRider seats the rider, and Entity#startRiding moves
     * nothing: on its first ride tick a rider pushes from where it was when the set_passengers mounted it.
     */
    @Test
    void aRiderPushesFromWhereItMountedOnItsFirstRideTick() throws Exception {
        try (var f = mountedOnASpawnedPlayer()) {
            f.tickEnd();
            PredictionResult pushed = f.tick(STANDING.add(SPAWNED_PUSH_X, 0, SPAWNED_PUSH_Z), true);
            assertFalse(pushed.hasFlag(InputKeys.class), describe(pushed));
            assertEquals(1, pushed.getSimulationContext().getWorldData().getNumPushing());
            assertExact(pushed);
        }
    }

    /**
     * On its first ride tick a rider pushes from where it mounted, and from the next one from its seat, whether the
     * timer accepts the tick ends or not: {@code ends} gives those between the mount and the pushed move.
     */
    @Test
    void aRiderPushesFromWhereItMountedInItsFirstRideTickOnly() throws Exception {
        for (String ends : new String[] {"accepted", "rejected", "accepted accepted", "rejected accepted"}) {
            try (var f = new JavaTickFixture()) {
                f.place(STANDING, GROUNDED);
                f.input(NONE);
                assertExact(f.tick(STANDING, true));
                f.addRemotePlayer(100, FAR_VEHICLE, GameMode.SURVIVAL);
                f.player.compensatedEntities.addEntity(
                        RIDER, EntityTypeIds.ZOMBIE, STANDING.add(TOUCHING.subtract(START)), 0, 0, 0);
                f.setPassengers(100, List.of(RIDER));
                f.pongThrough(f.player.lastTransactionSent.get());

                for (String end : ends.split(" ")) {
                    if (end.equals("rejected")) rejectedTickEnd(f);
                    else f.tickEnd();
                }
                PredictionResult pushed = f.tick(STANDING.add(0, 0, PUSH), true);
                assertEquals(!ends.contains(" "), exact(pushed), ends + ": " + describe(pushed));
            }
        }
    }

    /**
     * A vehicle the client ticks before the local player (a LocalPlayer appended after it in a retained level) ticks its
     * rider before the player too, so the first ride tick's push moves the player in that same tick.
     */
    @Test
    void aRiderTickingBeforeThePlayerPushesFromWhereItMountedInTheSameTick() throws Exception {
        try (var f = mountedOnASpawnedPlayer(true)) {
            PredictionResult pushed = f.tick(STANDING.add(SPAWNED_PUSH_X, 0, SPAWNED_PUSH_Z), true);
            assertFalse(pushed.hasFlag(InputKeys.class), describe(pushed));
            assertEquals(1, pushed.getSimulationContext().getWorldData().getNumPushing());
            assertExact(pushed);
        }
    }

    /**
     * Entity#startRiding cancels no interpolation and RemotePlayer#aiStep takes its InterpolationHandler step before
     * pushEntities: on its first ride tick a remote player pushes from a third of the way to its synced target.
     */
    @Test
    void aRemoteRiderPushesFromItsInterpolationStepOnItsFirstRideTick() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            PredictionResult first = f.tick(STANDING, true);
            assertExact(first);
            assertEquals(0, first.getSimulationContext().getWorldData().getNumPushing());
            assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
        }
    }

    /**
     * A passenger's ServerEntity#sendChanges sends only rotations, and each one restarts the rider's
     * InterpolationHandler toward the target it holds: the rider steps a third of the way from its seat to it.
     */
    @Test
    void aRotationRestartsARemoteRidersInterpolationTowardItsHeldTarget() throws Exception {
        for (ClientVersion client : INTERPOLATING_RIDERS) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, ROT_TARGET)) {
                assertExact(f.tick(STANDING, true));
                rotate(f, RIDER_PLAYER, 45.0F);
                PredictionResult restarted = f.tick(STANDING, true);
                assertExact(restarted);
                assertEquals(0, restarted.getSimulationContext().getWorldData().getNumPushing());
                assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
            }
        }
    }

    @Test
    void aRemoteRiderWithoutARotationLeavesThePlayerUnpushed() throws Exception {
        for (ClientVersion client : INTERPOLATING_RIDERS) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, ROT_TARGET)) {
                assertExact(f.tick(STANDING, true));
                assertExact(f.tick(STANDING, true));
                PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
                assertFalse(exact(claimed), describe(claimed));
                assertEquals(0, claimed.getSimulationContext().getWorldData().getNumPushing());
            }
        }
    }

    @Test
    void aSidewaysSprintBesideAPushingRemoteRiderIsOmniSprint() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            assertExact(f.tick(STANDING, true));
            f.command(PlayerCommandAction.START_SPRINTING);
            ServerboundPlayerInput left = new ServerboundPlayerInput(false, false, true, false, false, false, false);
            f.input(left);
            Vec3 input = ClientMoveInput.of(f, left, 1.0F, SPRINT_SPEED, f.player.xRot);
            PredictionResult sideways = f.tick(STANDING.add(input.x, 0, input.z + PUSH), true);
            assertTrue(sideways.hasFlag(OmniSprint.class), describe(sideways));
        }
    }

    /**
     * A server that seats players on a vehicle only its clients know moves them with ClientboundMoveEntityPacket.Pos,
     * whose position becomes the target of the rider's InterpolationHandler.
     */
    @Test
    void aPositionMoveRestartsARemoteRidersInterpolationTowardItsPosition() throws Exception {
        for (ClientVersion client : INTERPOLATING_RIDERS) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, ROT_TARGET)) {
                for (int i = 0; i < 4; i++) assertExact(f.tick(STANDING, true));
                assertFalse(riderInterpolation(f).running());
                move(f, RIDER_PLAYER, (short) 0, (short) 0);
                PredictionResult restarted = f.tick(STANDING, true);
                assertExact(restarted);
                assertEquals(0, restarted.getSimulationContext().getWorldData().getNumPushing());
                assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
            }
        }
    }

    /**
     * A rider of the local player's vehicle steps its InterpolationHandler too: on the tick the player leaves for a
     * teleport, the rider pushes it from a third of the way back from its seat to where the server moved it.
     */
    @Test
    void aRiderOfTheVehicleThePlayerLeavesPushesFromItsInterpolationStep() throws Exception {
        for (ClientVersion client : INTERPOLATING_RIDERS) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, ROT_TARGET)) {
                f.setPassengers(100, List.of(f.player.entityID, RIDER_PLAYER));
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int i = 0; i < 4; i++) f.rideTick();
                f.setPassengers(100, List.of(RIDER_PLAYER));
                move(f, RIDER_PLAYER, (short) 0, (short) 0);
                f.place(STANDING, Vec3.ZERO);
                PredictionResult left = f.tick(STANDING, false);
                assertExact(left);
                assertEquals(0, left.getSimulationContext().getWorldData().getNumPushing());
                assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
            }
        }
    }

    /**
     * ClientLevel#tickPassenger seats a vehicle that rides another before it ticks that vehicle's riders, so a rider's
     * seat follows the root in the same tick, also in the riding tree of the local player.
     */
    @Test
    void aRiderOfAVehicleThatRidesAnotherTakesItsSeatInTheTickTheRootMoves() throws Exception {
        for (ClientVersion client : INTERPOLATING_RIDERS) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, ROT_TARGET)) {
                PacketEntity root = entity(f, 101, FAR_VEHICLE);
                f.setPassengers(101, List.of(100));
                f.setPassengers(100, List.of(f.player.entityID, RIDER_PLAYER));
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int i = 0; i < 4; i++) f.rideTick();

                Vec3 moved = FAR_VEHICLE.add(0, 0, 2);
                snap(f, root, moved);
                move(f, RIDER_PLAYER, (short) 0, (short) 0);
                f.rideTick();
                SimpleCollisionBox next = riderInterpolation(f)
                        .pushBox(f.player, f.player.compensatedEntities.getEntity(RIDER_PLAYER));
                double step = (ROT_TARGET.z - FAR_VEHICLE.z) / 3;
                assertEquals(moved.z + step, (next.minZ + next.maxZ) / 2, 1.0E-6, client.toString());
            }
        }
    }

    /**
     * From 26.3 Entity#commonTick interpolates a passenger before its ride tick: the first step ends halfway from the
     * seat to the position the server sent, over a player's update interval of 2 ticks, and from 26.4 a third of the way.
     */
    @Test
    void aPositionMoveStepsARemoteRiderFromItsSeatFrom26Dot3() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, firstStepTarget(client))) {
                for (int i = 0; i < 6; i++) assertExact(f.tick(STANDING, true));
                move(f, RIDER_PLAYER, (short) 0, (short) 0);
                PredictionResult restarted = f.tick(STANDING, true);
                assertExact(restarted);
                assertEquals(0, restarted.getSimulationContext().getWorldData().getNumPushing());
                assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
            }
        }
    }

    @Test
    void aRiderOfTheVehicleThePlayerLeavesPushesFromItsInterpolationStepFrom26Dot3() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, firstStepTarget(client))) {
                f.setPassengers(100, List.of(f.player.entityID, RIDER_PLAYER));
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int i = 0; i < 6; i++) f.rideTick();
                f.setPassengers(100, List.of(RIDER_PLAYER));
                move(f, RIDER_PLAYER, (short) 0, (short) 0);
                f.place(STANDING, Vec3.ZERO);
                assertExact(f.tick(STANDING, false));
                assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
            }
        }
    }

    /** A rider without a new packet pushes from its seat. */
    @Test
    void aRemoteRiderWithoutAPacketStaysAtItsSeatFrom26Dot3() throws Exception {
        try (var f = standingBesideARemoteRider(ClientVersion.V_26_3, FAR_VEHICLE, ROT_MOUNTED_FROM, STEPPED_TARGET)) {
            for (int i = 0; i < 7; i++) assertExact(f.tick(STANDING, true));
            PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
            assertFalse(exact(claimed), describe(claimed));
        }
    }

    /** ClientLevel#tickEntities runs no ride tick below a root that does not tick, so the handler takes no step. */
    @Test
    void aRemoteRiderBelowAnUntickedRootTakesNoInterpolationStep() throws Exception {
        try (var f = standingBesideARemoteRider(UNLOADED_VEHICLE, LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            assertFalse(f.player.compensatedEntities.isTicking(f.player.compensatedEntities.getEntity(100)));
            int steps = riderInterpolation(f).steps();
            assertTrue(steps > 0);
            f.tick(STANDING, true);
            assertEquals(steps, riderInterpolation(f).steps());
        }
    }

    /** A root whose place spans more than one position gives Entity#positionRider no one seat. */
    @Test
    void aRemoteRiderOnAnUncertainRootLeavesItsPlaceUnknown() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            PacketEntity root = f.player.compensatedEntities.getEntity(100);
            ReachInterpolationData before = root.newPacketLocation.copy();
            positionSync(f, 100, FAR_VEHICLE.add(0.0, 0.0, 1.0));
            f.tick(STANDING, true);
            assertTrue(riderInterpolation(f).knowsPushPlace());
            // The interpolation a move replaces, still possible before the move's second transaction.
            root.oldPacketLocation = before;
            SimpleCollisionBox possible = root.getPossibleMovementCollisionBoxes();
            // A zombie is 0.6 wide.
            assertTrue(possible.maxZ - possible.minZ > 0.6 + 1.0E-3, possible.toString());
            f.player.compensatedEntities.tickUntrackedRiderInterpolations();
            assertFalse(riderInterpolation(f).knowsPushPlace());
        }
    }

    @Test
    void aDismountedRemoteRiderDropsItsInterpolation() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            assertTrue(riderInterpolation(f).knowsPushPlace());
            f.setPassengers(100, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tick(STANDING, true);
            assertNull(f.player.compensatedEntities.getEntity(RIDER_PLAYER).riderInterpolation);
        }
    }

    @Test
    void aRemovedRemoteRiderDropsItsInterpolation() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER_PLAYER);
            assertTrue(riderInterpolation(f).knowsPushPlace());
            f.player.compensatedEntities.removeEntity(RIDER_PLAYER);
            f.tick(STANDING, true);
            assertNull(rider.riderInterpolation);
        }
    }

    /**
     * InterpolationHandler#position of an idle handler is the entity's own position, so a rotation restarts it toward
     * the seat it stands at.
     */
    @Test
    void aRotationOnAnIdleRemoteRiderRestartsTowardItsSeat() throws Exception {
        try (var f = standingBesideARemoteRider(ROT_MOUNTED_FROM, ROT_TARGET)) {
            for (int i = 0; i < 4; i++) assertExact(f.tick(STANDING, true));
            UntrackedRiderInterpolation interpolation = riderInterpolation(f);
            assertFalse(interpolation.running());
            rotate(f, RIDER_PLAYER, 45.0F);
            assertTrue(interpolation.knowsPushPlace());
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER_PLAYER);
            SimpleCollisionBox box = interpolation.pushBox(f.player, rider);
            assertEquals(FAR_VEHICLE.x, (box.minX + box.maxX) / 2.0, 1.0E-9);
            assertEquals(FAR_VEHICLE.z, (box.minZ + box.maxZ) / 2.0, 1.0E-9);
            PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
            assertFalse(exact(claimed), describe(claimed));
            assertEquals(0, claimed.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /** InterpolationHandler#interpolate keeps the target where the rider's box would not fit at the shifted one. */
    @Test
    void aBlockAtTheShiftedTargetKeepsARemoteRidersTarget() throws Exception {
        try (var f = standingBesideARemoteRider(LERP_MOUNTED_FROM, LERP_FIRST_TARGET)) {
            assertExact(f.tick(STANDING, true));
            UntrackedRiderInterpolation interpolation = riderInterpolation(f);
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER_PLAYER);
            SimpleCollisionBox shifted = interpolation.pushBox(f.player, rider);
            // Two steps remain: the shifted lerp is seat + (target - firstStep) / 2.
            Vec3 firstStep = LERP_MOUNTED_FROM.add(
                    LERP_FIRST_TARGET.subtract(LERP_MOUNTED_FROM).multiply(1.0 / 3.0, 1.0 / 3.0, 1.0 / 3.0));
            Vec3 halfMove = LERP_FIRST_TARGET.subtract(firstStep).multiply(0.5, 0.5, 0.5);
            Vec3 seat = new Vec3(
                    (shifted.minX + shifted.maxX) / 2.0 - halfMove.x,
                    shifted.minY - halfMove.y,
                    (shifted.minZ + shifted.maxZ) / 2.0 - halfMove.z);
            Vec3 shiftedTarget = LERP_FIRST_TARGET.add(seat.subtract(firstStep));
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(
                            (int) Math.floor(shiftedTarget.x),
                            (int) Math.floor(shiftedTarget.y) + 1,
                            (int) Math.floor(shiftedTarget.z)),
                    BlockIds.STONE.defaultState());
            SimpleCollisionBox kept = interpolation.pushBox(f.player, rider);
            Vec3 expected = seat.add(LERP_FIRST_TARGET.subtract(seat).multiply(0.5, 0.5, 0.5));
            assertEquals(expected.x, (kept.minX + kept.maxX) / 2.0, 1.0E-9);
            assertEquals(expected.y, kept.minY, 1.0E-9);
            assertEquals(expected.z, (kept.minZ + kept.maxZ) / 2.0, 1.0E-9);
        }
    }

    /** ClientLevel#tickNonPassenger ticks a passenger right after its vehicle, in the vehicle's tick-list place. */
    @Test
    void aLivingRiderTicksInItsVehiclesPlace() throws Exception {
        try (var f = falling()) {
            PacketEntity vehicle = entity(f, 100, BELOW_TOUCHING);
            vehicle.setClientTickOrder(-1L);
            seatSlime(f, vehicle);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    @Test
    void aLivingRiderAndItsVehiclePushTheirOwnPushes() throws Exception {
        try (var f = falling()) {
            seatSlime(f, entity(f, 100, TOUCHING));

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);
            assertEquals(2, contact.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer());
            PredictionResult next = f.tick(START.add(0, FIRST_FALL + SECOND_FALL, 2 * PUSH), false);
            assertEquals(2, next.getSimulationContext().getWorldData().getNumPushing());
            assertExact(next);
        }
    }

    /**
     * Interaction#getDimensions is EntityDimensions.scalable(width, height), whose default passenger attachment sits
     * at the height: a slime seated on a 0.7 tall interaction pushes from 0.7 above the interaction's feet.
     */
    @Test
    void aLivingRiderOfAnInteractionPushesFromItsHeight() throws Exception {
        try (var f = falling()) {
            seatScaledSlimeOnInteraction(f, 0.7F);

            assertExact(f.tick(CONTACT, false));
            PredictionResult pushed = f.tick(CONTACT.add(INTERACTION_PUSH_X, SECOND_FALL, INTERACTION_PUSH_Z), false);
            assertEquals(1, pushed.getSimulationContext().getWorldData().getNumPushing());
            assertExact(pushed);
        }
    }

    /** Avatar#POSES: a swimming player is 0.6 tall, so its hat sits 0.6 above its feet. */
    @Test
    void aLivingRiderOfASwimmingPlayerPushesFromItsLoweredSeat() throws Exception {
        assertVehicleAndRiderPush(EntityPose.SWIMMING, 0.5);
    }

    private static void assertVehicleAndRiderPush(EntityPose pose, double aboveContact) throws Exception {
        try (var f = falling()) {
            f.player.compensatedEntities.addEntity(
                    100, EntityTypeIds.PLAYER, TOUCHING.add(0, CONTACT.y - TOUCHING.y + aboveContact, 0), 0, 0, 0);
            PacketEntity vehicle = f.player.compensatedEntities.entityMap.get(100);
            vehicle.onPose(pose, Integer.MIN_VALUE);
            vehicle.onSizeHandled(Integer.MAX_VALUE);
            seatSlime(f, vehicle);

            PredictionResult contact = f.tick(CONTACT, false);
            assertExact(contact);
            assertEquals(2, contact.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer());
            assertExact(f.tick(START.add(0, FIRST_FALL + SECOND_FALL, 2 * PUSH), false));
        }
    }

    /** A vehicle that may be anywhere along its pending move may seat its rider anywhere along it too. */
    @Test
    void aLivingRiderOfAVehicleWithAnUncertainPositionMayPushFromAnySeat() throws Exception {
        try (var f = falling()) {
            PacketEntity vehicle = entity(f, 100, BELOW_TOUCHING);
            vehicle.onBundleFirstTransaction(true, true, 0, 0, 2.0, f.player);
            seatSlime(f, vehicle);

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);
            assertExact(contact);
            assertEquals(1, contact.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer());
        }
    }

    /**
     * ClientPacketListener#handleEntityPositionSync moves an entity too far to interpolate with Entity#snapTo, which
     * leaves its InterpolationHandler running: the next interpolate shifts the steps it still owes by the jump, so they
     * carry it on from the synced position into the player.
     */
    @Test
    void anEntitySnappedMidInterpolationPushesFromWhereItsRemainingStepsLeaveIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            PacketEntity entity = entity(f, 100, SNAP_FROM);
            assertExact(f.tick(STANDING, true));
            entity.onBundleFirstTransaction(true, true, SNAP_STEPPING_DX, 0, 0, f.player);
            entity.onSecondTransaction();
            assertExact(f.tick(STANDING, true));

            positionSync(f, 100, SNAPPED);
            assertExact(f.tick(STANDING, true));
            assertExact(f.tick(STANDING, true));
            assertExact(
                    f.tick(STANDING.add(-pushFrom(SNAPPED.x + 2.0 / 3.0 * SNAP_STEPPING_DX - STANDING.x), 0, 0), true));
        }
    }

    @Test
    void aChangedSyncBeforeTheEntityTickKeepsOnlyTheOtherPlayersPush() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            assertExact(f.tick(STANDING, true));
            Vec3 synced = STANDING.add(0.45, 0, 0);
            PacketEntity moving = startRemotePlayerPath(f, synced);
            f.addRemotePlayer(101, STANDING.add(0, 0, 0.5), GameMode.SURVIVAL);

            steppedPositionSync(f, synced, -90.0F, 0.0F, true);
            steppedPositionSync(f, synced, -120.0F, 10.0F, false);
            assertExact(f.tick(STANDING, true));
            assertTrue(moving.clientPhysicalPosition.z > 64.0, () -> moving.clientPhysicalPosition.toString());

            // The old step is still 80 blocks away. Only the second player's late push is in the next travel.
            PredictionResult next = f.tick(STANDING.add(0, 0, PUSH), true);
            assertTrue(exact(next), () -> describe(next) + ", accepted " + next.getAcceptedClosestToTarget());
            assertEquals(1, next.getSimulationContext().getWorldData().getNumColliding());
        }
    }

    @Test
    void aDuplicateRotationUpdateKeepsTheSnapDeltaThroughTheEntityTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            Vec3 synced = STANDING.add(0.95, 0, 0);
            PacketEntity moving = startRemotePlayerPath(f, synced);
            Vec3 previousTarget = moving.newPacketLocation.targetPosition();
            Vec3 previousPhysical = moving.clientPhysicalPosition;

            steppedPositionSync(f, synced, 30.0F, 0.0F, true);
            assertEquals(synced, moving.clientPhysicalPosition);
            assertEquals(previousTarget, moving.newPacketLocation.targetPosition());
            moving.onPositionPath(EntityPositionPath.linear(Vec3.ZERO), false, 0.0F, 0.0F, f.player);
            assertEquals(previousTarget, moving.newPacketLocation.targetPosition());
            // Until it ticks, the entity stands where the snap put it.
            SimpleCollisionBox shown = moving.getExactMovementCollisionBox();
            assertEquals(synced.x, (shown.minX + shown.maxX) / 2.0D, 1.0E-12);
            assertEquals(synced.z, (shown.minZ + shown.maxZ) / 2.0D, 1.0E-12);

            moving.onMovement(f.player, true);
            // The wire step spans three ticks and the player's interpolation interval is two. The first advance
            // is 1.25 ticks, so this tick samples at 2.25 / 3 of the translated step.
            double translatedStartX = synced.x - (previousPhysical.x - synced.x);
            double translatedTargetX = previousTarget.x + (synced.x - previousPhysical.x);
            assertEquals(translatedStartX + 0.3 * (2.25F / 3.0F), moving.clientPhysicalPosition.x, 1.0E-12);
            assertEquals(synced.z, moving.clientPhysicalPosition.z, 1.0E-12);
            assertEquals(
                    previousTarget.add(synced.subtract(previousPhysical)), moving.newPacketLocation.targetPosition());
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());

            // A changed sync arriving after that tick appends to the path already translated by the first tick.
            steppedPositionSync(f, synced, 60.0F, 0.0F, true);
            moving.onMovement(f.player, true);
            // The previous step advanced 1.125 more ticks, so the appended step begins with 0.375 ticks elapsed.
            assertEquals(
                    translatedTargetX + (synced.x - translatedTargetX) * (0.375F / 3.0F),
                    moving.clientPhysicalPosition.x,
                    1.0E-12);
            assertEquals(synced.z, moving.clientPhysicalPosition.z, 1.0E-12);
        }
    }

    @Test
    void aBlockAtTheTranslatedTargetPreventsPositionCarryButKeepsRotationCarry() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            Vec3 synced = STANDING.add(2.08, 0, 0);
            PacketEntity moving = startRemotePlayerPath(f, synced);
            Vec3 originalTarget = moving.newPacketLocation.targetPosition();

            steppedPositionSync(f, synced, 30.0F, 0.0F, true);
            f.player.compensatedWorld.updateBlock(new BlockPos(3, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            moving.onMovement(f.player, true);

            assertEquals(synced.z + 80.0, moving.clientPhysicalPosition.z, 1.0E-12);
            assertEquals(originalTarget, moving.newPacketLocation.targetPosition());
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());
        }
    }

    @Test
    void aDuplicateTargetBeforeTheEntityTickKeepsTheSnapDeltaOnAnInterpolationHandlerClient() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            PacketEntity moving = startLinearRemotePlayerPath(f);
            Vec3 stepped = moving.clientPhysicalPosition;
            assertEquals(LINEAR_FROM.z + (LINEAR_TARGET.z - LINEAR_FROM.z) / 3.0, stepped.z, 1.0E-12);

            linearPositionSync(f, LINEAR_SNAPPED, 30.0F);
            assertEquals(LINEAR_SNAPPED, moving.clientPhysicalPosition);
            // Within 64 blocks of the snapped position and equal to the running target: the path is kept.
            linearPositionSync(f, LINEAR_TARGET, 0.0F);
            assertEquals(LINEAR_TARGET, moving.newPacketLocation.targetPosition());
            SimpleCollisionBox shown = moving.getExactMovementCollisionBox();
            assertEquals(LINEAR_SNAPPED.z, (shown.minZ + shown.maxZ) / 2.0D, 1.0E-12);

            moving.onMovement(f.player, true);
            double shiftedZ = LINEAR_TARGET.z + (LINEAR_SNAPPED.z - stepped.z);
            assertEquals(shiftedZ, moving.newPacketLocation.targetPosition().z, 1.0E-12);
            assertEquals(LINEAR_TARGET.x, moving.newPacketLocation.targetPosition().x, 1.0E-12);
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());
            assertEquals(
                    LINEAR_SNAPPED.z + (shiftedZ - LINEAR_SNAPPED.z) / 2.0, moving.clientPhysicalPosition.z, 1.0E-12);
        }
    }

    @Test
    void aBlockAtTheTranslatedTargetKeepsTheUnshiftedTargetOnAnInterpolationHandlerClient() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            PacketEntity moving = startLinearRemotePlayerPath(f);
            Vec3 stepped = moving.clientPhysicalPosition;

            linearPositionSync(f, LINEAR_SNAPPED, 30.0F);
            linearPositionSync(f, LINEAR_TARGET, 0.0F);
            int shiftedZ = (int) Math.floor(LINEAR_TARGET.z + (LINEAR_SNAPPED.z - stepped.z));
            for (int z = shiftedZ - 1; z <= shiftedZ + 1; z++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos((int) Math.floor(LINEAR_TARGET.x), FLOOR_Y, z), BlockIds.STONE.defaultState());
            }
            moving.onMovement(f.player, true);

            assertEquals(LINEAR_TARGET, moving.newPacketLocation.targetPosition());
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());
            assertEquals(
                    LINEAR_SNAPPED.z + (LINEAR_TARGET.z - LINEAR_SNAPPED.z) / 2.0,
                    moving.clientPhysicalPosition.z,
                    1.0E-12);
        }
    }

    @Test
    void aChangedTargetBeforeTheEntityTickIsNotShiftedOnAnInterpolationHandlerClient() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            PacketEntity moving = startLinearRemotePlayerPath(f);

            linearPositionSync(f, LINEAR_SNAPPED, 30.0F);
            Vec3 changed = LINEAR_SNAPPED.add(0, 0, 1.5);
            linearPositionSync(f, changed, 30.0F);
            moving.onMovement(f.player, true);

            assertEquals(changed, moving.newPacketLocation.targetPosition());
            assertEquals(LINEAR_SNAPPED.x, moving.clientPhysicalPosition.x, 1.0E-12);
            assertEquals(
                    LINEAR_SNAPPED.z + (changed.z - LINEAR_SNAPPED.z) / 3.0, moving.clientPhysicalPosition.z, 1.0E-12);
        }
    }

    /** Where the linear remote player spawns. */
    private static final Vec3 LINEAR_FROM = new Vec3(3.5, FLOOR_Y, 90.5);
    /** The first sync's target, which the first tick reaches a third of the way to. */
    private static final Vec3 LINEAR_TARGET = LINEAR_FROM.add(0, 0, -4);
    /** More than 64 blocks from the first step and less than 64 from {@link #LINEAR_TARGET}. */
    private static final Vec3 LINEAR_SNAPPED = new Vec3(3.5, FLOOR_Y, 24.5);

    private static PacketEntity startLinearRemotePlayerPath(JavaTickFixture f) {
        f.place(STANDING, Vec3.ZERO);
        f.input(NONE);
        f.addRemotePlayer(100, LINEAR_FROM, GameMode.SURVIVAL);
        PacketEntity entity = f.player.compensatedEntities.getEntity(100);
        linearPositionSync(f, LINEAR_TARGET, 0.0F);
        assertExact(f.tick(STANDING, true));
        return entity;
    }

    private static void linearPositionSync(JavaTickFixture f, Vec3 position, float yaw) {
        var path = new PositionPath.Linear(new Vec3d(position.x, position.y, position.z));
        positionSync(f, new ClientboundEntityPositionSync(100, path, yaw, 0.0F, true));
    }

    private static PacketEntity startRemotePlayerPath(JavaTickFixture f, Vec3 synced) {
        Vec3 from = synced.add(0, 0, 80);
        f.addRemotePlayer(100, from, GameMode.SURVIVAL);
        PacketEntity entity = f.player.compensatedEntities.getEntity(100);
        steppedPositionSync(f, from.add(0.3, 0, 0), 0.0F, 0.0F, false);
        assertExact(f.tick(STANDING, true));
        return entity;
    }

    @Test
    void anEntityKeptThroughARespawnPushesThePlayerOnFirstContact() throws Exception {
        try (var f = new JavaTickFixture()) {
            PacketEntity kept = entity(f, 100, AWAY);
            respawnFalling(f);
            snap(f, kept, CONTACT.add(0, -1, 0.5));

            assertExact(f.tick(CONTACT.add(0, SECOND_FALL, PUSH), false));
        }
    }

    @Test
    void anEntityAddedAfterARespawnTicksAfterThePlayer() throws Exception {
        try (var f = new JavaTickFixture()) {
            entity(f, 100, AWAY);
            respawnFalling(f);
            entity(f, 101, CONTACT.add(0, -1, 0.5));

            PredictionResult contact = f.tick(CONTACT.add(0, SECOND_FALL, 0), false);
            assertExact(contact);
            assertEquals(1, contact.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer());
            Vec3 pushed = CONTACT.add(0, SECOND_FALL + fall(SECOND_FALL), PUSH);
            assertExact(f.tick(pushed, false));
        }
    }

    /**
     * ClientPacketListener#handleRespawn gives the new LocalPlayer the old delta movement with KEEP_ENTITY_DATA, the push
     * of the entity that ticked after the last travel included; the waiting ticks in the new level do not replace it.
     */
    @Test
    void aPushCarriedIntoARespawnKeepingEntityDataMovesTheFirstLoadedTick() throws Exception {
        try (var f = falling()) {
            Vec3 contact = respawnElsewhereAfterContact(f, ClientboundRespawn.KEEP_ENTITY_DATA, true);

            assertExact(f.tick(contact.add(0, SECOND_FALL, PUSH), false));
        }
    }

    @Test
    void aRespawnWithoutKeptEntityDataDropsTheCarriedPush() throws Exception {
        try (var f = falling()) {
            Vec3 contact = respawnElsewhereAfterContact(f, 0, true);

            PredictionResult after = f.tick(contact.add(0, FIRST_FALL, PUSH), false);
            assertFalse(exact(after), describe(after));
            assertEquals(0, after.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    @Test
    void aRespawnKeepingEntityDataCarriesNoPushWithoutAPusher() throws Exception {
        try (var f = falling()) {
            Vec3 contact = respawnElsewhereAfterContact(f, ClientboundRespawn.KEEP_ENTITY_DATA, false);

            PredictionResult after = f.tick(contact.add(0, SECOND_FALL, PUSH), false);
            assertFalse(exact(after), describe(after));
            assertEquals(0, after.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /**
     * LocalPlayer#tick waits for the level to load while ClientLevel#tickEntities runs the other entity's
     * pushEntities, so every waiting tick's push is in the first loaded move.
     */
    @Test
    void pushesWhileTheLevelLoadsMoveTheFirstLoadedTick() throws Exception {
        try (var f = loadingBesideOther()) {
            PredictionResult first =
                    f.tick(LOADING.add(-TICKS_LOADING * pushFrom(LOADING_OTHER.x - LOADING.x), 0, 0), true);
            assertExact(first);
            assertEquals(0, first.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3", "V_26_4"})
    void loadingBoatPushesAcrossTheGapOncePerWaitingTick(ClientVersion version) throws Exception {
        try (var f = loadingBesideBoat(version, 1.1, 0)) {
            double impulse = -7 * pushFrom(1.1);
            assertLoadingPush(f, impulse);
            assertExact(f.tick(LOADING.add(impulse, 0, 0), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3", "V_26_4"})
    void loadingBoatOutsideReachOrBelowTheFeetCannotPush(ClientVersion version) throws Exception {
        for (var offset : List.of(new Vec3(1.19, 0, 0), new Vec3(1.1, -0.1, 0))) {
            try (var f = loadingBesideBoat(version, offset.x, offset.y)) {
                assertLoadingPush(f, 0);
                PredictionResult excess = f.tick(LOADING.add(-7 * pushFrom(1.1), 0, 0), true);
                assertFalse(excess.isExempt());
                assertTrue(excess.getOffset() > 1.0E-5, describe(excess));
            }
        }
    }

    private static JavaTickFixture loadingBesideBoat(ClientVersion version, double dx, double dy) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.place(LOADING, Vec3.ZERO);
        f.input(NONE);
        f.player.packetStateData.playerLoadedIntoLevel = false;
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.OAK_BOAT, LOADING.add(dx, dy, 0), 0, 0, 0);
        for (int tick = 0; tick < 7; tick++) f.tickEnd();
        f.player.compensatedEntities.removeEntity(100);
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
    }

    /** EntitySelector#pushableBy's team collision rules can stop a pusher touching the player from pushing it. */
    @Test
    void pushesWhileTheLevelLoadsMayNotHappen() throws Exception {
        try (var f = loadingBesideOther()) {
            assertExact(f.tick(LOADING, true));
        }
    }

    /** A teleport with absolute zero DELTA_X/DELTA_Z replaces the movement the waiting ticks' pushes were added to. */
    @Test
    void aTeleportWhileTheLevelLoadsDropsThePushesBeforeIt() throws Exception {
        try (var f = loadingBesideOther()) {
            f.teleport(LOADING, new RelativeFlag(0));
            PredictionResult first =
                    f.tick(LOADING.add(-TICKS_LOADING * pushFrom(LOADING_OTHER.x - LOADING.x), 0, 0), true);
            assertFalse(exact(first), describe(first));
        }
    }

    /**
     * While LocalPlayer#tick waits for the level to load, a zombie added after the player steps its lerp in
     * Entity#commonTick before its own LivingEntity#pushEntities: each waiting tick pushes from the stepped position.
     */
    @Test
    void aLerpingPusherAddedAfterTheWaitingPlayerPushesFromItsSteppedPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(LOADING, Vec3.ZERO);
            f.input(NONE);
            f.player.packetStateData.playerLoadedIntoLevel = false;
            entity(f, 100, LOADING_OTHER);
            positionSync(f, 100, LOADING_OTHER.add(LOADING_LERP, 0, 0));
            double push = 0;
            for (int step = 1; step <= TICKS_LOADING; step++) {
                f.tickEnd();
                push += pushFrom(LOADING_OTHER.x + LOADING_LERP * step / TICKS_LOADING - LOADING.x);
            }
            f.player.compensatedEntities.removeEntity(100);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            assertExact(f.tick(LOADING.add(-push, 0, 0), true));
        }
    }

    // A remote player steps 3/8 block per tick. Only that first step is within both contact widths.
    private static final double SEAT_STEP = 0.375;

    /** Entity#rideTick pushes before positionRider. The player and its passenger hit on successive waiting ticks. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aLoadingRiderPushesOnceFromThePreviousSeat(ClientVersion version) throws Exception {
        double impulse = -pushFrom(SEAT_STEP);
        try (var f = loadingWithRider(version, START, 0, 3 * SEAT_STEP)) {
            f.tickEnd();
            assertLoadingPush(f, impulse);
            f.tickEnd();
            assertLoadingPush(f, 2 * impulse);
            f.tickEnd();
            assertLoadingPush(f, 2 * impulse);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            assertExact(f.tick(START.add(2 * impulse, 0, 0), false));
        }
    }

    @Test
    void aThirdPushWhileLoadingExceedsTheTwoContacts() throws Exception {
        try (var f = loadingWithRider(ClientVersion.V_26_2, START, 0, 3 * SEAT_STEP)) {
            f.tickEnd();
            f.tickEnd();
            f.player.packetStateData.playerLoadedIntoLevel = true;
            PredictionResult excess = f.tick(START.add(-3 * pushFrom(SEAT_STEP), 0, 0), false);
            assertFalse(excess.isExempt());
            assertTrue(excess.getOffset() > 1.0E-5, describe(excess));
        }
    }

    @Test
    void aLoadingRiderCannotPushFromASeatJustEnteringReach() throws Exception {
        try (var f = loadingWithRider(ClientVersion.V_1_21_11, START, 3 * SEAT_STEP, 0)) {
            f.tickEnd();
            assertLoadingPush(f, 0);
            f.tickEnd();
            assertLoadingPush(f, -pushFrom(SEAT_STEP));
        }
    }

    @Test
    void aDismountedRiderStepsAwayInsteadOfPushingFromTheOldSeat() throws Exception {
        try (var f = loadingWithRider(ClientVersion.V_26_2, START, 0, 3 * SEAT_STEP)) {
            f.tickEnd();
            f.setPassengers(100, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            positionSync(f, RIDER, START.add(3, 1, 0));
            f.tickEnd();
            assertLoadingPush(f, -pushFrom(SEAT_STEP));
        }
    }

    @Test
    void aLoadingSlimeSeatedOutsideTheTickingChunksCannotPush() throws Exception {
        // Chunk 1 is loaded and chunk 2 is not. Only the player keeps ticking across the boundary.
        Vec3 edge = new Vec3(31.875, START.y, START.z);
        try (var f = loadingWithRider(ClientVersion.V_26_2, edge, 0, 3 * SEAT_STEP)) {
            f.tickEnd();
            f.tickEnd();
            assertLoadingPush(f, -pushFrom(SEAT_STEP));
        }
    }

    private static JavaTickFixture loadingWithRider(ClientVersion version, Vec3 at, double from, double to)
            throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.place(at, Vec3.ZERO);
        f.input(NONE);
        f.player.packetStateData.playerLoadedIntoLevel = false;
        f.addRemotePlayer(100, at.add(from, -0.5, 0), GameMode.SURVIVAL);
        f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.SLIME, at, 0, 0, 0);
        f.setPassengers(100, List.of(RIDER));
        f.pongThrough(f.player.lastTransactionSent.get());
        positionSync(f, 100, at.add(to, -0.5, 0));
        return f;
    }

    private static void assertLoadingPush(JavaTickFixture f, double expected) {
        SimpleCollisionBox pushes = f.player.checkManager.getSimulationProcessor().getPushesWhileLoadingLevel();
        assertEquals(expected, pushes.minX, 1.0E-12);
        assertEquals(0, pushes.maxX, 1.0E-12);
        assertEquals(0, pushes.minZ, 1.0E-12);
        assertEquals(0, pushes.maxZ, 1.0E-12);
    }

    /**
     * A client standing at {@link #LOADING} that waited {@link #TICKS_LOADING} ticks for its level beside a zombie,
     * which then left; its level has just loaded.
     */
    private static JavaTickFixture loadingBesideOther() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(LOADING, Vec3.ZERO);
        f.input(NONE);
        f.player.packetStateData.playerLoadedIntoLevel = false;
        entity(f, 100, LOADING_OTHER);
        for (int tick = 0; tick < TICKS_LOADING; tick++) f.tickEnd();
        f.player.compensatedEntities.removeEntity(100);
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
    }

    /** Entity#push's impulse on the pushed entity from one {@code dx} away on the x axis alone. */
    private static double pushFrom(double dx) {
        double root = Math.sqrt(Math.abs(dx));
        return dx / root * Math.min(1.0, 1.0 / root) * 0.05F;
    }

    /** Entity#push's impulse along an axis {@code d} away, {@code other} away on the other horizontal axis. */
    private static double push(double d, double other) {
        double root = Math.sqrt(Math.max(Math.abs(d), Math.abs(other)));
        return d / root * Math.min(1.0, 1.0 / root) * 0.05F;
    }

    /**
     * The player slides to a stop at {@link #STANDING}; the server adds a size 4 slime just beside and above it,
     * mounts it on a player far below, then sends that player a stepped entity_position_sync to the slime's place
     * over three ticks.
     */
    private static final Vec3 SPAWNED_FROM_STANDING = new Vec3(-1.1, 1.0, 0.3);
    private static final double SPAWNED_PUSH_X = -push(SPAWNED_FROM_STANDING.x, SPAWNED_FROM_STANDING.z);
    private static final double SPAWNED_PUSH_Z = -push(SPAWNED_FROM_STANDING.z, SPAWNED_FROM_STANDING.x);
    private static final int SPAWNED_SLIME_SIZE = 4;
    /** The movement the slide starts with; each tick keeps 0.6 * 0.91 of it until LivingEntity#aiStep zeroes it. */
    private static final Vec3 SLIDE_START = new Vec3(0.02, 0, 0.03);

    private static final double SLIDE_FRICTION = 0.6F * 0.91F;
    private static final int STILL_TICKS = 15;
    private static final Vec3 VEHICLE_FROM_STANDING = new Vec3(6.0, -55.0, 9.0);
    private static final int VEHICLE_SYNC_TICKS = 3;

    /**
     * A player with no keys that slid to a stop at {@link #STANDING}, after a set_passengers it answered put a size
     * {@link #SPAWNED_SLIME_SIZE} slime, added at {@link #SPAWNED_FROM_STANDING}, on remote player 100 at
     * {@link #VEHICLE_FROM_STANDING}, whose answered stepped sync then heads for the spawn.
     */
    private static JavaTickFixture mountedOnASpawnedPlayer() throws Exception {
        return mountedOnASpawnedPlayer(false);
    }

    /** {@link #mountedOnASpawnedPlayer()}, with player 100 ahead of the local player in the client's tick order or not. */
    private static JavaTickFixture mountedOnASpawnedPlayer(boolean vehicleTicksBeforePlayer) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        List<Vec3> moves = new ArrayList<>();
        Vec3 from = STANDING;
        for (Vec3 move = SLIDE_START; move.lengthSqr() >= 0.003 * 0.003; move = move.scale(SLIDE_FRICTION)) {
            moves.add(move);
            from = from.add(-move.x, 0, -move.z);
        }
        f.place(from, SLIDE_START.add(GROUNDED));
        f.input(NONE);
        for (Vec3 move : moves) {
            from = from.add(move);
            assertExact(f.tick(from, true));
        }
        for (int tick = 0; tick < STILL_TICKS; tick++) f.tickEnd();
        Vec3 spawn = STANDING.add(SPAWNED_FROM_STANDING);
        f.addRemotePlayer(100, STANDING.add(VEHICLE_FROM_STANDING), GameMode.SURVIVAL);
        var entities = f.player.compensatedEntities;
        if (vehicleTicksBeforePlayer) entities.appendSelfToClientTickOrder();
        entities.addEntity(RIDER, EntityTypeIds.SLIME, spawn, 0, 0, 0);
        entities.updateEntityMetadata(
                RIDER, List.of(new EntityMetadata.Entry(18, SPAWNED_SLIME_SIZE, ByteBuffer.allocate(0))));
        f.setPassengers(100, List.of(RIDER));
        var sync = new ClientboundEntityPositionSync(
                100,
                new PositionPath.Stepped(List.of(
                        new PositionPath.Step(new Vec3d(spawn.x, spawn.y, spawn.z), VEHICLE_SYNC_TICKS))),
                -90.0F,
                0.0F,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static final int RIDER_PLAYER = 102;
    /** A zombie whose seat stays far from {@link #STANDING}. */
    private static final Vec3 FAR_VEHICLE = new Vec3(0.5, FLOOR_Y - 1, 10.5);
    /** A zombie in a chunk the fixture never loads. */
    private static final Vec3 UNLOADED_VEHICLE = new Vec3(0.5, FLOOR_Y - 1, 40.5);
    /** Clear of {@link #STANDING}'s contact box. */
    private static final Vec3 LERP_MOUNTED_FROM = new Vec3(0.5, FLOOR_Y, 1.4);
    /** A third of the way to it from {@link #LERP_MOUNTED_FROM} lands the rider 0.5 along Z from {@link #STANDING}. */
    private static final Vec3 LERP_FIRST_TARGET = new Vec3(0.5, FLOOR_Y, 3 * 1.0 - 2 * 1.4);
    /** Far enough that no step toward {@link #ROT_TARGET} from here reaches {@link #STANDING}. */
    private static final Vec3 ROT_MOUNTED_FROM = new Vec3(0.5, FLOOR_Y, 30.5);
    /** A third of the way to it from the seat on {@link #FAR_VEHICLE} lands the rider 0.5 along Z from STANDING. */
    private static final Vec3 ROT_TARGET = new Vec3(0.5, FLOOR_Y + 1, 3 * 1.0 - 2 * FAR_VEHICLE.z);
    /** Half of the way to it from the seat on {@link #FAR_VEHICLE} lands the rider 0.5 along Z from STANDING. */
    private static final Vec3 STEPPED_TARGET = new Vec3(0.5, FLOOR_Y + 1, 2 * 1.0 - FAR_VEHICLE.z);
    /** LivingEntity#getSpeed of a sprinting player on the ground. */
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));

    /** The clients whose riders lerp along an InterpolationHandler in RemotePlayer#aiStep. */
    private static final List<ClientVersion> INTERPOLATING_RIDERS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2);

    /**
     * A 1.21.11 player standing still at {@link #STANDING}, after remote player {@link #RIDER_PLAYER}, synced from
     * {@code mountedFrom} toward {@code target}, mounted a zombie at {@link #FAR_VEHICLE} before its first step.
     */
    private static JavaTickFixture standingBesideARemoteRider(Vec3 mountedFrom, Vec3 target) throws Exception {
        return standingBesideARemoteRider(FAR_VEHICLE, mountedFrom, target);
    }

    private static JavaTickFixture standingBesideARemoteRider(Vec3 vehicle, Vec3 mountedFrom, Vec3 target)
            throws Exception {
        return standingBesideARemoteRider(ClientVersion.V_1_21_11, vehicle, mountedFrom, target);
    }

    private static JavaTickFixture standingBesideARemoteRider(
            ClientVersion client, Vec3 vehicle, Vec3 mountedFrom, Vec3 target) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.of(client.getProtocolVersion()), client);
        f.place(STANDING, Vec3.ZERO);
        f.input(NONE);
        assertExact(f.tick(STANDING, true));
        entity(f, 100, vehicle);
        f.player.packetEntityReplication.addEntity(RIDER_PLAYER, EntityTypeIds.PLAYER, mountedFrom, 0, 0, 0, -1);
        positionSync(f, RIDER_PLAYER, target);
        f.setPassengers(100, List.of(RIDER_PLAYER));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static Vec3 firstStepTarget(ClientVersion client) {
        return client == ClientVersion.V_26_3 ? STEPPED_TARGET : ROT_TARGET;
    }

    private static UntrackedRiderInterpolation riderInterpolation(JavaTickFixture f) {
        return assertInstanceOf(
                UntrackedRiderInterpolation.class,
                f.player.compensatedEntities.getEntity(RIDER_PLAYER).riderInterpolation);
    }

    /** ClientPacketListener#handleMoveEntity of a position-only move of entity {@code id} by wire units. */
    private static void move(JavaTickFixture f, int id, short dx, short dz) {
        var move = new ClientboundMoveEntity(
                id, new EntityDelta.Linear(dx, (short) 0, dz), 0.0F, 0.0F, false, true, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** ClientPacketListener#handleMoveEntity of a rotation-only move turning entity {@code id} to {@code yaw}. */
    private static void rotate(JavaTickFixture f, int id, float yaw) {
        var move = new ClientboundMoveEntity(id, EntityDelta.ZERO, yaw, 0.0F, false, false, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static final int TICKS_LOADING = 3;
    private static final Vec3 LOADING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 LOADING_OTHER = new Vec3(0.94, FLOOR_Y, 0.5);
    private static final double LOADING_LERP = 0.15;

    /** A client that has just stepped off into the air at {@link #START}. */
    private static JavaTickFixture falling() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        assertExact(f.tick(START, false));
        return f;
    }

    /** LivingEntity#travel: gravity, then the 0.98F air drag. */
    private static double fall(double velocity) {
        return (velocity - 0.08) * 0.98F;
    }

    private static PacketEntity entity(JavaTickFixture f, int id, Vec3 position) {
        f.player.compensatedEntities.addEntity(id, EntityTypeIds.ZOMBIE, position, 0, 0, 0);
        return f.player.compensatedEntities.entityMap.get(id);
    }

    /** Seats a slime, a living rider like a hat mob on a player, on {@code vehicle}; it spawns far from the player. */
    private static void seatSlime(JavaTickFixture f, PacketEntity vehicle) {
        f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.SLIME, AWAY, 0, 0, 0);
        f.player.compensatedEntities.entityMap.get(RIDER).mount(vehicle);
    }

    /**
     * An interaction {@code height} tall at {@link #INTERACTION_FROM_CONTACT} from {@link #CONTACT}, carrying a slime of
     * scale {@link #INTERACTION_SLIME_SCALE} that spawns far from the player.
     */
    private static void seatScaledSlimeOnInteraction(JavaTickFixture f, float height) {
        var entities = f.player.compensatedEntities;
        entities.addEntity(100, EntityTypeIds.INTERACTION, CONTACT.add(INTERACTION_FROM_CONTACT), 0, 0, 0);
        entities.updateEntityMetadata(
                100,
                List.of(
                        new EntityMetadata.Entry(8, 0.7F, ByteBuffer.allocate(0)),
                        new EntityMetadata.Entry(9, height, ByteBuffer.allocate(0))));
        entities.addEntity(RIDER, EntityTypeIds.SLIME, AWAY, 0, 0, 0);
        var scale = new ClientboundUpdateAttributes(
                RIDER, List.of(new AttributeSnapshot("minecraft:scale", INTERACTION_SLIME_SCALE, List.of())));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, scale, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, scale);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        entities.entityMap.get(RIDER).mount(entities.entityMap.get(100));
    }

    /** A set_passengers putting zombie 100 on the player, its ping answered or not. */
    private static void carry(JavaTickFixture f, boolean answered) {
        carry(f, EntityTypeIds.ZOMBIE, answered);
    }

    private static void carry(JavaTickFixture f, int type, boolean answered) {
        f.player.compensatedEntities.addEntity(100, type, AWAY, 0, 0, 0);
        f.setPassengers(f.player.entityID, List.of(100));
        if (answered) {
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.compensatedEntities.getSelf().passengers.isEmpty());
        } else {
            assertUnanswered(f);
        }
    }

    private static void removeEntity(JavaTickFixture f, int id) {
        var packet = new ClientboundRemoveEntities(List.of(id));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void assertUnanswered(JavaTickFixture f) {
        assertTrue(f.player.lastTransactionSent.get() > f.player.lastTransactionReceived.get());
    }

    /**
     * A falling tick beside a zombie at {@link #TOUCHING} when {@code pusher}, then a respawn into another dimension
     * keeping {@code dataToKeep}, {@link #TICKS_LOADING} waiting ticks and the spawn teleport keeping the delta
     * movement; the position the client loads at.
     */
    private static Vec3 respawnElsewhereAfterContact(JavaTickFixture f, int dataToKeep, boolean pusher) {
        if (pusher) entity(f, 100, TOUCHING);
        Vec3 contact = START.add(0, FIRST_FALL, 0);
        assertExact(f.tick(contact, false));
        DeadPlayerSetbackTest.respawn(f, dataToKeep, "minecraft:the_nether");
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < TICKS_LOADING; tick++) f.tickEnd();
        f.teleport(contact, keep(RelativeFlag.DELTA_X, RelativeFlag.DELTA_Y, RelativeFlag.DELTA_Z));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return contact;
    }

    /** A respawn into the current level, its spawn teleport to {@link #START}, then two falling ticks to {@link #CONTACT}. */
    private static void respawnFalling(JavaTickFixture f) {
        f.fixture.respawn((byte) 0);
        f.teleport(START, new RelativeFlag(0));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        assertExact(f.tick(START, false));
        assertExact(f.tick(CONTACT, false));
    }

    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    /** Clear of {@link #STANDING}'s contact box; the last of the steps it still owes there lands the entity on it. */
    private static final Vec3 SNAPPED = new Vec3(1.75, FLOOR_Y, 0.5);
    /** More than 64 blocks from {@link #SNAPPED}, so a position sync there snaps rather than interpolates. */
    private static final Vec3 SNAP_FROM = SNAPPED.add(0, 0, 80);
    /** Three interpolation steps of -0.4 each. */
    private static final double SNAP_STEPPING_DX = -1.2;

    /** An entity_position_sync of entity {@code id} to {@code position}, answered through its pings. */
    private static void positionSync(JavaTickFixture f, int id, Vec3 position) {
        var path = new PositionPath.Linear(new Vec3d(position.x, position.y, position.z));
        positionSync(f, new ClientboundEntityPositionSync(id, path, 0.0F, 0.0F, true));
    }

    private static void steppedPositionSync(
            JavaTickFixture f, Vec3 position, float yaw, float pitch, boolean onGround) {
        var step = new PositionPath.Step(new Vec3d(position.x, position.y, position.z), 3);
        var path = new PositionPath.Stepped(List.of(step));
        positionSync(f, new ClientboundEntityPositionSync(100, path, yaw, pitch, onGround));
    }

    private static void positionSync(JavaTickFixture f, ClientboundEntityPositionSync sync) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** An entity snapped to {@code position}, as by a position sync too far to interpolate. */
    private static void snap(JavaTickFixture f, PacketEntity entity, Vec3 position) {
        entity.setPositionRaw(
                GetBoundingBox.getPacketEntityBoundingBox(f.player, position.x, position.y, position.z, entity));
    }

    private static RelativeFlag keep(RelativeFlag... flags) {
        int mask = 0;
        for (RelativeFlag flag : flags) mask |= flag.getMask();
        return new RelativeFlag(mask);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
