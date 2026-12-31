package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Entity#turn ends every mouse turn of a boat rider with AbstractBoat#clampRotation against the boat's yaw, which the
 * boat's own tick changes only after Minecraft#tick sent the use_item, so a use_item carries a yaw that clampRotation
 * returns for the boat's yaw at the last tick end, or the yaw the client last sent.
 */
class BadPacketsJBoatUseYawTest {
    private static final int BOAT = 100;
    private static final int DRIVER = 101;
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final float PITCH = 19.679043f;
    private static final int FAR_X = 88;
    private static final Vec3 DRIFT = new Vec3(0.01, 0.0, 0.0);

    @Test
    void useYawsPastTheClampOfADrivenBoatFlag() throws Exception {
        try (var f = new JavaTickFixture()) {
            ride(f, 0.0F, false);
            BadPacketsJ check = f.player.checkManager.getListener(BadPacketsJ.class);
            rot(f, 105.0F);
            moveBoat(f, 0.0F);
            f.tickEnd();
            int uses = 0;
            for (float yaw : new float[] {120.0F, 150.0F, 179.0F, -150.0F}) {
                assertNotEquals(yaw, f.player.xRot);
                use(f, yaw);
                uses++;
                assertEquals(uses, check.getViolations(), "use yaw " + yaw);
                rot(f, clampRotation(yaw, 0.0F));
                moveBoat(f, 0.0F);
                f.tickEnd();
            }
            assertEquals(uses, check.getViolations());
        }
    }

    /** AbstractBoat#controlBoat's deltaRotation while a turn key is held and as friction slows it after release. */
    @Test
    void aDriverUsesItemsThroughATurn() throws Exception {
        var left = new ServerboundPlayerInput(false, false, true, false, false, false, false);
        var released = new ServerboundPlayerInput(false, false, false, false, false, false, false);
        try (var f = new JavaTickFixture()) {
            float boatYaw = -66.75605F;
            ride(f, boatYaw, false);
            BadPacketsJ check = f.player.checkManager.getListener(BadPacketsJ.class);
            float friction = 0.0F;
            for (int i = 0; i < 9; i++) friction += 0.6F;
            friction /= 9;
            float deltaRotation = 0.0F;
            float yaw = -71.855606F;
            int clamped = 0;
            for (int tick = 0; tick < 16; tick++) {
                if (tick == 0) f.input(left);
                if (tick == 4) f.input(released);
                if (tick > 0) {
                    // A mouse turn ends in Entity#turn's clampRotation against the boat's yaw before this tick.
                    float looked = clampRotation(yaw + 20.0F, boatYaw);
                    if (looked != yaw + 20.0F) clamped++;
                    yaw = looked;
                    use(f, yaw);
                }
                deltaRotation *= friction;
                if (tick > 0 && tick <= 4) deltaRotation--;
                boatYaw += deltaRotation;
                yaw = clampRotation(yaw + deltaRotation, boatYaw);
                rot(f, yaw);
                moveBoat(f, boatYaw);
                f.tickEnd();
            }
            assertTrue(clamped > 0);
            assertEquals(0, check.getViolations());
        }
    }

    /**
     * ClientPacketListener#handleTeleportEntity interpolates a ticking boat within 64 blocks: for three ticks
     * Entity#commonTick runs LinearInterpolationHandler#interpolate before AbstractBoat#controlBoat turns the boat.
     */
    @Test
    void aDriverUsesItemsWhileItsTeleportedBoatInterpolates() throws Exception {
        assertEquals(0, useItemsThroughATeleport(false));
    }

    /** The ping after a teleport bundle can reach the client after its next tick. */
    @Test
    void aDriverUsesItemsAfterItsStillBoatInterpolatesOntoTheTargetBeforeTheNextPing() throws Exception {
        assertEquals(0, useItemsAfterAStillBoatIsTeleported(true));
    }

    /**
     * Steers left on stone, releases the keys and has the server teleport the turning boat 5 blocks and 150 degrees
     * round; the boat does not move itself, and the rider uses an item every tick for a second. The ping the server
     * sends after the teleport is answered after the first tick when {@code trailingPong}. Returns BadPacketsJ's
     * violations.
     */
    private static double useItemsAfterAStillBoatIsTeleported(boolean trailingPong) throws Exception {
        try (var f = new JavaTickFixture()) {
            ride(f, 0.0F, false);
            BadPacketsJ check = f.player.checkManager.getListener(BadPacketsJ.class);
            float friction = stoneFriction();
            float deltaRotation = 0.0F;
            float boatYaw = 0.0F;
            float yaw = 0.0F;
            for (int tick = 0; tick < 6; tick++) {
                if (tick == 0) f.input(new ServerboundPlayerInput(false, false, true, false, false, false, false));
                if (tick == 4) f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
                deltaRotation *= friction;
                if (tick > 0 && tick <= 4) deltaRotation--;
                boatYaw += deltaRotation;
                yaw = clampRotation(yaw + deltaRotation, boatYaw);
                rot(f, yaw);
                moveBoat(f, boatYaw);
                f.tickEnd();
            }
            Vec3 target = new Vec3(SEAT.x, SEAT.y, SEAT.z + 5.0);
            float targetYaw = boatYaw + 150.0F;
            teleportBoat(f, target, targetYaw);
            int bundlePing = f.player.lastTransactionSent.get();
            int nextPing = f.player.sendTransactionAndGetId();
            f.pongThrough(trailingPong ? bundlePing : nextPing);
            Vec3 boat = SEAT;
            Vec3 lastStep = boat;
            float lastStepYaw = boatYaw;
            int steps = 3;
            int clamped = 0;
            for (int tick = 0; tick < 20; tick++) {
                if (steps > 0) {
                    // AbstractInterpolationHandler#interpolate carries the boat's own turn into the target.
                    targetYaw += boatYaw - lastStepYaw;
                    boat = boat.lerp(target, 1.0 / steps);
                    boatYaw = rotLerp(1.0 / steps, boatYaw, targetYaw);
                    lastStep = boat;
                    lastStepYaw = boatYaw;
                    steps--;
                }
                use(f, yaw);
                deltaRotation *= friction;
                boatYaw += deltaRotation;
                float turned = yaw + deltaRotation;
                yaw = clampRotation(turned, boatYaw);
                if (yaw != turned) clamped++;
                rot(f, yaw);
                moveBoat(f, new Vec3d(boat.x, boat.y, boat.z), boatYaw);
                f.tickEnd();
                if (tick == 0) f.pongThrough(nextPing);
            }
            assertEquals(target, lastStep);
            assertEquals(deltaRotation, f.player.boatData.deltaRotation);
            assertEquals(boatYaw, riding(f).clientPhysicalYaw);
            assertTrue(clamped > 0);
            return check.getViolations();
        }
    }

    /**
     * Steers left on stone, has the server teleport the boat 150 degrees round, past 64 blocks when {@code far}, and
     * uses an item every tick after, the rider's yaw held 105 degrees from the boat by clampRotation. The boat drifts
     * {@link #DRIFT} a tick from the teleport on. Returns BadPacketsJ's violations.
     */
    private static double useItemsThroughATeleport(boolean far) throws Exception {
        try (var f = new JavaTickFixture()) {
            layFarFloor(f);
            ride(f, 0.0F, false);
            BadPacketsJ check = f.player.checkManager.getListener(BadPacketsJ.class);
            float friction = stoneFriction();
            float deltaRotation = 0.0F;
            float boatYaw = 0.0F;
            float yaw = 0.0F;
            for (int tick = 0; tick < 6; tick++) {
                if (tick == 0) f.input(new ServerboundPlayerInput(false, false, true, false, false, false, false));
                deltaRotation *= friction;
                if (tick > 0) deltaRotation--;
                boatYaw += deltaRotation;
                yaw = clampRotation(yaw + deltaRotation, boatYaw);
                rot(f, yaw);
                moveBoat(f, boatYaw);
                f.tickEnd();
            }
            Vec3 target = far ? new Vec3(FAR_X + 0.5, SEAT.y, SEAT.z) : new Vec3(SEAT.x, SEAT.y, SEAT.z + 5.0);
            float targetYaw = boatYaw + 150.0F;
            teleportBoat(f, target, targetYaw);
            Vec3 boat = far ? target : SEAT;
            if (far) {
                boatYaw = targetYaw;
                yaw = clampRotation(yaw + deltaRotation, boatYaw);
                moveBoat(f, new Vec3d(boat.x, boat.y, boat.z), boatYaw);
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            int steps = far ? 0 : 3;
            Vec3 lastStep = boat;
            float lastStepYaw = boatYaw;
            int clamped = 0;
            for (int tick = 0; tick < 5; tick++) {
                if (steps > 0) {
                    // AbstractInterpolationHandler#interpolate carries the boat's own move and turn into the target.
                    Vec3 moved = boat.subtract(lastStep);
                    if (moved.lengthSqr() > 1.0E-5F) target = target.add(moved);
                    targetYaw += boatYaw - lastStepYaw;
                    boat = boat.lerp(target, 1.0 / steps);
                    boatYaw = rotLerp(1.0 / steps, boatYaw, targetYaw);
                    lastStep = boat;
                    lastStepYaw = boatYaw;
                    steps--;
                }
                use(f, yaw);
                deltaRotation *= friction;
                deltaRotation--;
                boatYaw += deltaRotation;
                float turned = yaw + deltaRotation;
                yaw = clampRotation(turned, boatYaw);
                if (yaw != turned) clamped++;
                boat = boat.add(DRIFT);
                rot(f, yaw);
                moveBoat(f, new Vec3d(boat.x, boat.y, boat.z), boatYaw);
                f.tickEnd();
            }
            assertTrue(clamped > 0);
            return check.getViolations();
        }
    }

    // Stone around FAR_X, more than 64 blocks from SEAT, in the chunks that hold it.
    private static void layFarFloor(JavaTickFixture f) {
        for (int chunkZ = -1; chunkZ <= 0; chunkZ++) {
            f.player.compensatedWorld.ensureValidationChunkLoaded(FAR_X >> 4, chunkZ);
        }
        for (int x = FAR_X - 6; x <= FAR_X + 6; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    // AbstractBoat#getGroundFriction averages the friction of the nine stone blocks under the boat.
    private static float stoneFriction() {
        float friction = 0.0F;
        for (int i = 0; i < 9; i++) friction += 0.6F;
        return friction / 9;
    }

    private static void teleportBoat(JavaTickFixture f, Vec3 target, float yaw) {
        var packet = new ClientboundTeleportEntity(
                BOAT, new Vec3d(target.x, target.y, target.z), Vec3d.ZERO, yaw, 0, Set.of(), true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void ride(JavaTickFixture f, float boatYaw, boolean passenger) {
        f.place(SEAT, Vec3.ZERO);
        Vec3d seat = new Vec3d(SEAT.x, SEAT.y, SEAT.z);
        send(
                f,
                ClientboundPackets.ADD_ENTITY,
                new ClientboundAddEntity(BOAT, "minecraft:oak_boat", seat, boatYaw, 0, 0));
        if (passenger) {
            send(f, ClientboundPackets.ADD_ENTITY, new ClientboundAddEntity(DRIVER, "minecraft:zombie", seat, 0, 0, 0));
            f.setPassengers(BOAT, List.of(DRIVER, f.player.entityID));
        } else {
            f.setPassengers(BOAT, List.of(f.player.entityID));
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntity boat = riding(f);
        assertEquals(BOAT, boat.getEntityId());
        assertEquals(passenger, boat.passengers.get(0) != f.player.compensatedEntities.getSelf());
    }

    private static PacketEntity riding(JavaTickFixture f) {
        return f.player.compensatedEntities.getSelf().getRiding();
    }

    private static void use(JavaTickFixture f, float yaw) {
        var packet = new ServerboundUseItem(Hand.MAIN_HAND, 0, yaw, PITCH);
        f.listener.onUseItem(f.event(ServerboundPackets.USE_ITEM, packet), f.player, packet);
    }

    private static void rot(JavaTickFixture f, float yaw) {
        var packet = new ServerboundMovePlayer(0, 0, 0, yaw, PITCH, f.player.onGround, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
    }

    private static void moveBoat(JavaTickFixture f, float boatYaw) {
        moveBoat(f, new Vec3d(SEAT.x, SEAT.y, SEAT.z), boatYaw);
    }

    private static void moveBoat(JavaTickFixture f, Vec3d position, float boatYaw) {
        var packet = new ServerboundMoveVehicle(position, boatYaw, 0, true, true);
        f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, packet), f.player, packet);
    }

    private static <T extends ClientboundPacket> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        var replication = f.player.packetEntityReplication;
        if (packet instanceof ClientboundAddEntity add) {
            replication.onAddEntity((PacketSendEvent<ClientboundAddEntity>) event, f.player, add);
        } else {
            replication.onMoveEntity(
                    (PacketSendEvent<ClientboundMoveEntity>) event, f.player, (ClientboundMoveEntity) packet);
        }
        event.tasksAfter().forEach(Runnable::run);
    }

    // LinearInterpolationHandler#doInterpolate's yaw: Mth#rotLerp in doubles, cast to float.
    private static float rotLerp(double alpha, float from, float to) {
        double delta = ((double) to - from) % 360.0;
        if (delta >= 180.0) delta -= 360.0;
        if (delta < -180.0) delta += 360.0;
        return (float) (from + alpha * delta);
    }

    // AbstractBoat#clampRotation's yaw for a player passenger, in Mth's float operations.
    private static float clampRotation(float yaw, float boatYaw) {
        float delta = wrapDegrees(yaw - boatYaw);
        float target = delta < -105.0F ? -105.0F : Math.min(delta, 105.0F);
        return yaw + target - delta;
    }

    private static float wrapDegrees(float degrees) {
        float delta = degrees % 360.0F;
        if (delta >= 180.0F) delta -= 360.0F;
        if (delta < -180.0F) delta += 360.0F;
        return delta;
    }
}
