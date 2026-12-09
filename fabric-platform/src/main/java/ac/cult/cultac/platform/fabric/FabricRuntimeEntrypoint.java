package ac.cult.cultac.platform.fabric;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.runtime.EngineRuntime;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.api.RuntimeEntrypoint;
import ac.cult.reload.api.RuntimeInstance;
import io.netty.channel.Channel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.minecraft.server.MinecraftServer;

public final class FabricRuntimeEntrypoint implements RuntimeEntrypoint {
    @Override
    public RuntimeInstance create(HostContext context) {
        RuntimeEnvironment.initialize(context);
        var platform = new FabricPlatform(context, (MinecraftServer) context.server());
        return new EngineRuntime() {
            public void load() {
                platform.load();
            }

            public void start() {
                platform.start();
            }

            public void attach(Object connection, Object player) {
                platform.attach((Channel) connection);
            }

            protected CompletionStage<Void> disconnectChannel(Channel connection) {
                return platform.disconnect(connection);
            }

            public CompletionStage<Void> close() {
                platform.stop();
                return CompletableFuture.completedFuture(null);
            }

            protected Sender sender(Object source) {
                return platform.sender(source);
            }
        };
    }
}
