package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 rider saddles, from the mount screen, the tamed horse it sits on while the server walks it, as in a capture
 * shifted onto the fixture floor. The saddle slot sets the horse's equipment on the click, so
 * AbstractHorse#getControllingPassenger returns the rider from the next tick. That tick's LivingEntity#aiStep runs
 * InterpolationHandler#interpolate before travel and then travels on the horse's own delta movement;
 * ServerboundMoveVehiclePacket#fromEntity reports the interpolation target while a step remains, else the position.
 */
class LinearSaddleHandOverTest {
    private static final int HORSE = 100;
    private static final double OX = -834;
    private static final double OZ = 669;
    private static final float RIDER_YAW = 4.143721F;
    private static final float RIDER_PITCH = -0.07502902F;
    private static final int WINDOW = 62;
    private static final int HOTBAR_0 = 2 + 27;
    /** The server's step of the walking horse every three ticks, in 1/4096 blocks. */
    private static final int STEP_X = -11;

    private static final int STEP_Z = 648;
    private static final int STEPS = 6;
    /** Where the horse stood at its entity_position_sync, before the steps. */
    private static final long START_X = -3402967;

    private static final long START_Z = 2746889;
    private static final double FRICTION = 0.6F * 0.91F;
    /** The horse's delta movement from a capture, kept while it interpolates. */
    private static final Vec3 MOTION = new Vec3(-0.052791838359942424, 0, 0.0626894156796816);

    /**
     * Saddled with one lerp step left: the tick's interpolate lands the horse on the step's end, and with no delta
     * movement it stays there. The level move leaves it off the ground until the next tick's fall lands it.
     */
    @Test
    void saddlingOnTheStepsLastLerpReportsTheStepsEnd() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 target = walk(f, null);
            f.rideTick();
            saddle(f);
            PredictionResult first = move(f, target, false);
            PredictionResult second = move(f, target, true);
            PredictionResult third = move(f, target, true);

            assertExact(first, second, third);
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * Saddled one tick earlier, with two lerp steps left: fromEntity reports the interpolation target while the horse
     * stands on the middle step, and the next tick's interpolate finishes the step.
     */
    @Test
    void saddlingWithTwoLerpsLeftReportsTheTarget() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 target = walk(f, null);
            saddle(f);
            PredictionResult first = move(f, target, false);
            PredictionResult second = move(f, target, true);
            PredictionResult third = move(f, target, true);
            PredictionResult fourth = move(f, target, true);

            assertExact(first, second, third, fourth);
            assertFalse(first.hasFlag(VehicleOffset.class), describe(first));
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * The horse kept a delta movement from a set_entity_motion it got while the server walked it, which an
     * interpolating LivingEntity#aiStep leaves as it is. The saddled tick lands on the step's end and travels it; the
     * next tick slows it by the ground friction the first tick started on, the one after by the air friction its level
     * move left.
     */
    @Test
    void saddlingAHorseThatKeptItsDeltaMovement() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 target = walk(f, MOTION);
            f.rideTick();
            saddle(f);
            Vec3 second = MOTION.multiply(FRICTION, 0, FRICTION);
            Vec3 third = second.multiply(0.91F, 0, 0.91F);
            PredictionResult r1 = move(f, target.add(MOTION), false);
            PredictionResult r2 = move(f, target.add(MOTION).add(second), true);
            PredictionResult r3 = move(f, target.add(MOTION).add(second).add(third), true);

            assertExact(r1, r2, r3);
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** A saddled tick that travels 0.05 further than the horse's delta movement carries it flags. */
    @Test
    void aSaddledTickFasterThanTheHorseFlags() throws Exception {
        try (var f = fixture()) {
            enabled(f, VehicleOffset.class);
            Vec3 target = walk(f, MOTION);
            f.rideTick();
            saddle(f);
            double scale = 1 + 0.05 / Math.hypot(MOTION.x, MOTION.z);
            Vec3 faster = MOTION.multiply(scale, 0, scale);
            PredictionResult result = move(f, target.add(faster), false);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** A saddled tick reported where the horse stood before its interpolate is not where the client puts it: it flags. */
    @Test
    void aSaddledTickThatSkipsTheLastLerpFlags() throws Exception {
        try (var f = fixture()) {
            enabled(f, VehicleOffset.class);
            Vec3 target = walk(f, null);
            f.rideTick();
            saddle(f);
            Vec3 lerped = target.subtract(STEP_X / 4096.0 / 3, 0, STEP_Z / 4096.0 / 3);
            PredictionResult result = move(f, lerped, false);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    private static void assertExact(PredictionResult... results) {
        for (int tick = 0; tick < results.length; tick++) {
            PredictionResult result = results[tick];
            assertTrue(
                    result.getOffset() < 1.0E-5 && !result.isExempt() && result.getFlags().isEmpty(),
                    "tick " + (tick + 1) + " " + describe(result));
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        return new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    /**
     * Seats the rider on the horse, opens its mount screen and lets the server walk it {@link #STEPS} steps, the last
     * with {@code motion}; the last step's position.
     */
    private static Vec3 walk(JavaTickFixture f, Vec3 motion) {
        Vec3d spawn = new Vec3d(START_X / 4096.0 - OX, FLOOR_Y, START_Z / 4096.0 - OZ);
        f.place(new Vec3(spawn.x(), spawn.y() + 1, spawn.z()), Vec3.ZERO);
        send(f, ClientboundPackets.ADD_ENTITY, new ClientboundAddEntity(HORSE, "minecraft:horse", spawn, 0F, 0F, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        var speed = new ClientboundUpdateAttributes(
                HORSE, List.of(new AttributeSnapshot("minecraft:movement_speed", 0.225, List.of())));
        var speedEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, speed, false);
        f.player.packetEntityReplication.onUpdateAttributes(speedEvent, f.player, speed);
        speedEvent.tasksAfter().forEach(Runnable::run);
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.isTame = true;
        horse.onGround = true;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        openMountScreen(f);
        f.player.xRot = RIDER_YAW;
        f.player.yRot = RIDER_PITCH;
        for (int tick = 0; tick < 20; tick++) f.rideTick();
        for (int step = 1; step <= STEPS; step++) {
            if (step > 1) {
                f.rideTick();
                f.rideTick();
            }
            if (step == STEPS && motion != null) {
                send(f, ClientboundPackets.ENTITY_MOTION, new ClientboundEntityMotion(HORSE, vec3d(motion)));
            }
            send(
                    f,
                    ClientboundPackets.MOVE_ENTITY,
                    new ClientboundMoveEntity(
                            HORSE,
                            new EntityDelta.Linear((short) STEP_X, (short) 0, (short) STEP_Z),
                            0F,
                            0F,
                            true,
                            true,
                            false));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
        }
        return new Vec3(
                (START_X + STEPS * STEP_X) / 4096.0 - OX, FLOOR_Y, (START_Z + STEPS * STEP_Z) / 4096.0 - OZ);
    }

    /** A shift-click of the saddle from the first hotbar slot into the mount screen's saddle slot. */
    private static void saddle(JavaTickFixture f) {
        var click = new InventoryClick(
                WINDOW,
                1,
                HOTBAR_0,
                0,
                WindowClickType.QUICK_MOVE,
                Map.of(0, saddleStack(), HOTBAR_0, SimItemStack.EMPTY),
                SimItemStack.EMPTY);
        var event = new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        f.player.getInventory().onContainerClick(event, f.player, click);
        f.player.getInventory().onClickForwarded(click);
    }

    /** One LocalPlayer#tick of the rider: its Rot packet, then the horse's ServerboundMoveVehiclePacket. */
    private static PredictionResult move(JavaTickFixture f, Vec3 at, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, RIDER_YAW, RIDER_PITCH, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var vehicle = new ServerboundMoveVehicle(new Vec3d(at.x, at.y, at.z), RIDER_YAW, 0F, onGround, true);
        f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, vehicle), f.player, vehicle);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void openMountScreen(JavaTickFixture f) {
        var open = new ClientboundMountScreenOpen(WINDOW, 0, HORSE);
        var openEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
        new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
        f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);
        var items = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
        items.set(HOTBAR_0, saddleStack());
        var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
        var contentEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static SimItemStack saddleStack() {
        return ItemUtil.modelItems().stack("minecraft:saddle", 1);
    }

    private static Vec3d vec3d(Vec3 v) {
        return new Vec3d(v.x, v.y, v.z);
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
        }
        event.tasksAfter().forEach(Runnable::run);
    }
}
