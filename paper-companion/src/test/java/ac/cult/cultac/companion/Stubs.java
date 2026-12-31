package ac.cult.cultac.companion;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

public final class Stubs {
    private Stubs() {}

    /** A proxy of {@code type} that answers every call through {@code handler}. */
    public static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
