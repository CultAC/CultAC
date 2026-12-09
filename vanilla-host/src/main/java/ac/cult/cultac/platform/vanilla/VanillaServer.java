package ac.cult.cultac.platform.vanilla;

import java.util.Objects;
import net.minecraft.server.MinecraftServer;

/** The server this generation runs in. */
public final class VanillaServer {
    private static volatile MinecraftServer server;

    private VanillaServer() {}

    public static MinecraftServer get() {
        return Objects.requireNonNull(server, "The server has not started");
    }

    static void set(MinecraftServer value) {
        server = Objects.requireNonNull(value);
    }

    /** Runs {@code task} now on the server thread, or queues it there. */
    public static void onServerThread(Runnable task) {
        MinecraftServer current = get();
        if (current.isSameThread()) task.run();
        else current.execute(task);
    }
}
