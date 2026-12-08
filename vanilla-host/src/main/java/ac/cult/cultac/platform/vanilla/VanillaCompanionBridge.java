package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.companion.bridge.VanillaCompanion;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.manager.init.stop.StoppableInitable;
import ac.cult.cultac.network.CompanionBridgeSettings;
import ac.cult.cultac.network.UpstreamInspection;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.channel.Channel;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The companion bridge for a CultAC Geyser extension in front of this server: the Bedrock sessions it inspects, and
 * which this server leaves to it, get the server actions the companion mod would give them. Only connections that
 * carried the extension's valid mark are served.
 */
final class VanillaCompanionBridge implements StartableInitable, StoppableInitable {
    /**
     * Connections marked after their login. Such a connection gives its handlers up for a watch and leaves the
     * network manager, so the companion, which asks once a tick, could no longer find it marked there.
     */
    private final Set<Channel> marked = ConcurrentHashMap.newKeySet();

    private volatile VanillaCompanion companion;
    private volatile boolean stopped;

    @Override
    public void start() {
        byte[] key = CompanionBridgeSettings.backendKey();
        if (key == null) return;
        var server = VanillaServer.get();
        UpstreamInspection.onInspected(connection -> {
            Channel channel = connection.channel();
            if (marked.add(channel)) channel.closeFuture().addListener(closed -> marked.remove(channel));
        });
        Runnable open = () -> {
            if (stopped) return;
            companion = VanillaCompanion.serve(server, key, LogUtil.getLogger(), false, this::serves);
            CompanionBridgeSettings.logEnabled();
        };
        if (server.isSameThread()) open.run();
        else server.execute(open);
    }

    private boolean serves(Channel channel) {
        if (marked.contains(channel)) return true;
        var connection = CultAPI.INSTANCE.getNetworkManager().connection(channel);
        return connection != null && connection.inspectedUpstream();
    }

    @Override
    public void stop() {
        stopped = true;
        UpstreamInspection.onInspected(null);
        marked.clear();
        var running = companion;
        companion = null;
        if (running != null) running.stop();
    }
}
