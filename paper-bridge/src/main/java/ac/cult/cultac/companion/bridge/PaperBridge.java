package ac.cult.cultac.companion.bridge;

import io.netty.channel.Channel;
import java.lang.invoke.MethodHandles;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;

/**
 * The backend end of the CultAC bridge on Paper: the companion plugin's, and the CultAC plugin's own for the Bedrock
 * sessions a CultAC Geyser extension in front of the server inspects. Owns the netty handlers, the session handshake
 * and the server actions.
 */
public final class PaperBridge {
    /** A bridge that never opens a session. */
    public static final CompanionBridge DISABLED = new CompanionBridge() {
        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public @Nullable CompanionSession session(UUID player) {
            return null;
        }

        @Override
        public @Nullable CompanionSession anySession() {
            return null;
        }

        @Override
        public void addHandler(CompanionMessageHandler handler) {}

        @Override
        public void setListenerBits(int listenerKindBits) {}

        @Override
        public void addCapabilities(long capabilityMask) {}
    };

    private final BridgeService service;
    private final BridgeInjector injector;
    private final BridgeListener listener;
    private final TickMarkers markers;
    private final BukkitTask ticker;

    private PaperBridge(Plugin plugin, BridgeService service, boolean everyConnection) {
        this.service = service;
        service.addHandler(new ServerActions(plugin, service));
        markers = new TickMarkers();
        service.addHandler(markers);
        injector = new BridgeInjector(service);
        if (everyConnection) injector.install();
        listener = new BridgeListener(service);
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        Bukkit.getPluginManager().registerEvents(markers, plugin);
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, new BridgeTicker(service), 20L, 20L);
    }

    /**
     * Starts the bridge.
     *
     * @param key the shared secret both ends authenticate the handshake with
     * @param everyConnection true to serve every connection, false to serve only those passed to {@link #attach}
     * @return the running bridge, or null when this server's custom payloads are unsupported (logged)
     */
    public static @Nullable PaperBridge start(
            Plugin plugin, byte[] key, Logger logger, boolean debug, boolean everyConnection) {
        try {
            MethodHandles.lookup().ensureInitialized(BridgeChannelHandler.class);
        } catch (LinkageError | IllegalAccessException unsupported) {
            logger.log(
                    Level.WARNING,
                    "This server's custom payloads are unsupported; the CultAC bridge stays disabled.",
                    unsupported);
            return null;
        }
        return new PaperBridge(
                plugin, new BridgeService(key, new PaperPlatform(plugin), logger, debug), everyConnection);
    }

    public CompanionBridge bridge() {
        return service;
    }

    /** Serves the bridge on {@code channel} from now on; safe from any thread, a no-op when already served. */
    public void attach(Channel channel) {
        injector.attach(channel);
    }

    /** Tells the other end every session is gone and removes this bridge's handlers. */
    public void stop() {
        service.closeAll("companion disabled");
        ticker.cancel();
        HandlerList.unregisterAll(listener);
        HandlerList.unregisterAll(markers);
        injector.uninstall();
    }
}
