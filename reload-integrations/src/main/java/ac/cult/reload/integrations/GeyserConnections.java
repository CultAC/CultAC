package ac.cult.reload.integrations;

import io.netty.channel.Channel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.session.GeyserSession;

/** Resolves native transport identity once at admission, independently of engine generations. */
public final class GeyserConnections {
    private GeyserConnections() {}

    public static Object upstream(Object connection) {
        if (!(connection instanceof Channel channel)) return null;
        try {
            for (var connectionInfo : GeyserApi.api().onlineConnections()) {
                if (!(connectionInfo instanceof GeyserSession session) || session.getDownstream() == null) continue;
                var transport = GeyserDownstreams.session(session.getDownstream());
                if (!transport.isConnected()) continue;
                Channel downstream = transport.getChannel();
                if (downstream != null
                        && downstream.localAddress() != null
                        && channel.unsafe() != null
                        && downstream.localAddress().equals(channel.unsafe().remoteAddress())) return session;
            }
        } catch (NoClassDefFoundError | IllegalStateException unavailable) {
            // Geyser is optional and can still be initializing its dummy status transport.
        }
        return null;
    }

    /** Completes when a Geyser session's Bedrock transport closes; null for anything else. */
    public static CompletionStage<Void> closed(Object connection) {
        try {
            if (!(connection instanceof GeyserSession session)) return null;
            Channel channel = session.getUpstream().getSession().getPeer().getChannel();
            var closed = new CompletableFuture<Void>();
            channel.closeFuture().addListener(ignored -> closed.complete(null));
            return closed;
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }
}
