package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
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
    private static final Vec3 TOUCHING = new Vec3(0.5, FLOOR_Y + 9, 1.0);
    /** Entity#push from {@link #TOUCHING}, 0.5 along Z: more than airborne input reaches. */
    private static final double PUSH = -0.05 * 0.5 / Math.sqrt(0.5);

    private static final double FIRST_FALL = fall(0);
    private static final double SECOND_FALL = fall(FIRST_FALL);
    private static final Vec3 CONTACT = START.add(0, FIRST_FALL, 0);
    private static final Vec3 AWAY = new Vec3(4.5, FLOOR_Y, 4.5);

    private static final int RIDER = 101;
    /** Beside a player seated on an armor stand at {@link #START}. */
    private static final Vec3 SEAT_SIDE = START.add(0, 1, 0.5);

    /**
     * A passenger Rot proves that ClientLevel ticked the shared vehicle, even before its column is available.
     * The other player takes the same ride tick. After the local player drops, the rider steps a third of
     * the way from the last seat to the position the server sends, then pushes before being seated again.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPassengerRotationProvesTheOtherPlayersRideTick(boolean nested) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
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
            f.place(left, Vec3.ZERO);
            assertExact(f.tick(left, false));
            PredictionResult after = f.tick(left.add(0, FIRST_FALL, PUSH), false);
            assertEquals(1, after.getSimulationContext().getWorldData().getNumPushing());
            assertExact(after);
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

    /** Entity#rideTick zeroes the delta before the entities after the vehicle push, so one tick's pushes are left. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void aDismountKeepsThePushOfTheLastRideTick(ClientVersion client) throws Exception {
        for (int pushes : new int[] {0, 1, 3}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client);
                    var ignored = JavaTickFixture.observeOnly()) {
                f.place(START, Vec3.ZERO);
                f.input(NONE);
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.ARMOR_STAND, START, 0, 0, 0);
                f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.ZOMBIE, SEAT_SIDE, 0, 0, 0);
                f.setPassengers(100, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.rideTick();
                f.rideTick();
                Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
                f.setPassengers(100, List.of());
                f.pongThrough(f.player.lastTransactionSent.get());
                PredictionResult first = f.tick(seat.add(0, FIRST_FALL, pushes * PUSH), false);
                assertEquals(pushes < 3, exact(first), describe(first));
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
     * A chicken seats its rider 0.7 above its feet and 0.1 behind. A baby zombie sinks into the seat by half the
     * adult's 0.7, by 0.1875 from 26.1, so its 0.975 or more of height end at least 1.325 above the chicken's feet.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBabyZombieOnAChickenPushesFromItsSeat(ClientVersion version) throws Exception {
        boolean ownAttachment = version.isNewerThanOrEquals(ClientVersion.V_26_1);
        PredictionResult pushed = afterContactWithAChickenJockey(version, ownAttachment ? 1.6 : 1.4);
        assertExact(pushed);
        assertEquals(1, pushed.getSimulationContext().getWorldData().getNumPushing());

        PredictionResult above = afterContactWithAChickenJockey(version, ownAttachment ? 1.8 : 1.6);
        assertFalse(exact(above), describe(above));
    }

    /** The tick pushed by the jockey of a chicken whose feet are {@code below} the player's at the contact. */
    private static PredictionResult afterContactWithAChickenJockey(ClientVersion version, double below)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.place(START, Vec3.ZERO);
            f.input(NONE);
            assertExact(f.tick(START, false));
            f.player.compensatedEntities.addEntity(
                    100, EntityTypeIds.CHICKEN, CONTACT.add(0, -below, 0.5), 0, 0, 0);
            PacketEntity jockey = entity(f, RIDER, AWAY);
            jockey.isBaby = true;
            jockey.mount(f.player.compensatedEntities.entityMap.get(100));
            assertExact(f.tick(CONTACT, false));
            return f.tick(START.add(0, FIRST_FALL + SECOND_FALL, -pushFrom(0.4)), false);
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

    // A remote player steps 3/8 block per tick. Only that first step is within both contact widths.
    private static final double SEAT_STEP = 0.375;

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

    private static final int RIDER_PLAYER = 102;
    /** A zombie whose seat stays far from {@link #STANDING}. */
    private static final Vec3 FAR_VEHICLE = new Vec3(0.5, FLOOR_Y - 1, 10.5);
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

    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    /** An entity_position_sync of entity {@code id} to {@code position}, answered through its pings. */
    private static void positionSync(JavaTickFixture f, int id, Vec3 position) {
        var path = new PositionPath.Linear(new Vec3d(position.x, position.y, position.z));
        positionSync(f, new ClientboundEntityPositionSync(id, path, 0.0F, 0.0F, true));
    }

    private static void positionSync(JavaTickFixture f, ClientboundEntityPositionSync sync) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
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
