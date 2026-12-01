package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.companion.bridge.VanillaCompanion;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.manager.init.stop.StoppableInitable;
import ac.cult.cultac.network.CompanionBridgeSettings;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.channel.Channel;

/**
 * The companion bridge for a CultAC Geyser extension in front of this server: the Bedrock sessions it inspects, and
 * which this server leaves to it, get the server actions the companion mod would give them. Only connections whose
 * handshake carried the extension's valid mark are served.
 */
final class VanillaCompanionBridge implements StartableInitable, StoppableInitable {
    private volatile VanillaCompanion companion;
    private volatile boolean stopped;

    @Override
    public void start() {
        byte[] key = CompanionBridgeSettings.backendKey();
        if (key == null) return;
        var server = VanillaServer.get();
        Runnable open = () -> {
            if (stopped) return;
            companion = VanillaCompanion.serve(server, key, LogUtil.getLogger(), false, this::serves);
            CompanionBridgeSettings.logEnabled();
        };
        if (server.isSameThread()) open.run();
        else server.execute(open);
    }

    private boolean serves(Channel channel) {
        var connection = CultAPI.INSTANCE.getNetworkManager().connection(channel);
        return connection != null && connection.inspectedUpstream();
    }

    @Override
    public void stop() {
        stopped = true;
        var running = companion;
        companion = null;
        if (running != null) running.stop();
    }
}
