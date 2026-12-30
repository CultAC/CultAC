package ac.cult.cultac.network;

import static ac.cult.cultac.network.HorsePushedBeforeSaddleTest.HORSE;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A pushed horse saddled one tick after a server move that names the place it already stands on. ServerEntity repeats
 * the position of a resting entity every 60 ticks, and InterpolationHandler#interpolateTo starts its three steps for it.
 * While they run ServerboundMoveVehiclePacket#fromEntity reports the target, and InterpolationHandler#interpolate
 * carries the first travel into that target one tick later: the first ride move names the old place, the second holds
 * two travels. The positions come from a vanilla 1.21.11 capture, moved onto the fixture's floor.
 */
class HorseSaddledFirstRideTickTest {
    private static final Vec3 HORSE_AT = new Vec3(0.5, FLOOR_Y, 3.5);
    /** The sneaking walk against the horse, one client tick each; NaN is a tick without a movement packet. */
    private static final double[] WALK = {
        1.329400003395, 1.374852410507, 1.429069431068, 1.488071931126, 1.549687303295, 1.612729303801,
        1.67655024347, 1.740796483971, 1.805274938753, 1.869880182549, 1.934554653152, 1.999266921598,
        2.063999827668, 2.128744001882, 2.193494328503, 2.258248014339, 2.323003534307, 2.38776005571,
        2.452517123898, 2.51727449063, 2.532465763229, 2.520978542592, 2.494633765474, 2.509649518891,
        2.497489946617, 2.520250822779, 2.512587125218, 2.488118423153, 2.504158513668, 2.492420477907,
        2.515411513032, 2.507751406166, 2.483163152128, 2.499137967258, 2.537260220727, 2.538415324265,
        2.519415801528, 2.488929837841, 2.501684503129, 2.538048554579, Double.NaN, 2.518526503115,
        2.487732792313, 2.500319427656, 2.536591734746, Double.NaN, 2.516984945691, 2.48610608245,
        2.498646224557, 2.534893146337, Double.NaN, 2.515211933389, 2.484247748235, 2.496741304572,
        2.532962790518, Double.NaN, 2.513198087675, 2.482137609445, 2.494578589755, 2.530771369189,
        2.501307923375, 2.485220880092
    };
    /** The horse's last set_entity_motion, and the ticks from it to the walk: a rest of it is left at the saddle. */
    private static final Vec3 FALL = new Vec3(0, -0.0783739241897089, 0);

    private static final int IDLE_TICKS = 57;
    /** The tick of the walk after which the server names the horse's place for the first time. */
    private static final int FIRST_SERVER_MOVE = 6;
    /** The capture's second MoveVehicle after the click. */
    private static final Vec3 SECOND_MOVE = HORSE_AT.add(0, 0, 1.2169789261946);

    @Test
    void theFirstTwoTravelsArriveTogether() throws Exception {
        try (var ignored = observeOnly();
                var f = pushedAndMounted(true)) {
            PredictionResult first = f.rideTick(HORSE_AT, true);
            assertTrue(!first.hasEffectiveFlags(), describe(first));
            PredictionResult second = f.rideTick(SECOND_MOVE, true);
            assertTrue(exact(second), describe(second));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** The two travels bound the second move: farther flags. */
    @Test
    void aSecondMoveBeyondBothTravelsFlags() throws Exception {
        try (var ignored = observeOnly();
                var f = pushedAndMounted(true)) {
            f.rideTick(HORSE_AT, true);
            PredictionResult second = f.rideTick(SECOND_MOVE.add(0, 0, 0.05), true);
            assertTrue(second.hasFlag(VehicleOffset.class), describe(second));
        }
    }

    /** A horse that is not on its steps reports its own place, so no travel waits for the second move. */
    @Test
    void bothTravelsWithoutAServerMoveFlag() throws Exception {
        try (var ignored = observeOnly();
                var f = pushedAndMounted(false)) {
            f.rideTick(HORSE_AT, true);
            PredictionResult second = f.rideTick(SECOND_MOVE, true);
            assertTrue(second.hasFlag(VehicleOffset.class), describe(second));
        }
    }

    /** The walk, the mount, one passive tick, then the server's move, one more passive tick and the saddle. */
    private static JavaTickFixture pushedAndMounted(boolean serverMove) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getCheck(VehicleOffset.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        f.place(new Vec3(HORSE_AT.x, FLOOR_Y, 1.3), Vec3.ZERO);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.addEntity(HORSE, "minecraft:horse", HORSE_AT);
        f.entityMotion(HORSE, FALL);
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());

        for (int tick = 0; tick < IDLE_TICKS; tick++) f.tickEnd();
        f.input(new ServerboundPlayerInput(true, false, false, false, false, true, false));
        for (int i = 0; i < WALK.length; i++) {
            if (i == FIRST_SERVER_MOVE) restingMove(f);
            if (i == WALK.length - 2) {
                f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            }
            if (Double.isNaN(WALK[i])) f.tickEnd();
            else f.tick(new Vec3(HORSE_AT.x, FLOOR_Y, WALK[i]), true);
        }
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.rideTick();
        if (serverMove) restingMove(f);
        f.rideTick();
        HorsePushedBeforeSaddleTest.saddle(f);
        return f;
    }

    /** ServerEntity#sendChanges's move of an entity that stands still, handled by the client. */
    private static void restingMove(JavaTickFixture f) {
        var packet = new ClientboundMoveEntity(
                HORSE, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), 0, 0, true, true, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
