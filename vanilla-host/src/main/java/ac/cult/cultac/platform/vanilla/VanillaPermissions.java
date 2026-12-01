package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.manager.PermissionRegistrationManager;
import ac.cult.cultac.platform.api.permissions.PermissionDefaultValue;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import org.jetbrains.annotations.Nullable;

/**
 * Permission defaults as Paper registers them from CultAC's descriptor: a node is granted to operators unless its
 * default says otherwise, and a permission mod's explicit value wins. Operator means vanilla's gamemaster level.
 */
public final class VanillaPermissions implements PermissionRegistrationManager {
    /** The host's explicit value of a node for a player or command source; null when the host leaves it unset. */
    @FunctionalInterface
    public interface Lookup {
        @Nullable Boolean value(Object subject, String node);

        /** A node and its default, declared before the host is asked for it, for hosts that keep defaults. */
        default void declare(String node, PermissionDefaultValue defaultValue) {}
    }

    private static final Map<String, PermissionDefaultValue> DESCRIPTOR = Map.ofEntries(
            Map.entry("cult.nosetback", PermissionDefaultValue.FALSE),
            Map.entry("cult.nomodifypacket", PermissionDefaultValue.FALSE),
            Map.entry("cult.disabled", PermissionDefaultValue.FALSE),
            Map.entry("cult.exempt", PermissionDefaultValue.FALSE),
            Map.entry("cult.verbose.enable-on-join", PermissionDefaultValue.FALSE),
            Map.entry("cult.list", PermissionDefaultValue.FALSE),
            Map.entry("cult.portal.admin", PermissionDefaultValue.FALSE),
            Map.entry("cult.portal.moderator", PermissionDefaultValue.FALSE),
            Map.entry("cult.portal.viewer", PermissionDefaultValue.FALSE));

    private final Map<String, PermissionDefaultValue> defaults = new ConcurrentHashMap<>(DESCRIPTOR);
    private final Lookup lookup;

    public VanillaPermissions(Lookup lookup) {
        this.lookup = lookup;
        DESCRIPTOR.forEach(lookup::declare);
    }

    @Override
    public void registerPermission(String name, PermissionDefaultValue defaultValue) {
        defaults.put(name, defaultValue);
        lookup.declare(name, defaultValue);
    }

    /** {@code subject} is a {@link ServerPlayer} or a {@link CommandSourceStack}. */
    public boolean has(Object subject, String node) {
        Boolean explicit = lookup.value(subject, node);
        if (explicit != null) return explicit;
        return switch (defaults.getOrDefault(node, PermissionDefaultValue.OP)) {
            case TRUE -> true;
            case FALSE -> false;
            case OP -> operator(subject);
            case NOT_OP -> !operator(subject);
        };
    }

    public boolean has(Object subject, String node, boolean defaultIfUnset) {
        Boolean explicit = lookup.value(subject, node);
        return explicit != null ? explicit : defaultIfUnset;
    }

    public static boolean operator(Object subject) {
        if (subject instanceof ServerPlayer player)
            return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        if (subject instanceof CommandSourceStack source)
            return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        return false;
    }
}
