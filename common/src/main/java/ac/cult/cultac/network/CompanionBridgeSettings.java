package ac.cult.cultac.network;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.nio.charset.StandardCharsets;
import org.jetbrains.annotations.Nullable;

/**
 * Whether a CultAC server serves the companion bridge to a CultAC Geyser extension in front of it, for the Bedrock
 * sessions the extension marks as inspected ({@link UpstreamInspection}). The extension's {@code bridge.secret}
 * authenticates each session's handshake, as it does with the companion.
 */
public final class CompanionBridgeSettings {
    /** A shorter secret can be guessed offline from a handshake this server answers. */
    private static final int MIN_SECRET_BYTES = 16;

    private CompanionBridgeSettings() {}

    /** The bridge key, or null when the bridge stays off (logged when it is set but cannot serve anyone). */
    public static byte @Nullable [] backendKey() {
        var config = CultAPI.INSTANCE.getConfigManager().getConfig();
        if (!config.getBooleanElse("bridge.enabled", true)) return null;
        String secret = config.getStringElse("bridge.secret", "");
        secret = secret == null ? "" : secret.strip();
        if (secret.isEmpty()) return null;
        if (UpstreamInspection.secret() == null) {
            LogUtil.warn("bridge.secret is set but network.secret is not: no CultAC Geyser extension can mark the"
                    + " Bedrock sessions it inspects, so the companion bridge stays off. Set the same network.secret"
                    + " (at least 16 characters) here and on the extension.");
            return null;
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < MIN_SECRET_BYTES)
            LogUtil.warn("bridge.secret is shorter than " + MIN_SECRET_BYTES + " bytes; use a long random value");
        return key;
    }

    public static void logEnabled() {
        LogUtil.info("Companion bridge enabled for the Bedrock sessions a CultAC Geyser extension in front of this"
                + " server inspects");
    }
}
