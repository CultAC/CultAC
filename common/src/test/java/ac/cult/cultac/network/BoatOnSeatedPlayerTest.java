package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AbstractBoat#canVehicleCollide admits every pushable entity that is no passenger of the same vehicle, so a boat that
 * falls onto another one stops on the head of the player who sits in it, and Entity#move sets onGround.
 */
class BoatOnSeatedPlayerTest {
    private static final int BOAT = 100;

    private static final int LOWER = 101;

    private static final int RIDER = 102;

    private static final double TOP = FLOOR_Y;

    /** The second tick of the fall would end at 0.12 below the ledge. */
    private static final double HEAD = TOP - 0.0892;

    /** AbstractBoat's passenger attachment, Player's vehicle attachment and the height of a standing player. */
    private static final double HEAD_OVER_BOAT = 0.1875 - 0.6 + 1.8F;

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Disabled("Not ported: d81e593a")
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_3"})
    void theBoatStandsOnTheHead(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = fall(protocol, version)) {
            PredictionResult landed = f.rideTick(at(HEAD), true);
            assertTrue(landed.getFlags().isEmpty(), describe(landed));
            assertEquals(0.0, ground(f), "landed");
            // The lower boat ticks after the ridden one. From then on the head is inside the boat, which falls through.
            sync(f, HEAD - HEAD_OVER_BOAT + 1.0E-6);
            PredictionResult stands = f.rideTick(at(HEAD), true);
            assertTrue(stands.getFlags().isEmpty(), describe(stands));
            assertEquals(0.0, ground(f), "stands");
            PredictionResult fell = f.rideTick(at(HEAD - 0.04), false);
            assertTrue(fell.getFlags().isEmpty(), describe(fell));
            assertEquals(0.0, ground(f), "fell on");
        }
    }

    /** A boat whose ledge is gone, one tick into its fall. */
    private static JavaTickFixture fall(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        var f = JavaTickFixture.olderHost(protocol, version);
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        f.place(at(TOP), Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at(TOP), 0, 0, 0);
        f.player.compensatedEntities.addEntity(LOWER, EntityTypeIds.OAK_BOAT, at(HEAD - HEAD_OVER_BOAT), 0, 0, 0);
        f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, at(HEAD - HEAD_OVER_BOAT), 0, 0, 0);
        f.setPassengers(LOWER, List.of(RIDER));
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
        f.tickEnd();
        for (int tick = 0; tick < 10; tick++) f.rideTick(at(TOP), true);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        PredictionResult first = f.rideTick(at(TOP - 0.04), false);
        assertTrue(first.getFlags().isEmpty(), describe(first));
        assertEquals(0.0, ground(f), "the fall began");
        return f;
    }

    private static void sync(JavaTickFixture f, double y) {
        var packet = new ClientboundEntityPositionSync(LOWER, new PositionPath.Linear(vec3d(at(y))), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5, y, 0.5);
    }

    private static double ground(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }
}
