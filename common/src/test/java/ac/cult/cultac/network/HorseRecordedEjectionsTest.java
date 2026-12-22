package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A recorded 1.21.11 session over its recorded terrain, shifted by whole blocks onto the fixture's floor: an untamed
 * horse throws its rider three times, each time onto a dismount spot beside it, and the rider remounts; the horse is
 * tamed and saddled, and its first saddled ticks travel by the delta the pushes left it.
 *
 * <p>{@code horse-ejections-slice.txt} holds, in recorded order, the client's packets and the server's packets about
 * the horse and the rider, the server's pings and the client's pongs. A teleport names the pings written right before
 * and after it. Any other ping inside a bundle without a teleport sits at the bundle's close, where the client's
 * answer to it reaches. {@code horse-ejections-terrain.txt} turns the floor into the recorded
 * blocks: full cubes become stone and plants without collision air.
 */
class HorseRecordedEjectionsTest {
    private static final int HORSE = 1236;
    /** AbstractHorse's DATA_ID_FLAGS on a 1.21.11 wire. */
    private static final int HORSE_FLAGS = 17;

    private static final int WINDOW = 41;
    private static final int SADDLE_SLOT = 3;

    @Test
    void theSaddledTicksTravelByThePushesTheHorseKept() throws Exception {
        try (var observe = JavaTickFixture.observeOnly();
                var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.setExperimentalChecks(true);
            var check = f.player.checkManager.getCheck(VehicleOffset.class);
            check.setEnabled(true);
            check.reload();
            check.violations = 0;
            terrain(f);

            List<String> misses = new Replay(f).run(lines("horse-ejections-slice.txt"));
            assertEquals(List.of(), misses);
            assertEquals(0, check.violations);
        }
    }

    /** Feeds the slice's events to the fixture and returns each saddled tick that did not match exactly. */
    private static final class Replay {
        private final JavaTickFixture f;
        private final Map<Integer, Integer> pings = new HashMap<>();
        private final List<String> misses = new ArrayList<>();
        private boolean vehicleMoved;
        private PredictionResult beforeVehicleMove;
        private int vehicleTicks;

        Replay(JavaTickFixture f) {
            this.f = f;
        }

        List<String> run(List<String> lines) {
            for (String line : lines) {
                String[] a = line.split(" ");
                switch (a[0]) {
                    case "START" -> start(new Vec3(d(a[1]), d(a[2]), d(a[3])));
                    case "PING" -> pings.put(Integer.parseInt(a[1]), f.player.sendTrailingTransaction());
                    case "PONG" -> {
                        Integer through = pings.remove(Integer.parseInt(a[1]));
                        if (through != null) f.pongThrough(through);
                    }
                    case "MOVE" -> moveEntity(a);
                    case "SYNC" -> sync(a);
                    case "PASSENGERS" -> f.setPassengers(
                            HORSE, a[1].equals("rider") ? List.of(f.player.entityID) : List.of());
                    case "MOTION" -> motion(new Vec3(d(a[1]), d(a[2]), d(a[3])));
                    case "FLAGS" -> flags(Byte.parseByte(a[1]));
                    case "TELEPORT" -> teleport(a);
                    case "ACCEPT" -> f.acceptTeleport(Integer.parseInt(a[1]));
                    case "POSITION" -> {
                        boolean rot = !a[4].equals("-");
                        float yaw = rot ? Float.parseFloat(a[4]) : f.player.xRot;
                        float pitch = rot ? Float.parseFloat(a[5]) : f.player.yRot;
                        movePlayer(new ServerboundMovePlayer(
                                d(a[1]), d(a[2]), d(a[3]), yaw, pitch, ground(a[6]), a[7].equals("1"), true, rot));
                    }
                    case "ROTATION" -> movePlayer(new ServerboundMovePlayer(
                            0, 0, 0,
                            Float.parseFloat(a[1]),
                            Float.parseFloat(a[2]),
                            ground(a[3]),
                            a[4].equals("1"),
                            false,
                            true));
                    case "STATUS" -> movePlayer(new ServerboundMovePlayer(
                            0, 0, 0, f.player.xRot, f.player.yRot, ground(a[1]), a[2].equals("1"), false, false));
                    case "INPUT" -> f.input(new ServerboundPlayerInput(
                            bit(a[1]), bit(a[2]), bit(a[3]), bit(a[4]), bit(a[5]), bit(a[6]), bit(a[7])));
                    case "VEHICLE" -> {
                        beforeVehicleMove = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                        f.moveVehicle(
                                new Vec3(d(a[1]), d(a[2]), d(a[3])),
                                Float.parseFloat(a[4]),
                                Float.parseFloat(a[5]),
                                ground(a[6]));
                        vehicleMoved = true;
                    }
                    case "SCREEN" -> mountScreen();
                    case "SADDLE" -> saddle();
                    case "TICK" -> tickEnd(Integer.parseInt(a[1]));
                    default -> throw new IllegalArgumentException(line);
                }
            }
            assertEquals(8, vehicleTicks);
            return misses;
        }

        /** The horse where the slice starts, with the rider it has carried since it spawned. */
        private void start(Vec3 horse) {
            f.place(horse, Vec3.ZERO);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            var add = new ClientboundAddEntity(HORSE, "minecraft:horse", new Vec3d(horse.x, horse.y, horse.z), 0, 0, 0);
            var event =
                    new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
            f.player.packetEntityReplication.onAddEntity(event, f.player, add);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        private void moveEntity(String[] a) {
            var packet = new ClientboundMoveEntity(
                    HORSE,
                    new EntityDelta.Linear(Short.parseShort(a[1]), Short.parseShort(a[2]), Short.parseShort(a[3])),
                    Byte.parseByte(a[6]) * 360.0F / 256.0F,
                    Byte.parseByte(a[7]) * 360.0F / 256.0F,
                    ground(a[8]),
                    a[4].equals("pos"),
                    a[5].equals("rot"));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
            f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        private void sync(String[] a) {
            var packet = new ClientboundEntityPositionSync(
                    HORSE,
                    new PositionPath.Linear(new Vec3d(d(a[1]), d(a[2]), d(a[3]))),
                    Float.parseFloat(a[4]),
                    Float.parseFloat(a[5]),
                    ground(a[6]));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        private void motion(Vec3 velocity) {
            var packet = new ClientboundEntityMotion(f.player.entityID, new Vec3d(velocity.x, velocity.y, velocity.z));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
            f.player.checkManager.getKnockbackHandler().handleEntityVelocity(event, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
        }

        private void flags(byte flags) {
            var packet = new EntityMetadata(
                    HORSE, List.of(new EntityMetadata.Entry(HORSE_FLAGS, flags, ByteBuffer.allocate(0))));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, type(EntityMetadata.class), packet, false);
            f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        /** A teleport between the two pings the engine writes around it, which are the recorded ones. */
        private void teleport(String[] a) {
            Set<Relative> relatives = EnumSet.noneOf(Relative.class);
            if (!a[12].equals("-")) {
                for (String relative : a[12].split(",")) relatives.add(Relative.valueOf(relative));
            }
            var packet = new ClientboundPlayerPosition(
                    Integer.parseInt(a[1]),
                    new Vec3d(d(a[4]), d(a[5]), d(a[6])),
                    new Vec3d(d(a[7]), d(a[8]), d(a[9])),
                    Float.parseFloat(a[10]),
                    Float.parseFloat(a[11]),
                    relatives);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, packet, false);
            int sent = f.player.lastTransactionSent.get();
            new PacketServerTeleport().onPlayerPosition(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            assertEquals(sent + 2, f.player.lastTransactionSent.get());
            pings.put(Integer.parseInt(a[2]), sent + 1);
            pings.put(Integer.parseInt(a[3]), sent + 2);
        }

        private void movePlayer(ServerboundMovePlayer packet) {
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        }

        /** The horse's screen, with a saddle in the player inventory slot the recorded click shift-moves. */
        private void mountScreen() {
            var open = new ClientboundMountScreenOpen(WINDOW, 0, HORSE);
            var openEvent = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
            new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
            f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
            openEvent.tasksAfter().forEach(Runnable::run);
            var items = new ArrayList<SimItemStack>();
            for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
            items.set(SADDLE_SLOT, saddleItem());
            var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
            var contentEvent = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
            f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
            contentEvent.tasksAfter().forEach(Runnable::run);
        }

        private void saddle() {
            var click = new InventoryClick(
                    WINDOW,
                    1,
                    SADDLE_SLOT,
                    0,
                    WindowClickType.QUICK_MOVE,
                    Map.of(0, saddleItem(), SADDLE_SLOT, SimItemStack.EMPTY),
                    SimItemStack.EMPTY);
            var event =
                    new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
            f.player.getInventory().onContainerClick(event, f.player, click);
            assertFalse(event.isCancelled());
            f.player.getInventory().onClickForwarded(click);
        }

        private void tickEnd(int tick) {
            f.tickEnd();
            if (!vehicleMoved) return;
            vehicleMoved = false;
            vehicleTicks++;
            PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            if (result == null || result == beforeVehicleMove) {
                misses.add("tick " + tick + " committed no prediction");
                return;
            }
            double offset =
                    result.getTarget().subtract(result.getAcceptedClosestToTarget()).length();
            if (offset >= 1.0E-5 || !result.getFlags().isEmpty() || result.isExempt()) {
                misses.add("tick " + tick + " vehicle offset " + offset + " " + describe(result));
            }
        }
    }

    /** The recorded blocks around the slice over the fixture's chunks. */
    private static void terrain(JavaTickFixture f) throws IOException {
        for (String line : lines("horse-ejections-terrain.txt")) {
            String[] a = line.split(" ");
            var position = new BlockPos(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
            var state = a[0].equals("SET") ? BlockIds.STONE.defaultState() : BlockIds.AIR.defaultState();
            f.player.compensatedWorld.updateBlock(position, state);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static List<String> lines(String resource) throws IOException {
        try (InputStream in = HorseRecordedEjectionsTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            return reader.lines().filter(line -> !line.isBlank()).toList();
        }
    }

    private static double d(String value) {
        return Double.parseDouble(value);
    }

    private static boolean ground(String value) {
        return value.equals("ground");
    }

    private static boolean bit(String value) {
        return value.equals("1");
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
}
