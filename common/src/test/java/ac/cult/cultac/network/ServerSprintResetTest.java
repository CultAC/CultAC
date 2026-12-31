package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A server that handles START_SPRINTING and a knockback hit in one tick ends it with the sprint clear and sends the
 * cleared shared flag, which equals the last one it sent, before movement_speed without the sprint modifier
 * (ServerEntity#sendDirtyEntityData). LocalPlayer#aiStep starts the sprint again on the cleared flag, which adds the
 * modifier back, and announces nothing, since LocalPlayer#wasSprinting is still set. Without the cleared flag the client
 * keeps its sprint flag and only loses the modifier.
 */
class ServerSprintResetTest {
    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final float WALK_SPEED = 0.1F;
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final float YAW = 30.0F;

    @ParameterizedTest(name = "{0}, answered after {1} ticks, flag cleared too: {2}")
    @CsvSource({
        "V_1_21_4, 1, true", "V_1_21_11, 1, true", "V_1_21_11, 2, true", "V_1_21_11, 5, true", "V_26_2, 1, true",
        "V_26_3, 1, true", "V_26_3, 5, true", "V_1_21_11, 1, false", "V_1_21_11, 5, false", "V_26_3, 1, false"
    })
    void theTicksAfterTheResetAreExact(ClientVersion version, int answered, boolean flagCleared) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.place(new Vec3(0.5, FLOOR_Y, -3.5), Vec3.ZERO);
            f.player.xRot = YAW;
            f.input(SPRINT);
            Vec3[] state = {new Vec3(0.5, FLOOR_Y, -3.5), Vec3.ZERO};
            f.command(PlayerCommandAction.START_SPRINTING);
            move(f, state, SPRINT_SPEED);

            if (flagCleared) clearFlag(f);
            dropModifier(f);
            for (int tick = 1; tick < answered; tick++) move(f, state, SPRINT_SPEED);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 4; tick++) move(f, state, flagCleared ? SPRINT_SPEED : WALK_SPEED);
        }
    }

    private static void move(JavaTickFixture f, Vec3[] state, float speed) {
        Vec3 delta = state[1].add(ClientMoveInput.of(f, SPRINT, 1.0F, speed, YAW));
        state[0] = state[0].add(delta.x, 0.0, delta.z);
        state[1] = new Vec3(delta.x * FRICTION, 0.0, delta.z * FRICTION);
        PredictionResult result = f.tick(state[0], true);
        assertTrue(exact(result), describe(result));
    }

    private static void clearFlag(JavaTickFixture f) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.ENTITY_SHARED_FLAGS, (byte) 0, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void dropModifier(JavaTickFixture f) {
        var packet = new ClientboundUpdateAttributes(
                f.player.entityID, List.of(new AttributeSnapshot("minecraft:movement_speed", 0.1F, List.of())));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
