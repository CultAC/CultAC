package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A rider stands a saddled horse, takes the saddle out, gets off and later back on, and saddles it again. Entity#removeVehicle
 * leaves the horse's delta movement as its last controlled LivingEntity#travelInAir left it, (0, -0.0784, 0); each
 * LivingEntity#aiStep after that scales it by 0.98. The first controlled travel moves the horse down by what is left,
 * Entity#move collides it with the floor and the move reports onGround.
 */
class HorseRemountVelocityTest {
    private static final int HORSE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 BESIDE = new Vec3(1.5, FLOOR_Y, 0.5);
    /** LivingEntity#travelInAir on the floor: the collided zero Y less 0.08 gravity, times the 0.98 vertical drag. */
    private static final double STANDING_FALL = -0.08 * 0.98F;

    private static final int CONTROLLED_TICKS = 12;
    private static final int UNSADDLED_TICKS = 6;
    private static final int ON_FOOT_TICKS = 84;
    private static final int REMOUNTED_TICKS = 11;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aResaddledHorseFallsOntoTheFloorFromTheVelocityItKept(ClientVersion version) throws Exception {
        try (var f = remountedAndResaddled(version)) {
            int damped = UNSADDLED_TICKS + ON_FOOT_TICKS + REMOUNTED_TICKS;
            double kept = STANDING_FALL;
            for (int tick = 0; tick < damped; tick++) kept *= 0.98;
            assertEquals(kept, horseVelocity(f).y, 1.0E-12);

            PredictionResult first = f.rideTick(START, true);
            assertTrue(exact(first), describe(first));
            assertEquals(0.0, groundViolations(f), describe(first));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aResaddledHorseThatKeptAFallCannotDenyTheFloor(ClientVersion version) throws Exception {
        try (var f = remountedAndResaddled(version)) {
            PredictionResult first = f.rideTick(START, false);
            assertTrue(groundViolations(f) > 0.0, describe(first));
        }
    }

    private static JavaTickFixture remountedAndResaddled(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.place(START.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(HORSE, "minecraft:horse", START);
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        mount(f);
        for (int tick = 0; tick < 20; tick++) f.rideTick();

        saddle(f, ItemUtil.modelItems().stack("minecraft:saddle", 1));
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        // A horse that never moved has no delta movement: its first controlled move stays off the floor.
        PredictionResult first = f.rideTick(START, false);
        assertTrue(exact(first), describe(first));
        for (int tick = 1; tick < CONTROLLED_TICKS; tick++) {
            PredictionResult standing = f.rideTick(START, true);
            assertTrue(exact(standing), "tick " + tick + ": " + describe(standing));
        }
        assertEquals(0.0, groundViolations(f));

        saddle(f, SimItemStack.EMPTY);
        for (int tick = 0; tick < UNSADDLED_TICKS; tick++) f.rideTick();
        f.setPassengers(HORSE, List.of());
        f.pongThrough(f.player.lastTransactionSent.get());
        // ServerPlayer#stopRiding teleports the player to its dismount position.
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.playerPosition(BESIDE, Vec3.ZERO, Set.of());
        for (int tick = 0; tick < ON_FOOT_TICKS; tick++) {
            if (tick % 50 == 0) f.resetTimerBalances();
            assertTrue(exact(f.tick(BESIDE, true)));
        }

        mount(f);
        for (int tick = 0; tick < REMOUNTED_TICKS; tick++) f.rideTick();
        f.resetTimerBalances();
        saddle(f, ItemUtil.modelItems().stack("minecraft:saddle", 1));
        return f;
    }

    private static void mount(JavaTickFixture f) {
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static Vec3 horseVelocity(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(HORSE).deltaMovement;
    }

    private static double groundViolations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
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
