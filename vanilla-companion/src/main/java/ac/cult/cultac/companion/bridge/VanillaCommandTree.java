package ac.cult.cultac.companion.bridge;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.Commands;

/** The server's root command tree, which moved between game versions. */
public final class VanillaCommandTree {
    private VanillaCommandTree() {}

    /** {@code Commands#getDispatcher} through 26.3, the parse box's dispatcher from 26.4. */
    public static CommandDispatcher<?> of(Commands commands) {
        try {
            try {
                return (CommandDispatcher<?>)
                        commands.getClass().getMethod("getDispatcher").invoke(commands);
            } catch (NoSuchMethodException absent) {
                Object box = commands.getClass().getMethod("parseBox").invoke(commands);
                Class<?> type = box.getClass();
                while (type != null) {
                    try {
                        var field = type.getDeclaredField("dispatcher");
                        field.setAccessible(true);
                        return (CommandDispatcher<?>) field.get(box);
                    } catch (NoSuchFieldException inherited) {
                        type = type.getSuperclass();
                    }
                }
                throw new IllegalStateException("No command dispatcher on this server version");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Whether the server has a command of this root name. */
    public static boolean has(Commands commands, String root) {
        return of(commands).getRoot().getChild(root) != null;
    }
}
