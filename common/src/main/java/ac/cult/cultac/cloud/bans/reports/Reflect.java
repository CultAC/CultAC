package ac.cult.cultac.cloud.bans.reports;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.jetbrains.annotations.Nullable;

/** Calls into another plugin's published API without building against it. */
final class Reflect {
    private Reflect() {}

    /** Calls the static {@code name} of {@code type}. */
    static @Nullable Object call(Class<?> type, String name) throws Exception {
        return invoke(type.getMethod(name), null);
    }

    /** Calls {@code name} as {@code type} declares it, whatever class {@code target} itself is. */
    static @Nullable Object call(Class<?> type, Object target, String name) throws Exception {
        return invoke(type.getMethod(name), target);
    }

    static @Nullable Object call(Class<?> type, @Nullable Object target, String name, Class<?> parameter, Object value)
            throws Exception {
        return invoke(type.getMethod(name, parameter), target, value);
    }

    static @Nullable Object invoke(Method method, @Nullable Object target, Object... arguments) throws Exception {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException thrown) {
            if (thrown.getCause() instanceof Exception cause) throw cause;
            throw thrown;
        }
    }
}
