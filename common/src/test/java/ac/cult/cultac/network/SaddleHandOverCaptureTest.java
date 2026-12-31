package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A rider saddles, through the mount screen's hotbar-key swap, the tamed donkey it sits on while the server walks it.
 * ServerboundMoveVehiclePacket#fromEntity sends Entity#getClientPositionAndRotation, the interpolation target while the
 * server path is still being followed, and AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas carries the
 * root's own travel into that target on the next tick. The donkey hand-overs replay a captured 26.3 session, shifted
 * onto the fixture floor.
 */
class SaddleHandOverCaptureTest {
    private static final int DONKEY = 100;
    private static final double OX = 128;
    private static final double OZ = 172;
    private static final float RIDER_YAW = -95.82344F;
    private static final float RIDER_PITCH = -11.1829F;
    private static final float SEATED_PITCH = -5.59145F;
    private static final double FALL = -0.0783739241897089;
    private static final int WINDOW = 4;
    private static final int HOTBAR_0 = 2 + 27;

    @Test
    void saddlingTwoTicksIntoAStep() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            int tick = mount(f, "minecraft:donkey", 30, 127.56587608531851, 172.2691780113773, 297.00494F, -40F);
            tick = walk(f, tick, 33, 361, 184, null, 0F, null);
            tick = walk(f, tick, 36, 362, 184, null, 0F, null);
            tick = walk(f, tick, 39, 362, 185, null, 0F, null);
            tick = walk(
                    f, tick, 42, 280, 280, -36.5625F, -40.78125F, new double[] {0.011475309772325026, 0.013550631752426323});
            walk(f, tick, 45, 245, 321, -36.5625F, 0F, new double[] {0.010681804309345067, 0.014466214978941627});
            swapSaddleIn(f);
            move(f, 127.958984375, 172.551025390625, -36.5625F, 0F, true);
            equipSaddle(f);
            move(f, 127.96966617930934, 172.56549160560394, RIDER_YAW, 21.59605F, true);
            move(f, 127.97868286265292, 172.57770277104638, RIDER_YAW, SEATED_PITCH, true);
            stop(f, 81, 109);
            move(f, 127.97868286265292, 172.57770277104638, RIDER_YAW, SEATED_PITCH, false);
            for (int i = 0; i < 3; i++) {
                move(f, 127.97868286265292, 172.57770277104638, RIDER_YAW, SEATED_PITCH, true);
            }

            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    @Test
    void saddlingOnTheTickAStepArrives() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            int tick = mount(f, "minecraft:donkey", 114, 128.1372353279964, 173.73488110529934, 6.126457F, 0F);
            tick = walk(f, tick, 117, -20, 385, null, 0F, new double[] {-9.155832265153041E-4, 0.0175181590673259});
            tick = walk(
                    f, tick, 120, -11, 402, 2.8125F, 0F, new double[] {-4.883110541414881E-4, 0.017945431239699605});
            tick = walk(f, tick, 123, -12, 405, null, 0F, null);
            tick = walk(f, tick, 126, -12, 405, null, 0F, null);
            tick = walk(f, tick, 129, -12, 405, null, 0F, null);
            tick = walk(f, tick, 132, -13, 405, null, 0F, null);
            tick = walk(f, tick, 135, -13, 406, null, 0F, null);
            tick = walk(f, tick, 138, -13, 405, 4.21875F, 0F, null);
            tick = walk(f, tick, 141, -14, 405, null, 0F, null);
            walk(f, tick, 144, -15, 405, null, 0F, null);
            swapSaddleIn(f);
            move(f, 128.104248046875, 174.71826171875, 4.21875F, 0F, true);
            equipSaddle(f);
            move(f, 128.104248046875, 174.733529028073, RIDER_YAW, SEATED_PITCH, true);
            move(f, 128.104248046875, 174.74641641017507, RIDER_YAW, SEATED_PITCH, true);
            stop(f, 0, 115);
            move(f, 128.104248046875, 174.74641641017507, RIDER_YAW, SEATED_PITCH, false);
            for (int i = 0; i < 3; i++) {
                move(f, 128.104248046875, 174.74641641017507, RIDER_YAW, SEATED_PITCH, true);
            }

            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** Seats the rider on the horse at an entity_position_sync and rides until {@code syncTick + 1}. */
    private static int mount(
            JavaTickFixture f, String type, int syncTick, double x, double z, float yaw, float pitch) {
        Vec3d spawn = new Vec3d(x - OX, FLOOR_Y, z - OZ);
        f.place(new Vec3(spawn.x(), spawn.y() + 1, spawn.z()), Vec3.ZERO);
        send(f, ClientboundPackets.ADD_ENTITY, new ClientboundAddEntity(DONKEY, type, spawn, yaw, pitch, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.updateEntityMetadata(
                DONKEY, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.setPassengers(DONKEY, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        openMountScreen(f);
        f.player.xRot = RIDER_YAW;
        f.player.yRot = RIDER_PITCH;
        for (int tick = 0; tick < 20; tick++) f.rideTick();
        return syncTick + 1;
    }

    /** Rides uncontrolled until {@code at}, then delivers that tick's set_entity_motion and stepped move_entity. */
    private static int walk(
            JavaTickFixture f, int tick, int at, int dx, int dz, Float yaw, float pitch, double[] motion) {
        for (; tick < at; tick++) f.rideTick();
        if (motion != null) {
            send(
                    f,
                    ClientboundPackets.ENTITY_MOTION,
                    new ClientboundEntityMotion(DONKEY, new Vec3d(motion[0], FALL, motion[1])));
        }
        moveEntity(f, dx, dz, yaw == null ? 0F : yaw, pitch, yaw != null);
        return tick;
    }

    private static void stop(JavaTickFixture f, int dx, int dz) {
        send(f, ClientboundPackets.ENTITY_MOTION, new ClientboundEntityMotion(DONKEY, new Vec3d(0, 0, 0)));
        moveEntity(f, dx, dz, -97.03125F, -5.625F, true);
    }

    private static void moveEntity(JavaTickFixture f, int dx, int dz, float yaw, float pitch, boolean hasRotation) {
        send(
                f,
                ClientboundPackets.MOVE_ENTITY,
                new ClientboundMoveEntity(
                        DONKEY,
                        new EntityDelta.Stepped(List.of(new EntityDelta.Step((short) dx, (short) 0, (short) dz, 3))),
                        yaw,
                        pitch,
                        true,
                        true,
                        hasRotation));
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** One LocalPlayer#tick of the rider: its Rot packet, then the root's ServerboundMoveVehiclePacket. */
    private static void move(JavaTickFixture f, double x, double z, float yaw, float pitch, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, RIDER_YAW, RIDER_PITCH, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var vehicle = new ServerboundMoveVehicle(new Vec3d(x - OX, FLOOR_Y, z - OZ), yaw, pitch, onGround, true);
        f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, vehicle), f.player, vehicle);
        f.tickEnd();
    }

    private static void openMountScreen(JavaTickFixture f) {
        var open = new ClientboundMountScreenOpen(WINDOW, 0, DONKEY);
        var openEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
        new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
        f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);
        var items = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
        items.set(HOTBAR_0, saddle());
        var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
        var contentEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void swapSaddleIn(JavaTickFixture f) {
        clickSaddle(f, saddle(), SimItemStack.EMPTY);
    }

    /** A hotbar-key swap between the mount screen's saddle slot and the first hotbar slot, leaving these stacks. */
    private static void clickSaddle(JavaTickFixture f, SimItemStack saddleSlot, SimItemStack hotbar) {
        var click = new InventoryClick(
                WINDOW,
                1,
                0,
                0,
                WindowClickType.SWAP,
                Map.of(0, saddleSlot, HOTBAR_0, hotbar),
                SimItemStack.EMPTY);
        var event = new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        f.player.getInventory().onContainerClick(event, f.player, click);
        f.player.getInventory().onClickForwarded(click);
    }

    private static void equipSaddle(JavaTickFixture f) {
        var packet = new InventoryPackets.Equipment(
                DONKEY, List.of(new InventoryPackets.EquipmentEntry(EquipmentSlot.SADDLE, saddle())));
        send(f, type(InventoryPackets.Equipment.class), packet);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static SimItemStack saddle() {
        return ItemUtil.modelItems().stack("minecraft:saddle", 1);
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketType<T> type(Class<T> record) {
        return (PacketType<T>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == record)
                .findFirst()
                .orElseThrow();
    }

    private static <T extends Check> T enabled(JavaTickFixture f, Class<T> type) {
        f.player.setExperimentalChecks(true);
        T check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        return check;
    }

    @SuppressWarnings("unchecked")
    private static <T> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        var replication = f.player.packetEntityReplication;
        Object raw = packet;
        if (raw instanceof ClientboundAddEntity add) {
            replication.onAddEntity((PacketSendEvent<ClientboundAddEntity>) (PacketSendEvent<?>) event, f.player, add);
        } else if (raw instanceof ClientboundMoveEntity move) {
            replication.onMoveEntity(
                    (PacketSendEvent<ClientboundMoveEntity>) (PacketSendEvent<?>) event, f.player, move);
        } else if (raw instanceof ClientboundEntityMotion motion) {
            replication.onSetEntityMotion(
                    (PacketSendEvent<ClientboundEntityMotion>) (PacketSendEvent<?>) event, f.player, motion);
        } else {
            replication.onSetEquipment(
                    (PacketSendEvent<InventoryPackets.Equipment>) (PacketSendEvent<?>) event,
                    f.player,
                    (InventoryPackets.Equipment) raw);
        }
        event.tasksAfter().forEach(Runnable::run);
    }
}
