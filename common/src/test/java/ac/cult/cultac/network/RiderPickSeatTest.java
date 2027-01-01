package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * The local player rides a marker armor stand carried by an item display. ClientPacketListener#handleMoveEntity moves
 * the display, and nothing moves the stand or its riders until ClientLevel#tickPassenger runs their Entity#rideTick,
 * whose Entity#positionRider seats them. Minecraft#tick runs GameRenderer#pick and handleKeybinds before
 * ClientLevel#tickEntities, so an attack in the tick that handles the display's move starts from the seat the last
 * ride tick left, and every other rider of the stand is still where that tick left it.
 */
class RiderPickSeatTest {
    private static final int DISPLAY = 100;

    private static final int STAND = 101;

    private static final int TARGET = 102;

    private static final int UPPER_STAND = 103;

    private static final int VEHICLE = 104;

    private static final byte MARKER = 16;

    private static final long MS = 1_000_000L;

    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    private static final Vec3 DISPLAY_AT = new Vec3(0.5, FLOOR_Y + 3.0, 0.5);

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aVehicleMoveLeavesEveryRiderOnItsSeatUntilTheRideTick(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of(TARGET));
            var target = f.player.compensatedEntities.getEntity(TARGET);
            double targetX = target.getPossibleMovementCollisionBoxes().minX;
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            assertEquals(List.of(seat), reach.getAttackOrigins());

            f.pongThrough(moveDisplay(f, 1.0));
            assertEquals(List.of(seat), reach.getAttackOrigins(), "the pick precedes the ride tick");
            assertEquals(targetX, target.getPossibleMovementCollisionBoxes().minX, 1.0E-9, "the other rider waits");

            f.rideTick();
            List<Vec3> origins = reach.getAttackOrigins();
            assertEquals(1, origins.size(), "one seat: " + origins);
            assertEquals(seat.x + 1.0, origins.get(0).x, 1.0E-9, "the ride tick carries the attacker");
            assertEquals(seat.y, origins.get(0).y, 1.0E-9);
            assertEquals(seat.z, origins.get(0).z, 1.0E-9);
            assertEquals(targetX + 1.0, target.getPossibleMovementCollisionBoxes().minX, 1.0E-9);
        }
    }

    /**
     * A player added at the rider's seat, then a display move handled in the tick of the attack: the eye on the last
     * seat lies inside the player's box, so the pick hits it whatever the look.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderHitsAPlayerAddedAtItsSeatAfterAVehicleMove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of());
            f.addRemotePlayer(TARGET, seat, GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, -90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the eye on the last seat is inside the player's box");
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and remounts the stand's riders without moving any
     * entity: a rider list change after the display's move leaves the attacker's pick on the last seat, inside a player
     * who left the stand and was added there, until the ride tick carries the attacker on.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderListChangeLeavesThePickOnTheLastSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of(TARGET));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.addRemotePlayer(TARGET, seat, GameMode.SURVIVAL);
            f.pongThrough(moveDisplay(f, 1.0));
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, -90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the eye on the last seat is inside the player's box");
            attack(f, -90.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the ride tick carried the attacker past the player");
        }
    }

    /** A look that reaches a player only from the seat the display's move gives, before the ride tick seats it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookThatHitsOnlyFromTheNextSeatMisses(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of());
            f.addRemotePlayer(TARGET, seat.add(1.0, 0, 2.0), GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the look along +Z passes a block beside the player");
        }
    }

    /**
     * Another rider of the stand, attacked after a display move in the tick of the attack: the attacker's eye and the
     * other rider stay on the same last seat, so the pick starts inside its box.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderHitsAnotherRiderOnTheSameSeatAfterAVehicleMove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            seatOnMarker(f, List.of(TARGET));

            f.pongThrough(moveDisplay(f, 1.0));
            PlayerHitboxes hitboxes = attack(f, 90.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "both riders wait on the last seat");
        }
    }

    /**
     * A rider of an armor stand standing on the attacker's marker stand, its box above the attacker's eye. After a
     * three block display move, a look aimed at that rider's box from the seat the move gives passes beside its box
     * on the last seat, where the pick finds it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLookAtAnotherRiderFromTheNextSeatMisses(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.packetEntityReplication.addEntity(UPPER_STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            Vec3 seat = seatOnMarker(f, List.of(UPPER_STAND));
            f.addRemotePlayer(TARGET, DISPLAY_AT, GameMode.SURVIVAL);
            f.setPassengers(UPPER_STAND, List.of(TARGET));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            SimpleCollisionBox box = f.player.compensatedEntities.getEntity(TARGET).getPossibleMovementCollisionBoxes();
            double eyeY = seat.y + 1.62;
            assertTrue(box.minY > eyeY, "the other rider sits above the eye");

            Vec3 eye = new Vec3(seat.x + 3.0, eyeY, seat.z);
            double dx = (box.minX + box.maxX) / 2.0 - eye.x;
            double dy = (box.minY + box.maxY) / 2.0 - eye.y;
            double dz = (box.minZ + box.maxZ) / 2.0 - eye.z;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.toDegrees(Math.atan2(-dy, Math.sqrt(dx * dx + dz * dz)));
            f.pongThrough(moveDisplay(f, 3.0));
            PlayerHitboxes hitboxes = attack(f, yaw, pitch);
            assertTrue(hitboxes.violations > 0, "the look from the next seat misses the rider on its last seat");
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket runs Entity#startRiding, which moves nothing: an attack in
     * the tick the client handles the mount starts from where the player stood.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void anAttackInTheTickOfTheMountStartsWhereThePlayerStood(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            assertEquals(List.of(STANDING), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the look from the standing position hits");
            attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the first ride tick seated the attacker above the target");
        }
    }

    /** Minecraft#runTick handles every queued packet of a frame before the ticks it owes, so these all precede the tick. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void pongsOfTheFramesBeforeTheTickLeaveTheMountedPlayerWhereItStood(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            var entities = f.player.compensatedEntities;
            long mounted = System.nanoTime();
            // Frames shorter than a tick.
            for (int ms = 5; ms <= 45; ms += 5) entities.pongAnswered(mounted + ms * MS, mounted + (ms + 1) * MS);
            // A frame that stalled for five seconds answers every ping of that time at once.
            for (int ms = 50; ms <= 5000; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + 5001 * MS);
            // Pings that still reached the queue of that frame.
            for (int ms = 5002; ms <= 5500; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + (ms + 1) * MS);
            assertEquals(List.of(STANDING), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
            assertEquals(0, attack(f, 0.0F, 0.0F).violations, "the look from the standing position hits");
        }
    }

    /** Minecraft#runTick counts the ticks it owes before it handles the packets, so the frame of the mount may owe none. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void pongsOfTheFrameOfTheMountLeaveThePlayerWhereItStood(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            var entities = f.player.compensatedEntities;
            long mounted = System.nanoTime();
            // The frame of the mount still drains its queue at 160 ms, and the next one answers the rest before its ticks.
            entities.pongAnswered(mounted + 150 * MS, mounted + 160 * MS);
            for (int ms = 200; ms <= 1500; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + 1510 * MS);
            assertEquals(List.of(STANDING), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
            assertEquals(0, attack(f, 0.0F, 0.0F).violations, "the look from the standing position hits");
        }
    }

    /**
     * DeltaTracker counts a frame's ticks at the rate the client had when the frame began. At one tick a second the frame
     * that begins 990 ms after the mount's owes none, although a faster rate or a freeze is among the packets it handles.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false", "V_1_21_11, true", "V_26_2, false", "V_26_2, true", "V_26_3, false", "V_26_3, true"
    })
    void aFrameThatBeganAtTheSlowRateOwesNoTickYet(ClientVersion version, boolean freeze) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            var state = f.player.packetStateData;
            state.serverTickRate = 1.0F;
            // TickRateManager#tick puts a freeze into force, so a client that has not ticked since still counts slowly.
            state.serverTicksFrozen = freeze;
            mountStand(f, STANDING.add(0, 0, 2.5));
            var entities = f.player.compensatedEntities;
            long mounted = System.nanoTime();
            for (int ms = 50; ms <= 950; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + (ms + 5) * MS);
            if (!freeze) state.serverTickRate = 20.0F;
            // The frame from 990 ms to 1070 ms owes no tick.
            entities.pongAnswered(mounted + 1060 * MS, mounted + 1070 * MS);
            // The next one begins at 2300 ms and handles these before its ticks.
            for (int ms = 1100; ms <= 2250; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + 2300 * MS);
            assertEquals(List.of(STANDING), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
        }
    }

    /** The answers to real pings reach the seat the same way. */
    @Test
    void anAnsweredPingOfAFrameAfterTheOwedRideTickSeatsThePlayer() throws Exception {
        try (var f = new JavaTickFixture()) {
            mountStand(f, STANDING.add(0, 0, 2.5));
            var entities = f.player.compensatedEntities;
            var reach = f.player.checkManager.getCheck(PlayerReach.class);
            answerPing(f);
            assertEquals(List.of(STANDING), reach.getAttackOrigins());
            JavaTickFixture.setField(CompensatedEntities.class, entities, "mountAnsweredAt", System.nanoTime() - 1100 * MS);
            answerPing(f);
            assertEquals(List.of(STANDING), reach.getAttackOrigins());
            JavaTickFixture.setField(CompensatedEntities.class, entities, "tickOwedAt", System.nanoTime() - 1100 * MS);
            answerPing(f);
            assertTrue(reach.getAttackOrigins().getFirst().y > STANDING.y + 1.0, "on the seat");
        }
    }

    private static void answerPing(JavaTickFixture f) {
        var ping = f.player.createTrackedTransactionPacketForDeferredSend();
        f.player.markTrackedTransactionPacketSent(ping);
        assertTrue(f.player.addTransactionResponse(ping.id()));
    }

    /** Entity#rideTick in the tick a frame owes puts the player on its seat before the next frame answers a ping. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPongOfAFrameAfterTheOwedRideTickSeatsThePlayer(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            long mounted = System.nanoTime();
            for (int ms = 50; ms <= 2500; ms += 50)
                f.player.compensatedEntities.pongAnswered(mounted + ms * MS, mounted + (ms + 30) * MS);
            Vec3 origin = f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins().getFirst();
            assertTrue(origin.y > STANDING.y + 1.0, "on the seat: " + origin);
            assertTrue(attack(f, 0.0F, 0.0F).violations > 0, "the look hits only from where the player stood");
        }
    }

    /** A look that reaches the target only from the seat, before the first ride tick gives the player that seat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aLookThatHitsOnlyFromTheSeatMissesInTheTickOfTheMount(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, DISPLAY_AT.add(0, 2.0, 2.5));
            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the look from the standing position passes below the target");
            double before = hitboxes.violations;
            attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations <= before, "the look from the seat hits");
        }
    }

    /**
     * Entity#startRiding and Entity#stopRiding both move nothing: a ride that ends before its first Entity#rideTick, by
     * a passenger list or by the vehicle's removal, leaves the player where it stood, and the mount after it in the
     * same tick picks from there.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false, false", "V_26_2, false, false", "V_26_3, false, false",
        "V_1_21_11, true, false", "V_26_3, true, false",
        "V_1_21_11, false, true", "V_26_3, false, true"
    })
    void aRideWithoutARideTickLeavesThePickOfTheNextMountWhereThePlayerStood(
            ClientVersion version, boolean removed, boolean observeOnly) throws Exception {
        try (var f = new JavaTickFixture();
                AutoCloseable ignored = observeOnly ? JavaTickFixture.observeOnly() : () -> {}) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            changeStand(f, removed, STANDING);
            assertEquals(List.of(STANDING), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the look from the standing position hits");
        }
        try (var f = new JavaTickFixture();
                AutoCloseable ignored = observeOnly ? JavaTickFixture.observeOnly() : () -> {}) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, DISPLAY_AT.add(0, 2.0, 2.5));
            changeStand(f, removed, STANDING);
            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertTrue(hitboxes.violations > 0, "the look hits only from the seat of the vehicle it left");
        }
    }

    /** Entity#rideTick seated the player on the vehicle, and Entity#stopRiding leaves it on that seat. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false, false", "V_26_2, false, false", "V_26_3, false, false",
        "V_1_21_11, true, false", "V_26_3, true, false",
        "V_1_21_11, false, true", "V_26_3, false, true"
    })
    void aRideWithARideTickLeavesThePickOfTheNextMountOnItsSeat(
            ClientVersion version, boolean removed, boolean observeOnly) throws Exception {
        try (var f = new JavaTickFixture();
                AutoCloseable ignored = observeOnly ? JavaTickFixture.observeOnly() : () -> {}) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, DISPLAY_AT.add(0, 2.0, 2.5));
            f.rideTick();
            Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
            assertTrue(seat.y > STANDING.y + 1.0, "the ride tick seated the player: " + seat);
            changeStand(f, removed, seat);
            assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
        }
    }

    /** The client ran the ride tick whose end the timer rejects, and stands on the seat it gave. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, false", "V_26_2, false", "V_26_3, false", "V_1_21_11, true", "V_26_3, true"})
    void aRejectedRideTickLeavesThePickOfTheNextMountOnItsSeat(ClientVersion version, boolean removed)
            throws Exception {
        for (boolean aimed : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                mountStand(f, aimed ? DISPLAY_AT.add(0, 2.0, 2.5) : STANDING.add(0, 0, 2.5));
                var entities = f.player.compensatedEntities;
                var stand = entities.getSelf().getRiding();
                Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(
                        stand, entities.getSelf(), f.player, stand.getPossibleMovementCollisionBoxes());
                rejectRideTick(f);
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the attack would be withheld");
                changeStand(f, removed, seat);
                assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

                PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
                assertEquals(aimed ? 0 : 1, hitboxes.violations, "aimed from the seat: " + aimed);
            }
        }
    }

    /** A passenger list moved the player straight from one stand to another, whose ride tick the client then ran. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRejectedRideTickSeatsAPlayerMovedStraightToAnotherVehicle(ClientVersion version) throws Exception {
        for (boolean fromTheNewSeat : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                mountStand(f, DISPLAY_AT.add(fromTheNewSeat ? 6.0 : 0.0, 2.0, 2.5));
                f.rideTick();
                Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
                f.player.packetEntityReplication.addEntity(
                        UPPER_STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT.add(6.0, 0, 0), 0, 0, 0, -1);
                f.setPassengers(UPPER_STAND, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                assertEquals(List.of(seat), origins(f), "startRiding moves nothing");
                rejectRideTick(f);
                assertEquals(List.of(seat.add(6.0, 0, 0)), origins(f));

                PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
                assertEquals(fromTheNewSeat ? 0 : 1, hitboxes.violations, "from the new seat: " + fromTheNewSeat);
            }
        }
    }

    /** ClientLevel#tickNonPassenger interpolates the vehicle in a tick whose end the timer rejects as in any other. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false", "V_26_2, false", "V_26_3, false", "V_1_21_11, true", "V_26_2, true", "V_26_3, true"
    })
    void aRejectedRideTickTakesTheVehiclesInterpolationStep(ClientVersion version, boolean minecart) throws Exception {
        List<List<Vec3>> accepted = ridePath(version, minecart, -1, null);
        assertTrue(accepted.stream().distinct().count() > 3, "the vehicle moves in steps: " + accepted);
        for (int rejected = 0; rejected < 3; rejected++) {
            assertEquals(accepted, ridePath(version, minecart, rejected, null), "rejected tick " + rejected);
        }
    }

    /** The seats a moving vehicle takes are the only places its rider attacks from, one tick at a time. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false", "V_26_2, false", "V_26_3, false", "V_1_21_11, true", "V_26_2, true", "V_26_3, true"
    })
    void anAttackAfterARejectedRideTickReachesOnlyFromThatTicksSeat(ClientVersion version, boolean minecart)
            throws Exception {
        List<List<Vec3>> accepted = ridePath(version, minecart, -1, null);
        Vec3 seat = accepted.get(1).getFirst();
        assertEquals(0, attackAfterRejectedStep(version, minecart, seat), "from the seat of the rejected tick");
        // Its seats before and after, and one the vehicle never had.
        for (Vec3 other : List.of(accepted.get(0).getFirst(), accepted.get(2).getFirst(), seat.add(-3.0, 0, 0)))
            assertTrue(attackAfterRejectedStep(version, minecart, other) > 0, "from " + other + " instead of " + seat);
    }

    private static double attackAfterRejectedStep(ClientVersion version, boolean minecart, Vec3 seat) throws Exception {
        double[] violations = {-1};
        ridePath(version, minecart, 0, f -> {
            f.addRemotePlayer(TARGET + 100, seat.add(0, 0, 2.5), GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
        }, f -> violations[0] = attack(f, TARGET + 100, 0.0F, 0.0F).violations);
        return violations[0];
    }

    private static List<List<Vec3>> ridePath(
            ClientVersion version, boolean minecart, int rejected, Consumer<JavaTickFixture> before) throws Exception {
        return ridePath(version, minecart, rejected, before, null);
    }

    /**
     * The rider's attack origins as its vehicle follows a sync three blocks along X: before the first tick after it, and
     * after each of five. The timer rejects the end of tick {@code rejected}, after which {@code then} may end the ride.
     */
    private static List<List<Vec3>> ridePath(
            ClientVersion version,
            boolean minecart,
            int rejected,
            Consumer<JavaTickFixture> before,
            Consumer<JavaTickFixture> then)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mount(f, VEHICLE, minecart ? EntityTypeIds.MINECART : EntityTypeIds.ARMOR_STAND, DISPLAY_AT.add(0, 20.0, 0));
            for (int tick = 0; tick < 4; tick++) f.rideTick();
            if (before != null) before.accept(f);
            place(f, VEHICLE, DISPLAY_AT.add(3.0, 0, 0), true);
            List<List<Vec3>> origins = new ArrayList<>(List.of(origins(f)));
            for (int tick = 0; tick < 5; tick++) {
                if (tick == rejected) rejectRideTick(f);
                else f.rideTick();
                origins.add(origins(f));
                if (tick == rejected && then != null) {
                    then.accept(f);
                    break;
                }
            }
            return origins;
        }
    }

    /** The passenger attachment of an open shulker rises from its position, not from its opened shell. */
    @ParameterizedTest
    @EnumSource(Direction.class)
    void aRejectedRideTickSeatsThePlayerOnAnOpenShulkerAsAnAcceptedOneDoes(Direction face) throws Exception {
        List<Vec3> accepted = null;
        for (boolean rejected : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(STANDING, new Vec3(0, -0.08 * 0.98F, 0));
                f.addEntity(STAND, "minecraft:shulker", DISPLAY_AT);
                f.pongThrough(f.player.lastTransactionSent.get());
                ((PacketEntityShulker) f.player.compensatedEntities.getEntity(STAND)).onShapeData(face, (byte) 100);
                for (int tick = 0; tick < 25; tick++) f.tick(STANDING, true);
                f.setPassengers(STAND, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                if (rejected) {
                    rejectRideTick(f);
                    assertEquals(accepted, origins(f));
                } else {
                    f.rideTick();
                    accepted = origins(f);
                }
            }
        }
    }

    /** The dismount leaves the player on the seat of the rejected ride tick on foot as well. */
    @Test
    void aDismountAfterARejectedRideTickLeavesThePlayerOnTheSeat() throws Exception {
        for (boolean removed : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture()) {
                mountStand(f, STANDING.add(0, 0, 2.5));
                rejectRideTick(f);
                Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
                if (removed) f.player.compensatedEntities.removeEntity(STAND);
                else dismount(f, STAND, seat);
                f.pongThrough(f.player.lastTransactionSent.get());
                assertEquals(List.of(seat), origins(f), "removed: " + removed);
            }
        }
    }

    /** The resync ahead of a dismount names no position from a movement the timer rejected. */
    @Test
    void theDismountResyncNamesNoRejectedPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
            Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.platformPlayer = world;
            f.player.observer = new PlayerObserver() {};
            f.input(NONE);
            f.place(STANDING, new Vec3(0, -0.08 * 0.98F, 0));
            f.tick(STANDING, true);
            f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            timer.setEnabled(true);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
            assertTrue(f.move(STANDING.add(0, 0, 5.0), true).isTimerRejected());
            f.resetTimerBalances();
            f.setPassengers(STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            var packet = new ClientboundSetPassengers(STAND, List.of());
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
            List<Vec3d> targets = event.writesAfter().stream()
                    .map(CultWrite::packet)
                    .filter(ClientboundPlayerPosition.class::isInstance)
                    .map(write -> ((ClientboundPlayerPosition) write).position())
                    .toList();
            assertEquals(List.of(JavaTickFixture.vec3d(STANDING)), targets);
        }
    }

    private static List<Vec3> origins(JavaTickFixture f) {
        return f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
    }

    /** A passive ride tick whose end is over the timer's budget, below the violations that set back. */
    static void rejectRideTick(JavaTickFixture f) throws Exception {
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        int ticks = f.player.packetStateData.acceptedClientTick;
        f.rideTick();
        assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
        f.resetTimerBalances();
    }

    /**
     * The server moves the player from the stand straight to a boat it steers, which ends before a ride tick: neither
     * moved the player off the stand's seat.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, false, false", "V_26_2, false, false", "V_26_3, false, false",
        "V_1_21_11, true, false", "V_26_3, true, false",
        "V_1_21_11, false, true", "V_26_3, false, true"
    })
    void aSteeredRideWithoutARideTickLeavesThePickOfTheNextMountOnTheSeatBefore(
            ClientVersion version, boolean removed, boolean observeOnly) throws Exception {
        try (var f = new JavaTickFixture();
                AutoCloseable ignored = observeOnly ? JavaTickFixture.observeOnly() : () -> {}) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, DISPLAY_AT.add(0, 2.0, 2.5));
            f.rideTick();
            Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
            f.addEntity(VEHICLE, "minecraft:oak_boat", new Vec3(2.5, FLOOR_Y, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var entities = f.player.compensatedEntities;
            assertEquals(entities.getEntity(VEHICLE), entities.getSelf().getRiding());
            assertTrue(entities.vehicles.canClientAuthoritativelyMoveVisibleRoot(entities.getEntity(VEHICLE)));
            endRideAndMountUpper(f, VEHICLE, removed, seat);
            assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the look from the stand's seat hits");
        }
    }

    /** Ends the ride on {@link #STAND} and mounts the player on {@link #UPPER_STAND}, with no client tick between. */
    private static void changeStand(JavaTickFixture f, boolean removed, Vec3 held) {
        endRideAndMountUpper(f, STAND, removed, held);
    }

    /**
     * A passenger list without the player. ClientPacketListener#handleMovePlayer moves no passenger and answers the
     * resync ahead of the list's pong with where the client holds it, {@code held}.
     */
    private static void dismount(JavaTickFixture f, int vehicle, Vec3 held) {
        var packet = new ClientboundSetPassengers(vehicle, List.of());
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        for (CultWrite write : event.writesAfter()) {
            if (!(write.packet() instanceof ClientboundPlayerPosition resync)) continue;
            var sent = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, resync, false);
            new PacketServerTeleport().onPlayerPosition(sent, f.player, resync);
            sent.getTasksAfterSend().forEach(Runnable::run);
            for (var pending : List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports)) {
                if (pending.getTeleportId() == resync.teleportId()) f.pongThrough(pending.getTransaction());
            }
            f.acceptTeleport(resync.teleportId());
            var answer = new ServerboundMovePlayer(
                    held.x, held.y, held.z, f.player.xRot, f.player.yRot, false, false, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, answer), f.player, answer);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the client answered the resync");
        }
    }

    /** Ends the ride on {@code vehicle} and mounts the player on {@link #UPPER_STAND}, with no client tick between. */
    private static void endRideAndMountUpper(JavaTickFixture f, int vehicle, boolean removed, Vec3 held) {
        f.player.packetEntityReplication.addEntity(
                UPPER_STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT.add(6.0, 0, 0), 0, 0, 0, -1);
        if (removed) f.player.compensatedEntities.removeEntity(vehicle);
        else dismount(f, vehicle, held);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
        f.setPassengers(UPPER_STAND, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    /**
     * ServerPlayer#startRiding teleports the player to the seat ahead of the set_passengers. The client answers the
     * ClientboundMoveVehicle that follows a mount it controls before the mount's pong, and the answer holds the
     * vehicle's position; ClientPacketListener#handleMoveVehicle leaves the player on the seat.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, minecraft:oak_boat, -0.4125",
        "V_26_2, minecraft:oak_boat, -0.4125",
        "V_26_4, minecraft:oak_boat, -0.4125",
        "V_1_21_11, minecraft:horse, 0.84375",
        "V_26_2, minecraft:horse, 0.84375",
        "V_26_4, minecraft:horse, 0.84375"
    })
    void anAttackInTheTickOfAMountTheClientControlsStartsFromTheSeat(
            ClientVersion version, String type, double seatHeight) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 vehicle = new Vec3(2.5, FLOOR_Y, 0.5);
            Vec3 seat = vehicle.add(0, seatHeight, 0);
            addSteered(f, type, vehicle);
            f.playerPosition(seat, Vec3.ZERO, Set.of());

            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.moveVehicle(vehicle, 0.0F, 0.0F, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            List<Vec3> origins = f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
            assertEquals(1, origins.size(), "one position: " + origins);
            assertEquals(seat.x, origins.get(0).x, 1.0E-6);
            assertEquals(seat.y, origins.get(0).y, 1.0E-6);
            assertEquals(seat.z, origins.get(0).z, 1.0E-6);
        }
    }

    /** ClientPacketListener#handleMoveEntity runs no Entity#positionRider. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aMoveOfTheVehicleInTheTickOfTheMountSeatsNobody(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            f.pongThrough(move(f, STAND, 1.0));
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            assertEquals(List.of(STANDING), reach.getAttackOrigins());

            f.rideTick();
            assertTrue(reach.getAttackOrigins().getFirst().y > STANDING.y + 1.0, "the ride tick seats the player");
        }
    }

    /**
     * ClientPacketListener#handleEntityPositionSync seats the rider only of a vehicle that does not interpolate, and
     * #handleTeleportEntity interpolates every near move: an armor stand sent on to its place in the tick of the mount
     * leaves the player where it stood.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, true", "V_1_21_11, false", "V_26_2, true", "V_26_2, false", "V_26_3, true", "V_26_3, false",
        "V_26_4, true", "V_26_4, false"
    })
    void aStandThatInterpolatesInTheTickOfTheMountSeatsNobody(ClientVersion version, boolean sync) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            place(f, STAND, DISPLAY_AT.add(10.0, 0, 0), sync);
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            assertEquals(List.of(STANDING), reach.getAttackOrigins());

            f.rideTick();
            assertTrue(reach.getAttackOrigins().getFirst().y > STANDING.y + 1.0, "the ride tick seats the player");
        }
    }

    /** A display with no teleport duration snaps to its sync, which seats the rider; a near teleport never does. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, true", "V_1_21_11, false", "V_26_2, true", "V_26_2, false", "V_26_3, true", "V_26_3, false",
        "V_26_4, true", "V_26_4, false"
    })
    void onlyTheSyncOfADisplaySeatsItsRiderInTheTickOfTheMount(ClientVersion version, boolean sync) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mount(f, DISPLAY, EntityTypeIds.ITEM_DISPLAY, STANDING.add(0, 0, 2.5));
            place(f, DISPLAY, DISPLAY_AT.add(6.0, 0, 0), sync);
            List<Vec3> origins =
                    f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
            assertEquals(1, origins.size(), "one position: " + origins);
            assertEquals(sync ? DISPLAY_AT.x + 6.0 : STANDING.x, origins.getFirst().x, 1.0E-9);
        }
    }

    /** ClientPacketListener#setValuesFromPositionPacket sets a vehicle beyond 64 blocks, whose rider then follows. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aFarTeleportInTheTickOfTheMountSeatsThePlayer(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            place(f, STAND, DISPLAY_AT.add(70.0, 0, 0), false);
            List<Vec3> origins =
                    f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
            assertEquals(1, origins.size(), "one position: " + origins);
            assertEquals(DISPLAY_AT.x + 70.0, origins.getFirst().x, 1.0E-9);
        }
    }

    /**
     * ClientPacketListener#handleTeleportEntity seats the player on a vehicle it steers and answers inside the handler,
     * ahead of the teleport's pong, for a position beyond 64 blocks; a near one it interpolates and leaves unanswered.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, minecraft:oak_boat, true", "V_1_21_11, minecraft:horse, true",
        "V_26_2, minecraft:oak_boat, true", "V_26_2, minecraft:horse, true",
        "V_26_4, minecraft:oak_boat, true", "V_26_4, minecraft:horse, true",
        "V_1_21_11, minecraft:oak_boat, false", "V_1_21_11, minecraft:horse, false",
        "V_26_4, minecraft:oak_boat, false", "V_26_4, minecraft:horse, false"
    })
    void theAnswerToAFarTeleportOfASteeredVehicleSeatsThePlayer(ClientVersion version, String type, boolean settled)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 vehicle = new Vec3(2.5, FLOOR_Y, 0.5);
            addSteered(f, type, vehicle);
            List<Vec3> corrections = mountSteered(f);
            if (settled) {
                for (Vec3 at : corrections) f.moveVehicle(at, 0.0F, 0.0F, true);
                f.pongThrough(f.player.lastTransactionSent.get());
                var rot = new ServerboundMovePlayer(0, 0, 0, 0.0F, 0.0F, false, false, false, true);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
                f.moveVehicle(vehicle, 0.0F, 0.0F, true);
                f.tickEnd();
            }
            Vec3 far = vehicle.add(70.0, 0, 0);
            f.player.compensatedWorld.ensureValidationChunkLoaded((int) far.x >> 4, 0);
            f.player.compensatedWorld.ensureValidationChunkLoaded((int) far.x >> 4, -1);
            send(f, VEHICLE, far, false);
            if (!settled) for (Vec3 at : corrections) f.moveVehicle(at, 0.0F, 0.0F, true);
            f.moveVehicle(far, 0.0F, 0.0F, true);
            assertEquals(
                    0, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
            f.pongThrough(f.player.lastTransactionSent.get());

            List<Vec3> origins =
                    f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
            assertEquals(1, origins.size(), "one position: " + origins);
            assertEquals(far.x, origins.getFirst().x, 1.0E-6);
        }
    }

    /** The server seats the player on {@link #VEHICLE}; every move_vehicle written for it, which the client answers. */
    private static List<Vec3> mountSteered(JavaTickFixture f) {
        var packet = new ClientboundSetPassengers(VEHICLE, List.of(f.player.entityID));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .map(move -> new Vec3(
                        move.position().x(), move.position().y(), move.position().z()))
                .toList();
    }

    /** Stands the player at {@link #STANDING} beside a tame, saddled {@link #VEHICLE} at {@code at}. */
    private static void addSteered(JavaTickFixture f, String type, Vec3 at) throws Exception {
        PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
        Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.platformPlayer = world;
        f.input(NONE);
        f.place(STANDING, Vec3.ZERO);
        f.addEntity(VEHICLE, type, at);
        f.pongThrough(f.player.lastTransactionSent.get());
        if (f.player.compensatedEntities.getEntity(VEHICLE) instanceof PacketEntityHorse horse) {
            horse.hasSaddle = true;
            horse.isTame = true;
        }
    }

    /** A rider moved to another vehicle keeps the seat its last ride tick gave it until the next one. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderMovedToAnotherVehiclePicksFromItsLastSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            Vec3 seat = seatOnMarker(f, List.of());
            f.player.packetEntityReplication.addEntity(
                    UPPER_STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT.add(6.0, 0, 0), 0, 0, 0, -1);
            f.setPassengers(UPPER_STAND, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            assertEquals(List.of(seat), reach.getAttackOrigins());

            f.rideTick();
            assertEquals(seat.x + 6.0, reach.getAttackOrigins().getFirst().x, 1.0E-9, "the ride tick reseats it");
        }
    }

    /** Stands the player at {@link #STANDING}, adds the target at {@code target}, and mounts the player on a stand. */
    private static void mountStand(JavaTickFixture f, Vec3 target) throws Exception {
        mount(f, STAND, EntityTypeIds.ARMOR_STAND, target);
    }

    private static void mount(JavaTickFixture f, int vehicle, int type, Vec3 target) throws Exception {
        PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
        Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.platformPlayer = world;
        f.player.observer = new PlayerObserver() {};
        f.input(NONE);
        f.place(STANDING, new Vec3(0, -0.08 * 0.98F, 0));
        f.player.packetEntityReplication.addEntity(vehicle, type, DISPLAY_AT, 0, 0, 0, -1);
        f.addRemotePlayer(TARGET, target, GameMode.SURVIVAL);
        f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
        f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        f.setPassengers(vehicle, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    /**
     * Seats the local player and {@code others} on a marker stand on a display at {@link #DISPLAY_AT}, adding each
     * other as a player unless it is already tracked; the seat the first ride tick left.
     */
    private static Vec3 seatOnMarker(JavaTickFixture f, List<Integer> others) {
        f.player.observer = new PlayerObserver() {};
        f.input(NONE);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
        f.player.packetEntityReplication.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, DISPLAY_AT, 0, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(STAND, EntityTypeIds.ARMOR_STAND, DISPLAY_AT, 0, 0, 0, -1);
        for (int other : others) {
            if (f.player.compensatedEntities.getEntity(other) == null) {
                f.addRemotePlayer(other, DISPLAY_AT, GameMode.SURVIVAL);
            }
        }
        clientFlags(f, MARKER);
        f.setPassengers(DISPLAY, List.of(STAND));
        List<Integer> riders = new ArrayList<>();
        riders.add(f.player.entityID);
        riders.addAll(others);
        f.setPassengers(STAND, riders);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
        f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        f.rideTick();
        return f.player.compensatedEntities.lastRideTickSeat();
    }

    /** Attacks {@link #TARGET} with the look {@code yaw}, {@code pitch} and ends the tick; the PlayerHitboxes check. */
    private static PlayerHitboxes attack(JavaTickFixture f, float yaw, float pitch) {
        return attack(f, TARGET, yaw, pitch);
    }

    private static PlayerHitboxes attack(JavaTickFixture f, int target, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        var packet = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        f.player.checkManager.getCheck(PlayerReach.class).onInteract(event, f.player, packet);
        f.rideTick();
        return f.player.checkManager.getCheck(PlayerHitboxes.class);
    }

    /** ArmorStand's DATA_CLIENT_FLAGS for {@link #STAND}; its proof transaction. */
    private static int clientFlags(JavaTickFixture f, byte flags) {
        var packet = new EntityMetadata(STAND, List.of(EntityMetadata.Entry.byteValue(15, flags)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }

    /** A move_entity of the display by {@code dx} blocks along X; its proof transaction. */
    private static int moveDisplay(JavaTickFixture f, double dx) {
        return move(f, DISPLAY, dx);
    }

    /** An entity_position_sync, or else a teleport_entity, of {@code entity} to {@code to}, and its pong. */
    private static void place(JavaTickFixture f, int entity, Vec3 to, boolean sync) {
        send(f, entity, to, sync);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void send(JavaTickFixture f, int entity, Vec3 to, boolean sync) {
        Vec3d at = new Vec3d(to.x, to.y, to.z);
        if (sync) {
            var packet = new ClientboundEntityPositionSync(entity, new PositionPath.Linear(at), 0F, 0F, false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        } else {
            var packet = new ClientboundTeleportEntity(entity, at, Vec3d.ZERO, 0, 0, Set.of(), false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
            f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }
    }

    /** A move_entity of {@code entity} by {@code dx} blocks along X; its proof transaction. */
    private static int move(JavaTickFixture f, int entity, double dx) {
        var packet = new ClientboundMoveEntity(
                entity,
                new EntityDelta.Linear((short) Math.round(dx * 4096), (short) 0, (short) 0),
                0.0F,
                0.0F,
                true,
                true,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    /** A player seated by a later frame answers the teleport of its dismount from that seat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aClientSeatedByALaterFrameAnswersItsDismountFromTheSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
            Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.platformPlayer = world;
            var entities = f.player.compensatedEntities;
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(entities.getSelf().getRiding(), f.player);
            long mounted = System.nanoTime();
            for (int ms = 50; ms <= 2500; ms += 50) entities.pongAnswered(mounted + ms * MS, mounted + (ms + 30) * MS);

            dismount(f, STAND, seat);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the teleport is answered");
        }
    }

    /**
     * ClientPacketListener#handleMovePlayer moves no passenger and answers with the passenger's own position, so the
     * teleport ahead of a dismount has to name the seat the client's ride tick gave it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aClientAnswersTheDismountAfterARejectedRideTickFromItsSeat(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, STANDING.add(0, 0, 2.5));
            PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
            Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.platformPlayer = world;
            var entities = f.player.compensatedEntities;
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(entities.getSelf().getRiding(), f.player);
            rejectRideTick(f);

            dismount(f, STAND, seat);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(entities.getSelf().inVehicle());
            assertEquals(
                    List.of(seat),
                    f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
        }
    }

    /**
     * The server moves the player from the stand straight to a boat it steers, which ends before a ride tick: neither
     * moved the player off the stand's seat.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSteeredRideWithoutARideTickLeavesThePickOfTheNextMountOnTheSeatBefore(ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mountStand(f, DISPLAY_AT.add(0, 2.0, 2.5));
            PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
            Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.platformPlayer = world;
            f.rideTick();
            Vec3 seat = f.player.compensatedEntities.lastRideTickSeat();
            f.addEntity(VEHICLE, "minecraft:oak_boat", new Vec3(2.5, FLOOR_Y, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var entities = f.player.compensatedEntities;
            assertEquals(entities.getEntity(VEHICLE), entities.getSelf().getRiding());
            assertTrue(entities.vehicles.canClientAuthoritativelyMoveVisibleRoot(entities.getEntity(VEHICLE)));
            endRideAndMountUpper(f, VEHICLE, true, seat);
            assertEquals(List.of(seat), f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());

            PlayerHitboxes hitboxes = attack(f, 0.0F, 0.0F);
            assertEquals(0, hitboxes.violations, "the look from the stand's seat hits");
        }
    }
}
