package ac.cult.cultac.network;

import ac.cult.cultac.network.logging.JavaPacketLogger;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import io.netty.channel.Channel;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class CultNetworkManager {
    /** Hostile input can fail every packet on every connection, so each operation's trace is throttled. */
    private static volatile LogThrottle failures = new LogThrottle();

    private final PacketConnections connections = new PacketConnections();
    private PacketDispatcher dispatcher;
    private Runnable installChannels;
    private Runnable startPlatform;
    private Supplier<CompletionStage<Void>> removeChannels;
    private Function<Channel, PacketOwner> ownerResolver = channel -> null;

    private boolean loaded;
    private boolean started;
    private CompletableFuture<Void> stopped;
    private volatile JavaPacketLogger packetLogger;

    public JavaPacketLogger getJavaPacketLogger() {
        return packetLogger;
    }

    public synchronized void initializePacketLogger(
            Path directory, String platform, String version, Consumer<String> report) {
        if (packetLogger != null) return;
        var logger = new JavaPacketLogger(directory, platform, version, report);
        packetLogger = logger;
        for (var connection : connections.snapshot()) {
            connection.packetObserver(logger.observer(connection));
            connection.execute(connection::notifyPacketLogIdentity);
        }
    }

    public PacketDispatcher dispatcher() {
        return Objects.requireNonNull(dispatcher, "Configure transport before use");
    }

    public synchronized void configureTransport(
            ProtocolRuntime runtime, Runnable install, Supplier<CompletionStage<Void>> remove) {
        configureTransport(runtime, install, () -> {}, remove);
    }

    public synchronized void configureTransport(
            ProtocolRuntime runtime, Runnable install, Runnable start, Supplier<CompletionStage<Void>> remove) {
        requireUnconfigured();
        configureTransport(new PacketDispatcher(runtime), install, start, remove);
    }

    synchronized void configureTransport(
            PacketDispatcher routes, Runnable install, Runnable start, Supplier<CompletionStage<Void>> remove) {
        requireUnconfigured();
        dispatcher = routes;
        installChannels = Objects.requireNonNull(install);
        startPlatform = Objects.requireNonNull(start);
        removeChannels = Objects.requireNonNull(remove);
    }

    private void requireUnconfigured() {
        if (dispatcher != null) throw new IllegalStateException("Transport already configured");
    }

    public CultConnection createConnection(PlatformConnection platform, Channel channel) {
        var connection = new CultConnection(
                Objects.requireNonNull(platform), channel, dispatcher(), ch -> ownerResolver.apply(ch));
        var logger = packetLogger;
        if (logger != null) connection.packetObserver(logger.observer(connection));
        connections.attach(connection);
        return connection;
    }

    /**
     * Hooks new connections into the packet interceptor. Runs at plugin load so the
     * hook is in place before anything else snapshots the server's connection
     * initializer (Geyser captures it at enable time for its local channels).
     */
    public synchronized void load() {
        if (stopped != null && !stopped.isDone())
            throw new IllegalStateException("Network shutdown is still in progress");
        if (loaded) {
            return;
        }
        stopped = null;
        Objects.requireNonNull(installChannels, "Configure transport before load")
                .run();
        loaded = true;
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        load();
        startPlatform.run();
        started = true;
    }

    public CompletionStage<Void> stop() {
        CompletableFuture<Void> completion;
        synchronized (this) {
            if (stopped != null && !stopped.isCompletedExceptionally()) return stopped.minimalCompletionStage();
            started = false;
            completion = stopped = new CompletableFuture<>();
        }
        try {
            removeChannels
                    .get()
                    .thenCompose(ignored -> connections.disconnectRemainingUsers())
                    // Writer draining must not block a connection's packet owner.
                    .thenRunAsync(this::finishStop)
                    .whenComplete((ignored, failure) -> {
                        if (failure == null) completion.complete(null);
                        else completion.completeExceptionally(failure);
                    });
        } catch (RuntimeException | Error failure) {
            completion.completeExceptionally(failure);
        }
        return completion.minimalCompletionStage();
    }

    private synchronized void finishStop() {
        var logger = packetLogger;
        packetLogger = null;
        if (logger != null) logger.close();
        connections.clearUsers();
        dispatcher.clear();
        loaded = false;
    }

    public void lifecycleHooks(UserLifecycleHooks hooks) {
        connections.hooks(hooks);
    }

    public CultConnection connection(Channel channel) {
        return connections.get(channel);
    }

    public List<CultConnection> connections() {
        return connections.snapshot();
    }

    public CompletionStage<Void> disconnect(Channel channel) {
        var connection = connections.get(channel);
        return connection == null ? CompletableFuture.completedFuture(null) : connections.disconnect(connection);
    }

    /** Ends this engine's session without ending the player's; call on its packet owner after removing handlers. */
    public void release(Channel channel) {
        var connection = connections.get(channel);
        if (connection != null) connections.release(connection);
    }

    public CompletionStage<Void> disconnect(User user) {
        return connections.disconnect(user.getCultConnection());
    }

    public User getUser(PlatformPlayer player) {
        return connections.getUser(player);
    }

    public User getUser(UUID uuid) {
        return connections.getUser(uuid);
    }

    /** Platform adapters must supply the player instance as well as its account identity. */
    public User getUser(UUID uuid, Object nativePlayer) {
        return connections.getUser(uuid, nativePlayer);
    }

    public void setPacketOwnerResolver(Function<Channel, PacketOwner> resolver) {
        ownerResolver = Objects.requireNonNull(resolver);
    }

    public void playerJoined(Channel channel) {
        var connection = connections.get(channel);
        if (connection != null) connections.playerJoined(connection);
    }

    public static void runDeferredPacketTask(String phase, Runnable runnable) {
        try {
            runnable.run();
        } catch (Throwable throwable) {
            reportFailure("Deferred packet task in " + phase, throwable);
        }
    }

    /** Cult failures stay out of the host's exception handler, which may disconnect players. */
    public static void reportFailure(String operation, Throwable failure) {
        report(operation, operation, failure);
    }

    /** {@link #reportFailure(String, Throwable)} naming a subject, such as a player, that shares the operation's throttle. */
    public static void reportFailure(String operation, String subject, Throwable failure) {
        report(operation, operation + " for " + subject, failure);
    }

    private static void report(String operation, String described, Throwable failure) {
        try {
            failures.error(operation, "CultAC failure in " + described + "; keeping the connection open", failure);
        } catch (Throwable loggingFailure) {
            // Logging during startup/shutdown must not turn a recovered failure into a kick.
            try {
                failure.printStackTrace();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * A frame from a client that starts with none of its phase's packet IDs. The host disconnects that client itself,
     * so this is not a CultAC failure and does not share one's throttle.
     */
    public static void reportUnknownPacket(String described) {
        failures.warn("unknown inbound packet", described, null);
    }

    static void failureThrottle(LogThrottle throttle) {
        failures = throttle;
    }
}
