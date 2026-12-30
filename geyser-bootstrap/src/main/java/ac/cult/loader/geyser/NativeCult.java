package ac.cult.loader.geyser;

import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.api.util.PlatformType;

/**
 * Whether the server or proxy that Geyser runs in also has the CultAC plugin or mod, which then inspects the Bedrock
 * players itself. Read through the host's own plugin registry by reflection, since the extension is built against
 * none of them.
 */
final class NativeCult {
    private static final String ID = "cultac";
    private static final String BUKKIT_NAME = "CultAC";

    private NativeCult() {}

    /**
     * @return whether a native CultAC is installed beside this Geyser; false on hosts CultAC has no plugin for
     * @throws ReflectiveOperationException when the host's registry cannot be read
     */
    static boolean installed(PlatformType platform, ClassLoader geyser) throws ReflectiveOperationException {
        if (platform == PlatformType.SPIGOT) {
            var bukkit = Class.forName("org.bukkit.Bukkit", false, geyser);
            var manager = bukkit.getMethod("getPluginManager").invoke(null);
            var managerType = Class.forName("org.bukkit.plugin.PluginManager", false, geyser);
            return managerType.getMethod("getPlugin", String.class).invoke(manager, BUKKIT_NAME) != null;
        }
        if (platform == PlatformType.FABRIC) {
            var loaderType = Class.forName("net.fabricmc.loader.api.FabricLoader", false, geyser);
            var loader = loaderType.getMethod("getInstance").invoke(null);
            return (boolean) loaderType.getMethod("isModLoaded", String.class).invoke(loader, ID);
        }
        if (platform == PlatformType.VELOCITY) {
            Object bootstrap = GeyserImpl.getInstance().getBootstrap();
            var proxyType = Class.forName(
                    "com.velocitypowered.api.proxy.ProxyServer",
                    false,
                    bootstrap.getClass().getClassLoader());
            Object proxy = null;
            for (var type = bootstrap.getClass(); type != null && proxy == null; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    if (!proxyType.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    proxy = field.get(bootstrap);
                    if (proxy != null) break;
                }
            }
            if (proxy == null) throw new NoSuchFieldException("Geyser-Velocity holds no ProxyServer");
            var manager = proxyType.getMethod("getPluginManager").invoke(proxy);
            var managerType =
                    Class.forName("com.velocitypowered.api.plugin.PluginManager", false, proxyType.getClassLoader());
            return (boolean) managerType.getMethod("isLoaded", String.class).invoke(manager, ID);
        }
        return false;
    }
}
