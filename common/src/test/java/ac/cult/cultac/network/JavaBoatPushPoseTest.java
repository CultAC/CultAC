package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A boat that ticks after the player steps into the player's standing box. Player#updatePlayerPose tests the box in the
 * player's own tick, so AbstractBoat#tick pushes a player who still stands.
 */
class JavaBoatPushPoseTest {
    private static final int BOAT = 101;
    private static final Vec3 START = new Vec3(0.5, 67.0, 0.5);
    private static final double BOAT_ABOVE = 0.7;

    static List<ClientVersion> versions() {
        return List.of(ClientVersion.V_1_21_4, ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    }

    @ParameterizedTest
    @MethodSource("versions")
    void aBoatPushesThePlayerItsOwnStepReaches(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
            f.place(START, new Vec3(0, -0.1, 0));
            f.addEntity(BOAT, "minecraft:oak_boat", START.add(1.5, BOAT_ABOVE, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            sync(f, START.add(0.6, BOAT_ABOVE, 0));
            // The boat's three steps end 1.2, 0.9 and 0.6 beside the player: past its reach, in it, and in it.
            Vec3 at = START;
            Vec3 velocity = new Vec3(0, -0.1, 0);
            for (int tick = 0; tick < 3; tick++) {
                at = at.add(velocity.x, velocity.y, velocity.z);
                PredictionResult result = f.tick(at, false);
                assertFalse(result.isExempt(), describe(result));
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                velocity = new Vec3(velocity.x * 0.91F, (velocity.y - 0.08) * 0.98F, 0);
                if (tick == 1) velocity = velocity.add(push(at.x - (START.x + 0.9)), 0, 0);
            }
        }
    }

    /** The boat ticks first, as every entity does after a respawn that keeps the level. */
    @ParameterizedTest
    @MethodSource("versions")
    void aBoatThatStepsFirstLeavesThePlayerNoRoomToStand(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
            f.place(START, new Vec3(0, -0.1, 0));
            f.addEntity(BOAT, "minecraft:oak_boat", START.add(1.5, BOAT_ABOVE, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.compensatedEntities.appendSelfToClientTickOrder();
            sync(f, START.add(0.6, BOAT_ABOVE, 0));
            // The step to 0.9 pushes the standing player, who then swims in the air: the last step finds no one.
            Vec3 at = START;
            Vec3 velocity = new Vec3(0, -0.1, 0);
            for (int tick = 0; tick < 4; tick++) {
                if (tick == 1) velocity = velocity.add(push(at.x - (START.x + 0.9)), 0, 0);
                at = at.add(velocity.x, velocity.y, velocity.z);
                PredictionResult result = f.tick(at, false);
                assertFalse(result.isExempt(), describe(result));
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                velocity = new Vec3(velocity.x * 0.91F, (velocity.y - 0.08) * 0.98F, 0);
            }
        }
    }

    /** Entity#push along one axis for a distance below 1. */
    private static double push(double x) {
        return x / Math.sqrt(Math.abs(x)) * 0.05F;
    }

    private static void sync(JavaTickFixture f, Vec3 to) {
        var packet = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
