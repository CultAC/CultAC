package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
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

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket ejects and remounts the stand's riders without moving any
     * entity: a rider list change after the display's move leaves the attacker's pick on the last seat, inside a player
     * who left the stand and was added there, until the ride tick carries the attacker on.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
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

    /** Two players mount one stand between two ticks: the pick sees both where they stood. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPlayerWhoMountsWithTheAttackerIsPickedWhereItStood(ClientVersion version) throws Exception {
        for (boolean aimsAtTheSeat : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                mountTogether(f, version);
                float pitch = aimsAtTheSeat ? -89.0F : 0.0F;
                f.player.lastTickYRot = pitch;
                PlayerHitboxes hitboxes = attack(f, 0.0F, pitch);
                assertEquals(aimsAtTheSeat ? 1 : 0, hitboxes.violations, "aims at the seat: " + aimsAtTheSeat);
            }
        }
    }

    /** The ride tick that seats the attacker seats the other riders, however Cult learns of it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRideTickProvenWithoutItsTickEndSeatsTheOtherRidersToo(ClientVersion version) throws Exception {
        for (boolean rejectedTick : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                mountTogether(f, version);
                var entities = f.player.compensatedEntities;
                assertNotNull(entities.getEntity(TARGET).heldSeat);
                if (rejectedTick) {
                    entities.onRejectedTickEnd();
                } else {
                    long mounted = System.nanoTime();
                    for (int ms = 50; ms <= 2500; ms += 50)
                        entities.pongAnswered(mounted + ms * MS, mounted + (ms + 30) * MS);
                }
                assertNull(entities.getEntity(TARGET).heldSeat, "rejected tick: " + rejectedTick);
            }
        }
    }

    private static void mountTogether(JavaTickFixture f, ClientVersion version) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.place(STANDING, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(STAND, EntityTypeIds.ARMOR_STAND, STANDING.add(0, 1, 0), 0, 0, 0);
        f.addRemotePlayer(TARGET, STANDING.add(0, 0, 2), GameMode.SURVIVAL);
        f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
        f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        f.setPassengers(STAND, List.of(f.player.entityID, TARGET));
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /**
     * The first rider of a happy ghast leaves and the second one moves up: until its ride tick it digs from the left
     * seat, which sees the north face of a block the front seat is past.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aRiderThatMovesUpDigsFromItsOldSeatUntilItsRideTick(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(STANDING, Vec3.ZERO);
            f.addEntity(VEHICLE, "minecraft:happy_ghast", STANDING);
            f.addRemotePlayer(TARGET, STANDING.add(0, 4, 0), GameMode.SURVIVAL);
            f.setPassengers(VEHICLE, List.of(TARGET, f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 2; tick++) f.rideTick();
            var block = new BlockPos(-1, FLOOR_Y + 5, 1);
            f.player.compensatedWorld.updateBlock(
                    block, DataTables.defaults().registry().block("minecraft:stone").defaultState());
            var visibility = f.player.checkManager.getListener(ClientVisibilityProcessor.class);

            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(visibility.blockFaceHidden(block, Direction.NORTH));
            f.rideTick();
            assertTrue(visibility.blockFaceHidden(block, Direction.NORTH));
        }
    }

    /** A happy ghast turns 8 % of the way to its rider each tick on the client of its other riders too. */
    @ParameterizedTest
    @CsvSource({"true, false, 7.2", "false, false, 0", "true, true, 0"})
    void aHappyGhastTurnsTowardsTheOtherPlayerThatRidesIt(boolean harness, boolean still, float yaw) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.addEntity(VEHICLE, "minecraft:happy_ghast", STANDING);
            f.addRemotePlayer(TARGET, STANDING.add(0, 4, 0), GameMode.SURVIVAL);
            f.setPassengers(VEHICLE, List.of(TARGET, f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var ghast = (PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(VEHICLE);
            ghast.hasBodyArmor = harness;
            ghast.staysStill = still;
            f.player.compensatedEntities.getEntity(TARGET).clientPhysicalYaw = 90;
            float before = ghast.interpYaw;
            f.rideTick();
            assertEquals(yaw, ghast.interpYaw - before, 1.0E-4);
        }
    }

    /** InterpolationHandler#interpolate adds each turn of the rider to its target, which the last step reaches. */
    @Test
    void aHappyGhastKeepsItsRidersTurnsThroughAnInterpolation() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.addEntity(VEHICLE, "minecraft:happy_ghast", STANDING);
            f.addRemotePlayer(TARGET, STANDING.add(0, 4, 0), GameMode.SURVIVAL);
            f.setPassengers(VEHICLE, List.of(TARGET, f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var ghast = (PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(VEHICLE);
            ghast.hasBodyArmor = true;
            f.player.compensatedEntities.getEntity(TARGET).clientPhysicalYaw = 90;
            ghast.packetYaw = ghast.interpYaw = 0;
            ghast.steps = 2;
            f.rideTick();
            assertEquals(7.2F, ghast.interpYaw, 1.0E-4);
            f.rideTick();
            assertEquals(7.2F + 82.8F * 0.08F, ghast.interpYaw, 1.0E-4);
        }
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
            Vec3 seat = entities.seatCandidates(entities.getSelf().getRiding()).getFirst();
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
        for (double away : new double[] {0.0, 2.0}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                mountStand(f, STANDING.add(0, 0, 2.5));
                PlatformPlayer world = Mockito.mock(PlatformPlayer.class);
                Mockito.when(world.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                f.player.platformPlayer = world;
                var entities = f.player.compensatedEntities;
                Vec3 seat = entities.seatCandidates(entities.getSelf().getRiding()).getFirst();
                rejectRideTick(f);

                dismount(f, STAND, seat.add(away, 0, 0));
                assertEquals(away != 0.0, f.player.getSetbackTeleportUtil().isPendingSetback(), "away " + away);
                f.pongThrough(f.player.lastTransactionSent.get());
                assertFalse(entities.getSelf().inVehicle());
                if (away == 0.0) {
                    assertEquals(
                            List.of(seat),
                            f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
                }
            }
        }
    }

    /** A passenger list without the player, whose teleport the client answers from {@code held} ahead of its pong. */
    private static void dismount(JavaTickFixture f, int vehicle, Vec3 held) {
        var packet = new ClientboundSetPassengers(vehicle, List.of());
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        int answered = 0;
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
            answered++;
        }
        assertEquals(1, answered, "the dismount wrote no teleport");
    }

    /** ClientLevel#tickNonPassenger interpolates the vehicle in a tick whose end the timer rejects as in any other. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, armor_stand", "V_26_2, armor_stand", "V_26_3, armor_stand",
        "V_1_21_11, minecart", "V_26_2, minecart", "V_26_3, minecart",
        "V_1_21_11, horse", "V_26_2, horse", "V_26_3, horse",
        "V_1_21_11, bat", "V_26_2, bat", "V_26_3, bat"
    })
    void aRejectedRideTickTakesTheVehiclesInterpolationStep(ClientVersion version, String type) throws Exception {
        List<List<Vec3>> accepted = ridePath(version, type, -1, null);
        assertTrue(accepted.stream().distinct().count() > 3, "the vehicle moves in steps: " + accepted);
        for (int rejected = 0; rejected < 3; rejected++) {
            assertEquals(accepted, ridePath(version, type, rejected, null), "rejected tick " + rejected);
        }
    }

    private static List<List<Vec3>> ridePath(
            ClientVersion version, String type, int rejected, Consumer<JavaTickFixture> before) throws Exception {
        return ridePath(version, type, rejected, before, null);
    }

    /**
     * The rider's attack origins as its vehicle follows a sync three blocks along X: before the first tick after it, and
     * after each of five. The timer rejects the end of tick {@code rejected}, after which {@code then} may end the ride.
     */
    private static List<List<Vec3>> ridePath(
            ClientVersion version,
            String type,
            int rejected,
            Consumer<JavaTickFixture> before,
            Consumer<JavaTickFixture> then)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mount(f, VEHICLE, EntityTypes.defaults().byKey("minecraft:" + type).id(), DISPLAY_AT.add(0, 20.0, 0));
            // Bat#tick hangs a resting bat from the block above it after each interpolation step.
            f.player.compensatedEntities.getEntity(VEHICLE).batResting = type.equals("bat");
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

    /** No server position ends the way of a bullet beside the cart: rejected ticks in a row move it once. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void rejectedTicksInARowMoveABulletBesideTheCartOnce(ClientVersion version) throws Exception {
        for (int rejected = 1; rejected <= 3; rejected++) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                mount(f, VEHICLE, EntityTypeIds.MINECART, DISPLAY_AT.add(0, 0, 5));
                f.addEntity(UPPER_STAND, "minecraft:shulker_bullet", DISPLAY_AT.add(5, 0, 0));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.entityMotion(UPPER_STAND, new Vec3(0, 0, 0.25));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.rideTick();
                PacketEntity bullet = f.player.compensatedEntities.getEntity(UPPER_STAND);
                double z = bullet.clientPhysicalPosition.z;
                for (int tick = 0; tick < rejected; tick++) rejectRideTick(f);
                assertEquals(z + 0.25, bullet.clientPhysicalPosition.z, 1.0E-9, rejected + " rejected");
            }
        }
    }

    /** A vehicle that follows the server ends on the last position the client answered after three steps. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void tenRejectedTicksMoveTheRiderAsTenAcceptedOnes(ClientVersion version) throws Exception {
        List<List<Vec3>> accepted = tenTicks(version, false);
        assertEquals(accepted, tenTicks(version, true));
        assertEquals(accepted.getFirst().getFirst().x + 3.0, accepted.get(3).getFirst().x, 1.0E-6);
        assertEquals(accepted.get(3), accepted.getLast());
    }

    private static List<List<Vec3>> tenTicks(ClientVersion version, boolean rejected) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            mount(f, VEHICLE, EntityTypeIds.ARMOR_STAND, DISPLAY_AT.add(0, 20.0, 0));
            for (int tick = 0; tick < 4; tick++) f.rideTick();
            place(f, VEHICLE, DISPLAY_AT.add(3.0, 0, 0), true);
            List<List<Vec3>> origins = new ArrayList<>(List.of(origins(f)));
            for (int tick = 0; tick < 10; tick++) {
                if (rejected) rejectRideTick(f);
                else f.rideTick();
                origins.add(origins(f));
            }
            return origins;
        }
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
            assertEquals(vehicle.x, f.player.x, 1.0E-9);
            assertEquals(vehicle.y, f.player.y, 1.0E-9, "the answer places the vehicle");
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            List<Vec3> origins = f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins();
            assertEquals(1, origins.size(), "one position: " + origins);
            assertEquals(seat.x, origins.get(0).x, 1.0E-6);
            assertEquals(seat.y, origins.get(0).y, 1.0E-6);
            assertEquals(seat.z, origins.get(0).z, 1.0E-6);
        }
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

    /** Stands the player at {@link #STANDING}, adds the target at {@code target}, and mounts the player on a stand. */
    private static void mountStand(JavaTickFixture f, Vec3 target) throws Exception {
        mount(f, STAND, EntityTypeIds.ARMOR_STAND, target);
    }

    private static void mount(JavaTickFixture f, int vehicle, int type, Vec3 target) throws Exception {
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
    private static Vec3 seatOnMarker(JavaTickFixture f, List<Integer> others) throws Exception {
        f.trackDisplays(false);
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
    private static List<Vec3> origins(JavaTickFixture f) {
        return List.copyOf(f.player.checkManager.getCheck(PlayerReach.class).getAttackOrigins());
    }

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
}
