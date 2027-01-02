package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsC;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsR;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import ac.cult.blocksim.data.BlockIds;

/**
 * LocalPlayer#sendChanges sends a passenger's Rot every tick, changed or not, and a ServerboundMoveVehiclePacket only
 * when the root vehicle is Entity#isLocalInstanceAuthoritative, which needs a controlling passenger that is the local
 * player. A pig is controlled only by a rider holding a carrot on a stick, so an idle rider sends nothing else.
 */
class VehiclePassengerChecksTest {
    private static final int VEHICLE = 100;
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y + 1, 0.5);
    private static final List<String> FACINGS = List.of("north", "south", "west", "east");

    /** The saddle's Equippable admits only can_equip_saddle, which holds no llama, so Mob#isSaddled stays false. */
    @Test
    void aRiderOfALlamaWearingASaddleSendsOnlyItsRot() throws Exception {
        assertEquals(0, ridesSendingOnlyRot(EntityTypeIds.LLAMA));
    }

    /** ClientLevel#tickPassenger never reaches LocalPlayer#tick below a root in a chunk the client has not loaded. */
    @Test
    void aPassengerWhoseVehicleLeftTheLoadedChunksOwesNoPosition() throws Exception {
        assertEquals(0, silentRide(new Vec3(2000.5D, FLOOR_Y, .5D)));
        assertEquals(1, silentRide(SEAT));
    }

    private static double silentRide(Vec3 vehicle) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(SEAT, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, vehicle, 0, 0, 0);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);
            return check.violations;
        }
    }

    private static double ridesSendingOnlyRot(int mount) throws Exception {
        try (var f = ride(mount)) {
            f.player.compensatedEntities.updateEntityEquipment(
                    VEHICLE,
                    List.of(new InventoryPackets.EquipmentEntry(
                            EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1))));
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            for (int tick = 0; tick < 21; tick++) passengerTick(f, check, false);
            pongAfterTwoSeconds(f, check);
            return check.violations;
        }
    }

    @Test
    void aFrozenPlayerAtTickRateOneThatStopsSendingPositionsIsStillFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(SEAT.x, FLOOR_Y, SEAT.z), Vec3.ZERO);
            BadPacketsR check = enabled(f, BadPacketsR.class);
            tickRate(f, 1F);
            f.player.packetStateData.serverTicksFrozen = true;
            pong(f, check);
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(1, check.violations);
        }
    }

    @Test
    void aPositionIsDueOnlyAfterTheReminderRunsOnTheOwnCamera() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(SEAT.x, FLOOR_Y, SEAT.z), Vec3.ZERO);
            f.addRemotePlayer(VEHICLE, new Vec3(3.5D, FLOOR_Y, 3.5D), GameMode.SURVIVAL);
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            camera(f, VEHICLE);
            for (int tick = 0; tick < 41; tick++) f.tickEnd();
            pong(f, check);
            camera(f, f.player.entityID);
            assertTrue(f.player.cameraEntity.isSelf());
            f.tickEnd();
            pongAfterTwoSeconds(f, check);
            assertEquals(0, check.violations);

            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);
            assertEquals(1, check.violations);
        }
    }

    @Test
    void aTeleportedClientAnsweringOnlyWithAcceptancesIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(SEAT.x, FLOOR_Y, SEAT.z), Vec3.ZERO);
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            var accept = acceptance(f, teleport(f, new Vec3(SEAT.x + 3, FLOOR_Y, SEAT.z)));
            assertFalse(accept.isCancelled(), "the acceptance did not answer the teleport");
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(0, check.violations);
        }
    }

    @Test
    void aRepeatedAcceptanceIsNotAnotherPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(new Vec3(SEAT.x, FLOOR_Y, SEAT.z), Vec3.ZERO);
            BadPacketsR check = enabled(f, BadPacketsR.class);
            int id = teleport(f, new Vec3(SEAT.x + 3, FLOOR_Y, SEAT.z));
            assertFalse(acceptance(f, id).isCancelled(), "the acceptance did not answer the teleport");
            pongAfterTwoSeconds(f, check);
            assertTrue(acceptance(f, id).isCancelled(), "a repeated acceptance answered the teleport again");
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(1, check.violations);
        }
    }

    @Test
    void aSleeperRestingOnTheBedsTopStillSendsItsPosition() throws Exception {
        try (var f = sleeping()) {
            var route = moveRoute();
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            var rest = positionEvent(f, FLOOR_Y + 0.5625);
            route.dispatch(rest, f.player);
            assertFalse(rest.isCancelled(), "the resting sleeper's position was cancelled");
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(0, check.violations);
        }
    }

    @Test
    void aSleeperBelowTheBedsTopIsStillCancelled() throws Exception {
        try (var f = sleeping()) {
            var route = moveRoute();
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            var below = positionEvent(f, FLOOR_Y + 0.5);
            route.dispatch(below, f.player);
            assertTrue(below.isCancelled(), "a sleeper below the bed was taken");
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(1, check.violations);
        }
    }

    @Test
    void aSleeperRestingOnAStrawBedsPillowStillSendsItsPosition() throws Exception {
        for (String facing : FACINGS) {
            try (var f = sleepingOnStraw(facing)) {
                var route = moveRoute();
                var rest = positionEvent(f, FLOOR_Y + 0.3125);
                route.dispatch(rest, f.player);
                assertFalse(rest.isCancelled(), "the resting sleeper's position was cancelled, facing " + facing);
            }
        }
    }

    @Test
    void aBoatPassengerAnsweringATeleportStillOwesTheVehicle() throws Exception {
        try (var f = ride(EntityTypeIds.OAK_BOAT)) {
            BadPacketsR check = enabled(f, BadPacketsR.class);
            pong(f, check);
            var accept = acceptance(f, teleport(f, new Vec3(SEAT.x + 3, FLOOR_Y, SEAT.z)), SEAT);
            assertFalse(accept.isCancelled(), "the acceptance did not answer the teleport");
            for (int tick = 0; tick < 21; tick++) f.tickEnd();
            pongAfterTwoSeconds(f, check);

            assertEquals(1, check.violations);
        }
    }

    /** A sleeper in a red bed's head on the floor, at LivingEntity#setPosToBed's position. */
    private static JavaTickFixture sleeping() throws Exception {
        var registry = DataTables.defaults().registry();
        int head = registry.with(registry.block("minecraft:red_bed").defaultState(), "part", "head");
        return sleepingIn(head, FLOOR_Y + 0.6875);
    }

    /** A 26.3 sleeper in a straw bed's head on the floor, at LivingEntity#setPosToBed's position. */
    private static JavaTickFixture sleepingOnStraw(String facing) throws Exception {
        var registry = DataTables.defaults().registry();
        int head = registry.with(registry.with(BlockIds.STRAW_BED.defaultState(), "part", "head"), "facing", facing);
        return sleepingIn(head, FLOOR_Y + 0.375);
    }

    private static JavaTickFixture sleepingIn(int head, double y) throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), head);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 bed = new Vec3(SEAT.x, y, SEAT.z);
        f.place(bed, Vec3.ZERO);
        f.player.isInBed = true;
        f.player.bedPosition = bed;
        return f;
    }

    private static void tickEnd(JavaTickFixture f, BadPacketsC check) {
        var opaque = ServerboundPackets.CLIENT_TICK_END.opaqueValue();
        check.onClientTickEnd(f.event(ServerboundPackets.CLIENT_TICK_END, opaque), f.player, opaque);
    }

    private static PacketDispatcher.ReceiveRoute<ServerboundPacket> moveRoute() {
        var dispatcher = new PacketDispatcher(
                CultAPI.INSTANCE.getNetworkManager().dispatcher().runtime());
        dispatcher.register(PacketManager::registerListeners);
        return dispatcher.get(ServerboundPackets.MOVE_PLAYER).receive();
    }

    private static PacketReceiveEvent<ServerboundMovePlayer> positionEvent(JavaTickFixture f, double y) {
        var packet =
                new ServerboundMovePlayer(SEAT.x, y, SEAT.z, f.player.xRot, f.player.yRot, true, false, true, false);
        return f.event(ServerboundPackets.MOVE_PLAYER, packet);
    }

    private static JavaTickFixture ride(int type) throws Exception {
        var f = new JavaTickFixture();
        f.place(SEAT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(VEHICLE, type, SEAT, 0, 0, 0);
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        return f;
    }

    private static void camera(JavaTickFixture f, int entity) {
        f.player.cameraEntity.onSetCamera(entity);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static <T extends ac.cult.cultac.checks.Check> T enabled(JavaTickFixture f, Class<T> type) {
        f.player.setExperimentalChecks(true);
        T check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        return check;
    }

    /**
     * One ridden client tick as BadPacketsR sees it: the passenger Rot, the vehicle's move when it controls it, and the
     * tick end.
     */
    private static void passengerTick(JavaTickFixture f, BadPacketsR check, boolean echoVehicle) {
        var rot =
                new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, f.player.onGround, false, false, true);
        check.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        if (echoVehicle) {
            var move = new ServerboundMoveVehicle(
                    new Vec3d(SEAT.x, SEAT.y, SEAT.z), f.player.xRot, f.player.yRot, f.player.onGround, true);
            check.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, move), f.player, move);
        }
        f.tickEnd();
    }

    /** A server teleport to {@code target} whose ping the client has answered; returns its ID. */
    private static int teleport(JavaTickFixture f, Vec3 target) {
        int id = 7;
        int transaction = f.player.sendTrailingTransaction();
        f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(target, Vec3.ZERO, transaction, new RelativeFlag(0), false, id, 0, 0, 0, 0);
        f.pongThrough(transaction);
        return id;
    }

    /** ClientPacketListener#handleMovePlayer's 26.3 answer, carrying the client's position after the teleport. */
    private static PacketReceiveEvent<ServerboundAcceptTeleportation> acceptance(JavaTickFixture f, int id) {
        return acceptance(f, id, new Vec3(SEAT.x + 3, FLOOR_Y, SEAT.z));
    }

    /** The acceptance of a client at {@code at}; ClientPacketListener#handleMovePlayer leaves a passenger seated. */
    private static PacketReceiveEvent<ServerboundAcceptTeleportation> acceptance(JavaTickFixture f, int id, Vec3 at) {
        var event = acceptanceEvent(f, id, at);
        new PacketServerTeleport().onAcceptTeleportation(event, f.player, event.getPacket());
        f.listener.onAcceptTeleportation(event, f.player, event.getPacket());
        return event;
    }

    private static PacketReceiveEvent<ServerboundAcceptTeleportation> acceptanceEvent(
            JavaTickFixture f, int id, Vec3 at) {
        var packet = new ServerboundAcceptTeleportation(id, new Vec3d(at.x, at.y, at.z), 0, 0);
        return f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
    }

    /** The first pong after more than two seconds without a position, which BadPacketsR judges. */
    private static void pongAfterTwoSeconds(JavaTickFixture f, BadPacketsR check) throws Exception {
        pongAfter(f, check, 5_000_000_000L);
    }

    /** A pong {@code nanos} after the start of BadPacketsR's window. */
    private static void pongAfter(JavaTickFixture f, BadPacketsR check, long nanos) throws Exception {
        long clock = System.nanoTime() - nanos;
        JavaTickFixture.setField(BadPacketsR.class, check, "clock", clock);
        JavaTickFixture.setField(BadPacketsR.class, check, "lastTransTime", 0L);
        pong(f, check);
    }

    /** A ClientboundTickingState the client has acknowledged. */
    private static void tickRate(JavaTickFixture f, float rate) {
        f.player.itemUseBurst.tickRateSent(rate);
        f.player.packetStateData.serverTickRate = rate;
    }

    private static void pong(JavaTickFixture f, BadPacketsR check) {
        var packet = new ServerboundPong(17);
        var event = f.event(ServerboundPackets.PONG, packet);
        event.setAcceptedTransactionResponse(true);
        check.onPong(event, f.player, packet);
    }
}
