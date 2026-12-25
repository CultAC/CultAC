package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AbstractNautilus#tickRidden turns the root half of the way from its own yaw to the controller's before
 * LivingEntity#travel. One that comes under control during its interpolation steps reports their target, so its own
 * yaw is the step's plus that turn.
 */
class NautilusHandOverTurnTest {
    private static final int NAUTILUS = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y + 2, 0.5);
    private static final float STEP_YAW = 45.0F;
    private static final float RIDER_YAW = 90.0F;

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aNautilusMountedDuringItsStepsTurnsHalfOfTheWay(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            f.water(new BlockPos(-4, FLOOR_Y, -4), new BlockPos(4, FLOOR_Y + 5, 4));
            f.place(AT.add(3, 0, 0), Vec3.ZERO);
            f.addEntity(NAUTILUS, "minecraft:nautilus", AT);
            f.pongThrough(f.player.lastTransactionSent.get());
            var nautilus = (PacketEntityNautilus) f.player.compensatedEntities.getEntity(NAUTILUS);
            nautilus.isTame = true;
            nautilus.hasSaddle = true;
            for (int tick = 0; tick < 5; tick++) f.tickEnd();
            turn(f);
            f.setPassengers(NAUTILUS, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(nautilus));
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));

            float stepped = STEP_YAW / 3.0F;
            rideTick(f);
            assertEquals(stepped + (RIDER_YAW - stepped) * 0.5F, nautilus.clientPhysicalYaw, 1.0E-4F);
        }
    }

    /** The rider's Rot and the report of the steps' target. */
    private static void rideTick(JavaTickFixture f) {
        var rot = new ServerboundMovePlayer(0, 0, 0, RIDER_YAW, 0.0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(AT, STEP_YAW, 0.0F, false);
    }

    private static void turn(JavaTickFixture f) {
        var packet = new ClientboundMoveEntity(NAUTILUS, EntityDelta.ZERO, STEP_YAW, 0.0F, false, false, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
