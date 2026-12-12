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
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.ResourceLeakDetector;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import java.io.ByteArrayOutputStream;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
        return group.next().submit(task).get(5, TimeUnit.SECONDS);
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
                .get(5, TimeUnit.SECONDS);
        return pair;
    }

    /** Sends {@code packet} compressed from {@code backend}'s server end and starts the proxy side's reads. */
    private static void serve(Pair backend, byte[] packet) throws Exception {
        backend.remote()
                .writeAndFlush(Unpooled.wrappedBuffer(frame(body(packet, THRESHOLD))))
                .sync();
        backend.proxySide().eventLoop().execute(() -> {
            backend.proxySide().config().setAutoRead(true);
            backend.proxySide().read();
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static <T> T within(Channel channel, Callable<T> task) throws Exception {
        return channel.eventLoop().submit(task).get(5, TimeUnit.SECONDS);
    }

    @Test
    void oldBackendMovedToAnotherLoopPublishesNothingWhileTheNextBackendPublishesAsWithTheSwitchOff() throws Exception {
        var second = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        byte[] old = packet(4000, 97);
        byte[] next = packet(3000, 98);
        List<byte[]> sent = new ArrayList<>();
        try {
            for (boolean on : new boolean[] {false, true}) {
                synchronized (received) {
                    received.reset();
                }
                Pair client = client(on);
                Channel toClient = client.proxySide();
                var forwarder = (CompressedForwarder) toClient.pipeline().get(CompressedForwarder.NAME);
                if (on) assertNotNull(forwarder);
                var oldRead = new CountDownLatch(1);
                var nextPublished = new CountDownLatch(1);
                var oldDone = new CountDownLatch(1);
                Pair oldBackend = backend(group, new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ByteBuf buf = (ByteBuf) msg;
                        try {
                            toClient.writeAndFlush(buf.retain());
                            oldRead.countDown();
                            // The old backend's read stays inside its fire until the next backend's has published.
                            await(nextPublished);
                        } finally {
                            buf.release();
                        }
                    }

                    @Override
                    public void channelReadComplete(ChannelHandlerContext ctx) {
                        oldDone.countDown();
                    }
                });
                Pair nextBackend = backend(group, new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ByteBuf buf = (ByteBuf) msg;
                        try {
                            toClient.writeAndFlush(buf.retain());
                            nextPublished.countDown();
                            // The next backend's read restores its mark only after the old backend's read ends.
                            await(oldDone);
                        } finally {
                            buf.release();
                        }
                    }
                });
                if (on) {
                    within(toClient, () -> {
                        VelocityCompressedForward.link(
                                forwarder, toClient, oldBackend.proxySide(), CompressDecoder.class, COMPRESSORS);
                        return null;
                    });
                    assertEquals("linked", within(toClient, forwarder::linkStatus));
                }
                oldBackend.proxySide().deregister().sync();
                second.register(oldBackend.proxySide()).sync();
                assertNotSame(toClient.eventLoop(), oldBackend.proxySide().eventLoop());
                serve(oldBackend, old);
                await(oldRead);
                if (on) {
                    within(toClient, () -> {
                        VelocityCompressedForward.link(
                                forwarder, toClient, nextBackend.proxySide(), CompressDecoder.class, COMPRESSORS);
                        return null;
                    });
                    assertEquals("linked", within(toClient, forwarder::linkStatus));
                }
                serve(nextBackend, next);
                var frames = awaitFrames(2);
                assertPackets(List.of(old, next), frames);
                sent.add(frames.getFirst().body());
                if (on) {
                    assertArrayEquals(body(next, THRESHOLD), frames.get(1).body(), "the next backend's frame as sent");
                    assertEquals(1L, within(toClient, forwarder::forwarded));
                    assertNull(within(toClient, () -> forwarder.markBuf), "no mark outlives the reads");
                    assertNull(within(toClient, forwarder::markFrame), "every private frame is taken or released");
                    assertNull(
                            within(
                                    oldBackend.proxySide(),
                                    () -> oldBackend.proxySide().pipeline().get(CompressedKeep.NAME)),
                            "the old keep is removed on its own loop");
                }
                oldBackend.proxySide().close().sync();
                nextBackend.proxySide().close().sync();
                toClient.close().sync();
            }
            assertArrayEquals(sent.get(0), sent.get(1), "the old frame the encoder compresses with the switch off");
        } finally {
            second.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).sync();
        }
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
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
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
    void encoderOnItsOwnExecutorInstallsNothingAndWritesKeepTheirOrder() throws Exception {
        var encoders = new DefaultEventExecutorGroup(1);
        try {
            Pair client = connect(true);
            receive(client);
            CompressedForwarder forwarder = onLoop(() -> {
                var pipeline = client.proxySide().pipeline();
                pipeline.addLast("cipher-encoder", new CipherEncoder());
                pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD));
                pipeline.addLast(encoders, CompressedForwarder.COMPRESSION_ENCODER, new CompressEncoder(THRESHOLD));
                pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter());
                pipeline.addLast("minecraft-encoder", new ChannelOutboundHandlerAdapter());
                return VelocityCompressedForward.install(
                        pipeline, CompressEncoder.class, CompressDecoder.class, COMPRESSORS);
            });
            assertNull(forwarder);
            assertNull(onLoop(() -> client.proxySide().pipeline().get(CompressedForwarder.NAME)));
            byte[] large = packet(3000, 90);
            byte[] small = packet(100, 91);
            var busy = new CountDownLatch(1);
            encoders.next().execute(() -> {
                try {
                    busy.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            onLoop(() -> {
                client.proxySide().write(Unpooled.wrappedBuffer(large));
                client.proxySide().write(Unpooled.wrappedBuffer(small));
                client.proxySide().flush();
                return null;
            });
            busy.countDown();
            assertPackets(List.of(large, small), awaitFrames(2));
            client.proxySide().close().sync();
        } finally {
            encoders.shutdownGracefully(0, 1, TimeUnit.SECONDS).await();
        }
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

    /**
     * A thread that, holding the backend pipeline's monitor, inserts a handler between the keep and the decoder, lets
     * a backend read on the shared loop reach the keep, which refuses the frame, and once that read has returned
     * submits a task to the loop and waits for it.
     */
    @Test
    void backendMonitorHolderWaitingForTheLoopDuringARefusedReadGetsItsAnswerAsWithTheSwitchOff() throws Exception {
        byte[] packet = packet(4000, 109);
        List<byte[]> sent = new ArrayList<>();
        for (boolean on : new boolean[] {false, true}) {
            synchronized (received) {
                received.reset();
            }
            Pair client = client(on);
            Channel toClient = client.proxySide();
            var forwarder = (CompressedForwarder) toClient.pipeline().get(CompressedForwarder.NAME);
            var answers = new CopyOnWriteArrayList<Boolean>();
            var holder = new AtomicReference<Thread>();
            var ended = new CountDownLatch(1);
            Pair backend = connect(false);
            ChannelPipeline backendPipeline = backend.proxySide().pipeline();
            onLoop(() -> {
                backendPipeline.addLast("frame-decoder", new FrameDecoder());
                backendPipeline.addLast("holder", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                        ctx.pipeline().remove(this);
                        var holding = new CountDownLatch(1);
                        var other = new Thread(() -> {
                            synchronized (backendPipeline) {
                                backendPipeline.addBefore(
                                        VelocityCompressedForward.COMPRESSION_DECODER,
                                        "inserted",
                                        new ChannelInboundHandlerAdapter());
                                holding.countDown();
                                try {
                                    assertTrue(ended.await(5, TimeUnit.SECONDS), "the read has ended the link");
                                    Future<Boolean> task = toClient.eventLoop().submit(() -> true);
                                    answers.add(task.get(5, TimeUnit.SECONDS));
                                } catch (Exception timedOut) {
                                    answers.add(false);
                                }
                            }
                        });
                        holder.set(other);
                        other.start();
                        assertTrue(holding.await(5, TimeUnit.SECONDS), "the holder holds the monitor");
                        ctx.fireChannelRead(msg);
                        ended.countDown();
                    }
                });
                backendPipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD));
                backendPipeline.addLast("handler", relay(toClient));
                if (on)
                    VelocityCompressedForward.link(
                            forwarder, toClient, backend.proxySide(), CompressDecoder.class, COMPRESSORS);
                return null;
            });
            if (on) assertEquals("linked", onLoop(forwarder::linkStatus));
            serve(backend, packet);
            assertPackets(List.of(packet), awaitFrames(1));
            Thread other = holder.get();
            assertNotNull(other);
            other.join(10_000);
            assertFalse(other.isAlive(), "the holder finished");
            assertEquals(List.of(true), answers, "the holder's task ran on the loop");
            synchronized (received) {
                sent.add(received.toByteArray());
            }
            if (on) {
                assertEquals(0L, onLoop(forwarder::forwarded));
                assertEquals("backend-adjacency", onLoop(forwarder::linkStatus));
                assertNotNull(onLoop(() -> backendPipeline.get(CompressedKeep.NAME)), "the keep stays until an unlink");
                onLoop(() -> {
                    VelocityCompressedForward.uninstall(toClient);
                    return null;
                });
                assertNull(onLoop(() -> backendPipeline.get(CompressedKeep.NAME)), "the forwarder's removal takes it");
            }
            backend.proxySide().close().sync();
            toClient.close().sync();
        }
        assertArrayEquals(sent.get(0), sent.get(1), "the bytes the encoder sends with the switch off");
    }

    @Test
    void endedLinkHoldsNoReferenceToItsClosedBackend() throws Exception {
        Pair client = client();
        Channel toClient = client.proxySide();
        var forwarder = (CompressedForwarder) toClient.pipeline().get(CompressedForwarder.NAME);
        Channel fromBackend = backend(toClient).proxySide();
        Object keep = onLoop(() -> {
            VelocityCompressedForward.link(forwarder, toClient, fromBackend, CompressDecoder.class, COMPRESSORS);
            return fromBackend.pipeline().get(CompressedKeep.NAME);
        });
        assertNotNull(keep);
        onLoop(() -> {
            forwarder.disable("threshold");
            return null;
        });
        assertSame(keep, onLoop(() -> fromBackend.pipeline().get(CompressedKeep.NAME)), "an ended link's keep stays");
        closeFully(fromBackend);
        assertNull(onLoop(() -> fromBackend.pipeline().get(CompressedKeep.NAME)));
        onLoop(() -> {
            assertHoldsNeither(forwarder, fromBackend, keep);
            return null;
        });
        toClient.close().sync();
    }

    /** Asserts that no field of {@code forwarder} is {@code backend} or {@code keep} and each reference is weak. */
    private static void assertHoldsNeither(CompressedForwarder forwarder, Channel backend, Object keep)
            throws IllegalAccessException {
        for (Field field : CompressedForwarder.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Object value = field.get(forwarder);
            assertNotSame(backend, value, field.getName());
            assertNotSame(keep, value, field.getName());
            if (value instanceof Reference<?>) assertInstanceOf(WeakReference.class, value, field.getName());
        }
    }

    /** Closes {@code channel} and returns once its loop has run the unregistration a close queues after its future. */
    private static void closeFully(Channel channel) throws Exception {
        channel.close().sync();
        within(channel, () -> null);
        within(channel, () -> null);
    }

    /** Writes every inflated buffer to {@code client} and flushes it when the read completes. */
    private static ChannelInboundHandlerAdapter relay(Channel client) {
        return new ChannelInboundHandlerAdapter() {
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
        };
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
