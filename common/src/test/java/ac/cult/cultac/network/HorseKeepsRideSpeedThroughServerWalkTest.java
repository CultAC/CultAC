package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A rider leaves a moving horse without its saddle, mounts it again while the server walks it and saddles it before the
 * walk's last step. Entity#removePassenger keeps the delta movement of the ride, LivingEntity#aiStep damps it only while
 * no interpolation runs, and the first controlled travels start from what is left. ServerboundMoveVehiclePacket#fromEntity
 * names the walk's target until its last step, and InterpolationHandler#interpolate carries each travel into that target.
 */
class HorseKeepsRideSpeedThroughServerWalkTest {
    private static final int HORSE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double RIDE_SPEED = 0.3;
    /** LivingEntity#travelInAir's horizontal drag on a block of friction 0.6. */
    private static final double DRAG = 0.6F * 0.91F;

    private static final int DAMPED_TICKS = 10;
    private static final int WALK_PACKETS = 4;
    /** One walk packet's step along x, and the ride's along z, in 1/4096 blocks. */
    private static final int WALK_STEP = 400;

    private static final int RIDE_STEP = 1229;

    private static final double KEPT = RIDE_SPEED * DRAG * Math.pow(0.98, DAMPED_TICKS);

    @Test
    void theKeptSpeedCarriesTheResaddledHorse() throws Exception {
        try (var ignored = observeOnly();
                var f = resaddledWhileWalking(true)) {
            Vec3 at = walkEnd();
            assertLegal(f, at);
            at = at.add(0, 0, KEPT);
            assertLegal(f, at);
            at = at.add(0, 0, KEPT * DRAG + KEPT * DRAG * DRAG);
            assertLegal(f, at);
            at = at.add(0, 0, KEPT * DRAG * DRAG * DRAG);
            assertLegal(f, at);
        }
    }

    @Test
    void aHorseLeftAtRestCannotTravelThatFar() throws Exception {
        try (var ignored = observeOnly();
                var f = resaddledWhileWalking(false)) {
            f.rideTick(walkEnd(), true);
            PredictionResult second = f.rideTick(walkEnd().add(0, 0, KEPT), true);
            assertTrue(second.hasFlag(VehicleOffset.class), describe(second));
        }
    }

    @Test
    void theKeptSpeedBoundsTheTravel() throws Exception {
        try (var ignored = observeOnly();
                var f = resaddledWhileWalking(true)) {
            f.rideTick(walkEnd(), true);
            PredictionResult second = f.rideTick(walkEnd().add(0, 0, KEPT + 0.05), true);
            assertTrue(second.hasFlag(VehicleOffset.class), describe(second));
        }
    }

    @Test
    void theResaddledHorseCannotDenyTheFloor() throws Exception {
        try (var ignored = observeOnly();
                var f = resaddledWhileWalking(true)) {
            PredictionResult first = f.rideTick(walkEnd(), false);
            assertTrue(f.player.checkManager.getCheck(VehicleGround.class).violations > 0.0, describe(first));
        }
    }

    private static void assertLegal(JavaTickFixture f, Vec3 at) {
        PredictionResult result = f.rideTick(at, true);
        assertTrue(!result.hasEffectiveFlags(), describe(result));
        assertEquals(0.0, f.player.checkManager.getCheck(VehicleOffset.class).violations, describe(result));
        assertEquals(0.0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(result));
    }

    private static Vec3 walkEnd() {
        return START.add(WALK_PACKETS * WALK_STEP / 4096.0, 0, RIDE_STEP / 4096.0);
    }

    /** The ride and its end, the walk of three ticks a packet, and the saddle after the last packet. */
    private static JavaTickFixture resaddledWhileWalking(boolean moving) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.setExperimentalChecks(true);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(START.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(HORSE, "minecraft:horse", START);
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        mount(f);
        saddle(f, ItemUtil.modelItems().stack("minecraft:saddle", 1));
        PredictionResult first = f.rideTick(START, false);
        assertTrue(exact(first), describe(first));
        PredictionResult standing = f.rideTick(START, true);
        assertTrue(exact(standing), describe(standing));
        Vec3 travel = new Vec3(0, -0.08 * 0.98F, RIDE_SPEED);
        f.entityMotion(HORSE, travel);
        f.pongThrough(f.player.lastTransactionSent.get());
        PredictionResult ridden = f.rideTick(START.add(0, 0, RIDE_SPEED), true);
        assertTrue(exact(ridden), describe(ridden));
        serverMove(f, 0, RIDE_STEP);
        if (!moving) {
            f.entityMotion(HORSE, new Vec3(0, -0.08 * 0.98F, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        saddle(f, SimItemStack.EMPTY);
        f.setPassengers(HORSE, List.of());
        Vec3 beside = START.add(2, 0, RIDE_SPEED);
        f.entityMotion(f.player.entityID, Vec3.ZERO);
        f.playerPosition(beside, Vec3.ZERO, Set.of());
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < DAMPED_TICKS / 2; tick++) f.tick(beside, true);
        mount(f);
        for (int tick = DAMPED_TICKS / 2; tick < DAMPED_TICKS; tick++) f.rideTick();

        for (int packet = 0; packet < WALK_PACKETS; packet++) {
            serverMove(f, WALK_STEP, 0);
            if (packet == WALK_PACKETS - 1) break;
            for (int tick = 0; tick < 3; tick++) f.rideTick();
        }
        saddle(f, ItemUtil.modelItems().stack("minecraft:saddle", 1));
        enable(f, VehicleOffset.class);
        enable(f, VehicleGround.class);
        return f;
    }

    private static void enable(JavaTickFixture f, Class<? extends Check> type) {
        var check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
    }

    private static void mount(JavaTickFixture f) {
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static void serverMove(JavaTickFixture f, int x, int z) {
        var packet = new ClientboundMoveEntity(
                HORSE, new EntityDelta.Linear((short) x, (short) 0, (short) z), 0, 0, true, true, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void saddle(JavaTickFixture f, SimItemStack saddle) {
        var packet = new InventoryPackets.Equipment(
                HORSE, List.of(new InventoryPackets.EquipmentEntry(EquipmentSlot.SADDLE, saddle)));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Equipment.class), packet, false);
        f.player.packetEntityReplication.onSetEquipment(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketType<T> type(Class<T> record) {
        return (PacketType<T>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == record)
                .findFirst()
                .orElseThrow();
    }
}
