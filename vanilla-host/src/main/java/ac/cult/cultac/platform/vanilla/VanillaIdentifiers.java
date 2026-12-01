package ac.cult.cultac.platform.vanilla;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Bridges Mojang's ResourceLocation-to-Identifier rename without leaking either type. */
public final class VanillaIdentifiers {
    private VanillaIdentifiers() {}

    public static String resourceKey(Object resourceKey) {
        Object identifier = invoke(resourceKey, "identifier", "location");
        return identifier == null ? "minecraft:unknown" : identifier.toString();
    }

    private static Object invoke(Object target, String... names) {
        for (String name : names) {
            try {
                Method method = target.getClass().getMethod(name);
                return method.invoke(target);
            } catch (NoSuchMethodException ignored) {
                // The name the other supported mapping generation uses.
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException("Cannot access " + target.getClass().getName() + "#" + name, failure);
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("Identifier accessor failed", failure.getCause());
            }
        }
        throw new IllegalStateException("No identifier accessor on " + target.getClass().getName());
    }
}
