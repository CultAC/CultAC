package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.utils.latency.ClientInterpolationOptIn;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The client's declaration of {@link ClientInterpolationOptIn#CHANNEL}, observed from its plugin channel lists. */
class ClientInterpolationOptInTest {
    @Test
    void aDeclarationFollowsRegisterAndUnregisterInPlay() throws Exception {
        try (var f = new JavaTickFixture()) {
            var optIn = f.player.interpolationOptIn;
            channels(f, ConnectionPhase.PLAY, "minecraft:register", "fabric:registry/sync\0antistutter:linear_3");
            assertTrue(optIn.isDeclared());
            channels(f, ConnectionPhase.PLAY, "minecraft:unregister", "antistutter:linear_3");
            assertFalse(optIn.isDeclared());
            assertTrue(f.player.pluginChannelManager.getRegisteredChannels().contains("fabric:registry/sync"));
        }
    }

    @Test
    void theOfferIsFixedForThePlaySessionAtItsLogin() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = LinearInterpolationOfferTest.proxy(true)) {
            var optIn = f.player.interpolationOptIn;
            LinearInterpolationOfferTest.login(f);
            LinearInterpolationOfferTest.key(false);
            channels(f, ConnectionPhase.PLAY, "minecraft:register", "antistutter:linear_3");
            assertTrue(optIn.linearForNewEntities());
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, new Vec3(0.5, 64, 0.5), 0, 0, 0);
            assertTrue(f.player.compensatedEntities.getEntity(100).usesLinearInterpolationHandler());
            LinearInterpolationOfferTest.reconfigure(f);
            LinearInterpolationOfferTest.login(f);
            channels(f, ConnectionPhase.PLAY, "minecraft:register", "antistutter:linear_3");
            assertFalse(optIn.isOffered());
            assertFalse(optIn.linearForNewEntities());
        }
    }

    static void channels(JavaTickFixture f, ConnectionPhase phase, String channel, String list) {
        var payload = new ServerboundCustomPayload(channel, list.getBytes(StandardCharsets.UTF_8));
        var event = new PacketReceiveEvent<>(f.fixture.user, phase, ServerboundPackets.CUSTOM_PAYLOAD, payload);
        f.player.pluginChannelManager.onCustomPayload(event, f.player, payload);
    }
}
