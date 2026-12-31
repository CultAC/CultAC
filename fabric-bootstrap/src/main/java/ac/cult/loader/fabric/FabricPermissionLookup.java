package ac.cult.loader.fabric;

import java.lang.reflect.Method;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.permissions.Permissions;

/**
 * The loader's own permission checks ({@code cult.update}, {@code cult.runtimes}): a permission mod's answer through
 * fabric-permissions-api when one is installed, else operators.
 */
final class FabricPermissionLookup {
    private static final Method CHECK = check();

    private FabricPermissionLookup() {}

    static boolean has(CommandSourceStack source, String node) {
        boolean operator = source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        if (CHECK == null) return operator;
        try {
            return (Boolean) CHECK.invoke(null, source, node, operator);
        } catch (ReflectiveOperationException failure) {
            return operator;
        }
    }

    private static Method check() {
        try {
            for (Method method : Class.forName("me.lucko.fabric.api.permissions.v0.Permissions")
                    .getMethods()) {
                var parameters = method.getParameterTypes();
                if (method.getName().equals("check")
                        && parameters.length == 3
                        && parameters[0].isAssignableFrom(CommandSourceStack.class)
                        && parameters[1] == String.class
                        && parameters[2] == boolean.class) return method;
            }
            return null;
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }
}
