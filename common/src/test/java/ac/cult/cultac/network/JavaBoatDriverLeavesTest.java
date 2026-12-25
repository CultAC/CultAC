package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaBoatMountWhileGlidingTest.inWorld;
import static ac.cult.cultac.network.JavaBoatMountWhileGlidingTest.transactionOf;
import static ac.cult.cultac.network.JavaBoatMountWhileGlidingTest.write;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Another player steers a boat the local player sits in, then leaves. AbstractBoat#tick clears the motion of a boat the
 * client does not steer in each tick, so the new driver starts from rest, or from a motion the client handled after the
 * last such tick.
 */
class JavaBoatDriverLeavesTest {
    private static final int BOAT = 101;
    private static final int DRIVER = 102;
    private static final Vec3 REST = Vec3.ZERO;
    private static final Vec3 MOTION = new Vec3(0, 0.19, 0.05);

    /** {@code later}: the boat's ticks between the motion and the driver's leave; {@code observe}: no setbacks. */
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
        try (var f = passenger(version, type, observe)) {
            motion(f);
            for (int tick = 0; tick < later; tick++) f.rideTick();
            Vec3 velocity = leave(f, later == 0 ? MOTION : REST);
            for (Travel travel : travels(velocity)) {
                PredictionResult result = f.rideTick(travel.to, travel.onGround);
                assertFalse(result.isExempt(), describe(result));
                assertTrue(exact(result), travel + ": " + describe(result));
            }
        }
    }

    private record Travel(Vec3 to, boolean onGround) {}

    /** AbstractBoat#floatBoat and Entity#move from the stone floor, without a key. */
    private static List<Travel> travels(Vec3 velocity) {
        var travels = new ArrayList<Travel>();
        Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
        for (int tick = 0; tick < 14; tick++) {
            float friction = at.y - 0.001 < FLOOR_Y ? 0.6F : 0.9F;
            velocity = new Vec3(0, velocity.y - 0.04, velocity.z * friction);
            double y = Math.max(at.y + velocity.y, FLOOR_Y);
            boolean ground = y != at.y + velocity.y;
            at = new Vec3(at.x, y, at.z + velocity.z);
            if (ground) velocity = new Vec3(0, 0, velocity.z);
            travels.add(new Travel(at, ground));
        }
        return travels;
    }

    private static JavaTickFixture passenger(ClientVersion version, String type, boolean observe) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", observe);
        f.player.platformPlayer = inWorld();
        f.player.recordProvenance(true);
        f.player.xRot = 0;
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
        f.place(at, Vec3.ZERO);
        f.addRemotePlayer(DRIVER, at, GameMode.SURVIVAL);
        f.addEntity(BOAT, "minecraft:" + type, at);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).onGround = true;
        ride(f, REST, DRIVER, f.player.entityID);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        for (int tick = 0; tick < 6; tick++) f.rideTick();
        return f;
    }

    private static Vec3 leave(JavaTickFixture f, Vec3 velocity) {
        return ride(f, velocity, f.player.entityID);
    }

    /** The client handles the rider list and what CultAC writes behind it; the boat's motion after that. */
    private static Vec3 ride(JavaTickFixture f, Vec3 velocity, Integer... riders) {
        var passengers = new ClientboundSetPassengers(BOAT, List.of(riders));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, passengers, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, passengers);
        var wire = new ArrayList<Object>();
        write(f, wire, event.writesAfter());
        event.tasksAfter().forEach(Runnable::run);
        for (Object packet : wire) {
            if (packet instanceof Integer transaction) {
                f.pongThrough(transaction);
            } else if (packet instanceof ClientboundPing ping) {
                f.pongThrough(transactionOf(f, ping.id()));
            } else if (packet instanceof ClientboundMoveVehicle move) {
                f.moveVehicle(
                        new Vec3(move.position().x(), move.position().y(), move.position().z()), 0F, 0F, true);
            } else if (packet instanceof ClientboundEntityMotion motion && motion.entityId() == BOAT) {
                velocity = received(f, motion);
            }
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        return velocity;
    }

    private static Vec3 received(JavaTickFixture f, ClientboundEntityMotion motion) {
        return PacketCodecUtil.clientVelocityFromObserved(
                ProtocolVersion.MODEL,
                f.player.getClientVersion(),
                new Vec3(motion.velocity().x(), motion.velocity().y(), motion.velocity().z()));
    }

    private static void motion(JavaTickFixture f) {
        f.player.sendTransaction();
        var packet = new ClientboundEntityMotion(BOAT, new Vec3d(MOTION.x, MOTION.y, MOTION.z));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
        f.player.packetEntityReplication.onSetEntityMotion(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
