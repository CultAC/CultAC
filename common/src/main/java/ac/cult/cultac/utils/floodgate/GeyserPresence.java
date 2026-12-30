package ac.cult.cultac.utils.floodgate;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.platform.api.Platform;
import ac.cult.cultac.platform.api.PlatformPlugin;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Whether a Geyser shares this process, by the name each host lists it under; the one place hosts are named. */
public final class GeyserPresence {
    /** Geyser-Spigot and Geyser-Velocity by plugin name, Geyser-Fabric by mod id. */
    private static final List<String> NAMES = List.of("Geyser-Spigot", "Geyser-Velocity", "geyser-fabric");

    private GeyserPresence() {}

    /** Whether Geyser is installed beside CultAC, enabled or not; a Geyser extension always runs inside one. */
    public static boolean installed() {
        return CultAPI.INSTANCE.getPlatform() == Platform.GEYSER || plugin() != null;
    }

    /** Whether Geyser is installed and enabled. */
    public static boolean enabled() {
        if (CultAPI.INSTANCE.getPlatform() == Platform.GEYSER) return true;
        var plugins = CultAPI.INSTANCE.getPluginManager();
        for (String name : NAMES) if (plugins.isPluginEnabled(name)) return true;
        return false;
    }

    public static String version() {
        var plugin = plugin();
        if (plugin != null) return plugin.getVersion();
        try {
            return String.valueOf(Class.forName("org.geysermc.geyser.GeyserImpl")
                    .getField("VERSION")
                    .get(null));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unknown) {
            return "unknown";
        }
    }

    private static @Nullable PlatformPlugin plugin() {
        var plugins = CultAPI.INSTANCE.getPluginManager();
        for (String name : NAMES) {
            var plugin = plugins.getPlugin(name);
            if (plugin != null) return plugin;
        }
        return null;
    }
}
