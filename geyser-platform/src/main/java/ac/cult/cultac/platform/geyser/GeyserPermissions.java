package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.platform.api.manager.PermissionRegistrationManager;
import ac.cult.cultac.platform.api.permissions.PermissionDefaultValue;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.geysermc.geyser.api.command.CommandSource;

/**
 * Geyser answers whether a source holds a node but has no operator status: as on Velocity, a node is granted when
 * Geyser grants it, the console holds every node, and otherwise only a default of TRUE or NOT_OP grants it.
 */
final class GeyserPermissions implements PermissionRegistrationManager {
    private final Map<String, Boolean> defaults = new ConcurrentHashMap<>();

    @Override
    public void registerPermission(String name, PermissionDefaultValue value) {
        defaults.put(name, value == PermissionDefaultValue.TRUE || value == PermissionDefaultValue.NOT_OP);
    }

    boolean has(CommandSource source, String node) {
        return source.isConsole() || granted(source, node) || defaults.getOrDefault(node, false);
    }

    /**
     * Whether Geyser grants the node. Inside a server or proxy, Geyser asks that host's permissions for the player,
     * which fails until the host has placed the player; the node counts as not granted until then.
     */
    static boolean granted(CommandSource source, String node) {
        try {
            return source.hasPermission(node);
        } catch (RuntimeException notPlacedYet) {
            return false;
        }
    }
}
