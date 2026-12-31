package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage.ServerStats;
import ac.cult.cultac.bridge.protocol.BridgeMessage.World;
import io.netty.channel.Channel;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/**
 * The CultAC companion on a vanilla-based server (Fabric, Sponge): the backend end of the bridge to the CultAC Velocity
 * plugin or Geyser extension in front of this server. It runs no checks. Everything it needs is the game's own server
 * classes; the platform entry points only start and stop it.
 */
public final class VanillaCompanion {
    private static final int STATS_INTERVAL_TICKS = 20;
    /** A shorter configured secret can be guessed offline from a handshake the proxy answers. */
    private static final int MIN_SECRET_BYTES = 16;

    private static final VarHandle CHANNEL;

    static {
        try {
            CHANNEL = MethodHandles.privateLookupIn(Connection.class, MethodHandles.lookup())
                    .findVarHandle(Connection.class, "channel", Channel.class);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private final MinecraftServer server;
    private final Logger logger;
    private final BridgeService service;
    private final VanillaPlatform platform;
    private final VanillaActions actions;
    private final Predicate<Channel> serves;
    /** Open connections the handler was placed on or is about to be. Main thread only. */
    private final Map<Connection, VanillaBridgeHandler> handlers = new HashMap<>();
    /** Each READY session's last reported level. Main thread only. */
    private final Map<UUID, UUID> levels = new HashMap<>();

    private volatile boolean stopped;
    private int ticks;

    private VanillaCompanion(
            MinecraftServer server, Logger logger, byte[] secret, boolean debug, Predicate<Channel> serves) {
        this.server = server;
        this.logger = logger;
        this.serves = serves;
        this.platform = new VanillaPlatform(server);
        this.service = new BridgeService(secret, platform, logger, debug);
        this.actions = new VanillaActions(server, platform, service);
        service.addHandler(actions);
        service.addHandler(new CompanionMessageHandler() {
            @Override
            public void onClosed(CompanionSession session) {
                levels.remove(session.playerId());
            }
        });
    }

    /**
     * Starts the bridge on {@code server}; call on the server thread once the server has started.
     *
     * @param configDirectory where {@code config.properties} lives; created with defaults when missing
     * @return the running companion, or null when it stays off (no secret)
     */
    public static @Nullable VanillaCompanion start(MinecraftServer server, Path configDirectory, Logger logger)
            throws IOException {
        Properties config = config(configDirectory);
        String secret = config.getProperty("secret", "").trim();
        String file = configDirectory.resolve("config.properties").toString();
        if (secret.isEmpty()) {
            logger.warning("No bridge secret: set secret in " + file
                    + " to the bridge.secret of the CultAC proxy or Geyser extension in front of this server;"
                    + " the CultAC bridge stays disabled.");
            return null;
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < MIN_SECRET_BYTES)
            logger.warning("The secret in " + file + " is shorter than " + MIN_SECRET_BYTES
                    + " bytes; use a long random value");
        var companion =
                serve(server, key, logger, Boolean.parseBoolean(config.getProperty("debug", "false")), channel -> true);
        logger.info("Bridge enabled; waiting for the CultAC proxy or Geyser extension");
        return companion;
    }

    /**
     * Starts the bridge for the connections {@code serves} accepts, asked each tick for a connection that has passed
     * login until it accepts it; call on the server thread once the server has started. The CultAC mod serves it this
     * way to a CultAC Geyser extension in front of the server.
     */
    public static VanillaCompanion serve(
            MinecraftServer server, byte[] key, Logger logger, boolean debug, Predicate<Channel> serves) {
        var companion = new VanillaCompanion(server, logger, key, debug, serves);
        // The server never removes a tickable; a stopped companion's stays inert.
        server.addTickable(companion::tick);
        return companion;
    }

    private static Properties config(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve("config.properties");
        if (!Files.exists(file)) {
            try (OutputStream output = Files.newOutputStream(file)) {
                output.write(("""
                        # CultAC companion. It runs no checks: it serves the CultAC Velocity plugin or Geyser extension
                        # in front of this server.
                        # The bridge secret: the same long random value (at least 32 characters) as bridge.secret in the
                        # CultAC config of that Velocity plugin or Geyser extension. Empty keeps the bridge off.
                        secret=
                        # Logs the bridge handshake and the bridge messages this server receives.
                        debug=false
                        """).getBytes(StandardCharsets.ISO_8859_1));
            }
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    /** At the end of each server tick, on the server thread. */
    private void tick() {
        if (stopped) return;
        handlers.keySet().removeIf(connection -> !channel(connection).isOpen());
        injectNew();
        for (VanillaBridgeHandler handler : handlers.values()) {
            if (handler.attachedOnce || handler.playerId() == null) continue;
            handler.attachedOnce = true;
            channel(handler.connection()).eventLoop().execute(handler::attached);
        }
        reportLevels();
        actions.tickEnd();
        if (++ticks % STATS_INTERVAL_TICKS == 0) {
            service.sendPlayerFacts();
            var stats = new ServerStats(platform.tps());
            for (BridgeSession session : service.readySessions()) session.send(stats);
        }
    }

    /** Places the bridge handler on connections that have passed login, whose pipeline is complete then. */
    private void injectNew() {
        var listener = server.getConnection();
        if (listener == null) return;
        var connections = listener.getConnections();
        synchronized (connections) {
            for (Connection connection : connections) {
                if (handlers.containsKey(connection)) continue;
                var packets = connection.getPacketListener();
                if (!(packets instanceof ServerConfigurationPacketListenerImpl)
                        && !(packets instanceof ServerGamePacketListenerImpl)) continue;
                Channel channel = channel(connection);
                if (channel == null || !channel.isOpen()) continue;
                // Asked again each tick: a connection can come to be served after its login.
                if (!serves.test(channel)) continue;
                var handler = new VanillaBridgeHandler(service, server, connection, channel);
                handlers.put(connection, handler);
                channel.eventLoop().execute(handler::install);
            }
        }
    }

    private void reportLevels() {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            CompanionSession session = service.session(player.getUUID());
            if (session == null) continue;
            UUID level = VanillaPlatform.levelId(player.level());
            UUID previous = levels.put(player.getUUID(), level);
            if (previous != null && !previous.equals(level))
                session.send(new World(level, VanillaPlatform.levelName(player.level())));
        }
    }

    /**
     * Stops answering; call on the server thread as the server stops. The server closes every connection right after,
     * which ends the sessions upstream, so the connections are left as they are: a frame or a pipeline change racing
     * the server's own disconnect could cost the player the clean shutdown kick.
     */
    public void stop() {
        stopped = true;
        handlers.clear();
    }

    private static @Nullable Channel channel(Connection connection) {
        return (Channel) CHANNEL.get(connection);
    }
}
