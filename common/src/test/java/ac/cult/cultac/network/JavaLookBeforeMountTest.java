package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A client that has yet to handle the set_passengers that seats it runs LocalPlayer#sendPosition on foot: its Rot is
 * the look of the tick's travel, and a Pos in the next tick, sent without a rotation, travels with that look.
 */
class JavaLookBeforeMountTest {
    private static final int BOAT = 3382;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 BOAT_AT = new Vec3(5.5, FLOOR_Y, 5.5);
    private static final float TURNED = -90.0F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void theNextMoveTravelsWithTheLookSentBeforeTheClientMounts() throws Exception {
        try (var f = beforeMount()) {
            seat(f);
            turn(f);
            f.input(FORWARD);
            PredictionResult result = walk(f, TURNED);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void aMoveAlongTheLookBeforeThatOneFlags() throws Exception {
        try (var f = beforeMount()) {
            seat(f);
            turn(f);
            f.input(FORWARD);
            assertRejected(walk(f, 0.0F), "InputKeys");
        }
    }

    /** From the ping before the set_passengers on, the Rot can be the one LocalPlayer#tick sends for a passenger. */
    @Test
    void aRotAfterThePingBeforeTheMountCanBeAPassengers() throws Exception {
        try (var f = beforeMount()) {
            seat(f);
            int mount = f.player.compensatedEntities.vehicles.serverPlayerVehicleTransaction;
            f.pongThrough(mount - 2);
            rot(f);
            assertFalse(f.player.packetStateData.hasPassengerRotationThisClientTick());
            f.tickEnd();
            f.pongThrough(mount - 1);
            rot(f);
            assertTrue(f.player.packetStateData.hasPassengerRotationThisClientTick());
        }
    }

    private static JavaTickFixture beforeMount() throws Exception {
        var f = new JavaTickFixture();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(START, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_AT, 0, 0.0F, 0);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tick(START, true);
        return f;
    }

    /** The server seats the player in the boat behind two pings the client has yet to answer. */
    private static void seat(JavaTickFixture f) {
        f.player.sendTrailingTransaction();
        f.player.sendTrailingTransaction();
        f.setPassengers(BOAT, List.of(f.player.entityID));
    }

    private static void turn(JavaTickFixture f) {
        rot(f);
        f.tickEnd();
    }

    private static void rot(JavaTickFixture f) {
        var rot = new ServerboundMovePlayer(0, 0, 0, TURNED, 0.0F, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
    }

    /** A first step forward from rest along {@code yaw}, reported without a rotation. */
    private static PredictionResult walk(JavaTickFixture f, float yaw) {
        Vec3 to = START.add(ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, yaw));
        var pos = new ServerboundMovePlayer(to.x, to.y, to.z, 0.0F, 0.0F, true, false, true, false);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, pos), f.player, pos);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
