package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/**
 * A slime block pushes a boat another player steers and the local player sits in. Through 26.2
 * PistonMovingBlockEntity#moveCollidedEntities sets the boat's motion behind its tick, and AbstractBoat#tick clears it
 * in the next one. The local player who takes over goes on with it only if the other player has left before that tick.
 */
class JavaPushedBoatDriverLeavesTest {
    private static final int BOAT = 101;
    private static final int DRIVER = 102;
    private static final double HALF = 1.375F / 2.0;
    private static final Vec3 PUSH = new Vec3(1, 0, 0);

    /** {@code later}: the boat's ticks between the push and the driver's leave; {@code observe}: no setbacks. */
    static List<Arguments> leaves() {
        var rows = new ArrayList<Arguments>();
        for (var version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3))
            for (String type : List.of("oak_boat", "bamboo_raft"))
                for (int later : new int[] {0, 1, 40})
                    for (boolean observe : new boolean[] {true, false})
                        rows.add(Arguments.of(version, type, later, observe));
        return rows;
    }

    @ParameterizedTest
    @MethodSource("leaves")
    void theRiderWhoTakesOverStartsFromTheMotionTheBoatStillHas(
            ClientVersion version, String type, int later, boolean observe) throws Exception {
        try (var f = pushed(version, type, later, observe)) {
            Boat boat = leave(f, motion(version, later));
            for (int tick = 0; tick < 6; tick++) {
                boat = boat.floated();
                PredictionResult result = f.rideTick(boat.at, true);
                assertFalse(result.isExempt(), tick + ": " + describe(result));
                assertTrue(exact(result), tick + ": " + describe(result));
            }
        }
    }

    private static Vec3 motion(ClientVersion version, int later) {
        return later == 0 && version.isOlderThan(ClientVersion.V_26_3) ? PUSH : Vec3.ZERO;
    }

    private record Boat(Vec3 at, Vec3 velocity) {
        /** AbstractBoat#floatBoat and Entity#move on the stone floor, without a key. */
        Boat floated() {
            Vec3 next = new Vec3(velocity.x * 0.6F, 0, 0);
            return new Boat(at.add(next.x, 0, 0), next);
        }
    }

    private static JavaTickFixture pushed(ClientVersion version, String type, int later, boolean observe)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", observe);
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        f.player.platformPlayer = Mockito.mock(PlatformPlayer.class);
        Mockito.when(f.player.platformPlayer.getWorld()).thenReturn(world);
        f.player.recordProvenance(true);
        f.player.xRot = 0;
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        Vec3 at = new Vec3(HALF + 0.1, FLOOR_Y, 0.5);
        f.place(at, Vec3.ZERO);
        f.addRemotePlayer(DRIVER, at, GameMode.SURVIVAL);
        f.addEntity(BOAT, "minecraft:" + type, at);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).onGround = true;
        ride(f, new Boat(at, Vec3.ZERO), DRIVER, f.player.entityID);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        for (int tick = 0; tick < 6; tick++) f.rideTick();
        slime(f);
        for (int tick = 0; tick < 2 + later; tick++) f.rideTick();
        return f;
    }

    private static Boat leave(JavaTickFixture f, Vec3 velocity) {
        // The block's front stands at x = 1 and takes the boat 0.01 further.
        return ride(f, new Boat(new Vec3(1.01 + HALF, FLOOR_Y, 0.5), velocity), f.player.entityID);
    }

    /** The client handles the rider list and what CultAC writes behind it; the boat after that. */
    private static Boat ride(JavaTickFixture f, Boat boat, Integer... riders) {
        var passengers = new ClientboundSetPassengers(BOAT, List.of(riders));
        var event = send(f, ClientboundPackets.SET_PASSENGERS, passengers);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, passengers);
        var wire = new ArrayList<Object>();
        write(f, wire, event.writesAfter());
        event.tasksAfter().forEach(Runnable::run);
        for (Object packet : wire) {
            if (packet instanceof ClientboundPing ping) {
                f.pongThrough(transactionOf(f, ping.id()));
            } else if (packet instanceof ClientboundMoveVehicle move) {
                Vec3 to = new Vec3(move.position().x(), move.position().y(), move.position().z());
                f.moveVehicle(to, 0F, 0F, true);
                boat = new Boat(to, boat.velocity);
            } else if (packet instanceof ClientboundEntityMotion motion && motion.entityId() == BOAT) {
                boat = new Boat(
                        boat.at,
                        PacketCodecUtil.clientVelocityFromObserved(
                                ProtocolVersion.MODEL,
                                f.player.getClientVersion(),
                                new Vec3(motion.velocity().x(), motion.velocity().y(), motion.velocity().z())));
            }
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        return boat;
    }

    /** CultEncoder: each write CultAC appends goes through CultAC's send handlers unless it is silent. */
    private static void write(JavaTickFixture f, List<Object> wire, List<CultWrite> writes) {
        for (CultWrite write : List.copyOf(writes)) {
            Object packet = write.packet();
            if (!write.silent() && packet instanceof ClientboundMoveVehicle move) {
                var event = send(f, ClientboundPackets.MOVE_VEHICLE, move);
                event.authored();
                new PacketServerTeleport().onMoveVehicle(event, f.player, move);
                written(f, wire, event, packet);
            } else if (!write.silent() && packet instanceof ClientboundEntityMotion motion) {
                var event = send(f, ClientboundPackets.ENTITY_MOTION, motion);
                event.authored();
                f.player.packetEntityReplication.onSetEntityMotion(event, f.player, motion);
                written(f, wire, event, packet);
            } else {
                wire.add(packet);
            }
        }
    }

    private static void written(JavaTickFixture f, List<Object> wire, PacketSendEvent<?> event, Object packet) {
        write(f, wire, event.getWritesBeforeSend());
        wire.add(packet);
        write(f, wire, event.getWritesAfterSend());
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static int transactionOf(JavaTickFixture f, int wireId) {
        for (int transaction = f.player.lastTransactionSent.get(); transaction > 0; transaction--) {
            Integer id = f.player.wireIdOf(transaction);
            if (id != null && id == wireId) return transaction;
        }
        throw new IllegalStateException("no ping " + wireId);
    }

    private static <T extends ClientboundPacket> PacketSendEvent<T> send(
            JavaTickFixture f, PacketType<T> type, T packet) {
        return new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
    }

    private static void slime(JavaTickFixture f) {
        BlockRegistry blocks = DataTables.defaults().registry();
        BlockPos base = new BlockPos(-2, FLOOR_Y, 0);
        int piston = blocks.with(blocks.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(
                base.east(), blocks.block("minecraft:slime_block").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        var packet = new ClientboundBlockEvent(base, 0, 5, blocks.blockIndex(piston));
        var event = send(f, ClientboundPackets.BLOCK_EVENT, packet);
        new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
