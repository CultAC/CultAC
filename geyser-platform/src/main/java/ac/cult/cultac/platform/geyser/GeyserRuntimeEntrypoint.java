package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.runtime.EngineRuntime;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.api.RuntimeEntrypoint;
import ac.cult.reload.api.RuntimeInstance;
import io.netty.channel.Channel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

public final class GeyserRuntimeEntrypoint implements RuntimeEntrypoint {
    @Override
    public RuntimeInstance create(HostContext context) {
        RuntimeEnvironment.initialize(context);
        var platform = new GeyserPlatform(context);
        return new EngineRuntime() {
            public void load() {
                platform.load();
            }

            public void start() {
                platform.start();
            }

            public void attach(Object connection, Object session) {
                platform.attach((Channel) connection, session);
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
