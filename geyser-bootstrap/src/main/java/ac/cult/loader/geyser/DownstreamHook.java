package ac.cult.loader.geyser;

import ac.cult.reload.integrations.GeyserDownstreams;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import org.geysermc.geyser.session.GeyserSession;

/**
 * Finds each Java connection Geyser opens for a Bedrock session before its first packet: Geyser's downstream event
 * loop groups register every such channel, so a group that hooks registration puts a first handler on it, and that
 * handler, once the channel is active and its pipeline complete, hands the channel and its session on. Sessions are
 * matched by the downstream session object their pipeline holds.
 */
final class DownstreamHook implements AutoCloseable {
    private static final String CLIENT_SESSION = "org.geysermc.mcprotocollib.network.session.ClientNetworkSession";
    private static final String LOCAL_SESSION = "org.geysermc.geyser.network.java.LocalSession";
    static final String NAME = "cult-geyser-hook";

    private final Set<GeyserSession> pending = ConcurrentHashMap.newKeySet();
    private final BiConsumer<Channel, GeyserSession> active;
    private Field clientGroup, localGroup;
    private EventLoopGroup clientOriginal, localOriginal;

    DownstreamHook(BiConsumer<Channel, GeyserSession> active) {
        this.active = active;
    }

    /** A session that is about to open its Java connection. */
    void expect(GeyserSession session) {
        pending.add(session);
    }

    void forget(GeyserSession session) {
        pending.remove(session);
    }

    void install(ClassLoader geyser) throws ReflectiveOperationException {
        var client = Class.forName(CLIENT_SESSION, true, geyser);
        clientGroup = client.getDeclaredField("EVENT_LOOP_GROUP");
        clientGroup.setAccessible(true);
        if (clientGroup.get(null) == null) {
            Method create = client.getDeclaredMethod("createEventLoopGroup");
            create.setAccessible(true);
            create.invoke(null);
        }
        clientOriginal = (EventLoopGroup) clientGroup.get(null);
        clientGroup.set(null, new HookedEventLoopGroup(clientOriginal, this::registered));
        try {
            var local = Class.forName(LOCAL_SESSION, true, geyser);
            localGroup = local.getDeclaredField("DEFAULT_EVENT_LOOP_GROUP");
            localGroup.setAccessible(true);
            localOriginal = (EventLoopGroup) localGroup.get(null);
            if (localOriginal == null) localOriginal = new DefaultEventLoopGroup(new DefaultThreadFactory(local, true));
            localGroup.set(null, new HookedEventLoopGroup(localOriginal, this::registered));
        } catch (ReflectiveOperationException absent) {
            localGroup = null;
        }
    }

    private void registered(Channel channel) {
        channel.pipeline().addFirst(NAME, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelActive(ChannelHandlerContext ctx) throws Exception {
                ctx.pipeline().remove(this);
                Object manager = ctx.pipeline().get("manager");
                GeyserSession owner = null;
                for (GeyserSession session : pending) {
                    var downstream = session.getDownstream();
                    if (downstream != null && GeyserDownstreams.session(downstream) == manager) {
                        owner = session;
                        break;
                    }
                }
                if (owner != null) {
                    pending.remove(owner);
                    active.accept(ctx.channel(), owner);
                }
                ctx.fireChannelActive();
            }
        });
    }

    @Override
    public void close() throws IllegalAccessException {
        if (clientGroup != null && clientGroup.get(null) instanceof HookedEventLoopGroup hooked)
            clientGroup.set(null, hooked.delegate);
        if (localGroup != null && localGroup.get(null) instanceof HookedEventLoopGroup hooked)
            localGroup.set(null, hooked.delegate);
    }
}
