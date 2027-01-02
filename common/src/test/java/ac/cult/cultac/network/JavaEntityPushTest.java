package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaLivingEntityPushes;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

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

    private static final int CAMEL = 102;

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

    /**
     * Vex#tick sets noPhysics around super.tick(), and Entity#push skips a pusher with noPhysics, so the Vex's
     * LivingEntity#pushEntities never moves the player, on either side of its tick.
     */
    @Test
    void aVexNeverPushesThePlayer() throws Exception {
        for (boolean beforePlayer : new boolean[] {true, false}) {
            try (var f = falling()) {
                // 0.4 along Z from the falling player, and within its box: a zombie there pushes it by -0.0316.
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.VEX, START.add(0, -0.5, 0.4), 0, 0, 0);
                if (beforePlayer) f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);

                assertExact(f.tick(CONTACT, false));
                assertExact(f.tick(CONTACT.add(0, SECOND_FALL, 0), false));
            }
        }
    }

    @Test
    void anEntityTickingBeforeThePlayerPushesItOnFirstContact() throws Exception {
        try (var f = falling()) {
            entity(f, 100, TOUCHING).setClientTickOrder(-1L);

            assertExact(f.tick(START.add(0, FIRST_FALL, PUSH), false));
        }
    }

    /**
     * Player#tick assigns noPhysics from isSpectator at its start, and Entity#push skips a player with noPhysics. In the
     * first tick out of spectator an entity ticking before the player still meets the spectator's noPhysics, so only
     * the next tick is pushed, and the ticks after the flight grace carry that push alone.
     */
    @Test
    void anEntityTickingBeforeThePlayerFirstPushesItTheTickAfterSpectator() throws Exception {
        try (var f = new JavaTickFixture()) {
            leaveSpectatorBeside(f, -1L);

            PredictionResult first = f.tick(START, false);
            assertTrue(first.getOffset() < 1.0E-5, describe(first));
            PredictionResult pushed = f.tick(CONTACT.add(0, 0, PUSH), false);
            assertTrue(pushed.getOffset() < 1.0E-5, describe(pushed));
            removeEntity(f, 100);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertCarried(f, PUSH * 0.91F);
        }
    }

    /** Spectator noPhysics never reaches an entity ticking after the player: Player#tick has reassigned it. */
    @Test
    void anEntityTickingAfterThePlayerPushesItFromTheFirstTickAfterSpectator() throws Exception {
        try (var f = new JavaTickFixture()) {
            leaveSpectatorBeside(f, Long.MAX_VALUE);

            PredictionResult first = f.tick(START, false);
            assertTrue(first.getOffset() < 1.0E-5, describe(first));
            PredictionResult pushed = f.tick(CONTACT.add(0, 0, PUSH), false);
            assertTrue(pushed.getOffset() < 1.0E-5, describe(pushed));
            removeEntity(f, 100);
            f.pongThrough(f.player.lastTransactionSent.get());
            // Entity#push after the second travel, from 0.5 - PUSH along Z.
            double dz = 0.5 - PUSH;
            assertCarried(f, PUSH * 0.91F - dz / Math.sqrt(dz) * 0.05F);
        }
    }

    /**
     * The third and fourth falling ticks with no pusher left, carrying {@code velocityZ} from the second through the
     * 0.91F air drag; the fourth is past the flight grace.
     */
    private static void assertCarried(JavaTickFixture f, double velocityZ) {
        Vec3 third = CONTACT.add(0, SECOND_FALL, PUSH + velocityZ);
        PredictionResult result = f.tick(third, false);
        assertTrue(result.getOffset() < 1.0E-5, describe(result));
        assertExact(f.tick(third.add(0, fall(SECOND_FALL), velocityZ * 0.91F), false));
    }

    /**
     * One spectator tick hovering at {@link #START}, then a zombie at {@link #TOUCHING} ticking at {@code order} and the
     * return to survival, whose GameType#updatePlayerAbilities stops the flight.
     */
    private static void leaveSpectatorBeside(JavaTickFixture f, long order) throws Exception {
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        gameMode(f, 3);
        f.tick(START, false);
        PacketEntity zombie = entity(f, 100, TOUCHING);
        if (order != Long.MAX_VALUE) zombie.setClientTickOrder(order);
        gameMode(f, 0);
    }

    /**
     * PolarBear#tick refreshes the dimensions after super.tick(), whose LivingEntity#pushEntities meets the box of the
     * last refresh. 1.75 below the player's feet, a standing bear's box reaches them once 1.8667 tall: refreshed in its
     * third tick of standing, it first pushes in the fourth, which moves the player's fifth travel. Through 26.2 the
     * late push follows the report, after the entity tick that refreshed the box.
     */
    @Test
    void aStandingPolarBearPushesFromTheBoxBeforeItsTicksRefresh() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0, -0.0784000015258789, 0));
            f.input(NONE);
            PredictionResult rest = f.tick(at, true);
            assertTrue(exact(rest), "rest: " + describe(rest));
            f.player.compensatedEntities.addEntity(
                    100, EntityTypes.defaults().byKey("minecraft:polar_bear").id(), at.add(0.7, -1.75, 0), 0, 0, 0);
            int proof = f.player.lastTransactionSent.get() + 1;
            f.player.compensatedEntities.updateEntityMetadata(
                    100,
                    List.of(new EntityMetadata.Entry(
                            WatchableIndexUtil.polarBearStanding(ProtocolVersion.V26_2), true, ByteBuffer.allocate(0))),
                    proof);
            f.pongThrough(f.player.sendTrailingTransaction());

            for (int tick = 0; tick < 4; tick++) {
                PredictionResult result = f.tick(at, true);
                assertTrue(exact(result), tick + ": " + describe(result));
            }
            // Entity#push from 0.7 along X.
            assertExact(f.tick(at.add(-(0.7 / Math.sqrt(0.7)) * 0.05F, 0, 0), true));
        }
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

    /** Entity#onSyncedDataUpdated refreshes the dimensions on DATA_POSE, so a camel standing up pushes again. */
    @Test
    void aSittingCamelThatStandsUpPushesFromItsStandingBox() throws Exception {
        try (var f = falling()) {
            camel(f, EntityPose.SITTING);
            assertExact(f.tick(CONTACT, false));

            pose(f, CAMEL, EntityPose.STANDING);
            // Entity#push from 1.0 along Z: the 0.05F step.
            assertExact(f.tick(CONTACT.add(0, SECOND_FALL, -(double) 0.05F), false));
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
            f.player.compensatedEntities.tickClientEntities(entity -> {});
            f.player.packetStateData.acceptedClientTick++;

            PredictionResult contact = f.tick(START.add(0, FIRST_FALL, 0), false);

            assertEquals(0, contact.getSimulationContext().getWorldData().getNumPushing());
            assertExact(contact);
        }
    }

    /**
     * Entity#rideTick runs LivingEntity#tick before Entity#positionRider seats the rider, and Entity#startRiding moves
     * nothing: on its first ride tick a rider pushes from where it was when the set_passengers mounted it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_9", "V_26_1", "V_26_3"})
    void aRiderPushesFromWhereItMountedOnItsFirstRideTick(ClientVersion version) throws Exception {
        try (var f = mountedOnASpawnedPlayer()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.tickEnd();
            PredictionResult pushed = f.tick(STANDING.add(SPAWNED_PUSH_X, 0, SPAWNED_PUSH_Z), true);
            assertFalse(pushed.hasFlag(InputKeys.class), describe(pushed));
            assertEquals(1, pushed.getSimulationContext().getWorldData().getNumPushing());
            assertExact(pushed);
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
            // The push is in the deltaMovement the travel starts from; Entity#positionRider has seated the rider away
            // by the time the player moves.
            assertEquals(SPAWNED_PUSH_X, pushed.getInitialStartingVel().x, 1.0E-12);
            assertEquals(SPAWNED_PUSH_Z, pushed.getInitialStartingVel().z, 1.0E-12);
            assertExact(pushed);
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

    /**
     * ClientLevel#tickPassenger runs a non-player passenger's rideTick, whose LivingEntity#aiStep pushes, only while
     * that passenger is in tickingEntities itself. AbstractBoat#getPassengerAttachmentPoint seats an Animal first
     * passenger 0.4 along the boat, rotated by -yRot, so at yaw 90 the pig sits in chunk -1 while its boat stays in
     * chunk 0. Once the client unloads chunk -1, the boat keeps ticking but the pig neither pushes nor is reseated.
     */
    @Test
    void aRiderWhoseOwnChunkStoppedTickingDoesNotPushWhileItsVehicleTicks() throws Exception {
        try (var f = falling()) {
            var entities = f.player.compensatedEntities;
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, new Vec3(0.25, CONTACT.y - 0.8, 0.5), 90, 0, 0);
            PacketEntity boat = entities.entityMap.get(100);
            entities.addEntity(RIDER, EntityTypeIds.PIG, AWAY, 0, 0, 0);
            PacketEntity pig = entities.entityMap.get(RIDER);
            pig.mount(boat);
            entities.addEntity(102, EntityTypeIds.ARMOR_STAND, AWAY, 0, 0, 0);
            entities.entityMap.get(102).mount(boat);
            // The established tree: the last tick's positionRider seated the pig, overlapping the falling player.
            entities.tickClientEntities(entity -> {});
            f.player.packetStateData.acceptedClientTick++;
            SimpleCollisionBox seat = pig.getPossibleMovementCollisionBoxes();
            assertEquals(-0.15, (seat.minX + seat.maxX) / 2, 1.0E-6);

            f.player.compensatedWorld.removeChunkLater(-1, 0, 0);
            assertTrue(entities.isTicking(boat));
            assertFalse(entities.ticksInClientTick(pig));

            assertExact(f.tick(CONTACT, false));
            assertExact(f.tick(START.add(0, FIRST_FALL + SECOND_FALL, 0), false));
            seat = pig.getPossibleMovementCollisionBoxes();
            assertEquals(-0.15, (seat.minX + seat.maxX) / 2, 1.0E-6, "a non-ticking passenger keeps its seat");
        }
    }

    /**
     * ClientLevel#tickPassenger admits a rider by the tickingEntities membership it holds as its tick starts. Its
     * Entity#rideTick interpolates, then positionRider seats it in a chunk that no longer ticks, and only that move's
     * section callback stops its ticking: the step it took stays taken. Once the chunk ticks again,
     * InterpolationHandler#interpolate adds the reseat since that step to the target, so the pig pushes from its seat.
     */
    @Test
    void aRiderSeatedIntoANonTickingChunkKeepsTheInterpolationStepItTook() throws Exception {
        try (var f = falling()) {
            var world = f.player.compensatedWorld;
            var entities = f.player.compensatedEntities;
            var west = world.getChunk(-1, 0);
            world.removeChunkLater(-1, 0, 0);
            // A second passenger seats the pig 0.4 along the boat, rotated by -yRot: west of it at yaw 90.
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, new Vec3(0.6, FLOOR_Y, 0.5), 90, 0, 0);
            PacketEntity boat = entities.entityMap.get(100);
            entities.addEntity(RIDER, EntityTypeIds.PIG, AWAY, 0, 0, 0);
            PacketEntity pig = entities.entityMap.get(RIDER);
            pig.mount(boat);
            entities.addEntity(102, EntityTypeIds.ARMOR_STAND, AWAY, 0, 0, 0);
            entities.entityMap.get(102).mount(boat);
            entities.tickClientEntities(entity -> entity.onMovement(f.player));
            f.player.packetStateData.acceptedClientTick++;
            double first = centerX(pig.lazyRiderCommittedBox(new SimpleCollisionBox(), false));
            assertTrue(first > 0, "the pig starts in the ticking chunk");

            // A rotation-only move interpolates the pig toward where it sits; the boat then moves west.
            pig.onPositionPath(EntityPositionPath.linear(Vec3.ZERO), false, 10F, 0F, f.player);
            snap(f, boat, new Vec3(0.25, FLOOR_Y, 0.5));
            entities.tickClientEntities(entity -> entity.onMovement(f.player));
            f.player.packetStateData.acceptedClientTick++;
            double second = centerX(pig.lazyRiderCommittedBox(new SimpleCollisionBox(), false));
            assertTrue(second < 0, "positionRider seats the pig in the unloaded chunk");
            assertFalse(entities.ticksInClientTick(pig));

            world.putChunk(-1, 0, west);
            assertTrue(entities.ticksInClientTick(pig));
            var pushes = entities.untrackedRiderPushBoxes(
                    pig, pig.lazyRiderCommittedBox(new SimpleCollisionBox(), false).copy().expand(1),
                    new SimpleCollisionBox(), new SimpleCollisionBox());
            assertEquals(1, pushes.size());
            assertEquals(second, centerX(pushes.getFirst()), 1.0E-9, "not from the place of an untaken first step");
        }
    }

    /**
     * The pig's Entity#rideTick, after the player's tick, pushes from the seat it held in the ticking chunk before
     * positionRider seats it in the one that stopped: that push reaches the player's next travel. Through 26.2 the
     * movement report precedes that rideTick, so the push is read after the tick's entity traversal.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_2", "V_26_3"})
    void aRiderSeatedIntoANonTickingChunkStillPushesFromTheSeatItTickedOn(ClientVersion version) throws Exception {
        try (var f = falling()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            var entities = f.player.compensatedEntities;
            f.player.compensatedWorld.removeChunkLater(-1, 0, 0);
            // A second passenger seats the pig 0.4 along the boat, rotated by -yRot: west of it at yaw 90.
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, new Vec3(0.45, CONTACT.y - 0.8, 0.5), 90, 0, 0);
            PacketEntity boat = entities.entityMap.get(100);
            entities.addEntity(RIDER, EntityTypeIds.PIG, AWAY, 0, 0, 0);
            PacketEntity pig = entities.entityMap.get(RIDER);
            pig.mount(boat);
            entities.addEntity(102, EntityTypeIds.ARMOR_STAND, AWAY, 0, 0, 0);
            entities.entityMap.get(102).mount(boat);
            entities.tickClientEntities(entity -> entity.onMovement(f.player));
            f.player.packetStateData.acceptedClientTick++;
            SimpleCollisionBox seat = pig.lazyRiderCommittedBox(new SimpleCollisionBox(), false).copy();
            assertTrue(centerX(seat) > 0, "the pig starts in the ticking chunk");
            snap(f, boat, new Vec3(0.25, CONTACT.y - 0.8, 0.5));

            assertExact(f.tick(CONTACT, false));
            assertTrue(centerX(pig.lazyRiderCommittedBox(new SimpleCollisionBox(), false)) < 0);
            Vec3 push = JavaLivingEntityPushes.impulse(new Vec3(centerX(seat), 0, 0.5), CONTACT);
            assertTrue(push.x > 0);
            assertExact(f.tick(START.add(push.x, FIRST_FALL + SECOND_FALL, push.z), false));
        }
    }

    private static double centerX(SimpleCollisionBox box) {
        return (box.minX + box.maxX) / 2;
    }

    /**
     * PistonMovingBlockEntity#moveCollidedEntities shoves the vehicle east, but its rider sits above the piston's reach
     * and keeps the seat Entity#positionRider gave it: the rider's next Entity#rideTick pushes from there before
     * positionRider reseats it on the moved vehicle.
     */
    @Test
    void aRiderPushesFromTheSeatAPistonLeftItOnWhileItsVehicleMovesAway() throws Exception {
        try (var f = falling()) {
            PacketEntity vehicle = entity(f, 100, BELOW_TOUCHING);
            seatSlime(f, vehicle);
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER);
            // A piston west of the vehicle extends stone east through the vehicle's lower half, below the rider.
            extendStoneEast(f, FLOOR_Y + 8);

            assertExact(f.tick(CONTACT, false));
            assertEquals(
                    BELOW_TOUCHING.x + 0.31, vehicle.clientPhysicalPosition.x, 1.0E-6, "the stone shoves the vehicle");
            SimpleCollisionBox near = GetBoundingBox.getPlayerBoundingBox(f.player, 0.5, CONTACT.y, 0.5);
            var seats = f.player.compensatedEntities.untrackedRiderPushBoxes(
                    rider, near, new SimpleCollisionBox(), new SimpleCollisionBox());
            assertEquals(1, seats.size());
            assertEquals(
                    BELOW_TOUCHING.x,
                    (seats.getFirst().minX + seats.getFirst().maxX) / 2,
                    1.0E-9,
                    "the rider still holds its seat on the vehicle's place before the shove");

            Vec3 second = START.add(0, FIRST_FALL + SECOND_FALL, PUSH);
            assertExact(f.tick(second, false));
            // The rider's push from its kept seat lands on the drag-reduced first push.
            Vec3 push = JavaLivingEntityPushes.impulse(new Vec3(BELOW_TOUCHING.x, 0, BELOW_TOUCHING.z), second);
            assertEquals(0.0, push.x, 0.0, "the kept seat is straight ahead of the player");
            assertExact(f.tick(second.add(0, fall(SECOND_FALL), PUSH * 0.91F + push.z), false));
        }
    }

    /**
     * PistonMovingBlockEntity#moveCollidedEntities moves each entity its area meets on its own, riders included. An
     * armor stand neither pushes nor collides with the player, yet a boat seated on it is shoved like one seated on a
     * zombie, and its collision and reach boxes hold where the stone left it until its next Entity#rideTick.
     */
    @Test
    void aPistonMovesABoatRidingARootThePlayerNeitherPushesNorCollidesWith() throws Exception {
        for (int rootType : new int[] {EntityTypeIds.ZOMBIE, EntityTypeIds.ARMOR_STAND}) {
            try (var f = falling()) {
                var entities = f.player.compensatedEntities;
                // Both roots stay below the stone; each seats the boat across its lower half, south of the player.
                entities.addEntity(100, rootType, new Vec3(0.5, FLOOR_Y + 7, 1.5), 0, 0, 0);
                entities.addEntity(RIDER, EntityTypeIds.OAK_BOAT, AWAY, 0, 0, 0);
                PacketEntity boat = entities.getEntity(RIDER);
                boat.mount(entities.getEntity(100));
                entities.tickClientEntities(entity -> {});
                f.player.packetStateData.acceptedClientTick++;
                assertEquals(-0.1875, boat.getPossibleMovementCollisionBoxes().minX, 1.0E-6);
                extendStoneEast(f, FLOOR_Y + 9);

                assertExact(f.tick(CONTACT, false));
                // The stone's face reaches half a block east; Entity#limitPistonMovement holds the shove to 0.51.
                String root = EntityTypes.defaults().byId(rootType).key();
                assertEquals(0.3225, boat.getPossibleMovementCollisionBoxes().minX, 1.0E-6, root + " collision");
                assertEquals(0.3225, boat.getPossibleCollisionBoxes().minX, 1.0E-6, root + " reach");
            }
        }
    }

    /**
     * Entity#limitPistonMovement holds the piston moves an entity takes at one Level#getGameTime to 0.51 per axis, and
     * Entity#pistonDeltas stays on the rider between block-entity passes. A time packet that sets the game time back
     * makes the stone's second stroke run at the game time of its first, so the held rider moves only what is left.
     */
    @Test
    void aRepeatedGameTimeLimitsAHeldRidersSecondShove() throws Exception {
        try (var f = falling()) {
            PacketEntity root = entity(f, 100, BELOW_TOUCHING);
            seatSlime(f, root);
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER);
            snap(f, root, new Vec3(1000.5, FLOOR_Y, 1000.5));
            double seat = rider.getPossibleMovementCollisionBoxes().minX;
            extendStoneEast(f, FLOOR_Y + 9);
            long gameTime = f.player.compensatedWorld.clientGameTime();
            assertExact(f.tick(CONTACT, false));
            double first = rider.getPossibleMovementCollisionBoxes().minX - seat;
            assertEquals(0.51 - seat, first, 1.0E-6, "the first stroke shoves the rider clear of its face");

            f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(gameTime, Map.of()));
            f.tick(START.add(0, FIRST_FALL + SECOND_FALL, 0), false);
            // The second stroke's face reaches x 1, which would shove the rider 1.01 - 0.51 = 0.5 more.
            double shoved = rider.getPossibleMovementCollisionBoxes().minX - seat;
            assertEquals(
                    Math.min(0.51, first + 0.5),
                    shoved,
                    1.0E-6,
                    "the rider's piston deltas carry the first stroke's move within that game time");
        }
    }

    /**
     * LivingEntity#handleEntityEvent(3) leaves a dying mob in the level until the server removes it, and its aiStep
     * still pushes the player. PistonMovingBlockEntity#moveCollidedEntities shoves it like any other non-spectator, so
     * its next push comes from where the stone left it.
     */
    @Test
    void aDyingMobPushesFromWhereAPistonShovedIt() throws Exception {
        try (var f = falling()) {
            PacketEntity zombie = entity(f, 100, TOUCHING);
            kill(f, 100);
            // A piston west of the zombie extends stone east through its lower half, beside the player.
            extendStoneEast(f, FLOOR_Y + 9);

            assertExact(f.tick(CONTACT, false));
            Vec3 shoved = new Vec3(TOUCHING.x + 0.31, 0, TOUCHING.z);
            assertEquals(shoved.x, zombie.clientPhysicalPosition.x, 1.0E-6, "the stone shoves the dying zombie");

            Vec3 second = START.add(0, FIRST_FALL + SECOND_FALL, PUSH);
            assertExact(f.tick(second, false));
            Vec3 push = JavaLivingEntityPushes.impulse(shoved, second);
            assertExact(f.tick(second.add(push.x, fall(SECOND_FALL), PUSH * 0.91F + push.z), false));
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

    /**
     * ClientPacketListener#handleMoveEntity turns an entity through InterpolationHandler#position: after
     * Entity#snapTo has moved it, that is still the running target, so the new interpolation leads back there.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_9", "V_1_21_11", "V_26_1", "V_26_2"})
    void aRotationOnlyMoveAfterASnapInterpolatesToTheRunningTarget(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            Vec3 target = STANDING.add(5, 0, 3);
            Vec3 far = STANDING.add(3, 0, 83);
            f.addRemotePlayer(100, STANDING.add(3, 0, 3), GameMode.SURVIVAL);
            positionSync(f, 100, target);
            assertExact(f.tick(STANDING, true));

            positionSync(f, 100, far);
            PacketEntity entity = f.player.compensatedEntities.getEntity(100);
            entity.onBundleFirstTransaction(true, false, 0, 0, 0, 90.0F, 0.0F, f.player);
            entity.onSecondTransaction();
            assertExact(f.tick(STANDING, true));
            assertEquals(far.x + (target.x - far.x) / 3.0, entity.clientPhysicalPosition.x, 1.0E-12);
            assertEquals(far.z + (target.z - far.z) / 3.0, entity.clientPhysicalPosition.z, 1.0E-12);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aChangedSyncBeforeTheEntityTickKeepsOnlyTheOtherPlayersPush(boolean claimExtraPush) throws Exception {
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
            double extraPush = claimExtraPush ? -pushFrom(0.45 + 0.125) : 0.0;
            PredictionResult next = f.tick(STANDING.add(extraPush, 0, PUSH), true);
            if (claimExtraPush) JavaTickFixture.assertRejected(next, "Speed");
            else assertTrue(exact(next), () -> describe(next) + ", accepted " + next.getAcceptedClosestToTarget());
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
            var entities = f.player.compensatedEntities;
            SimpleCollisionBox preview;
            entities.setPassTickedThroughOrder(entities.clientTickOrder(moving));
            try {
                preview = moving.getPositionCollisionBoxCandidates().getFirst();
            } finally {
                entities.setPassTickedThroughOrder(Long.MIN_VALUE);
            }
            assertEquals(previousTarget, moving.newPacketLocation.targetPosition());

            moving.onMovement(f.player);
            // The wire step spans three ticks and the player's interpolation interval is two. The first advance
            // is 1.25 ticks, so this tick samples at 2.25 / 3 of the translated step.
            double translatedStartX = synced.x - (previousPhysical.x - synced.x);
            double translatedTargetX = previousTarget.x + (synced.x - previousPhysical.x);
            assertEquals(translatedStartX + 0.3 * (2.25F / 3.0F), moving.clientPhysicalPosition.x, 1.0E-12);
            assertEquals(synced.z, moving.clientPhysicalPosition.z, 1.0E-12);
            assertEquals(moving.clientPhysicalPosition.x, (preview.minX + preview.maxX) / 2.0D, 1.0E-12);
            assertEquals(moving.clientPhysicalPosition.z, (preview.minZ + preview.maxZ) / 2.0D, 1.0E-12);
            assertEquals(previousTarget.add(synced.subtract(previousPhysical)), moving.newPacketLocation.targetPosition());
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());

            // A changed sync arriving after that tick appends to the path already translated by the first tick.
            steppedPositionSync(f, synced, 60.0F, 0.0F, true);
            moving.onMovement(f.player);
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
            moving.onMovement(f.player);

            assertEquals(synced.z + 80.0, moving.clientPhysicalPosition.z, 1.0E-12);
            assertEquals(originalTarget, moving.newPacketLocation.targetPosition());
            assertEquals(30.0F, moving.newPacketLocation.getCurrentYaw());
        }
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
     * LocalPlayer#tick waits for the level to load while ClientLevel#tickEntities runs the other entity's
     * pushEntities, so every waiting tick's push is in the first loaded move.
     */
    @Test
    void pushesWhileTheLevelLoadsMoveTheFirstLoadedTick() throws Exception {
        try (var f = loadingBesideOther()) {
            PredictionResult first =
                    f.tick(LOADING.add(-TICKS_LOADING * pushFrom(LOADING_OTHER.x - LOADING.x), 0, 0), false);
            assertExact(first);
            assertEquals(0, first.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /** EntitySelector#pushableBy's team collision rules can stop a pusher touching the player from pushing it. */
    @Test
    void pushesWhileTheLevelLoadsMayNotHappen() throws Exception {
        try (var f = loadingBesideOther()) {
            assertExact(f.tick(LOADING, false));
        }
    }

    /** A teleport with absolute zero DELTA_X/DELTA_Z replaces the movement the waiting ticks' pushes were added to. */
    @Test
    void aTeleportWhileTheLevelLoadsDropsThePushesBeforeIt() throws Exception {
        try (var f = loadingBesideOther()) {
            f.teleport(LOADING, new RelativeFlag(0));
            PredictionResult first =
                    f.tick(LOADING.add(-TICKS_LOADING * pushFrom(LOADING_OTHER.x - LOADING.x), 0, 0), false);
            assertFalse(exact(first), describe(first));
        }
    }

    /**
     * A client standing at {@link #LOADING} that waited {@link #TICKS_LOADING} ticks for its level beside a zombie,
     * which then left; its level has just loaded. No travel changed its initial zero Y velocity, so the first
     * loaded Entity#move attempts zero Y and clears onGround even though the floor is directly below it.
     */
    private static JavaTickFixture loadingBesideOther() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(LOADING, Vec3.ZERO);
        // The LocalPlayer has not travelled yet: its deltaMovement holds no gravity.
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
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

    private static final int TICKS_LOADING = 3;

    private static final Vec3 LOADING = new Vec3(0.5, FLOOR_Y, 0.5);

    private static final Vec3 LOADING_OTHER = new Vec3(0.94, FLOOR_Y, 0.5);

    /** A client that has just stepped off into the air at {@link #START}. */
    private static JavaTickFixture falling() throws Exception {
        return falling(new JavaTickFixture());
    }

    private static JavaTickFixture falling(ProtocolVersion protocol, ClientVersion client) throws Exception {
        return falling(new JavaTickFixture(protocol, client));
    }

    private static JavaTickFixture falling(JavaTickFixture f) throws Exception {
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

    /** A CHANGE_GAME_MODE game event, answered through its ping. */
    private static void gameMode(JavaTickFixture f, int mode) {
        var packet = new ClientboundGameEvent(GameEventType.CHANGE_GAME_MODE, mode);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
        f.player.checkManager.getListener(PacketChangeGameState.class).onGameEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** An adult camel ticking before the player, 1.0 along Z from it and 1.5 below its feet, in {@code pose}. */
    private static void camel(JavaTickFixture f, EntityPose pose) {
        f.player.compensatedEntities.addEntity(CAMEL, EntityTypeIds.CAMEL, START.add(0, -1.5, 1.0), 0, 0, 0);
        f.player.compensatedEntities.getEntity(CAMEL).setClientTickOrder(-1L);
        pose(f, CAMEL, pose);
    }

    private static void pose(JavaTickFixture f, int id, EntityPose pose) {
        f.player.compensatedEntities.updateEntityMetadata(
                id, List.of(new EntityMetadata.Entry(WatchableIndexUtil.ENTITY_POSE, pose, ByteBuffer.allocate(0))));
    }

    /** Seats a slime, a living rider like a hat mob on a player, on {@code vehicle}; it spawns far from the player. */
    private static void seatSlime(JavaTickFixture f, PacketEntity vehicle) {
        f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.SLIME, AWAY, 0, 0, 0);
        f.player.compensatedEntities.entityMap.get(RIDER).mount(vehicle);
        // This scenario starts with an established passenger. set_passengers alone does not seat it:
        // run the prior tick's positionRider pass without advancing the movement under test.
        f.player.compensatedEntities.tickClientEntities(entity -> {});
        f.player.packetStateData.acceptedClientTick++;
    }

    /** A piston at x -2, z 1 and height {@code y}, facing east, starts pushing the stone beside it east to x 0. */
    private static void extendStoneEast(JavaTickFixture f, int y) {
        BlockRegistry blocks = DataTables.defaults().registry();
        int piston = blocks.with(blocks.block("minecraft:piston").defaultState(), "facing", "east");
        BlockPos base = new BlockPos(-2, y, 1);
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(
                base.relative(Direction.EAST), blocks.block("minecraft:stone").defaultState());
        f.player.compensatedWorld.pistons.handleBlockEvent(base, 0, 5);
    }

    /** LivingEntity#handleEntityEvent(3): the mob is dying, and stays in the level until the server removes it. */
    private static void kill(JavaTickFixture f, int id) {
        var packet = new ClientboundEntityEvent(id, (byte) 3);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getEntity(id).isDead);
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
        // As in seatSlime, the passenger is established: run the prior tick's positionRider pass.
        entities.tickClientEntities(entity -> {});
        f.player.packetStateData.acceptedClientTick++;
    }

    /** A set_passengers putting zombie 100 on the player, its ping answered or not. */
    private static void carry(JavaTickFixture f, boolean answered) {
        entity(f, 100, AWAY);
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

    private static void steppedPositionSync(JavaTickFixture f, Vec3 position, float yaw, float pitch, boolean onGround) {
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
        try (var f = standingBesideARemoteRider(ROT_MOUNTED_FROM, ROT_TARGET)) {
            assertExact(f.tick(STANDING, true));
            rotate(f, RIDER_PLAYER, 45.0F);
            PredictionResult restarted = f.tick(STANDING, true);
            assertExact(restarted);
            assertEquals(0, restarted.getSimulationContext().getWorldData().getNumPushing());
            assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
        }
    }

    @Test
    void aRemoteRiderWithoutARotationLeavesThePlayerUnpushed() throws Exception {
        try (var f = standingBesideARemoteRider(ROT_MOUNTED_FROM, ROT_TARGET)) {
            assertExact(f.tick(STANDING, true));
            assertExact(f.tick(STANDING, true));
            PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
            assertFalse(exact(claimed), describe(claimed));
            assertEquals(0, claimed.getSimulationContext().getWorldData().getNumPushing());
        }
    }

    /**
     * ClientLevel#tickPassenger seats a vehicle that rides another before it ticks that vehicle's riders, so a rider's
     * seat follows the root in the same tick, also in the riding tree of the local player. It pushes from there once
     * the player got off.
     */
    @Test
    void aRiderOfAVehicleThatRidesAnotherTakesItsSeatInTheTickTheRootMoves() throws Exception {
        try (var f = standingBesideARemoteRider(ROT_MOUNTED_FROM, ROT_TARGET)) {
            PacketEntity root = entity(f, 101, FAR_VEHICLE);
            f.setPassengers(101, List.of(100));
            f.setPassengers(100, List.of(f.player.entityID, RIDER_PLAYER));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int i = 0; i < 4; i++) f.rideTick();
            PacketEntity rider = f.player.compensatedEntities.getEntity(RIDER_PLAYER);
            Vec3 seat = Collisions.feet(f.player.compensatedEntities.currentMovementBox(rider));

            snap(f, root, FAR_VEHICLE.add(0, 0, 2));
            f.rideTick();
            assertEquals(
                    0,
                    Collisions.feet(f.player.compensatedEntities.currentMovementBox(rider))
                            .distanceTo(seat.add(0, 0, 2)),
                    1.0E-9);

            f.setPassengers(100, List.of(RIDER_PLAYER));
            f.pongThrough(f.player.lastTransactionSent.get());
            var pushes = f.player.compensatedEntities.untrackedRiderPushBoxes(
                    rider,
                    new SimpleCollisionBox(seat, seat).expand(8),
                    new SimpleCollisionBox(),
                    new SimpleCollisionBox());
            assertEquals(1, pushes.size());
            assertEquals(0, Collisions.feet(pushes.getFirst()).distanceTo(seat.add(0, 0, 2)), 1.0E-9);
        }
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

    /**
     * A mob in a boat takes a third of the way from its seat to the position the server sent before it pushes, and
     * Entity#positionRider seats it again after the push: a zombie's update interval is 3 ticks.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aMobInABoatPushesFromItsInterpolationStep(ClientVersion client) throws Exception {
        try (var f = standingBesideAMobInABoat(client)) {
            move(f, RIDER_MOB, (short) 0, (short) 0);
            assertExact(f.tick(STANDING, true));
            assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aMobInABoatWithoutAPacketPushesNobody(ClientVersion client) throws Exception {
        try (var f = standingBesideAMobInABoat(client)) {
            assertExact(f.tick(STANDING, true));
            PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
            assertFalse(exact(claimed), describe(claimed));
        }
    }

    private static final int BOAT = 110;

    private static final int RIDER_MOB = 111;

    /** The mob's last synced position is {@link #ROT_TARGET}; it sits at rest in a boat at {@link #FAR_VEHICLE}. */
    private static JavaTickFixture standingBesideAMobInABoat(ClientVersion client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.of(client.getProtocolVersion()), client);
        f.place(STANDING, Vec3.ZERO);
        f.input(NONE);
        assertExact(f.tick(STANDING, true));
        f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, FAR_VEHICLE, 0, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(RIDER_MOB, EntityTypeIds.ZOMBIE, ROT_MOUNTED_FROM, 0, 0, 0, -1);
        positionSync(f, RIDER_MOB, ROT_TARGET);
        f.setPassengers(BOAT, List.of(RIDER_MOB));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int i = 0; i < 6; i++) assertExact(f.tick(STANDING, true));
        return f;
    }

    /** Half of the way to it from the seat on {@link #FAR_VEHICLE} lands the rider 0.5 along Z from STANDING. */
    private static final Vec3 STEPPED_TARGET = new Vec3(0.5, FLOOR_Y + 1, 2 * 1.0 - FAR_VEHICLE.z);

    private static Vec3 firstStepTarget(ClientVersion client) {
        return client == ClientVersion.V_26_3 ? STEPPED_TARGET : ROT_TARGET;
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aPositionMoveStepsARemoteRiderFromItsSeat(ClientVersion client) throws Exception {
        try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, firstStepTarget(client))) {
            for (int i = 0; i < 6; i++) assertExact(f.tick(STANDING, true));
            move(f, RIDER_PLAYER, (short) 0, (short) 0);
            assertExact(f.tick(STANDING, true));
            assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderOfTheVehicleThePlayerLeavesPushesFromItsInterpolationStep(ClientVersion client) throws Exception {
        try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, firstStepTarget(client))) {
            f.setPassengers(100, List.of(f.player.entityID, RIDER_PLAYER));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int i = 0; i < 6; i++) f.rideTick();
            f.setPassengers(100, List.of(RIDER_PLAYER));
            move(f, RIDER_PLAYER, (short) 0, (short) 0);
            f.place(STANDING, Vec3.ZERO);
            assertExact(f.tick(STANDING, true));
            assertExact(f.tick(STANDING.add(0, 0, PUSH), true));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRemoteRiderWithoutAPacketStaysAtItsSeat(ClientVersion client) throws Exception {
        try (var f = standingBesideARemoteRider(client, FAR_VEHICLE, ROT_MOUNTED_FROM, firstStepTarget(client))) {
            for (int i = 0; i < 7; i++) assertExact(f.tick(STANDING, true));
            PredictionResult claimed = f.tick(STANDING.add(0, 0, PUSH), true);
            assertFalse(exact(claimed), describe(claimed));
        }
    }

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

    /** Some clients take the push of an entity with only a name tag on them, though Entity#push asks isVehicle. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPlayerCarryingOnlyATextDisplayMayBePushed(boolean pushed) throws Exception {
        try (var f = falling()) {
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.TEXT_DISPLAY, AWAY, 0, 0, 0);
            f.setPassengers(f.player.entityID, List.of(100));
            f.pongThrough(f.player.lastTransactionSent.get());
            entity(f, 102, TOUCHING).setClientTickOrder(-1L);
            assertExact(f.tick(START.add(0, FIRST_FALL, pushed ? PUSH : 0), false));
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

    private static void assertLoadingPush(JavaTickFixture f, double expected) {
        SimpleCollisionBox pushes = f.player.checkManager.getSimulationProcessor().getPushesWhileLoadingLevel();
        assertEquals(expected, pushes.minX, 1.0E-12);
        assertEquals(0, pushes.maxX, 1.0E-12);
        assertEquals(0, pushes.minZ, 1.0E-12);
        assertEquals(0, pushes.maxZ, 1.0E-12);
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

    // A remote player steps 3/8 block per tick. Only that first step is within both contact widths.
    private static final double SEAT_STEP = 0.375;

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

    /**
     * A passenger Rot proves that ClientLevel ticked the shared vehicle, even before its column is available.
     * The other player takes the same ride tick. After the local player drops, the rider steps a third of
     * the way from the last seat to the position the server sends, then pushes before being seated again.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPassengerRotationProvesTheOtherPlayersRideTick(boolean nested) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.trackDisplays(true);
            f.place(START, Vec3.ZERO);
            f.input(NONE);
            Vec3 vehicle = START.add(0, 0.6, 45);
            f.player.packetEntityReplication.addEntity(100, EntityTypeIds.ITEM_DISPLAY, vehicle, 0, 0, 0, -1);
            int seat = nested ? 101 : 100;
            if (nested) {
                f.player.packetEntityReplication.addEntity(seat, EntityTypeIds.ITEM_DISPLAY, vehicle, 0, 0, 0, -1);
                f.setPassengers(100, List.of(seat));
            }
            f.addRemotePlayer(RIDER_PLAYER, vehicle, GameMode.SURVIVAL);
            f.setPassengers(seat, List.of(f.player.entityID, RIDER_PLAYER));
            f.pongThrough(f.player.sendTrailingTransaction());
            f.rideTick();
            for (int step = 1; step <= 3; step++) {
                positionSync(f, 100, vehicle.add(0, 0, step));
                f.rideTick();
            }
            assertFalse(f.player.compensatedWorld.isChunkLoaded(0, 2));
            f.player.compensatedWorld.ensureValidationChunkLoaded(0, 3);
            Vec3 left = START.add(0, 0, 48);
            f.setPassengers(seat, List.of(RIDER_PLAYER));
            positionSync(f, RIDER_PLAYER, left.add(0, 0, 1.5));
            f.entityMotion(f.player.entityID, Vec3.ZERO);
            f.playerPosition(left, Vec3.ZERO, Set.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertExact(f.tick(left, false));
            PredictionResult after = f.tick(left.add(0, FIRST_FALL, PUSH), false);
            assertEquals(1, after.getSimulationContext().getWorldData().getNumPushing());
            assertExact(after);
        }
    }
}
