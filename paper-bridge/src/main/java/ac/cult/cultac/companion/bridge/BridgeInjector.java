package ac.cult.cultac.companion.bridge;

import io.netty.channel.Channel;
import io.netty.channel.ChannelPipeline;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.util.List;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import net.minecraft.network.Connection;
import net.minecraft.network.HandlerNames;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConnectionListener;

/** Places the bridge handler after a connection's packet decoder: on every channel, or on the channels attached. */
final class BridgeInjector {
    private static final Key KEY = Key.key("cultac", "companion_bridge");

    private final BridgeService service;

    BridgeInjector(BridgeService service) {
        this.service = service;
    }

    private boolean everyChannel;

    /** Serves every new and existing channel. */
    void install() {
        everyChannel = true;
        ChannelInitializeListenerHolder.addListener(KEY, this::inject);
        forEachChannel(this::attach);
    }

    /** Serves one channel. */
    void attach(Channel channel) {
        if (channel.eventLoop().inEventLoop()) inject(channel);
        else channel.eventLoop().execute(() -> inject(channel));
    }

    void uninstall() {
        if (everyChannel) ChannelInitializeListenerHolder.removeListener(KEY);
        forEachChannel(channel -> channel.eventLoop().execute(() -> {
            ChannelPipeline pipeline = channel.pipeline();
            // Only this bridge's: another CultAC runtime generation may serve the same server.
            if (pipeline.get(BridgeChannelHandler.NAME) instanceof BridgeChannelHandler handler
                    && handler.service == service) pipeline.remove(handler);
        }));
    }

    private void inject(Channel channel) {
        ChannelPipeline pipeline = channel.pipeline();
        if (pipeline.get(BridgeChannelHandler.NAME) != null || pipeline.get(HandlerNames.DECODER) == null) return;
        if (!(pipeline.get(HandlerNames.PACKET_HANDLER) instanceof Connection connection)) return;
        pipeline.addAfter(
                HandlerNames.DECODER, BridgeChannelHandler.NAME, new BridgeChannelHandler(service, connection));
    }

    private static void forEachChannel(Consumer<Channel> action) {
        ServerConnectionListener listener = MinecraftServer.getServer().getConnection();
        if (listener == null) return;
        List<Connection> connections = listener.getConnections();
        synchronized (connections) {
            for (Connection connection : connections) {
                Channel channel = connection.channel;
                if (channel != null && channel.isOpen()) action.accept(channel);
            }
        }
    }
}
