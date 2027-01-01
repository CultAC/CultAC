package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.ConfigurationSection;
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
        long switches = switches(config);
        if (ServerCapability.has(switches, ServerCapability.SERVER_CHECKS_OFF)) {
            plugin.getLogger().info("Server checks are off for players here, except against crash and exploit packets");
        }
        if (ServerCapability.has(switches, ServerCapability.CLOUD_CHECKS_OFF)) {
            plugin.getLogger().info("Cloud checks are off: players here are not recorded for the cloud");
        }
        PaperBridge bridge = PaperBridge.start(
                plugin,
                key,
                plugin.getLogger(),
                config.getBoolean("debug", false),
                true,
                switches);
        if (bridge == null) return DISABLED;
        running = bridge;
        plugin.getLogger()
                .info("Bridge enabled (secret from " + (ownSecret ? "companion config" : "Paper velocity config")
                        + "); waiting for the CultAC proxy");
        return bridge.bridge();
    }

    /**
     * The capabilities that say what the config turns off on the proxy. {@code LOBBY}, which older proxies know, means
     * both and goes out only when both are off.
     */
    static long switches(ConfigurationSection config) {
        boolean lobby = config.getBoolean("lobby", false);
        boolean serverOff = lobby || config.getBoolean("disable-server-checks", false);
        boolean cloudOff = lobby || config.getBoolean("disable-cloud-checks", false);
        return (serverOff ? ServerCapability.SERVER_CHECKS_OFF.flag() : 0)
                | (cloudOff ? ServerCapability.CLOUD_CHECKS_OFF.flag() : 0)
                | (serverOff && cloudOff ? ServerCapability.LOBBY.flag() : 0);
    }

    public static void disable() {
        if (running != null) running.stop();
        running = null;
    }
}
