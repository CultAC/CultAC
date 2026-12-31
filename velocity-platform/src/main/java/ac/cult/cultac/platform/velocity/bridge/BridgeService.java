package ac.cult.cultac.platform.velocity.bridge;

import ac.cult.cultac.bridge.proxy.BridgeHub;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.ProxyBridgeSession;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.event.PacketEvent;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.grim.grimac.api.config.ConfigManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import io.netty.channel.Channel;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jetbrains.annotations.Nullable;

/** Opens a bridge session to the companion on each backend a player joins, keyed on the backend connection. */
public final class BridgeService extends BridgeHub {
    static final long REOPEN_POLL_MILLIS = 50;
    static final int REOPEN_ATTEMPTS = 100;

    private record Forwarding(@Nullable String mode, byte[] secret) {}

    private final ProxyServer proxy;
    private final Object plugin;
    private final Function<Player, Channel> channels;
    private final Function<Channel, @Nullable CultConnection> connections;

    /** Backend connections whose session ended at a backend configuration phase, awaiting the return to PLAY. */
    private final Map<UUID, ServerConnection> reconfiguring = new ConcurrentHashMap<>();

    private volatile Predicate<ServerConnection> backendInPlay = server -> false;
    private volatile boolean registered;

    public BridgeService(
            ProxyServer proxy,
            Object plugin,
            Function<Player, Channel> channels,
            Function<Channel, @Nullable CultConnection> connections,
            Logger logger) {
        this(
                proxy,
                plugin,
                channels,
                connections,
                logger,
                ProxyBridgeSession.HELLO_RETRY_MILLIS,
                ProxyBridgeSession.READY_TIMEOUT_MILLIS,
                System::nanoTime);
    }

    BridgeService(
            ProxyServer proxy,
            Object plugin,
            Function<Player, Channel> channels,
            Function<Channel, @Nullable CultConnection> connections,
            Logger logger,
            long helloRetryMillis,
            long readyTimeoutMillis,
            LongSupplier nanoClock) {
        super(logger, helloRetryMillis, readyTimeoutMillis, nanoClock);
        this.proxy = proxy;
        this.plugin = plugin;
        this.channels = channels;
        this.connections = connections;
    }

    /**
     * Strips the bridge channel from the packet stream and, when {@code bridge.enabled} is on and a secret is
     * available, starts opening sessions. {@code bridge.secret} empty uses Velocity's modern-forwarding secret.
     *
     * @return whether sessions are enabled
     */
    public boolean start(PacketDispatcher dispatcher, ConfigManager config) {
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
        String secretOverride = config.getStringElse("bridge.secret", "");
        Forwarding forwarding = forwarding(proxy);
        byte[] resolved =
                secretOverride.isEmpty() ? forwarding.secret() : secretOverride.getBytes(StandardCharsets.UTF_8);
        if (resolved.length == 0) {
            String mode = forwarding.mode();
            logger.warning(
                    mode == null || mode.equals("MODERN")
                            ? "CultAC companion bridge disabled: no Velocity forwarding secret and no bridge.secret set"
                            : "CultAC companion bridge disabled: Velocity uses " + mode + " player info forwarding,"
                                    + " not modern, and no bridge.secret is set");
            return false;
        }
        if (!secretOverride.isEmpty() && resolved.length < MIN_SECRET_BYTES) {
            logger.warning("bridge.secret is shorter than " + MIN_SECRET_BYTES + " bytes; use a long random value");
        }
        Predicate<ServerConnection> inPlay;
        try {
            inPlay = VelocityBackend.playStateProbe(proxy.getClass().getClassLoader());
        } catch (ReflectiveOperationException | LinkageError failure) {
            logger.log(
                    Level.WARNING,
                    "CultAC companion bridge disabled: unsupported Velocity backend connection internals",
                    failure);
            return false;
        }
        enable(resolved, inPlay);
        registerSessionRoutes(dispatcher);
        proxy.getEventManager().register(plugin, this);
        registered = true;
        return true;
    }

    void enable(byte[] secret, Predicate<ServerConnection> inPlay) {
        this.backendInPlay = inPlay;
        enableSessions(secret);
    }

    /** Connection-level, so players without a CultPlayer (exempt) still get sessions. */
    void registerSessionRoutes(PacketDispatcher dispatcher) {
        registerBackendPayloadRoute(dispatcher);
        dispatcher.registerOwn(routes -> {
            routes.sendConnection(ClientboundPackets.LOGIN, PacketListenerPriority.LOWEST, (event, packet) -> {
                endSession(event, false);
                rejoinedWorld(event);
            });
            routes.sendConnection(
                    ClientboundPackets.START_CONFIGURATION,
                    PacketListenerPriority.LOWEST,
                    (event, packet) -> endSession(event, true));
        });
    }

    void endSession(PacketEvent<?> event, boolean configuration) {
        var user = event.getUser();
        var session = user == null ? null : session(user.getUUID());
        if (session == null) return;
        if (configuration && session.connection() instanceof ServerConnection server) {
            reconfiguring.put(user.getUUID(), server);
        }
        session.close();
    }

    /**
     * Paper sends a play Login once the player is placed again after a configuration phase; when that phase began on
     * this backend connection, reopen once it is back in PLAY.
     */
    void rejoinedWorld(PacketEvent<?> event) {
        var user = event.getUser();
        if (closed || user == null) return;
        UUID playerId = user.getUUID();
        ServerConnection server = reconfiguring.get(playerId);
        if (server == null) return;
        Channel channel;
        try {
            channel = channels.apply(server.getPlayer());
        } catch (RuntimeException unavailable) {
            reconfiguring.remove(playerId, server);
            return;
        }
        scheduleReopen(playerId, server, channel, REOPEN_ATTEMPTS);
    }

    private void scheduleReopen(UUID playerId, ServerConnection server, Channel channel, int attemptsLeft) {
        channel.eventLoop()
                .schedule(
                        () -> reopen(playerId, server, channel, attemptsLeft),
                        REOPEN_POLL_MILLIS,
                        TimeUnit.MILLISECONDS);
    }

    private void reopen(UUID playerId, ServerConnection server, Channel channel, int attemptsLeft) {
        if (reconfiguring.get(playerId) != server) return;
        var existing = session(playerId);
        if (closed
                || !channel.isActive()
                || server.getPlayer().getCurrentServer().orElse(null) != server
                || (existing != null && existing.state() != BridgeSession.State.CLOSED)) {
            reconfiguring.remove(playerId, server);
            return;
        }
        if (!backendInPlay.test(server)) {
            if (attemptsLeft > 1) scheduleReopen(playerId, server, channel, attemptsLeft - 1);
            else reconfiguring.remove(playerId, server);
            return;
        }
        reconfiguring.remove(playerId, server);
        open(playerId, server, new VelocityBackend(server, channel, backendInPlay, connections.apply(channel)));
    }

    /**
     * A connection adopted from another runtime at a configuration acknowledgement. When that configuration phase is on
     * the current backend, the session reopens once the backend is back in PLAY.
     */
    public void adopted(Player player) {
        if (closed || !sessionsEnabled()) return;
        player.getCurrentServer().ifPresent(server -> reconfiguring.put(player.getUniqueId(), server));
    }

    @Override
    public void dormant(UUID playerId) {
        reconfiguring.remove(playerId);
        super.dormant(playerId);
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        if (closed) return;
        Player player = event.getPlayer();
        reconfiguring.remove(player.getUniqueId());
        Channel channel;
        try {
            channel = channels.apply(player);
        } catch (RuntimeException unavailable) {
            return;
        }
        if (!RuntimeEnvironment.owns(channel)) return;
        channel.eventLoop().execute(() -> {
            if (closed || !channel.isActive()) return;
            ServerConnection server = player.getCurrentServer().orElse(null);
            if (server == null || !backendInPlay.test(server)) return;
            open(
                    player.getUniqueId(),
                    server,
                    new VelocityBackend(server, channel, backendInPlay, connections.apply(channel)));
        });
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        forget(playerId);
        reconfiguring.remove(playerId);
        var session = session(playerId);
        if (session != null
                && session.connection() instanceof ServerConnection server
                && server.getPlayer() == event.getPlayer()) {
            session.close();
        }
    }

    @Override
    public void close() {
        closed = true;
        if (registered) proxy.getEventManager().unregisterListener(plugin, this);
        closeSessions("proxy shutting down");
    }

    /** Velocity's modern-forwarding secret; empty when forwarding is not modern or cannot be read. */
    public static byte[] forwardingSecret(ProxyServer proxy) {
        return forwarding(proxy).secret();
    }

    /** Velocity's player info forwarding mode, null when it cannot be read, and its secret while it is modern. */
    private static Forwarding forwarding(ProxyServer proxy) {
        try {
            Object configuration =
                    proxy.getClass().getMethod("getConfiguration").invoke(proxy);
            Object mode = configuration
                    .getClass()
                    .getMethod("getPlayerInfoForwardingMode")
                    .invoke(configuration);
            if (!(mode instanceof Enum<?> forwarding)) return new Forwarding(null, new byte[0]);
            if (!forwarding.name().equals("MODERN")) return new Forwarding(forwarding.name(), new byte[0]);
            Object secret =
                    configuration.getClass().getMethod("getForwardingSecret").invoke(configuration);
            return new Forwarding(forwarding.name(), secret instanceof byte[] bytes ? bytes.clone() : new byte[0]);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return new Forwarding(null, new byte[0]);
        }
    }
}
