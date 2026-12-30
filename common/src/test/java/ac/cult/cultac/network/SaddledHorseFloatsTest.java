package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A server spawns a horse in deep water, seats the player on it, syncs its position and saddles it before one client
 * tick. InterpolationHandler#interpolateTo starts a path to the place the horse already stands at, since a spawned
 * entity has none, and ServerboundMoveVehiclePacket#fromEntity names its target for two ticks while the horse floats.
 */
class SaddledHorseFloatsTest {
    private static final int HORSE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The heights above START a stock client reports, tick by tick. */
    private static final double[] RISE = {
        0, 0, 0.09799999791384, 0.183399996817116, 0.28671999606371, 0.40437599579859, 0.53350079609499
    };

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theHorseFloatsUpExactly(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            mount(f);
            for (int tick = 0; tick < RISE.length; tick++) {
                JavaTickFixture.assertVehicleExact(f.rideTick(START.add(0, RISE[tick], 0), false), tick);
            }
        }
    }

    @Test
    void aHorseThatRisesFasterIsRejected() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            mount(f);
            for (int tick = 0; tick < 6; tick++) f.rideTick(START.add(0, RISE[tick], 0), false);
            PredictionResult result = f.rideTick(START.add(0, RISE[6] + 0.03, 0), false);
            JavaTickFixture.assertRejected(result, "VehicleOffset");
        }
    }

    private static void mount(JavaTickFixture f) {
        f.water(new BlockPos(-5, (int) FLOOR_Y, -5), new BlockPos(5, (int) FLOOR_Y + 4, 5));
        f.place(START.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(HORSE, "minecraft:horse", START);
        f.setPassengers(HORSE, List.of(f.player.entityID));
        var sync = new ClientboundEntityPositionSync(
                HORSE, new PositionPath.Linear(JavaTickFixture.vec3d(START)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.isTame = true;
        horse.hasSaddle = true;
        f.player.compensatedEntities.vehicles.markSaddleControlSwitch(horse, false);
    }
}
