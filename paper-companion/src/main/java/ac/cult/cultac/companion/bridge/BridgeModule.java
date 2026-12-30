package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

/** The companion's bridge: its secret from the companion config or Paper's Velocity forwarding secret. */
public final class BridgeModule {
    private static final CompanionBridge DISABLED = PaperBridge.DISABLED;

    private static @Nullable PaperBridge running;

    /** A shorter configured secret can be guessed offline from a handshake the proxy answers. */
    private static final int MIN_SECRET_BYTES = 16;

    private BridgeModule() {}

    public static CompanionBridge enable(JavaPlugin plugin) {
        FileConfiguration config = plugin.getConfig();
        GlobalConfiguration.Proxies.Velocity velocity = GlobalConfiguration.get().proxies.velocity;
        String secret = config.getString("secret", "");
        boolean ownSecret = true;
        if (secret == null || secret.isEmpty()) {
            if (!velocity.enabled) {
                plugin.getLogger()
                        .warning("Velocity modern forwarding is off (proxies.velocity.enabled in"
                                + " config/paper-global.yml) and no secret is set in"
                                + " plugins/CultAC-Companion/config.yml; the CultAC proxy bridge stays disabled.");
                return DISABLED;
            }
            secret = velocity.secret;
            ownSecret = false;
        }
        if (secret == null || secret.isEmpty()) {
            plugin.getLogger()
                    .warning("No bridge secret: set proxies.velocity.secret in config/paper-global.yml or secret in"
                            + " plugins/CultAC-Companion/config.yml; the CultAC proxy bridge stays disabled.");
            return DISABLED;
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (ownSecret && key.length < MIN_SECRET_BYTES) {
            plugin.getLogger()
                    .warning("The secret in plugins/CultAC-Companion/config.yml is shorter than " + MIN_SECRET_BYTES
                            + " bytes; use a long random value");
        }
        boolean lobby = config.getBoolean("lobby", false);
        if (lobby) {
            plugin.getLogger()
                    .info("This server is a lobby: the CultAC proxy does not simulate, check or record players here");
        }
        PaperBridge bridge = PaperBridge.start(
                plugin,
                key,
                plugin.getLogger(),
                config.getBoolean("debug", false),
                true,
                lobby ? ServerCapability.LOBBY.flag() : 0);
        if (bridge == null) return DISABLED;
        running = bridge;
        plugin.getLogger()
                .info("Bridge enabled (secret from " + (ownSecret ? "companion config" : "Paper velocity config")
                        + "); waiting for the CultAC proxy");
        return bridge.bridge();
    }

    public static void disable() {
        if (running != null) running.stop();
        running = null;
    }
}
