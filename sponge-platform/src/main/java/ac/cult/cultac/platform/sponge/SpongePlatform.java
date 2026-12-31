package ac.cult.cultac.platform.sponge;

import ac.cult.cultac.platform.api.PlatformPlugin;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.platform.api.permissions.PermissionDefaultValue;
import ac.cult.cultac.platform.vanilla.VanillaLoader;
import ac.cult.cultac.platform.vanilla.VanillaPermissions;
import ac.cult.reload.api.HostContext;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.service.permission.Subject;
import org.spongepowered.api.service.permission.SubjectData;
import org.spongepowered.api.util.Tristate;
import org.spongepowered.plugin.PluginContainer;

/** A Sponge server: plugins from Sponge's plugin manager, permissions from its permission service. */
final class SpongePlatform extends VanillaLoader {
    private static final PlatformPluginManager PLUGINS = new PlatformPluginManager() {
        @Override
        public PlatformPlugin[] getPlugins() {
            return Sponge.pluginManager().plugins().stream().map(Entry::new).toArray(PlatformPlugin[]::new);
        }

        @Override
        public @Nullable PlatformPlugin getPlugin(String name) {
            return Sponge.pluginManager()
                    .plugin(name.toLowerCase(Locale.ROOT))
                    .map(Entry::new)
                    .orElse(null);
        }
    };

    SpongePlatform(HostContext host, MinecraftServer server) {
        super(host, server, new SpongePermissions());
    }

    @Override
    public PlatformPluginManager getPluginManager() {
        return PLUGINS;
    }

    /**
     * The permission service's values. Sponge's own service grants operators every node it has no value for, so there
     * the nodes that default to granted or refused are set on its default subject before a player is asked about them;
     * operator-only nodes stay unset. A permission plugin's service is left as it is.
     */
    private static final class SpongePermissions implements VanillaPermissions.Lookup {
        private final Map<String, Tristate> pending = new ConcurrentHashMap<>();

        @Override
        public @Nullable Boolean value(Object subject, String node) {
            if (!(subject instanceof Subject spongeSubject)) return null;
            if (!pending.isEmpty()) applyDefaults();
            Tristate value = spongeSubject.permissionValue(node);
            return value == Tristate.UNDEFINED ? null : value.asBoolean();
        }

        @Override
        public void declare(String node, PermissionDefaultValue defaultValue) {
            switch (defaultValue) {
                case TRUE -> pending.put(node, Tristate.TRUE);
                case FALSE -> pending.put(node, Tristate.FALSE);
                default -> {}
            }
        }

        private void applyDefaults() {
            if (!Sponge.isServerAvailable()) return;
            var service = Sponge.server().serviceProvider().permissionService();
            if (!service.getClass().getName().startsWith("org.spongepowered.common.")) {
                pending.clear();
                return;
            }
            var defaults = service.defaults().transientSubjectData();
            for (String node : List.copyOf(pending.keySet())) {
                Tristate value = pending.remove(node);
                if (value != null) defaults.setPermission(SubjectData.GLOBAL_CONTEXT, node, value);
            }
        }
    }

    private record Entry(PluginContainer plugin) implements PlatformPlugin {
        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public String getName() {
            return plugin.metadata().id();
        }

        @Override
        public String getVersion() {
            return plugin.metadata().version().toString();
        }
    }
}
