package ac.cult.cultac.platform.fabric;

import ac.cult.cultac.platform.api.PlatformPlugin;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.platform.vanilla.VanillaLoader;
import ac.cult.reload.api.HostContext;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/** A Fabric dedicated server: mods as plugins, and fabric-permissions-api's answers where a permission mod gives one. */
final class FabricPlatform extends VanillaLoader {
    private static final PlatformPluginManager MODS = new PlatformPluginManager() {
        @Override
        public PlatformPlugin[] getPlugins() {
            return FabricLoader.getInstance().getAllMods().stream()
                    .map(Mod::new)
                    .toArray(PlatformPlugin[]::new);
        }

        @Override
        public @Nullable PlatformPlugin getPlugin(String name) {
            // Mod ids are lower case (ViaFabric's ViaVersion is "viaversion"); callers pass plugin names.
            return FabricLoader.getInstance()
                    .getModContainer(name.toLowerCase(Locale.ROOT))
                    .map(Mod::new)
                    .orElse(null);
        }
    };

    FabricPlatform(HostContext host, MinecraftServer server) {
        super(host, server, FabricPlatform::permission);
    }

    @Override
    public PlatformPluginManager getPluginManager() {
        return MODS;
    }

    private record Mod(ModContainer container) implements PlatformPlugin {
        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public String getName() {
            return container.getMetadata().getId();
        }

        @Override
        public String getVersion() {
            return container.getMetadata().getVersion().getFriendlyString();
        }
    }

    private static final List<Method> VALUES = valueMethods();

    /** fabric-permissions-api's value for a player or command source; null when unset or not installed. */
    private static @Nullable Boolean permission(Object subject, String node) {
        for (Method method : VALUES) {
            if (!method.getParameterTypes()[0].isInstance(subject)) continue;
            try {
                Object state = method.invoke(null, subject, node);
                if (!(state instanceof Enum<?> value)) return null;
                return switch (value.name()) {
                    case "TRUE" -> Boolean.TRUE;
                    case "FALSE" -> Boolean.FALSE;
                    default -> null;
                };
            } catch (ReflectiveOperationException | RuntimeException unreadable) {
                return null;
            }
        }
        return null;
    }

    /** {@code Permissions.getPermissionValue(subject, node)} overloads, most specific subject first. */
    private static List<Method> valueMethods() {
        try {
            var methods = new ArrayList<Method>();
            for (Method method : Class.forName("me.lucko.fabric.api.permissions.v0.Permissions")
                    .getMethods()) {
                var parameters = method.getParameterTypes();
                if (method.getName().equals("getPermissionValue")
                        && parameters.length == 2
                        && parameters[1] == String.class
                        && !parameters[0].isPrimitive()
                        && parameters[0] != UUID.class) methods.add(method);
            }
            methods.sort((a, b) -> a.getParameterTypes()[0].isAssignableFrom(b.getParameterTypes()[0]) ? 1 : -1);
            return List.copyOf(methods);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return List.of();
        }
    }
}
