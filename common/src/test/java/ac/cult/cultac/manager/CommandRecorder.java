package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.scheduler.AsyncScheduler;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Runs the console commands punishments dispatch into a list, on the offline platform until closed. Asynchronous tasks
 * run at once.
 */
public final class CommandRecorder implements AutoCloseable {
    /** The commands a server ran, in order. */
    public final List<String> ran = new ArrayList<>();
    /** Whether a server can run commands. */
    boolean reachable = true;
    /** The global tasks handed over while this is not null; null runs each at once. */
    @Nullable
    List<Runnable> held;

    private final Field loader;
    private final Object original;

    public CommandRecorder() throws ReflectiveOperationException {
        loader = CultAPI.class.getDeclaredField("loader");
        loader.setAccessible(true);
        original = loader.get(CultAPI.INSTANCE);
        PlatformServer server = proxy(PlatformServer.class, (method, args) -> switch (method) {
            case "dispatchCommand" -> {
                if (reachable) ran.add((String) args[1]);
                yield reachable;
            }
            case "dispatchesVerbose", "routes" -> false;
            default -> null;
        });
        GlobalRegionScheduler global = proxy(GlobalRegionScheduler.class, (method, args) -> {
            Runnable task = (Runnable) args[1];
            if (held != null) held.add(task);
            else task.run();
            return null;
        });
        AsyncScheduler async = proxy(AsyncScheduler.class, (method, args) -> {
            ((Runnable) args[1]).run();
            return null;
        });
        PlatformScheduler scheduler = proxy(PlatformScheduler.class, (method, args) -> switch (method) {
            case "getGlobalRegionScheduler" -> global;
            case "getAsyncScheduler" -> async;
            default -> null;
        });
        loader.set(
                CultAPI.INSTANCE,
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {PlatformLoader.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getPlatformServer" -> server;
                            case "getScheduler" -> scheduler;
                            default -> method.invoke(original, args);
                        }));
    }

    /** Runs the held tasks, and each later one at once. */
    void release() {
        List<Runnable> tasks = held;
        held = null;
        if (tasks != null) tasks.forEach(Runnable::run);
    }

    private interface Answer {
        Object to(String method, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> answer.to(method.getName(), args)));
    }

    @Override
    public void close() throws ReflectiveOperationException {
        loader.set(CultAPI.INSTANCE, original);
    }
}
