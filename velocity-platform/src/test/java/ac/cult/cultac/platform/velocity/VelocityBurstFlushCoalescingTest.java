package ac.cult.cultac.platform.velocity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.PacketOwner;
import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.velocity.VelocityBackendBurstDeliveryTest.BackendConnection;
import ac.cult.cultac.platform.velocity.VelocityBackendBurstDeliveryTest.BackendServer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.api.ResourceScope;
import ac.grim.grimac.api.config.ConfigManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies that Velocity backend burst ends coalesce end-of-tick pings and flush-bundle closure into Velocity's own
 * {@code BackendPlaySessionHandler#readCompleted} flush without changing wire packet or transaction ordering.
 */
class VelocityBurstFlushCoalescingTest {
    private static final ProtocolRuntime RUNTIME = ProtocolRuntime.create(
            ProtocolData.load(ProtocolVersion.MODEL), ClientPacketCodecs.connectionCatalog(), 32767);

    private EventLoopGroup group;
    private Channel serverChannel;
    private final BlockingQueue<Channel> accepted = new ArrayBlockingQueue<>(8);
    private Field contextField;
    private Object previousContext;
    private Object previousLoader;
    private Object previousConfig;

    @BeforeEach
    void setUp() throws Exception {
        previousLoader = VelocityClientAdmissionTest.swap("loader", mock(PlatformLoader.class, RETURNS_DEEP_STUBS));
        try {
            CultAPI.INSTANCE.getNetworkManager().dispatcher();
        } catch (NullPointerException unset) {
            CultAPI.INSTANCE
                    .getNetworkManager()
                    .configureTransport(RUNTIME, () -> {}, () -> CompletableFuture.completedFuture(null));
        }
        ConfigManager cfg = mock(ConfigManager.class, withSettings().stubOnly());
        when(cfg.getIntElse(anyString(), anyInt())).thenAnswer(i -> i.getArgument(1));
        when(cfg.getBooleanElse(anyString(), anyBoolean())).thenAnswer(i -> i.getArgument(1));
        when(cfg.getDoubleElse(anyString(), anyDouble())).thenAnswer(i -> i.getArgument(1));
        when(cfg.getStringElse(anyString(), anyString())).thenAnswer(i -> i.getArgument(1));
        BaseConfigManager baseCfg = mock(BaseConfigManager.class, withSettings().stubOnly());
        when(baseCfg.getConfig()).thenReturn(cfg);
        when(baseCfg.isObserveOnly()).thenReturn(false);
        when(baseCfg.failsOpen()).thenReturn(false);
        when(baseCfg.getMaxPingKnockback()).thenReturn(1000);
        previousConfig = VelocityClientAdmissionTest.swap("configManager", baseCfg);
        contextField = RuntimeEnvironment.class.getDeclaredField("context");
        contextField.setAccessible(true);
        previousContext = contextField.get(null);
        group = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        var address = new LocalAddress("burst-flush-" + UUID.randomUUID());
        serverChannel = new ServerBootstrap()
                .group(group)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        accepted.add(ch);
                    }
                })
                .bind(address)
                .sync()
                .channel();
    }

    @AfterEach
    void tearDown() throws Exception {
        contextField.set(null, previousContext);
        VelocityClientAdmissionTest.swap("loader", previousLoader);
        VelocityClientAdmissionTest.swap("configManager", previousConfig);
        serverChannel.close().sync();
        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).sync();
    }

    @Test
    void bundledBurstClosesSynchronouslyInReadCompletedWithOneFlushAndNoDeferredTask() throws Exception {
        var scope = new CountingScope();
        bindScope(scope);
        try (var f = new Fixture(true)) {
            int tasksBefore = scope.onceCalls.get();
            f.sendBackendBurst(List.of(f.cameraFrame(1), f.soundFrame()));
            // One once() call for InlineBurstEnd, ZERO deferred flushBundle close tasks.
            assertEquals(tasksBefore + 1, scope.onceCalls.get(), "no deferred close task queued when loop is idle");
            assertEquals(
                    List.of(
                            "write D",
                            "write P",
                            "write minecraft:set_camera",
                            "write minecraft:sound",
                            "write D",
                            "flush"),
                    f.headLog);
            assertFalse(
                    f.onLoop(() -> f.connection.flushBundleOpen()).booleanValue(),
                    "flush bundle closed synchronously at readCompleted");
        }
    }

    @Test
    void unbundledBurstCoalescesEndOfTickPingIntoReadCompletedWithOneFlush() throws Exception {
        try (var f = new Fixture(true)) {
            f.sendBackendBurst(List.of(f.soundFrame()));
            assertEquals(List.of("write minecraft:sound", "write P", "flush"), f.headLog);
            assertEquals(1, f.player.lastTransactionSent.get());
        }
    }

    @Test
    void midBurstSplitTickInsertsPingAtExactBoundaryWithoutFlushingMidBurst() throws Exception {
        try (var f = new Fixture(true)) {
            f.sendBackendBurst(List.of(f.soundFrame(), f.splitTriggerFrame(), f.soundFrame()));
            // The split trigger runs onEntityTracked twice in one read; its ping lands before the second sound,
            // and the entire burst goes out in one single flush at readCompleted().
            assertEquals(
                    List.of(
                            "write minecraft:sound",
                            "write P",
                            "write minecraft:game_event",
                            "write minecraft:sound",
                            "write P",
                            "flush"),
                    f.headLog);
        }
    }

    @Test
    void queuedTaskOnLoopStillDefersBundleClosureSoLaterWriteJoinsSameBundle() throws Exception {
        try (var f = new Fixture(true)) {
            f.onLoop(() -> {
                // Simulate a cross-thread plugin write queued on the event loop ahead of bundle closure.
                f.enqueueBeforeReadComplete.set(true);
                return null;
            });
            f.sendBackendBurst(List.of(f.cameraFrame(1)));
            // Drain the queued write and the deferred bundle close.
            f.onLoop(() -> null);
            f.onLoop(() -> null);
            assertEquals(
                    List.of(
                            "write D",
                            "write P",
                            "write minecraft:set_camera",
                            "write minecraft:set_camera",
                            "write D",
                            "flush"),
                    f.headLog);
            assertEquals(1, f.player.lastTransactionSent.get(), "both cameras share one leading ping");
        }
    }

    @Test
    void deferredEndOfTickPingStillFlushesWhenReadCompletedDoesNotFlushClient() throws Exception {
        try (var f = new Fixture(false)) {
            f.sendBackendBurst(List.of(f.soundFrame()));
            assertEquals(List.of("write minecraft:sound", "write P", "flush"), f.headLog);
        }
    }

    @Test
    void bundledBurstStillClosesAndFlushesWhenReadCompletedDoesNotFlushClient() throws Exception {
        try (var f = new Fixture(false)) {
            f.sendBackendBurst(List.of(f.cameraFrame(1), f.soundFrame()));
            // Fallback flush runs via endBackendBurstComplete() after readComplete; drain deferred close task.
            f.onLoop(() -> null);
            assertEquals(
                    List.of(
                            "write D",
                            "write P",
                            "write minecraft:set_camera",
                            "write minecraft:sound",
                            "write D",
                            "flush"),
                    f.headLog);
        }
    }

    private void bindScope(ResourceScope scope) throws Exception {
        var host = mock(HostContext.class);
        when(host.resources()).thenReturn(scope);
        contextField.set(null, host);
    }

    private final class Fixture implements AutoCloseable {
        final Channel client;
        final Channel clientRemote;
        final Channel backend;
        final Channel backendRemote;
        final CultConnection connection;
        final CultPlayer player;
        final VelocityConnectionAdapter adapter;
        final List<String> headLog = new ArrayList<>();
        final AtomicBoolean enqueueBeforeReadComplete = new AtomicBoolean();
        final boolean flushOnReadComplete;

        Fixture(boolean flushOnReadComplete) throws Exception {
            this.flushOnReadComplete = flushOnReadComplete;
            client = new Bootstrap()
                    .group(group)
                    .channel(LocalChannel.class)
                    .handler(new ChannelInboundHandlerAdapter())
                    .connect(serverChannel.localAddress())
                    .sync()
                    .channel();
            clientRemote = accepted.poll(5, TimeUnit.SECONDS);
            backend = new Bootstrap()
                    .group(group)
                    .channel(LocalChannel.class)
                    .handler(new ChannelInboundHandlerAdapter())
                    .connect(serverChannel.localAddress())
                    .sync()
                    .channel();
            backendRemote = accepted.poll(5, TimeUnit.SECONDS);

            var dispatcher = new PacketDispatcher(RUNTIME);
            var nativePlayer = mock(Player.class);
            var server = mock(BackendServer.class);
            when(server.getConnection()).thenReturn(new BackendConnection(backend));
            when(nativePlayer.getCurrentServer()).thenReturn(Optional.of(server));
            var vPlayer = new VelocityPlayer(nativePlayer, mock(VelocitySenders.class));
            adapter = new VelocityConnectionAdapter(mock(ProxyServer.class), nativePlayer, vPlayer, client.eventLoop());
            connection = new CultConnection(
                    adapter, client, dispatcher, ignored -> new PacketOwner(client.eventLoop(), null));
            adapter.attach(connection);
            connection.phase(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY);
            connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY);
            connection.resolveOwner();

            var user = new User(new User.Profile(UUID.randomUUID(), "BurstTest"), connection);
            connection.bind(user);
            player = new CultPlayer(user);
            user.bind(mock(PlatformPlayer.class));
            player.nettyScheduler.removeScheduler();
            synchronized (connection) {
                connection.player(player);
            }

            var pingListener = new PacketPingListener();
            dispatcher.register(routes -> {
                routes.send(
                        ClientboundPackets.PING,
                        PacketListenerPriority.NORMAL,
                        (event, p, pkt) -> pingListener.onPing(event, player, pkt));
                routes.send(
                        ClientboundPackets.SET_CAMERA,
                        PacketListenerPriority.NORMAL,
                        (event, p, pkt) -> player.appendFlushProofTransaction(event));
                routes.send(ClientboundPackets.GAME_EVENT, PacketListenerPriority.NORMAL, (event, p, pkt) -> {
                    // Force a mid-burst splitMergedTick() inside a delayedWrite().
                    long now = System.nanoTime();
                    adapter.backendTicks().onEntityTracked(77, now);
                    adapter.backendTicks().onEntityTracked(77, now);
                });
            });

            onLoop(() -> {
                client.pipeline().addFirst("recorder", new ChannelOutboundHandlerAdapter() {
                    @Override
                    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                        if (msg instanceof ByteBuf buf) {
                            headLog.add("write " + frameName(buf));
                        }
                        ReferenceCountUtil.release(msg);
                        promise.setSuccess();
                    }

                    @Override
                    public void flush(ChannelHandlerContext ctx) {
                        headLog.add("flush");
                    }
                });
                client.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
                CultEncoder.install(connection);

                // Backend forwarding stub matching Velocity's BackendPlaySessionHandler:
                // delayedWrite() on each frame, flush() on channelReadComplete().
                backend.pipeline().addLast("forward", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        if (msg instanceof ByteBuf buf) {
                            try {
                                while (buf.isReadable()) {
                                    int len = Wire.readVarInt(buf);
                                    ByteBuf slice = buf.readRetainedSlice(len);
                                    client.write(slice);
                                }
                            } finally {
                                buf.release();
                            }
                        } else {
                            ReferenceCountUtil.release(msg);
                        }
                    }

                    @Override
                    public void channelReadComplete(ChannelHandlerContext ctx) {
                        if (enqueueBeforeReadComplete.compareAndSet(true, false)) {
                            client.eventLoop().execute(() -> client.writeAndFlush(cameraFrame(2)));
                        }
                        if (flushOnReadComplete) client.flush();
                    }
                });

                // Trigger refreshBackendObserver() to install VelocityBackendTickObserver at the head of backend.
                adapter.backendTicks().onGameTime(0, System.nanoTime());
                return null;
            });
            // Wait for backend.eventLoop().execute() that adds VelocityBackendTickObserver.
            onLoop(() -> {
                assertNotNull(backend.pipeline().get(VelocityBackendTickObserver.NAME));
                return null;
            });
        }

        void sendBackendBurst(List<ByteBuf> frames) throws Exception {
            ByteBuf wire = Unpooled.buffer();
            for (ByteBuf f : frames) {
                Wire.writeVarInt(wire, f.readableBytes());
                wire.writeBytes(f);
                f.release();
            }
            onLoop(() -> {
                backend.pipeline().fireChannelRead(wire);
                backend.pipeline().fireChannelReadComplete();
                return null;
            });
        }

        ByteBuf frame(String name) {
            ByteBuf buf = Unpooled.buffer();
            Wire.writeVarInt(
                    buf,
                    RUNTIME.data()
                            .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                            .id("minecraft:" + name));
            return buf;
        }

        ByteBuf cameraFrame(int entityId) {
            ByteBuf buf = frame("set_camera");
            Wire.writeVarInt(buf, entityId);
            return buf;
        }

        ByteBuf soundFrame() {
            return frame("sound").writeByte(0);
        }

        ByteBuf splitTriggerFrame() {
            return frame("game_event").writeByte(7).writeFloat(1);
        }

        String frameName(ByteBuf buf) {
            ByteBuf view = buf.duplicate();
            String name = RUNTIME.data()
                    .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                    .name(Wire.readVarInt(view));
            if (name.equals("minecraft:bundle_delimiter")) return "D";
            if (name.equals("minecraft:ping")) return "P";
            return name;
        }

        <T> T onLoop(Callable<T> task) throws Exception {
            return group.next().submit(task).get(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws Exception {
            onLoop(() -> {
                adapter.closeBackendTicks();
                player.onRemove();
                return null;
            });
            client.close().sync();
            clientRemote.close().sync();
            backend.close().sync();
            backendRemote.close().sync();
        }
    }

    private static final class CountingScope implements ResourceScope {
        final AtomicInteger onceCalls = new AtomicInteger();

        @Override
        public Lease acquire() {
            return () -> {};
        }

        @Override
        public <T> T track(T value, Runnable cleanup) {
            return value;
        }

        @Override
        public Runnable guard(Runnable callback) {
            return callback;
        }

        @Override
        public Runnable once(Runnable callback) {
            onceCalls.incrementAndGet();
            return new Once(callback);
        }

        @Override
        public void run(Runnable callback) {
            callback.run();
        }

        @Override
        public CompletionStage<Void> close() {
            return CompletableFuture.completedFuture(null);
        }

        private static final class Once implements Runnable, AutoCloseable {
            private Runnable callback;

            Once(Runnable callback) {
                this.callback = callback;
            }

            @Override
            public void run() {
                Runnable r = callback;
                callback = null;
                if (r != null) r.run();
            }

            @Override
            public void close() {
                callback = null;
            }
        }
    }
}
