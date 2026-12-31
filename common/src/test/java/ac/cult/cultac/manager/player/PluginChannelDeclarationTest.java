package ac.cult.cultac.manager.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.exploit.ExploitC;
import ac.cult.cultac.events.packets.listeners.PacketConfigurationListener;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PluginChannelDeclarationTest {
    private static CultPlayer player() {
        OfflineCultTestBootstrap.installConfig();
        User user =
                TestUsers.create(new User.Profile(UUID.randomUUID(), ".Plugin_Channel_Test"), new EmbeddedChannel());
        return new CultPlayer(user);
    }

    private static List<String> declaredChannels(int count) {
        List<String> channels = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            channels.add("example-networking-api-v1:declared_channel_" + i);
        }
        return channels;
    }

    private static byte[] declaration(List<String> channels) {
        return String.join("\0", channels).getBytes(StandardCharsets.UTF_8);
    }

    /** A declaration of exactly {@code length} bytes, for lengths near the ordinary payload cap. */
    private static byte[] declarationOfLength(int length) {
        List<String> channels = new ArrayList<>();
        for (int i = 0; i < 63; i++) channels.add(channelOfLength("example:c" + i + "_", 127));
        channels.add(channelOfLength("example:last_", length - 63 * 128));
        byte[] payload = declaration(channels);
        assertEquals(length, payload.length);
        return payload;
    }

    private static String channelOfLength(String prefix, int length) {
        return prefix + "x".repeat(length - prefix.length());
    }

    private static PacketReceiveEvent<ServerboundCustomPayload> configuration(
            CultPlayer player, String channel, byte[] data) {
        var packet = new ServerboundCustomPayload(channel, data);
        var event = new PacketReceiveEvent<>(
                player.user, ConnectionPhase.CONFIGURATION, ServerboundPackets.CUSTOM_PAYLOAD, packet);
        new PacketConfigurationListener().onCustomPayload(event, player, packet);
        return event;
    }

    private static PacketReceiveEvent<ServerboundCustomPayload> play(CultPlayer player, String channel, byte[] data) {
        var packet = new ServerboundCustomPayload(channel, data);
        var event =
                new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.CUSTOM_PAYLOAD, packet);
        player.pluginChannelManager.onCustomPayload(event, player, packet);
        return event;
    }

    private static int violations(CultPlayer player) {
        return (int) player.checkManager.getCheck(ExploitC.class).getViolations();
    }

    @Test
    void largeDeclarationRegistersItsChannelsWithBothSpellings() {
        for (String spelling : List.of("minecraft:register", "REGISTER")) {
            CultPlayer player = player();
            List<String> channels = declaredChannels(400);
            byte[] payload = declaration(channels);
            assertTrue(payload.length > PluginChannelManager.MAX_FORWARDED_CHANNEL_LIST_BYTES);
            assertTrue(payload.length <= PluginChannelManager.MAX_PAYLOAD_BYTES);

            var event = configuration(player, spelling, payload);

            assertTrue(event.isCancelled(), spelling);
            assertEquals(0, violations(player), spelling);
            assertTrue(player.pluginChannelManager.getRegisteredChannels().containsAll(channels), spelling);
            assertEquals(
                    channels.size(),
                    player.pluginChannelManager.getRegisteredChannels().size(),
                    spelling);
            assertTrue(player.pluginChannelManager.getPayloadChannels().isEmpty(), spelling);
        }
    }

    @Test
    void largeUndeclarationRemovesItsChannelsWithBothSpellings() {
        for (String spelling : List.of("minecraft:unregister", "UNREGISTER")) {
            CultPlayer player = player();
            List<String> channels = declaredChannels(400);
            configuration(player, "minecraft:register", declaration(channels));

            var event = configuration(player, spelling, declaration(channels));

            assertTrue(event.isCancelled(), spelling);
            assertEquals(0, violations(player), spelling);
            assertTrue(player.pluginChannelManager.getRegisteredChannels().isEmpty(), spelling);
        }
    }

    @Test
    void redeclarationOnEachConfigurationAndPlayEntryDoesNotFlagOrUsePayloadChannels() {
        CultPlayer player = player();
        List<String> channels = declaredChannels(400);
        byte[] payload = declaration(channels);
        for (int entry = 0; entry < 3; entry++) {
            assertTrue(configuration(player, "minecraft:register", payload).isCancelled());
            assertTrue(play(player, "minecraft:register", payload).isCancelled());
        }
        assertEquals(0, violations(player));
        assertEquals(
                channels.size(),
                player.pluginChannelManager.getRegisteredChannels().size());
        assertTrue(player.pluginChannelManager.getPayloadChannels().isEmpty());

        for (int i = 0; i < PluginChannelManager.MAX_PAYLOAD_CHANNELS; i++) {
            configuration(player, "example:payload_" + i, new byte[1]);
        }
        assertEquals(0, violations(player));
    }

    @Test
    void ordinaryChannelPayloadOverItsBoundFlagsAndIsCancelled() {
        CultPlayer player = player();
        var accepted = configuration(player, "example:data", new byte[PluginChannelManager.MAX_PAYLOAD_BYTES]);
        assertFalse(accepted.isCancelled());
        assertEquals(0, violations(player));

        var oversized = configuration(player, "example:data", new byte[PluginChannelManager.MAX_PAYLOAD_BYTES + 1]);
        assertTrue(oversized.isCancelled());
        assertEquals(1, violations(player));

        var oversizedPlay = play(player, "example:data", new byte[PluginChannelManager.MAX_PAYLOAD_BYTES + 1]);
        assertTrue(oversizedPlay.isCancelled());
        assertEquals(2, violations(player));
    }

    @Test
    void aModListBeyondTheByteBoundIsForwarded() {
        CultPlayer player = player();
        var event = configuration(player, "minecraft:mod_list", new byte[PluginChannelManager.MAX_PAYLOAD_BYTES + 1]);
        assertFalse(event.isCancelled());
        assertEquals(0, violations(player));
    }

    @Test
    void channelListBeyondTheVanillaPayloadBoundFlagsAndIsCancelled() {
        CultPlayer player = player();
        byte[] atBound = new byte[PluginChannelManager.MAX_PAYLOAD_BYTES];
        Arrays.fill(atBound, (byte) 'a');
        assertTrue(configuration(player, "minecraft:register", atBound).isCancelled());
        assertEquals(0, violations(player));
        assertTrue(player.pluginChannelManager.getRegisteredChannels().isEmpty());

        byte[] beyond = new byte[PluginChannelManager.MAX_PAYLOAD_BYTES + 1];
        Arrays.fill(beyond, (byte) 'a');
        assertTrue(configuration(player, "minecraft:register", beyond).isCancelled());
        assertEquals(1, violations(player));
        assertTrue(play(player, "minecraft:unregister", beyond).isCancelled());
        assertEquals(2, violations(player));
        assertTrue(player.pluginChannelManager.getRegisteredChannels().isEmpty());
    }

    @Test
    void distinctPayloadChannelPastTheLimitFlags() {
        CultPlayer player = player();
        for (int i = 0; i < PluginChannelManager.MAX_PAYLOAD_CHANNELS; i++) {
            configuration(player, "example:payload_" + i, new byte[1]);
        }
        assertEquals(0, violations(player));
        configuration(player, "example:payload_0", new byte[1]);
        assertEquals(0, violations(player));

        configuration(player, "example:payload_extra", new byte[1]);
        assertEquals(1, violations(player));
    }

    @Test
    void oversizedVerboseNamesChannelSizeAndChannelCount() {
        byte[] list = "a:one\0\0a:two\0a:three\0".getBytes(StandardCharsets.UTF_8);
        assertEquals(
                "Plugin message data too large: " + list.length + " bytes, 3 channels, minecraft:register",
                PluginChannelManager.oversizedVerbose("minecraft:register", list, true));
        assertEquals(
                "Plugin message data too large: " + list.length + " bytes, 3 channels, REGISTER",
                PluginChannelManager.oversizedVerbose("REGISTER", list, true));
        assertEquals(
                "Plugin message data too large: 9000 bytes, example:data",
                PluginChannelManager.oversizedVerbose("example:data", new byte[9000], false));
        String longChannel = "example:" + "x".repeat(200);
        assertEquals(
                "Plugin message data too large: 1 bytes, " + longChannel.substring(0, 64) + "...",
                PluginChannelManager.oversizedVerbose(longChannel, new byte[1], false));
        assertEquals(
                "Plugin message data too large: 1 bytes, malformed channel",
                PluginChannelManager.oversizedVerbose("Example:Data", new byte[1], false));
        assertEquals(
                "Plugin message data too large: 1 bytes, malformed channel",
                PluginChannelManager.oversizedVerbose("example:data hello", new byte[1], false));
        assertEquals(0, PluginChannelManager.channelCount(new byte[3]));
    }

    @Test
    void anOverlongDeclaredNameIsForwardedButNotKept() {
        CultPlayer player = player();
        String atLimit = "example:" + "n".repeat(PluginChannelManager.MAX_REGISTERED_CHANNEL_LENGTH - 8);
        String overlong = atLimit + "n";
        List<String> channels = List.of("example:kept_channel", atLimit, overlong);

        var event = configuration(player, "minecraft:register", declaration(channels));

        assertFalse(event.isCancelled());
        assertEquals(0, violations(player));
        assertTrue(player.pluginChannelManager.getRegisteredChannels().contains("example:kept_channel"));
        assertTrue(player.pluginChannelManager.getRegisteredChannels().contains(atLimit));
        assertFalse(player.pluginChannelManager.getRegisteredChannels().contains(overlong));
    }

    @Test
    void aChannelListWithinTheForwardingCapIsForwarded() {
        CultPlayer player = player();
        byte[] payload = declaration(declaredChannels(10));
        assertTrue(payload.length <= PluginChannelManager.MAX_FORWARDED_CHANNEL_LIST_BYTES);

        assertFalse(configuration(player, "minecraft:register", payload).isCancelled());
        assertFalse(play(player, "minecraft:unregister", payload).isCancelled());
        assertEquals(0, violations(player));
    }

    @Test
    void aChannelListAtTheForwardingCapIsForwardedAndOneByteMoreIsWithheld() {
        CultPlayer player = player();
        byte[] atCap = declarationOfLength(PluginChannelManager.MAX_FORWARDED_CHANNEL_LIST_BYTES);
        byte[] overCap = declarationOfLength(PluginChannelManager.MAX_FORWARDED_CHANNEL_LIST_BYTES + 1);

        assertFalse(configuration(player, "minecraft:register", atCap).isCancelled());
        assertFalse(play(player, "minecraft:register", atCap).isCancelled());
        assertEquals(0, player.cancelledPackets.get());
        assertTrue(configuration(player, "minecraft:register", overCap).isCancelled());
        assertTrue(play(player, "minecraft:unregister", overCap).isCancelled());
        assertEquals(2, player.cancelledPackets.get());
        assertEquals(0, violations(player));
    }
}
