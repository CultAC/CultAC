package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A rider sits on a tamed horse without a saddle, so AbstractHorse#getControllingPassenger names nobody and the client
 * cannot simulate the horse, then shift-clicks a saddle into the mount screen. The first controlled travel starts from
 * the horse's own Entity#getDeltaMovement: what its last set_entity_motion left after LivingEntity#aiStep scaled it by
 * 0.98 and zeroed each component below 0.003 on every tick it did not interpolate, before the mount and after it.
 */
class JavaUncontrolledMountVelocityTest {
    private static final int HORSE = 100;
    private static final int BOAT = 101;
    private static final int WINDOW = 1;
    /** The menu slot of the first hotbar slot: saddle, body armor, then the 27 inventory slots. */
    private static final int HOTBAR_0 = 2 + 27;

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 BESIDE = new Vec3(3.5, FLOOR_Y, 0.5);
    /** A resting LivingEntity's gravity, as ServerEntity#sendChanges sends it. */
    private static final Vec3 FALL = new Vec3(0, -0.0783739241897089, 0);

    private static final short STEP = 600;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    static Stream<Arguments> saddleCases() {
        List<Arguments> cases = new ArrayList<>();
        for (ClientVersion version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            for (int ticks : new int[] {5, 170}) cases.add(Arguments.of(version, ticks));
        }
        return cases.stream();
    }

    static Stream<ClientVersion> releases() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    }

    /** Mounted at once and ridden passively for {@code ticks}: the root's own aiStep damps it under the rider. */
    @ParameterizedTest(name = "{0} after {1} ridden ticks")
    @MethodSource("saddleCases")
    void aHorseSaddledUnderItsRiderStartsFromItsDampedMotion(ClientVersion version, int ticks) throws Exception {
        try (var f = fixture(version)) {
            VehicleGround ground = enabled(f, VehicleGround.class);
            f.place(START.add(0, 1, 0), Vec3.ZERO);
            addTamedHorse(f);
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            Vec3 expected = horse(f).deltaMovement;
            for (int tick = 0; tick < ticks; tick++) {
                f.rideTick();
                expected = damped(expected);
                assertEquals(expected, horse(f).deltaMovement, "ridden tick " + tick);
            }
            assertFirstControlledTick(f, ground, expected, ticks < 100);
        }
    }

    /** Ticked on foot beside the rider before the mount: a remote entity's aiStep damps it the same way. */
    @ParameterizedTest(name = "{0} after {1} remote ticks")
    @MethodSource("saddleCases")
    void aHorseIdleBeforeTheMountStartsFromItsDampedMotion(ClientVersion version, int ticks) throws Exception {
        try (var f = fixture(version)) {
            VehicleGround ground = enabled(f, VehicleGround.class);
            f.place(BESIDE, Vec3.ZERO);
            addTamedHorse(f);

            Vec3 expected = horse(f).deltaMovement;
            for (int tick = 0; tick < ticks; tick++) {
                if (tick % 100 == 99) f.resetTimerBalances();
                assertTrue(exact(f.tick(BESIDE, true)), "foot tick " + tick);
                expected = damped(expected);
                assertEquals(expected, horse(f).deltaMovement, "foot tick " + tick);
            }

            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            for (int tick = 0; tick < 5; tick++) {
                f.rideTick();
                expected = damped(expected);
            }
            assertEquals(expected, horse(f).deltaMovement);
            assertFirstControlledTick(f, ground, expected, ticks + 5 < 100);
        }
    }

    /**
     * The client applies set_passengers only when it handles it: until then the horse is a remote entity it does not
     * ride, and once seated it is a root it does not steer, until the dismount is handled too. Each client tick runs
     * the horse's LivingEntity#aiStep once in every one of those windows.
     */
    @ParameterizedTest
    @MethodSource("releases")
    void aHorseDampsOncePerTickAcrossItsMountAndDismount(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.place(BESIDE, Vec3.ZERO);
            addTamedHorse(f);
            Vec3 expected = horse(f).deltaMovement;

            f.setPassengers(HORSE, List.of(f.player.entityID));
            int mount = f.player.lastTransactionSent.get();
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(exact(f.tick(BESIDE, true)), "pending mount tick " + tick);
                expected = damped(expected);
                assertEquals(expected, horse(f).deltaMovement, "pending mount tick " + tick);
            }
            f.pongThrough(mount);
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            for (int tick = 0; tick < 3; tick++) {
                f.rideTick();
                expected = damped(expected);
                assertEquals(expected, horse(f).deltaMovement, "ridden tick " + tick);
            }

            f.setPassengers(HORSE, List.of());
            int dismount = f.player.lastTransactionSent.get();
            for (int tick = 0; tick < 3; tick++) {
                f.rideTick();
                expected = damped(expected);
                assertEquals(expected, horse(f).deltaMovement, "pending dismount tick " + tick);
            }
            f.pongThrough(dismount);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertTrue(expected.y < 0, "the motion must stay above the clamp");
        }
    }

    /**
     * ClientPacketListener#handleSetEntityMotion moves the entity it names. A horse knocked back just before it seats
     * the player keeps that velocity to itself until the client has handled set_passengers: the walking player carries
     * only its own.
     */
    @ParameterizedTest
    @MethodSource("releases")
    void aVelocityOfTheHorseLeavesThePlayerWalkingUntilItIsSeated(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.place(BESIDE, Vec3.ZERO);
            addTamedHorse(f);
            Vec3 knocked = new Vec3(0.2563022645425135, 0.39998779222364655, -0.30708661417322836);
            f.player.sendTransaction();
            f.entityMotion(HORSE, knocked);
            int motion = f.player.lastTransactionSent.get();
            f.player.sendTransaction();
            f.setPassengers(HORSE, List.of(f.player.entityID));
            int mount = f.player.lastTransactionSent.get();
            assertTrue(mount > motion, "the mount needs a ping after the velocity's");

            assertTrue(!knocked.equals(horse(f).deltaMovement), "the velocity's ping is unanswered");
            f.pongThrough(motion);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertEquals(knocked, horse(f).deltaMovement);
            PredictionResult still = f.tick(BESIDE, true);
            assertTrue(exact(still), describe(still));

            f.pongThrough(mount);
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            assertEquals(
                    List.of(horse(f).deltaMovement),
                    List.copyOf(f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()));
        }
    }

    /** Until the seat, the walking player's own travel does not read that velocity. */
    @ParameterizedTest
    @MethodSource("releases")
    void theHorsesVelocityIsNoPartOfAWalkBeforeTheSeat(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.place(BESIDE, Vec3.ZERO);
            addTamedHorse(f);
            Vec3 knocked = new Vec3(0.2563022645425135, 0.39998779222364655, -0.30708661417322836);
            f.player.sendTransaction();
            f.entityMotion(HORSE, knocked);
            int motion = f.player.lastTransactionSent.get();
            f.player.sendTransaction();
            f.setPassengers(HORSE, List.of(f.player.entityID));

            f.pongThrough(motion);
            PredictionResult moved = f.tick(BESIDE.add(knocked.x, knocked.y, knocked.z), false);
            assertTrue(moved.hasEffectiveFlags(), describe(moved));
        }
    }

    /**
     * Through 26.2 LivingEntity#aiStep tests InterpolationHandler#hasActiveInterpolation before it takes the step, so
     * the tick of the last step keeps the motion too; 26.3 tests it after Entity#commonTick took the step.
     */
    @ParameterizedTest
    @MethodSource("releases")
    void anInterpolatingHorseKeepsItsMotion(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.place(BESIDE, Vec3.ZERO);
            addTamedHorse(f);
            assertTrue(exact(f.tick(BESIDE, true)));
            Vec3 before = horse(f).deltaMovement;
            assertEquals(damped(FALL), before);

            send(
                    f,
                    ClientboundPackets.MOVE_ENTITY,
                    new ClientboundMoveEntity(
                            HORSE, new EntityDelta.Linear(STEP, (short) 0, (short) 0), 0, 0, true, true, false));
            f.pongThrough(f.player.lastTransactionSent.get());
            int keeping = version.isOlderThan(ClientVersion.V_26_3) ? 3 : 2;
            for (int tick = 0; tick < keeping; tick++) {
                assertTrue(exact(f.tick(BESIDE, true)));
                assertEquals(before, horse(f).deltaMovement, "interpolating tick " + tick);
            }
            assertTrue(exact(f.tick(BESIDE, true)));
            assertEquals(damped(before), horse(f).deltaMovement);
        }
    }

    /** AbstractBoat#tick zeroes the delta movement of a boat Entity#isLocalInstanceAuthoritative is false for. */
    @ParameterizedTest
    @MethodSource("releases")
    void anUnriddenBoatHoldsNoMotionAfterItsTick(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.place(BESIDE, Vec3.ZERO);
            f.addEntity(BOAT, "minecraft:oak_boat", START);
            f.pongThrough(f.player.lastTransactionSent.get());
            Vec3 motion = new Vec3(0.1, -0.04, 0.05);
            f.entityMotion(BOAT, motion);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.compensatedEntities.getEntity(BOAT).deltaMovement.equals(Vec3.ZERO));
            assertTrue(exact(f.tick(BESIDE, true)));
            assertEquals(Vec3.ZERO, f.player.compensatedEntities.getEntity(BOAT).deltaMovement);
        }
    }

    /**
     * Saddled while it still steps along a server move: each travel starts from the motion the horse kept, ends on the
     * floor and is carried into the interpolation target the horse's moves report, until the last step. The motion is
     * the one a recorded 1.21.11 hand-over shows.
     */
    @ParameterizedTest(name = "{0} saddled {1} steps into the move")
    @CsvSource({"V_1_21_11, 0", "V_1_21_11, 1", "V_26_2, 0", "V_26_2, 1"})
    void aHorseSaddledDuringAStepKeepsItsMotion(ClientVersion version, int stepsBefore) throws Exception {
        try (var f = fixture(version)) {
            VehicleGround ground = enabled(f, VehicleGround.class);
            VehicleOffset offset = enabled(f, VehicleOffset.class);
            f.place(START.add(0, 1, 0), Vec3.ZERO);
            addTamedHorse(f);
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            Vec3 motion = new Vec3(0.027747142839630001, FALL.y, 0.048210881);
            f.entityMotion(HORSE, motion);
            f.pongThrough(f.player.lastTransactionSent.get());
            motion = horse(f).deltaMovement;
            send(
                    f,
                    ClientboundPackets.MOVE_ENTITY,
                    new ClientboundMoveEntity(
                            HORSE, new EntityDelta.Linear(STEP, (short) 0, (short) 0), 0, 0, true, true, false));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < stepsBefore; tick++) f.rideTick();
            openMountScreen(f);
            click(
                    f,
                    HOTBAR_0,
                    WindowClickType.QUICK_MOVE,
                    Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                    SimItemStack.EMPTY);

            Vec3 travel = new Vec3(motion.x, 0, motion.z);
            Vec3 report = START.add(STEP / 4096.0, 0, 0);
            Vec3 carried = Vec3.ZERO;
            for (int step = stepsBefore; step < 5; step++) {
                carried = carried.add(travel);
                // Through the second step the move reports the target, which holds the travel of the ticks before.
                Vec3 at = step < 2 ? report.add(carried.subtract(travel)) : report.add(carried);
                PredictionResult result = f.rideTick(at, true);
                assertFalse(result.hasFlag(VehicleOffset.class), "step " + step + " " + describe(result));
                assertEquals(0, ground.violations, "step " + step);
                travel = travel.multiply(GROUND_FRICTION, 0, GROUND_FRICTION);
                if (travel.x < 0.003) travel = new Vec3(0, 0, travel.z);
                if (travel.z < 0.003) travel = new Vec3(travel.x, 0, 0);
            }
            assertEquals(0, offset.violations);
        }
    }

    /**
     * The saddle shift-clicked into the mount screen saddles the client's horse at once; its first controlled travel
     * moves by the damped motion, so a fall reaches the floor and a damped-out fall leaves the horse off the ground.
     */
    private static void assertFirstControlledTick(
            JavaTickFixture f, VehicleGround ground, Vec3 expected, boolean stillFalling) {
        openMountScreen(f);
        click(
                f,
                HOTBAR_0,
                WindowClickType.QUICK_MOVE,
                Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                SimItemStack.EMPTY);
        assertTrue(f.player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(horse(f)));
        assertEquals(expected, horse(f).deltaMovement);

        boolean onGround = expected.y < 0;
        assertEquals(stillFalling, onGround, "the case must keep its own ground");
        PredictionResult result = f.rideTick(START, onGround);
        assertTrue(exact(result), describe(result));
        assertEquals(0, ground.violations);
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        ProtocolVersion protocol = version == ClientVersion.V_1_21_11
                ? ProtocolVersion.V1_21_11
                : version == ClientVersion.V_26_2 ? ProtocolVersion.V26_2 : ProtocolVersion.V26_3;
        return new JavaTickFixture(protocol, version);
    }

    private static void addTamedHorse(JavaTickFixture f) {
        f.addEntity(HORSE, "minecraft:horse", START);
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME: AbstractHorse#canUseSlot opens the saddle slot.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.entityMotion(HORSE, FALL);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertEquals(FALL.y, horse(f).deltaMovement.y, 1.0E-4);
        assertFalse(f.player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(horse(f)));
    }

    private static PacketEntity horse(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(HORSE);
    }

    /** LivingEntity#aiStep's tick of an entity that neither interpolates nor simulates its movement. */
    private static Vec3 damped(Vec3 velocity) {
        Vec3 scaled = velocity.multiply(0.98D, 0.98D, 0.98D);
        return new Vec3(
                Math.abs(scaled.x) < 0.003D ? 0.0D : scaled.x,
                Math.abs(scaled.y) < 0.003D ? 0.0D : scaled.y,
                Math.abs(scaled.z) < 0.003D ? 0.0D : scaled.z);
    }

    /** The server opens the horse's screen, its saddle slot empty, with a saddle in the first hotbar slot. */
    private static void openMountScreen(JavaTickFixture f) {
        var open = new ClientboundMountScreenOpen(WINDOW, 0, HORSE);
        var openEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
        new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
        f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);

        var items = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
        items.set(HOTBAR_0, saddleItem());
        var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
        var contentEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** A click between client ticks, as AbstractContainerScreen#slotClicked sends it, forwarded to the server. */
    private static void click(
            JavaTickFixture f,
            int slot,
            WindowClickType clickType,
            Map<Integer, SimItemStack> changed,
            SimItemStack carried) {
        var click = new InventoryClick(WINDOW, 1, slot, 0, clickType, changed, carried);
        var event = new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        f.player.getInventory().onContainerClick(event, f.player, click);
        assertFalse(event.isCancelled());
        f.player.getInventory().onClickForwarded(click);
    }

    private static SimItemStack saddleItem() {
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
        f.player.packetEntityReplication.onMoveEntity(
                (PacketSendEvent<ClientboundMoveEntity>) (PacketSendEvent<?>) event, f.player, (ClientboundMoveEntity)
                        (Object) packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
