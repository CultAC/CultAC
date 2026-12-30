package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.DormancyController;
import ac.cult.cultac.protocol.netty.CultDecoder;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import io.netty.channel.Channel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.minecraft.network.Connection;

/** Adds and removes only Cult's two I/O handlers on connections the bootstrap admits. */
public final class VanillaInjector {
    private final CultNetworkManager manager;
    private final VanillaDormancy dormancy;
    private volatile boolean registered;

    VanillaInjector(CultNetworkManager manager, VanillaDormancy dormancy) {
        this.manager = manager;
        this.dormancy = dormancy;
    }

    void enable() {
        registered = true;
    }

    public synchronized void inject(Channel channel) {
        if (!registered || manager.connection(channel) != null) return;
        if (!(channel.pipeline().get("packet_handler") instanceof Connection nativeConnection)) return;
        boolean dormant = dormancy.dormant();
        if (dormant && VanillaDormancy.skips(channel)) {
            RuntimeEnvironment.release(channel, CompletableFuture.completedFuture(null));
            return;
        }
        var connection = manager.createConnection(new VanillaConnectionAdapter(nativeConnection, channel), channel);
        if (dormant) DormancyController.joinedDormant(connection);
        CultDecoder.install(connection);
        CultEncoder.install(connection);
    }

    public CompletionStage<Void> disconnect(Channel channel) {
        var connection = manager.connection(channel);
        if (connection == null) return CompletableFuture.completedFuture(null);
        var completion = new CompletableFuture<Void>();
        Runnable detach = () -> {
            try {
                connection
                        .removeHandlers(() -> {
                            CultDecoder.uninstall(channel);
                            CultEncoder.uninstall(channel);
                        })
                        .thenCompose(ignored -> manager.disconnect(channel))
                        .whenComplete((ignored, failure) -> {
                            if (failure == null) completion.complete(null);
                            else completion.completeExceptionally(failure);
                        });
            } catch (Throwable failure) {
                completion.completeExceptionally(failure);
            }
        };
        try {
            if (channel.eventLoop().inEventLoop()) detach.run();
            else channel.eventLoop().execute(detach);
        } catch (Throwable failure) {
            completion.completeExceptionally(failure);
        }
        return completion;
    }

    synchronized CompletionStage<Void> unregister() {
        registered = false;
        return CompletableFuture.allOf(manager.connections().stream()
                .map(connection -> {
                    var completion = new CompletableFuture<Void>();
                    connection
                            .channel()
                            .eventLoop()
                            .execute(() -> connection
                                    .removeHandlers(() -> {
                                        CultDecoder.uninstall(connection.channel());
                                        CultEncoder.uninstall(connection.channel());
                                    })
                                    .whenComplete((ignored, failure) -> {
                                        if (failure == null) completion.complete(null);
                                        else completion.completeExceptionally(failure);
                                    }));
                    return completion;
                })
                .toArray(CompletableFuture[]::new));
    }
}
