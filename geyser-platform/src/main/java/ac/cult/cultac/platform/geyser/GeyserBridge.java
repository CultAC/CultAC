package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.bridge.protocol.BridgeProtocol;
import ac.cult.cultac.bridge.proxy.BridgeBackend;
import ac.cult.cultac.bridge.proxy.BridgeHub;
import ac.cult.cultac.bridge.proxy.ProxyBridgeSession;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.event.PacketEvent;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.EventLoop;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;
import org.geysermc.geyser.api.GeyserApi;

/**
 * The companion bridge from the Geyser extension: one session per Bedrock player, to the companion on the server
 * Geyser's Java connection reaches, opened each time that server puts the connection into play. Frames to the server
 * go straight into Geyser's transport behind CultAC's decoder, which drops every other {@code cultac:bridge} payload
 * on the connection.
 */
final class GeyserBridge extends BridgeHub {
    /** The handler the extension's bootstrap puts in Geyser's downstream pipeline, in front of Geyser's codec. */
    private static final String TRANSPORT = "cult-geyser-tap";

    private final ProtocolRuntime runtime;
    private volatile int customPayloadId = -1;

    GeyserBridge(ProtocolRuntime runtime, Logger logger) {
        super(logger, ProxyBridgeSession.HELLO_RETRY_MILLIS, ProxyBridgeSession.READY_TIMEOUT_MILLIS, System::nanoTime);
        this.runtime = runtime;
    }

    /** @return whether sessions are enabled */
    boolean start(PacketDispatcher dispatcher, ConfigManager config) {
        boolean opened = open(dispatcher, config);
        off = !opened;
        return opened;
    }

    private boolean open(PacketDispatcher dispatcher, ConfigManager config) {
        registerStripRoutes(dispatcher);
        if (!config.getBooleanElse("bridge.enabled", true)) {
            logger.info("CultAC companion bridge off by configuration (bridge.enabled: false)");
            return false;
        }
        String secret = config.getStringElse("bridge.secret", "");
        if (secret.isEmpty()) {
            logger.info("CultAC companion bridge off: no bridge.secret set. Set it, and the same secret in the"
                    + " companion's config, to bridge to a CultAC companion on the server behind Geyser.");
            return false;
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < MIN_SECRET_BYTES)
            logger.warning("bridge.secret is shorter than " + MIN_SECRET_BYTES + " bytes; use a long random value");
        customPayloadId = customPayloadId(runtime);
        if (customPayloadId < 0) {
            logger.warning("CultAC companion bridge off: no serverbound custom payload in this protocol");
            return false;
        }
        enableSessions(key);
        registerBackendPayloadRoute(dispatcher);
        dispatcher.registerOwn(routes -> {
            routes.sendConnection(
                    ClientboundPackets.LOGIN, PacketListenerPriority.LOWEST, (event, packet) -> opened(event));
            routes.sendConnection(
                    ClientboundPackets.START_CONFIGURATION,
                    PacketListenerPriority.LOWEST,
                    (event, packet) -> ended(event));
        });
        return true;
    }

    /** The server placed the player in a world: a backend in play, whose companion may answer. */
    private void opened(PacketEvent<?> event) {
        var user = event.getUser();
        if (closed || user == null) return;
        CultConnection connection = user.getCultConnection();
        var previous = session(user.getUUID());
        if (previous != null) previous.close();
        // A new key per placement: a server switch or a configuration phase ends the last session.
        var session = open(user.getUUID(), new Object(), new Backend(connection));
        if (session != null) connection.channel().closeFuture().addListener(ignored -> session.close());
    }

    private void ended(PacketEvent<?> event) {
        var user = event.getUser();
        var session = user == null ? null : session(user.getUUID());
        if (session != null) session.close();
    }

    /** The one server behind Geyser, as its sessions name it. */
    static String serverName() {
        var remote = GeyserApi.api().defaultRemoteServer();
        return remote.address() + ":" + remote.port();
    }

    @Override
    public void close() {
        closeSessions("Geyser shutting down");
    }

    private static int customPayloadId(ProtocolRuntime runtime) {
        for (int id = 0; id < 0x100; id++) {
            try {
                var binding = runtime.binding(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND, id);
                if (binding != null && binding.type() == ServerboundPackets.CUSTOM_PAYLOAD) return id;
            } catch (RuntimeException unbound) {
            }
        }
        return -1;
    }

    /** One Bedrock player's Java connection, written to below CultAC's decoder. */
    private final class Backend implements BridgeBackend {
        private final CultConnection connection;
        private final String serverName;

        Backend(CultConnection connection) {
            this.connection = connection;
            this.serverName = GeyserBridge.serverName();
        }

        @Override
        public EventLoop eventLoop() {
            return connection.owner() instanceof EventLoop loop
                    ? loop
                    : connection.channel().eventLoop();
        }

        @Override
        public boolean inPlay() {
            return connection.channel().isActive()
                    && connection.phase(PacketDirection.SERVERBOUND) == ConnectionPhase.PLAY;
        }

        @Override
        public void write(byte[] frame) {
            var downstream = connection.channel().parent();
            ChannelHandlerContext transport =
                    downstream == null ? null : downstream.pipeline().context(TRANSPORT);
            if (transport == null || !connection.channel().isActive())
                throw new IllegalStateException("Geyser's connection is closed");
            byte[] channel = BridgeProtocol.CHANNEL.getBytes(StandardCharsets.UTF_8);
            ByteBuf packet = downstream.alloc().buffer(10 + channel.length + frame.length);
            writeVarInt(packet, customPayloadId);
            writeVarInt(packet, channel.length);
            packet.writeBytes(channel);
            packet.writeBytes(frame);
            transport.writeAndFlush(packet);
        }

        @Override
        public boolean midClientTick() {
            return connection.midClientTick();
        }

        @Override
        public void afterClientTick(Runnable task) {
            connection.afterClientTick(task);
        }

        @Override
        public String serverName() {
            return serverName;
        }
    }

    private static void writeVarInt(ByteBuf output, int value) {
        while ((value & ~0x7F) != 0) {
            output.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        output.writeByte(value);
    }
}
