package ac.cult.cultac.platform.velocity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.platform.api.PlatformLoader;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VelocityClientAdmissionTest {
    private Object originalLoader;
    private Object originalConfig;

    @BeforeEach
    void installLoader() throws ReflectiveOperationException {
        originalLoader = swap("loader", mock(PlatformLoader.class, RETURNS_DEEP_STUBS));
        originalConfig = swap("configManager", observeOnly(false));
    }

    @AfterEach
    void restoreLoader() throws ReflectiveOperationException {
        swap("loader", originalLoader);
        swap("configManager", originalConfig);
    }

    @ParameterizedTest
    @ValueSource(ints = {47, 767})
    void outdatedClientsWithoutViaAreDisconnectedBeforeProtocolResolution(int protocol) {
        Player player = player(protocol);
        var channel = new EmbeddedChannel();
        try {
            assertTrue(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player).disconnect(Component.text("Outdated client! Please use Minecraft 1.21.2 or newer."));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {768, 774})
    void clientsFrom1212OnwardAreAdmitted(int protocol) {
        Player player = player(protocol);
        var channel = new EmbeddedChannel();
        try {
            assertFalse(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player, never()).disconnect(any(Component.class));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {47, 767})
    void outdatedClientsBehindViaAreDisconnected(int original) {
        Player player = player(774);
        var channel = viaChannel(original);
        try {
            assertTrue(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player).disconnect(Component.text("Outdated client! Please use Minecraft 1.21.2 or newer."));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {768, 774})
    void supportedClientsBehindViaAreAdmitted(int original) {
        Player player = player(774);
        var channel = viaChannel(original);
        try {
            assertFalse(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player, never()).disconnect(any(Component.class));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void newerClientsBehindViaAreRefused() {
        Player player = player(774);
        var channel = viaChannel(VelocityProtocols.NEWEST.protocol() + 1);
        try {
            assertTrue(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player).disconnect(VelocityTransport.REFUSED);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void the26_4SecondNumberBehindViaIsAdmittedAndItsNeighboursRefused() {
        int second = ac.cult.cultac.protocol.ProtocolVersion.V26_4_SECOND_PROTOCOL;
        for (int protocol : new int[] {second - 1, second, second + 1}) {
            Player player = player(774);
            var channel = viaChannel(protocol);
            try {
                assertEquals(protocol != second, VelocityProtocols.disconnectUnsupportedClient(player, channel));
                verify(player, protocol == second ? never() : times(1)).disconnect(VelocityTransport.REFUSED);
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void observeOnlyLetsUnsupportedClientsJoinUninspected() throws ReflectiveOperationException {
        Object config = swap("configManager", observeOnly(true));
        try {
            assertJoinsUninspected(player(767), new EmbeddedChannel());
            assertJoinsUninspected(player(774), viaChannel(VelocityProtocols.NEWEST.protocol() + 1));
        } finally {
            swap("configManager", config);
        }
    }

    @Test
    void failingOpenLetsUnsupportedClientsJoinUninspected() throws ReflectiveOperationException {
        Object config = swap("configManager", config(false, true));
        try {
            assertJoinsUninspected(player(767), new EmbeddedChannel());
            assertJoinsUninspected(player(774), viaChannel(VelocityProtocols.NEWEST.protocol() + 1));
        } finally {
            swap("configManager", config);
        }
    }

    private static void assertJoinsUninspected(Player player, EmbeddedChannel channel) {
        try {
            assertTrue(VelocityProtocols.disconnectUnsupportedClient(player, channel));
            verify(player, never()).disconnect(any(Component.class));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    static BaseConfigManager observeOnly(boolean observeOnly) {
        return config(observeOnly, false);
    }

    static BaseConfigManager config(boolean observeOnly, boolean failOpen) {
        return new BaseConfigManager() {
            @Override
            public boolean isObserveOnly() {
                return observeOnly;
            }

            @Override
            public boolean failsOpen() {
                return observeOnly || failOpen;
            }
        };
    }

    static Object swap(String name, Object value) throws ReflectiveOperationException {
        Field field = CultAPI.class.getDeclaredField(name);
        field.setAccessible(true);
        Object original = field.get(CultAPI.INSTANCE);
        field.set(CultAPI.INSTANCE, value);
        return original;
    }

    /** A Velocity that registers 26.4 under its second number gives it for the player and both codecs. */
    @Test
    void aPlayerVelocityKnowsBy26_4sSecondNumberIsRead() {
        int second = ac.cult.cultac.protocol.ProtocolVersion.V26_4_SECOND_PROTOCOL;
        for (int protocol : new int[] {second, 778}) {
            var channel = codecChannel(second);
            try {
                var versions = VelocityProtocols.read(velocityPlayer(protocol), channel);
                assertEquals(ac.cult.cultac.protocol.ProtocolVersion.V26_4, versions.observed());
                assertEquals(ac.cult.cultac.protocol.ProtocolVersion.V26_4, versions.client());
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    /** 26.4.1 has 26.4's tables under its own two numbers; its players stay 26.4.1 players. */
    @Test
    void a26_4_1PlayerIsAdmittedAndReadAsItsOwnVersion() {
        var version = ac.cult.cultac.protocol.ProtocolVersion.V26_4_1;
        int second = ac.cult.cultac.protocol.ProtocolVersion.V26_4_1_SECOND_PROTOCOL;
        for (int protocol : new int[] {second, version.protocol()}) {
            Player behindVia = player(774);
            var via = viaChannel(protocol);
            try {
                assertFalse(VelocityProtocols.disconnectUnsupportedClient(behindVia, via));
                verify(behindVia, never()).disconnect(VelocityTransport.REFUSED);
            } finally {
                via.finishAndReleaseAll();
            }
            var channel = codecChannel(second);
            try {
                var versions = VelocityProtocols.read(velocityPlayer(protocol), channel);
                assertEquals(version, versions.observed());
                assertEquals(version, versions.client());
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void aPlayerOfAnotherVersionThanItsCodecsIsNotRead() {
        var channel = codecChannel(ac.cult.cultac.protocol.ProtocolVersion.V26_4_SECOND_PROTOCOL);
        try {
            assertThrows(IllegalStateException.class, () -> VelocityProtocols.read(velocityPlayer(777), channel));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static EmbeddedChannel codecChannel(int protocol) {
        var channel = new EmbeddedChannel();
        channel.pipeline().addLast("minecraft-decoder", new WireCodec(new WireRegistry(new WireVersion(protocol))));
        channel.pipeline().addLast("minecraft-encoder", new WireCodec(new WireRegistry(new WireVersion(protocol))));
        return channel;
    }

    /** A player whose Velocity version carries {@code protocol}, a number the API of this build may not have. */
    private static Player velocityPlayer(int protocol) {
        ProtocolVersion version = mock(ProtocolVersion.class);
        when(version.getProtocol()).thenReturn(protocol);
        Player player = mock(Player.class);
        when(player.getProtocolVersion()).thenReturn(version);
        return player;
    }

    record WireVersion(int getProtocol) {}

    static final class WireRegistry {
        public final WireVersion version;

        WireRegistry(WireVersion version) {
            this.version = version;
        }
    }

    /** Shaped like Velocity's codecs, which keep the version of their packets in a registry. */
    static final class WireCodec extends ChannelDuplexHandler {
        private final WireRegistry registry;

        WireCodec(WireRegistry registry) {
            this.registry = registry;
        }
    }

    private static EmbeddedChannel viaChannel(int original) {
        var channel = new EmbeddedChannel();
        var connection = new ViaConnection(channel, false, new ViaInfo(new ViaVersion(original)));
        channel.pipeline().addLast("via-decoder", new ViaCodec(connection));
        channel.pipeline().addLast("via-encoder", new ViaCodec(connection));
        return channel;
    }

    record ViaVersion(int getOriginalVersion) {}

    record ViaInfo(ViaVersion protocolVersion) {}

    record ViaConnection(Channel getChannel, boolean isClientSide, ViaInfo getProtocolInfo) {}

    static final class ViaCodec extends ChannelDuplexHandler {
        private final ViaConnection connection;

        ViaCodec(ViaConnection connection) {
            this.connection = connection;
        }

        public ViaConnection connection() {
            return connection;
        }
    }

    private static Player player(int protocol) {
        Player player = mock(Player.class);
        when(player.getProtocolVersion()).thenReturn(ProtocolVersion.getProtocolVersion(protocol));
        return player;
    }
}
