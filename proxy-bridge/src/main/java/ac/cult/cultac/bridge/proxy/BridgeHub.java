package ac.cult.cultac.bridge.proxy;

import ac.cult.cultac.bridge.protocol.BridgeCodec;
import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ServerStats;
import ac.cult.cultac.bridge.protocol.BridgeProtocol;
import ac.cult.cultac.bridge.protocol.BridgeProtocolException;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.event.PacketEvent;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundCustomPayload;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import io.netty.buffer.Unpooled;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jetbrains.annotations.Nullable;

/**
 * The upstream end of the companion bridge, shared by every host that inspects players in front of a backend: one
 * session per player, keyed on the backend connection the host opens it for. Hosts decide when a backend connection
 * is ready and how frames reach it ({@link BridgeBackend}).
 */
public abstract class BridgeHub implements BridgeSessions, AutoCloseable {
    private static final int MAX_LAST_SERVERS = 20_000;
    /** How long after its start a proxy that met no companion yet still expects one. */
    private static final long ABSENT_AFTER_NANOS = TimeUnit.MINUTES.toNanos(10);

    private static final long STATS_STALE_NANOS = TimeUnit.SECONDS.toNanos(5);
    public static final int MAX_LOGGED_REASON_CHARS = 256;
    /** A shorter configured secret can be guessed offline from a handshake the hub answers. */
    public static final int MIN_SECRET_BYTES = 16;

    private record Stats(float tps, long receivedNanos) {}

    protected final Logger logger;
    private final long helloRetryMillis;
    private final long readyTimeoutMillis;
    /** The clock of the sessions' control-frame budgets. */
    private final LongSupplier nanoClock;

    private final Map<UUID, ProxyBridgeSession> sessions = new ConcurrentHashMap<>();
    /** The backend of each player's last READY session, for the players seen last. */
    private final Map<UUID, String> lastServers = new LinkedHashMap<>(16, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, String> eldest) {
            return size() > MAX_LAST_SERVERS;
        }
    };

    private final List<BridgeMessageListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Stats> stats = new ConcurrentHashMap<>();
    private final Set<String> activeServers = ConcurrentHashMap.newKeySet();
    private final Set<String> missingServers = ConcurrentHashMap.newKeySet();
    private final Set<String> rejections = ConcurrentHashMap.newKeySet();
    private final Set<UUID> malformedPlayers = ConcurrentHashMap.newKeySet();
    /** Players CultAC does not inspect, whose frames no encoder would strip; they get no session. */
    private final Set<UUID> dormant = ConcurrentHashMap.newKeySet();

    private final Set<String> authFailures = ConcurrentHashMap.newKeySet();
    private final Set<Integer> unknownTypes = ConcurrentHashMap.newKeySet();
    private volatile byte @Nullable [] secret;
    protected volatile boolean closed;
    /** The host opens no sessions, so there are none. */
    protected volatile boolean off;

    private final long createdNanos;

    protected BridgeHub(Logger logger, long helloRetryMillis, long readyTimeoutMillis, LongSupplier nanoClock) {
        this.logger = logger;
        this.helloRetryMillis = helloRetryMillis;
        this.readyTimeoutMillis = readyTimeoutMillis;
        this.nanoClock = nanoClock;
        createdNanos = nanoClock.getAsLong();
    }

    /** Sessions open from now on, authenticated with {@code secret}. */
    protected void enableSessions(byte[] secret) {
        this.secret = secret.clone();
    }

    /** Whether a secret is set. */
    protected boolean sessionsEnabled() {
        return secret != null;
    }

    /** Always registered, so no client can forge bridge frames even when sessions are off. */
    public void registerStripRoutes(PacketDispatcher dispatcher) {
        dispatcher.registerOwn(routes -> {
            routes.earlyReceive(
                    ServerboundPackets.CUSTOM_PAYLOAD,
                    PacketListenerPriority.LOWEST,
                    (event, player, packet) -> stripClientPayload(event, packet));
            routes.receiveConnection(
                    ServerboundPackets.CUSTOM_PAYLOAD, PacketListenerPriority.LOWEST, this::stripClientPayload);
        });
    }

    /**
     * Clients never reach the backend on the bridge channel, but for a CultAC Geyser extension that inspects the
     * connection's Bedrock session: it holds the backend's session itself.
     */
    public void stripClientPayload(PacketEvent<?> event, ServerboundCustomPayload packet) {
        if (BridgeProtocol.CHANNEL.equals(packet.channel()) && !inspectedUpstream(event)) event.cancelFinally();
    }

    /** Takes the backend's bridge frames out of the stream to the client, unless they are that extension's. */
    public void interceptBackendPayload(PacketEvent<?> event, ClientboundCustomPayload packet) {
        if (!BridgeProtocol.CHANNEL.equals(packet.channel()) || inspectedUpstream(event)) return;
        event.cancelFinally();
        var user = event.getUser();
        if (user == null) return;
        // A throwing handler would have the dispatcher undo the cancel and forward the frame to the client.
        try {
            receiveFrame(user.getUUID(), packet.data());
        } catch (RuntimeException | LinkageError failure) {
            CultNetworkManager.reportFailure("CultAC bridge frame", failure);
        }
    }

    private static boolean inspectedUpstream(PacketEvent<?> event) {
        var user = event.getUser();
        var connection = user == null ? null : user.getCultConnection();
        return connection != null && connection.inspectedUpstream();
    }

    /** Registers {@link #interceptBackendPayload} for the backend's custom payloads. */
    protected void registerBackendPayloadRoute(PacketDispatcher dispatcher) {
        dispatcher.registerOwn(routes -> routes.sendConnection(
                ClientboundPackets.CUSTOM_PAYLOAD, PacketListenerPriority.LOWEST, this::interceptBackendPayload));
    }

    public void receiveFrame(UUID playerId, byte[] frame) {
        var session = sessions.get(playerId);
        if (session == null) return;
        BridgeMessage message;
        try {
            message = BridgeCodec.decode(Unpooled.wrappedBuffer(frame));
        } catch (BridgeProtocolException failure) {
            if (failure.isUnknownType()) {
                if (unknownTypes.add(failure.unknownType())) {
                    logger.warning("Ignoring unknown CultAC bridge message type " + failure.unknownType() + " from "
                            + session.serverName());
                }
                return;
            }
            if (malformedPlayers.add(playerId)) {
                logger.warning("Closing the CultAC bridge for " + playerId + " on " + session.serverName()
                        + ": malformed frame (" + printable(failure.getMessage(), MAX_LOGGED_REASON_CHARS) + ")");
            }
            session.close("malformed frame");
            return;
        }
        session.receive(message);
    }

    /** The session of {@code playerId} whatever its state, or null. */
    protected @Nullable ProxyBridgeSession session(UUID playerId) {
        return sessions.get(playerId);
    }

    /** CultAC stopped inspecting {@code playerId}: closes their session and opens none until {@link #awake}. */
    public void dormant(UUID playerId) {
        dormant.add(playerId);
        var session = sessions.get(playerId);
        if (session != null) session.close("player not inspected");
    }

    /** CultAC inspects {@code playerId} again. */
    public void awake(UUID playerId) {
        dormant.remove(playerId);
    }

    /** The player left; their next malformed frame is logged again. */
    protected void forget(UUID playerId) {
        malformedPlayers.remove(playerId);
        dormant.remove(playerId);
    }

    /** Call on the backend's loop. */
    public @Nullable ProxyBridgeSession open(UUID playerId, Object connection, BridgeBackend backend) {
        byte[] key = secret;
        if (closed || key == null || dormant.contains(playerId)) return null;
        var existing = sessions.get(playerId);
        if (existing != null) {
            if (existing.connection() == connection) return existing;
            existing.close();
        }
        var session = new ProxyBridgeSession(
                playerId, connection, backend, key, this, helloRetryMillis, readyTimeoutMillis, nanoClock);
        sessions.put(playerId, session);
        session.start();
        return session;
    }

    @Override
    public @Nullable BridgeSession current(UUID player) {
        var session = sessions.get(player);
        return session == null || session.state() == BridgeSession.State.CLOSED ? null : session;
    }

    @Override
    public Collection<? extends BridgeSession> ready() {
        return sessions.values().stream().filter(BridgeSession::isReady).toList();
    }

    @Override
    public @Nullable String lastServer(UUID player) {
        synchronized (lastServers) {
            return lastServers.get(player);
        }
    }

    @Override
    public boolean absent() {
        if (off) return true;
        return activeServers.isEmpty()
                && !(missingServers.isEmpty() && rejections.isEmpty() && authFailures.isEmpty())
                && nanoClock.getAsLong() - createdNanos >= ABSENT_AFTER_NANOS;
    }

    @Override
    public void addListener(BridgeMessageListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeListener(BridgeMessageListener listener) {
        listeners.remove(listener);
    }

    /** TPS last reported by the companion on the player's backend, or NaN. */
    public double tps(UUID player) {
        var session = current(player);
        var latest =
                session == null || !session.has(ServerCapability.SERVER_STATS) ? null : stats.get(session.serverName());
        return latest == null || System.nanoTime() - latest.receivedNanos() > STATS_STALE_NANOS
                ? Double.NaN
                : latest.tps();
    }

    /** Closes every session with {@code reason}; none opens afterwards. */
    protected void closeSessions(String reason) {
        closed = true;
        for (var session : List.copyOf(sessions.values())) session.close(reason);
    }

    /** {@code text} cut to {@code maxChars}, with control characters and section signs shown as {@code ?}. */
    public static String printable(String text, int maxChars) {
        int length = Math.min(text.length(), maxChars);
        var printable = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            printable.append(Character.isISOControl(c) || c == '§' ? '?' : c);
        }
        return printable.toString();
    }

    private static String describe(ProxyBridgeSession session) {
        var capabilities = new StringJoiner(", ");
        for (ServerCapability capability : ServerCapability.values()) {
            if (session.has(capability)) capabilities.add(capability.name());
        }
        return capabilities.toString();
    }

    void onReady(ProxyBridgeSession session) {
        String server = session.serverName();
        synchronized (lastServers) {
            lastServers.put(session.playerId(), server);
        }
        missingServers.remove(server);
        rejections.remove(server);
        if (activeServers.add(server)) {
            logger.info("CultAC bridge active on " + server + " ("
                    + printable(session.serverVersion(), MAX_LOGGED_REASON_CHARS) + "), capabilities "
                    + describe(session));
        }
        for (var listener : listeners) {
            try {
                listener.onReady(session);
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Bridge listener failed on ready", failure);
            }
        }
    }

    void onMessage(ProxyBridgeSession session, BridgeMessage message) {
        if (message instanceof ServerStats update) {
            stats.put(session.serverName(), new Stats(update.tps(), System.nanoTime()));
        }
        for (var listener : listeners) {
            try {
                listener.onMessage(session, message);
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Bridge listener failed on message type " + message.type(), failure);
            }
        }
    }

    void onRejected(ProxyBridgeSession session, String reason) {
        if (rejections.add(session.serverName())) {
            logger.warning("CultAC companion on " + session.serverName() + " rejected the bridge: "
                    + printable(reason, MAX_LOGGED_REASON_CHARS));
        }
    }

    void onNoCompanion(ProxyBridgeSession session) {
        if (missingServers.add(session.serverName())) {
            logger.warning("No CultAC companion answered on " + session.serverName()
                    + "; server-side features stay off there until a later join reaches one");
        }
        for (var listener : listeners) {
            try {
                listener.onNoCompanion(session);
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Bridge listener failed on a missing companion", failure);
            }
        }
    }

    void onAuthFailed(ProxyBridgeSession session) {
        if (authFailures.add(session.serverName())) {
            logger.warning("CultAC bridge on " + session.serverName() + ": backend failed authentication, so its "
                    + "sessions stay closed. Check the bridge secret there, or look for a plugin writing "
                    + "cultac:bridge frames.");
        }
    }

    void onClosed(ProxyBridgeSession session, boolean wasReady) {
        sessions.remove(session.playerId(), session);
        if (!wasReady) return;
        for (var listener : listeners) {
            try {
                listener.onClosed(session);
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Bridge listener failed on close", failure);
            }
        }
    }

    void warn(String message) {
        logger.warning(message);
    }
}
