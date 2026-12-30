package ac.cult.cultac.platform.velocity;

import static ac.cult.cultac.platform.velocity.CompressedFrames.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.platform.velocity.VelocityBackendBurstDeliveryTest.BackendConnection;
import ac.cult.cultac.platform.velocity.VelocityBackendBurstDeliveryTest.BackendServer;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.ResourceLeakDetector;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Local channels on one event loop: real reads and read completion, links installed from Velocity's connected event,
 * and the read resumed by a task queued after the event, as Velocity's backend transition does.
 */
class VelocityCompressedForwardLoopTest {
    private static final int THRESHOLD = 256;

    private EventLoopGroup group;
    private Channel serverChannel;
    private final BlockingQueue<Channel> accepted = new ArrayBlockingQueue<>(8);
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private ResourceLeakDetector.Level level;

    @BeforeEach
    void start() throws Exception {
        // Velocity starts with netty's leak detection disabled, the only level at which the keep holds frames.
        level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        group = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        var address = new LocalAddress("compressed-forward-" + UUID.randomUUID());
        serverChannel = new ServerBootstrap()
                .group(group)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        accepted.add(channel);
                    }
                })
                .bind(address)
                .sync()
                .channel();
    }

    @AfterEach
    void stop() throws Exception {
        try {
            serverChannel.close().sync();
            group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).sync();
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    /** A proxy-side channel and the remote end it is connected to. */
    private record Pair(Channel proxySide, Channel remote) {}

    private Pair connect(boolean autoRead) throws Exception {
        Channel proxySide = new Bootstrap()
                .group(group)
                .channel(LocalChannel.class)
                .option(ChannelOption.AUTO_READ, autoRead)
                // Socket transports allocate with the default allocator; local channels wrap it.
                .option(ChannelOption.ALLOCATOR, ByteBufAllocator.DEFAULT)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(serverChannel.localAddress())
                .sync()
                .channel();
        return new Pair(proxySide, accepted.poll(5, TimeUnit.SECONDS));
    }

    private <T> T onLoop(Callable<T> task) throws Exception {
        return group.next().submit(task).get(60, TimeUnit.SECONDS);
    }

    private Pair client() throws Exception {
        return client(true);
    }

    /** A client with Velocity's handlers, and the forwarder installed when {@code forward}. */
    private Pair client(boolean forward) throws Exception {
        Pair pair = connect(true);
        receive(pair);
        onLoop(() -> {
            var pipeline = pair.proxySide().pipeline();
            pipeline.addLast("cipher-encoder", new CipherEncoder());
            var compressor = new SharedCompressor();
            pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD, compressor));
            pipeline.addLast(CompressedForwarder.COMPRESSION_ENCODER, new CompressEncoder(THRESHOLD, true, compressor));
            pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter());
            pipeline.addLast("minecraft-encoder", new ChannelOutboundHandlerAdapter());
            return forward
                    ? VelocityCompressedForward.install(
                            pipeline, CompressEncoder.class, CompressDecoder.class, COMPRESSORS)
                    : null;
        });
        return pair;
    }

    /** As {@link #backend(Channel)} on {@code loop}'s next loop, with {@code handler} in place of the relay. */
    private Pair backend(EventLoopGroup loop, ChannelInboundHandlerAdapter handler) throws Exception {
        Channel proxySide = new Bootstrap()
                .group(loop)
                .channel(LocalChannel.class)
                .option(ChannelOption.AUTO_READ, false)
                .option(ChannelOption.ALLOCATOR, ByteBufAllocator.DEFAULT)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(serverChannel.localAddress())
                .sync()
                .channel();
        Pair pair = new Pair(proxySide, accepted.poll(5, TimeUnit.SECONDS));
        proxySide
                .eventLoop()
                .submit(() -> {
                    var pipeline = proxySide.pipeline();
                    pipeline.addLast("frame-decoder", new FrameDecoder());
                    pipeline.addLast("read-timeout", new ChannelInboundHandlerAdapter());
                    pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD));
                    pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter());
                    pipeline.addLast("handler", handler);
                })
                .get(60, TimeUnit.SECONDS);
        return pair;
    }

    /** Collects what the client end of {@code pair} receives into {@link #received}. */
    private void receive(Pair pair) {
        pair.remote().pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                ByteBuf buf = (ByteBuf) msg;
                try {
                    synchronized (received) {
                        byte[] bytes = new byte[buf.readableBytes()];
                        buf.readBytes(bytes);
                        received.writeBytes(bytes);
                    }
                } finally {
                    buf.release();
                }
            }
        });
    }

    private Pair backend(Channel client) throws Exception {
        Pair pair = connect(false);
        onLoop(() -> {
            var pipeline = pair.proxySide().pipeline();
            pipeline.addLast("frame-decoder", new FrameDecoder());
            pipeline.addLast("read-timeout", new ChannelInboundHandlerAdapter());
            pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD));
            pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter());
            pipeline.addLast("handler", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    ByteBuf buf = (ByteBuf) msg;
                    try {
                        if (client.isActive()) client.write(buf.retain());
                    } finally {
                        buf.release();
                    }
                }

                @Override
                public void channelReadComplete(ChannelHandlerContext ctx) {
                    client.flush();
                }
            });
            return null;
        });
        return pair;
    }

    private List<ClientFrame> awaitFrames(int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (true) {
            byte[] bytes;
            synchronized (received) {
                bytes = received.toByteArray();
            }
            try {
                var frames = read(bytes, THRESHOLD);
                if (frames.size() >= count) return frames;
            } catch (RuntimeException | AssertionError incomplete) {
                if (System.nanoTime() > deadline) throw incomplete;
            }
            if (System.nanoTime() > deadline) fail("expected " + count + " frames");
            Thread.onSpinWait();
        }
    }

    public abstract static class InFlightPlayer implements Player {
        public abstract Object getConnectionInFlight();
    }

    @Test
    void connectedEventLinksBeforeTheResumedReadAndASecondBackendReplacesIt() throws Exception {
        var proxy = mock(ProxyServer.class);
        var events = mock(EventManager.class);
        when(proxy.getEventManager()).thenReturn(events);
        Object plugin = new Object();
        Pair client = client();
        var forward = new VelocityCompressedForward(
                proxy,
                plugin,
                player -> client.proxySide(),
                new VelocityCompressedForward.Codecs(CompressEncoder.class, CompressDecoder.class, COMPRESSORS));
        forward.listen();
        verify(events).register(plugin, forward);
        for (String event : List.of("connected", "postConnected")) {
            Subscribe subscribe = Arrays.stream(VelocityCompressedForward.class.getMethods())
                    .filter(method -> method.getName().equals(event))
                    .findFirst()
                    .orElseThrow()
                    .getAnnotation(Subscribe.class);
            assertFalse(subscribe.async(), event + " runs on the thread that fires its event");
        }

        var player = mock(InFlightPlayer.class);
        var forwarder = (CompressedForwarder) client.proxySide().pipeline().get(CompressedForwarder.NAME);
        byte[] first = packet(20_000, 1);
        byte[] second = packet(9_000, 2);

        Pair backend = backend(client.proxySide());
        joinGame(forward::connected, player, backend, first);
        var frames = awaitFrames(1);
        assertPackets(List.of(first), frames);
        assertArrayEquals(body(first, THRESHOLD), frames.getFirst().body());
        assertEquals(1L, onLoop(forwarder::forwarded));

        Pair next = backend(client.proxySide());
        joinGame(forward::connected, player, next, second);
        assertPackets(List.of(first, second), awaitFrames(2));
        assertEquals(2L, onLoop(forwarder::forwarded));
        assertNull(onLoop(() -> backend.proxySide().pipeline().get(CompressedKeep.NAME)), "one link per client");
        assertNotNull(onLoop(() -> next.proxySide().pipeline().get(CompressedKeep.NAME)));

        onLoop(() -> {
            VelocityCompressedForward.uninstall(client.proxySide());
            return null;
        });
        assertNull(onLoop(() -> client.proxySide().pipeline().get(CompressedForwarder.NAME)));
        assertNull(onLoop(() -> next.proxySide().pipeline().get(CompressedKeep.NAME)));
        assertPackets(List.of(first, second), awaitFrames(2));

        forward.close();
        verify(events).unregisterListener(plugin, forward);
    }

    @Test
    void decoderRemovedFromAnotherThreadDuringAReadLeavesTheReadAsWithTheSwitchOff() throws Exception {
        byte[] first = body(packet(3000, 94), THRESHOLD);
        byte[] second = body(packet(3000, 95), THRESHOLD);
        List<List<byte[]>> got = new ArrayList<>();
        for (boolean forward : new boolean[] {false, true}) {
            synchronized (received) {
                received.reset();
            }
            Pair client = client();
            var forwarder = (CompressedForwarder) client.proxySide().pipeline().get(CompressedForwarder.NAME);
            Pair backend = backend(client.proxySide());
            onLoop(() -> {
                var pipeline = backend.proxySide().pipeline();
                pipeline.addAfter("frame-decoder", "remover", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                        ctx.pipeline().remove(this);
                        var remover = new Thread(() -> pipeline.remove(VelocityCompressedForward.COMPRESSION_DECODER));
                        remover.start();
                        remover.join(5000);
                        assertFalse(remover.isAlive(), "the remover thread finished");
                        ctx.fireChannelRead(msg);
                    }
                });
                if (forward)
                    VelocityCompressedForward.link(
                            forwarder, client.proxySide(), backend.proxySide(), CompressDecoder.class, COMPRESSORS);
                return null;
            });
            if (forward) assertEquals("linked", onLoop(forwarder::linkStatus));
            backend.remote()
                    .writeAndFlush(Unpooled.wrappedBuffer(concat(frame(first), frame(second))))
                    .sync();
            backend.proxySide().eventLoop().execute(() -> {
                backend.proxySide().config().setAutoRead(true);
                backend.proxySide().read();
            });
            got.add(packets(awaitFrames(2)));
            if (forward) {
                assertEquals(0L, onLoop(forwarder::forwarded));
                assertEquals("backend-adjacency", onLoop(forwarder::linkStatus));
            }
            backend.proxySide().close().sync();
            client.proxySide().close().sync();
        }
        for (List<byte[]> packets : got) {
            assertEquals(2, packets.size());
            assertArrayEquals(first, packets.get(0), "the first frame reaches the next handler compressed");
            assertArrayEquals(second, packets.get(1));
        }
    }

    /** With the backend's frame waiting, queues the event's install and then the resume, in Velocity's order. */
    private void joinGame(
            EventHandler<ServerConnectedEvent> handler, InFlightPlayer player, Pair backend, byte[] packet)
            throws Exception {
        var registered = mock(RegisteredServer.class);
        var connection = mock(BackendServer.class);
        when(connection.getConnection()).thenReturn(new BackendConnection(backend.proxySide()));
        when(connection.getServer()).thenReturn(registered);
        when(player.getConnectionInFlight()).thenReturn(connection);
        backend.remote()
                .writeAndFlush(Unpooled.wrappedBuffer(frame(body(packet, THRESHOLD))))
                .sync();
        handler.execute(new ServerConnectedEvent(player, registered, null));
        backend.proxySide().eventLoop().execute(() -> {
            backend.proxySide().config().setAutoRead(true);
            backend.proxySide().read();
        });
    }
}
