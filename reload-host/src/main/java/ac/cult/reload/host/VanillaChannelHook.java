package ac.cult.reload.host;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.local.LocalChannel;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.util.AbstractList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import sun.misc.Unsafe;

/**
 * Finds every connection a vanilla server accepts, for hosts with no channel initializer API (Fabric, Sponge). It
 * wraps the server connection listener's list of listening channels: each listening channel, including one a local
 * Geyser binds and lists there, gets a head handler that sees each accepted child before the child's own initializer
 * runs. Reflection only, so the bootstrap carries no reference to the game.
 */
public final class VanillaChannelHook implements AutoCloseable {
    public static final String ACCEPTOR = "cult-acceptor";
    public static final String ADMISSION = "cult-runtime-admission";

    private final Object listener;
    private final Field field;
    private final List<Object> original;
    private final List<Object> installed;
    private final Consumer<Channel> accepted;
    private final Unsafe unsafe;

    @SuppressWarnings("unchecked")
    private VanillaChannelHook(Object listener, Field field, Consumer<Channel> accepted)
            throws ReflectiveOperationException {
        this.listener = listener;
        this.field = field;
        this.accepted = accepted;
        original = (List<Object>) field.get(listener);
        var access = Unsafe.class.getDeclaredField("theUnsafe");
        access.setAccessible(true);
        unsafe = (Unsafe) access.get(null);
        installed = Collections.synchronizedList(new Hooked());
        synchronized (original) {
            for (Object future : original) hook(future);
            unsafe.putObject(listener, unsafe.objectFieldOffset(field), installed);
        }
    }

    /** Hooks {@code server}'s listening channels; {@code accepted} runs for each child before its initializer. */
    public static VanillaChannelHook install(Object server, Consumer<Channel> accepted)
            throws ReflectiveOperationException {
        Object listener = server.getClass().getMethod("getConnection").invoke(server);
        if (listener == null) throw new IllegalStateException("The server has no connection listener");
        return new VanillaChannelHook(listener, listField(listener.getClass(), ChannelFuture.class), accepted);
    }

    /** The server connection listener's list of connections, which the server iterates once per tick. */
    public static Field connectionsField(Object server) throws ReflectiveOperationException {
        Object listener = server.getClass().getMethod("getConnection").invoke(server);
        return listField(listener.getClass(), null);
    }

    public static Object connectionListener(Object server) throws ReflectiveOperationException {
        return server.getClass().getMethod("getConnection").invoke(server);
    }

    /**
     * The {@code List} field whose element type is {@code element}; with null, the list field whose element type is
     * not a {@link ChannelFuture}.
     */
    private static Field listField(Class<?> owner, Class<?> element) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field candidate : type.getDeclaredFields()) {
                if (candidate.getType() != List.class) continue;
                if (!(candidate.getGenericType() instanceof ParameterizedType generic)) continue;
                var argument = generic.getActualTypeArguments()[0];
                boolean futures = argument == ChannelFuture.class;
                if (element == null ? futures : !futures) continue;
                candidate.setAccessible(true);
                return candidate;
            }
        }
        throw new IllegalStateException("No list field in " + owner.getName());
    }

    /**
     * Adds the lazy admission handler Paper's bootstrap adds through its initializer API: the first frame attaches
     * the connection to the current generation, once the server's own handlers are in place.
     */
    public static void admit(
            GenerationManager runtimes, Channel channel, BooleanSupplier localGeyser, Consumer<Throwable> failed) {
        channel.closeFuture().addListener(ignored -> runtimes.disconnect(channel));
        channel.pipeline().addFirst(ADMISSION, new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object frame) throws Exception {
                try {
                    // A local Geyser also opens a dummy status connection; its real downstreams are pinned sessions.
                    boolean local = ctx.channel() instanceof LocalChannel && localGeyser.getAsBoolean();
                    runtimes.attach(ctx.channel(), null, local);
                } catch (Throwable failure) {
                    ReferenceCountUtil.release(frame);
                    ctx.close();
                    failed.accept(failure);
                    return;
                }
                ctx.pipeline().remove(this);
                ctx.fireChannelRead(frame);
            }
        });
    }

    private void hook(Object value) {
        if (!(value instanceof ChannelFuture future)) return;
        Channel server = future.channel();
        Runnable add = () -> {
            if (server.pipeline().get(ACCEPTOR) == null) server.pipeline().addFirst(ACCEPTOR, new Acceptor());
        };
        if (server.eventLoop().inEventLoop()) add.run();
        else server.eventLoop().execute(add);
    }

    @Override
    public void close() throws IllegalAccessException {
        synchronized (installed) {
            for (Object value : original) {
                if (!(value instanceof ChannelFuture future)) continue;
                Channel server = future.channel();
                server.eventLoop().execute(() -> {
                    if (server.pipeline().get(ACCEPTOR) != null)
                        server.pipeline().remove(ACCEPTOR);
                });
            }
            if (field.get(listener) == installed) unsafe.putObject(listener, unsafe.objectFieldOffset(field), original);
        }
    }

    @ChannelHandler.Sharable
    private final class Acceptor extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            if (message instanceof Channel child) {
                try {
                    accepted.accept(child);
                } catch (Throwable failure) {
                    Logger.getLogger("CultAC").log(Level.SEVERE, "CultAC connection hook failed", failure);
                }
            }
            ctx.fireChannelRead(message);
        }
    }

    /** The listening channels; a channel added later (a local Geyser) is hooked as it is listed. */
    private final class Hooked extends AbstractList<Object> {
        @Override
        public Object get(int index) {
            return original.get(index);
        }

        @Override
        public int size() {
            return original.size();
        }

        @Override
        public Object set(int index, Object value) {
            hook(value);
            return original.set(index, value);
        }

        @Override
        public void add(int index, Object value) {
            hook(value);
            original.add(index, value);
        }

        @Override
        public Object remove(int index) {
            return original.remove(index);
        }

        @Override
        public Iterator<Object> iterator() {
            return original.iterator();
        }
    }
}
