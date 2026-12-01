package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.DormancyController;
import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.data.RegistryNames;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.latency.ClientWorldRegistries;
import ac.cult.reload.host.HostEvents;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.server.level.ServerPlayer;

/** Resolves the codec catalog once, then follows the host's join and quit events. */
final class VanillaProtocolTransport {
    private VanillaProtocolTransport() {}

    static VanillaInjector initialize(CultNetworkManager manager) {
        var version = ProtocolVersion.of(SharedConstants.getProtocolVersion());
        // The dispatcher speaks the 26.3 model; an older host's wire is projected per connection.
        ProtocolCodecs.decoder();
        var runtime = ProtocolRuntime.create(
                ProtocolData.load(ProtocolVersion.V26_3),
                ClientPacketCodecs.catalog(
                        context -> context.state().require(RegistryNames.class),
                        context -> context.state().require(ClientWorldRegistries.class)),
                commandInputLimit(version));
        var dormancy = new VanillaDormancy();
        DormancyController.platform(dormancy);
        var injector = new VanillaInjector(manager, dormancy);
        List<AutoCloseable> subscriptions = new ArrayList<>();
        manager.configureTransport(
                runtime,
                injector::enable,
                () -> {
                    var host = RuntimeEnvironment.host();
                    subscriptions.add(HostEvents.subscribe(host, HostEvents.JOIN, value -> joined(manager, value)));
                    subscriptions.add(HostEvents.subscribe(host, HostEvents.QUIT, value -> quit(dormancy, value)));
                },
                () -> {
                    for (var subscription : subscriptions) {
                        try {
                            subscription.close();
                        } catch (Exception ignored) {
                            // A closed relay subscription has nothing left to release.
                        }
                    }
                    subscriptions.clear();
                    return injector.unregister().thenCompose(ignored -> dormancy.remove());
                });
        return injector;
    }

    private static void joined(CultNetworkManager manager, Object value) {
        if (!(value instanceof ServerPlayer player)) return;
        var connection = VanillaConnectionAdapter.connection(player);
        var channel = connection == null ? null : VanillaConnectionAdapter.channel(connection);
        if (channel != null) manager.playerJoined(channel);
        NetworkModule.playerChanged(player.getUUID(), player.getGameProfile().name(), null, null);
    }

    private static void quit(VanillaDormancy dormancy, Object value) {
        if (!(value instanceof ServerPlayer player)) return;
        CultAPI.INSTANCE
                .getPlayerDataManager()
                .clearExemptions(CultAPI.INSTANCE.getNetworkManager().getUser(player.getUUID(), player));
        NetworkModule.playerLeft(player.getUUID());
        dormancy.quit(player);
    }

    /** Vanilla reads a command with FriendlyByteBuf#readUtf() (32767); a server that declares a limit uses it. */
    private static int commandInputLimit(ProtocolVersion version) {
        if (!version.atLeast(ProtocolVersion.V1_21_11)) return 32767;
        try {
            return (Integer) ServerboundChatCommandPacket.class
                    .getField("MAX_CHAT_PACKET_INPUT_SIZE")
                    .get(null);
        } catch (ReflectiveOperationException vanilla) {
            return 32767;
        }
    }
}
