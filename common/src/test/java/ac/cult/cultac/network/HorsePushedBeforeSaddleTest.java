package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A rider walks into a tamed, unsaddled horse the server does not push, mounts it and shift-clicks a saddle onto it.
 * The horse's LivingEntity#pushEntities pushes the local player and itself (Entity#push) every tick their boxes
 * intersect; its client never moves it while it has no controller, so aiStep only scales that delta by 0.98, and the
 * first travel the saddle hands to the rider moves it by what is left. Positions come from a vanilla 1.21.11 capture,
 * moved 64 blocks along x and 32 along z onto the fixture's floor.
 */
class HorsePushedBeforeSaddleTest {
    private static final int HORSE = 1236;
    private static final Vec3 HORSE_AT = new Vec3(0.5, FLOOR_Y, 3.5);
    /** The rider's walk toward the horse, one client tick each; the last is the tick it sends the interact. */
    private static final double[] WALK = {
        0.59800000336766,
        0.749508014789164,
        0.9302314020015,
        1.126906386248464,
        1.33229094348796,
        1.54243092813375,
        1.755167376444945,
        1.96932149408213,
        2.184249659261205,
        2.399600454447246,
        2.615182005643895,
        2.78385716662468,
        2.93164120655519,
        3.07263651731491,
        3.21493344702238,
        3.36393177056002,
        3.42684115072536
    };
    /** Passive riding ticks between the mount and the click. */
    private static final int RIDDEN_TICKS = 10;
    /** The capture's first MoveVehicle after the click. */
    private static final Vec3 FIRST_TRAVEL = new Vec3(0.5, FLOOR_Y, 3.6656049194146);

    private static final int HOTBAR_0 = 2 + 27;
    private static final int WINDOW = 10;

    enum Client {
        V_1_21_11(ClientVersion.V_1_21_11),
        V_26_3(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void thePushedDeltaCarriesIntoTheFirstSaddledTravel(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** The horse has no rider until the client handles the set_passengers, so the ticks before that still push it. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void pushesBeforeTheClientHandlesTheMountCarryToo(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true, 3)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** With no push, the client's horse holds no delta, so a drift on the saddled tick has no vanilla source. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aDriftWithoutAPushFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, false)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** The pushes bound the drift: farther than they carry flags. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aDriftBeyondThePushesFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL.add(0, 0, 0.05), false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** A team whose collision rule refuses the push leaves the horse at rest, which is also vanilla. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHorseTeamRulesKeptAtRestTravelsNowhere(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(HORSE_AT, false);
            assertTrue(exact(first), describe(first));
        }
    }

    /**
     * The walk, the interact tick that releases the forward key, then the set_passengers and the passive ticks. Without
     * {@code push} the rider walks the same path two blocks to the side of the horse.
     */
    private static JavaTickFixture pushedAndMounted(Client client, boolean push) throws Exception {
        return pushedAndMounted(client, push, 0);
    }

    /** {@link #pushedAndMounted(Client, boolean)} with the set_passengers sent {@code inFlight} ticks before its proof. */
    private static JavaTickFixture pushedAndMounted(Client client, boolean push, int inFlight) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client.version);
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getCheck(VehicleOffset.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        double x = push ? HORSE_AT.x : HORSE_AT.x + 2.0;
        f.place(new Vec3(x, FLOOR_Y, 0.5), Vec3.ZERO);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        send(
                f,
                ClientboundPackets.ADD_ENTITY,
                new ClientboundAddEntity(
                        HORSE, "minecraft:horse", new Vec3d(HORSE_AT.x, HORSE_AT.y, HORSE_AT.z), 0, 0, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());

        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        for (int i = 0; i < WALK.length; i++) {
            if (inFlight > 0 && i == WALK.length - inFlight) f.setPassengers(HORSE, List.of(f.player.entityID));
            if (i == WALK.length - 1) {
                f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            }
            f.tick(new Vec3(x, FLOOR_Y, WALK[i]), true);
        }
        if (inFlight == 0) f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        for (int tick = 0; tick < RIDDEN_TICKS; tick++) f.rideTick();
        return f;
    }

    /** The mount screen with a saddle in the first hotbar slot, shift-clicked into the empty saddle slot. */
    private static void saddle(JavaTickFixture f) {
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

        var click = new InventoryClick(
                WINDOW,
                1,
                HOTBAR_0,
                0,
                WindowClickType.QUICK_MOVE,
                Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                SimItemStack.EMPTY);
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

    @SuppressWarnings("unchecked")
    private static <T> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        f.player.packetEntityReplication.onAddEntity(
                (PacketSendEvent<ClientboundAddEntity>) (PacketSendEvent<?>) event,
                f.player,
                (ClientboundAddEntity) packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
