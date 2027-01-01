package ac.cult.cultac.network;

import static ac.cult.cultac.protocol.ConnectionPhase.*;
import static ac.cult.cultac.protocol.PacketDirection.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.netty.CultDecoder;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.*;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.DefaultEventExecutor;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Replacement contract, written before the transport implementation (D1–D7, C1/C2). */
class CultTransportTest {
    private static final ProtocolRuntime RUNTIME = ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.MODEL));

    // The decoder reads CultAPI's config; it must initialize before a test binds a mock host.
    @BeforeAll
    static void initializeApi() {
        assertNotNull(CultAPI.INSTANCE.getConfigManager());
    }

    @Test
    void cachedDelimiterOwnsOnlyTheSpaceItsEncodingNeeds() {
        try (var f = new Fixture(true)) {
            var packets = f.connection.packets();
            var allocator = UnpooledByteBufAllocator.DEFAULT;
            ByteBuf first = packets.encodeBundleDelimiter(PLAY, allocator, f.connection);
            try {
                ByteBuf cached = packets.encodeBundleDelimiter(PLAY, allocator, f.connection);
                try {
                    assertEquals(first, cached);
                    assertEquals(first.readableBytes(), cached.capacity());
                    cached.setByte(0, cached.getByte(0) ^ 1);
                    assertNotEquals(first, cached);
                } finally {
                    cached.release();
                }
            } finally {
                first.release();
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "true,false", "false,true"})
    void aFailedHandoffClosesTheConnectionOnlyWhenNotFailingOpen(boolean observeOnly, boolean failOpen)
            throws Exception {
        var context = ac.cult.cultac.runtime.RuntimeEnvironment.class.getDeclaredField("context");
        context.setAccessible(true);
        Object previous = context.get(null);
        try (var f = new Fixture(false);
                var services = new RecordConsumerServices();
                var ignored = RecordReceiveFixture.observeOnly(observeOnly);
                var launchSafety = RecordReceiveFixture.failOpen(failOpen)) {
            var host = mock(ac.cult.reload.api.HostContext.class);
            when(host.platform()).thenReturn("velocity");
            when(host.handoff(f.channel, null)).thenThrow(new IllegalStateException("adopt failed"));
            f.connection.phase(CLIENTBOUND, CONFIGURATION);
            context.set(null, host);
            var ack = f.frame(SERVERBOUND, PLAY, "configuration_acknowledged");
            String bytes = ByteBufUtil.hexDump(ack);
            f.channel.writeInbound(ack);
            ByteBuf forwarded = f.channel.readInbound();
            if (observeOnly || failOpen) {
                assertEquals(bytes, ByteBufUtil.hexDump(forwarded));
                forwarded.release();
                assertTrue(f.channel.isOpen());
            } else {
                assertNull(forwarded);
                assertFalse(f.channel.isOpen());
            }
        } finally {
            context.set(null, previous);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void bedrockHandlersUseTheAssignedExecutorAndReentryKeepsItsQueuePosition(boolean encoderFirst) throws Exception {
        var owner = new DefaultEventExecutor(new io.netty.util.concurrent.DefaultThreadFactory("test-geyser-owner"));
        var channel = new EmbeddedChannel();
        var routes = new TestTransportRoutes(RUNTIME);
        var connection =
                new CultConnection(channel, routes.dispatcher, ignored -> new PacketOwner(owner, new Object()));
        connection.phase(SERVERBOUND, CONFIGURATION);
        connection.phase(CLIENTBOUND, PLAY);
        new User(new User.Profile(UUID.randomUUID(), "OwnerTest"), connection);
        if (encoderFirst) channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        channel.pipeline().addLast("decoder", new ChannelInboundHandlerAdapter());
        if (!encoderFirst) channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        CultDecoder.install(connection);
        CultEncoder.install(connection);
        var seen = java.util.Collections.synchronizedList(new ArrayList<Integer>());
        routes.receive(ServerboundPackets.PONG, event -> {
            assertTrue(owner.inEventLoop());
            seen.add(event.getPacket().id());
        });
        routes.send(ClientboundPackets.PING, event -> {
            assertTrue(owner.inEventLoop());
            seen.add(event.getPacket().id());
            if (event.getPacket().id() == 3) connection.write(new CultWrite(new ClientboundPing(4), false));
        });
        try {
            for (int id : List.of(1, 2)) {
                var input = Unpooled.buffer();
                Wire.writeVarInt(
                        input,
                        RUNTIME.data().packets(CONFIGURATION, SERVERBOUND).id("minecraft:pong"));
                input.writeInt(id);
                channel.writeInbound(input);
            }
            owner.submit(() -> {}).get(60, TimeUnit.SECONDS);
            channel.runPendingTasks();
            assertSame(owner, channel.pipeline().context(CultDecoder.NAME).executor());
            assertSame(owner, channel.pipeline().context(CultEncoder.NAME).executor());
            var output = Unpooled.buffer();
            Wire.writeVarInt(output, RUNTIME.data().packets(PLAY, CLIENTBOUND).id("minecraft:ping"));
            output.writeInt(3);
            channel.writeAndFlush(output);
            owner.submit(() -> {}).get(60, TimeUnit.SECONDS);
            channel.runPendingTasks();
            // A recursive write of the active family is emitted once without redispatching that family.
            assertEquals(List.of(1, 2, 3), seen);
            for (int id : List.of(1, 2)) {
                var input = (ByteBuf) channel.readInbound();
                assertNotNull(input);
                Wire.readVarInt(input);
                assertEquals(id, input.readInt());
                input.release();
            }
            for (int id : List.of(4, 3)) {
                var input = (ByteBuf) channel.readOutbound();
                assertNotNull(input);
                Wire.readVarInt(input);
                assertEquals(id, input.readInt());
                input.release();
            }
            assertNull(channel.readInbound());
            assertNull(channel.readOutbound());
            assertTrue(channel.config().isAutoRead());
        } finally {
            channel.finishAndReleaseAll();
            owner.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
            channel.runPendingTasks();
        }
    }

    @Test
    void receiveAndSendCancellationAndReplacementWorkSynchronously() throws Exception {
        for (boolean owned : List.of(false, true))
            try (var f = new Fixture(owned)) {
                f.routes.receive(ServerboundPackets.PONG, event -> {
                    f.assertOwner();
                    if (event.getPacket().id() == 1) event.setCancelled(true);
                    else event.replace(new ac.cult.cultac.protocol.packet.serverbound.ServerboundPong(22));
                });
                f.routes.send(ClientboundPackets.PING, event -> {
                    f.assertOwner();
                    if (event.getPacket().id() == 1) event.setCancelled(true);
                    else event.replace(new ClientboundPing(33));
                });
                ByteBuf cancelled = f.pong(PLAY, 1), replaced = f.pong(PLAY, 2);
                f.channel.writeInbound(cancelled, replaced);
                f.pump();
                assertEquals(0, cancelled.refCnt());
                assertEquals(0, replaced.refCnt());
                ByteBuf accepted = f.channel.readInbound();
                assertEquals(f.hex(f.pong(PLAY, 22)), f.hex(accepted));
                assertNull(f.channel.readInbound());
                var promise = f.channel.newPromise();
                f.channel.writeAndFlush(f.ping(PLAY, 1), promise);
                f.channel.writeAndFlush(f.ping(PLAY, 2));
                f.pump();
                assertTrue(promise.isSuccess());
                assertEquals(List.of("P33"), f.output());
            }
    }

    @Test
    void emptyAuthoredGroupsAndUnavailableChildrenSettleOnBothOwners() throws Exception {
        for (boolean owned : List.of(false, true))
            try (var f = new Fixture(owned)) {
                var empty = f.connection.write(List.of(), true);
                f.pump();
                assertTrue(empty.isSuccess());
                assertEquals(List.of("D", "D"), f.output());
                f.connection.phase(CLIENTBOUND, CONFIGURATION);
                var partial = f.connection.write(
                        List.of(
                                new CultWrite(new ClientboundPing(1), false),
                                new CultWrite(
                                        new ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion(
                                                7, new ac.cult.cultac.protocol.value.Vec3d(0, 0, 0)),
                                        false)),
                        false);
                f.pump();
                assertTrue(partial.isDone());
                assertInstanceOf(UnsupportedOnVersionException.class, partial.cause());
                ByteBuf frame = f.channel.readOutbound();
                try {
                    assertEquals(f.hex(f.ping(CONFIGURATION, 1)), ByteBufUtil.hexDump(frame));
                } finally {
                    frame.release();
                }
                assertNull(f.channel.readOutbound());
                assertTrue(f.channel.isOpen());
            }
    }

    @Test
    void malformedRoutedFramesStayWithTheHostAndLaterPacketsAreStillInspected() throws Exception {
        try (var f = new Fixture(true)) {
            var received = new ArrayList<Integer>();
            f.routes.receive(
                    ServerboundPackets.PONG,
                    event -> received.add(event.getPacket().id()));
            var decoder = f.channel.pipeline().get(CultDecoder.NAME);
            var encoder = f.channel.pipeline().get(CultEncoder.NAME);
            ByteBuf frame = f.frame(SERVERBOUND, PLAY, "pong");
            f.channel.writeInbound(frame);
            f.pump();
            assertSame(frame, f.channel.readInbound());
            frame.release();
            assertEquals(0, frame.refCnt());
            assertTrue(f.channel.isOpen());
            f.channel.writeInbound(f.pong(PLAY, 7));
            ((ByteBuf) f.channel.readInbound()).release();
            assertEquals(List.of(7), received);
            assertSame(decoder, f.channel.pipeline().get(CultDecoder.NAME));
            assertSame(encoder, f.channel.pipeline().get(CultEncoder.NAME));
        }
    }

    @Test
    void healthyRemovalFollowsCompletedWritesAndPreservesNativeHandlers() throws Exception {
        try (var f = new Fixture(false)) {
            var nativeDecoder = f.channel.pipeline().get("decoder");
            var nativeEncoder = f.channel.pipeline().get("encoder");
            f.routes.send(ClientboundPackets.PING, event -> f.user.write(new ClientboundPing(9)));
            var one = f.channel.writeAndFlush(f.ping(PLAY, 1));
            var two = f.channel.writeAndFlush(f.ping(PLAY, 2));
            var removal = f.connection
                    .removeHandlers(() -> {
                        f.channel.pipeline().remove(CultDecoder.NAME);
                        f.channel.pipeline().remove(CultEncoder.NAME);
                    })
                    .toCompletableFuture();
            assertTrue(one.isSuccess());
            assertTrue(two.isSuccess());
            assertTrue(removal.isDone());
            assertTrue(
                    f.user.write(new ClientboundPing(3)).toCompletableFuture().isCompletedExceptionally());
            assertEquals(List.of("P9", "P1", "P9", "P2"), f.output());
            assertSame(nativeDecoder, f.channel.pipeline().get("decoder"));
            assertSame(nativeEncoder, f.channel.pipeline().get("encoder"));
        }
    }

    @Test
    void reloadInPlayResolvesTheExistingOwnerOnceWithoutMovingNativeHandlers() throws Exception {
        try (var f = new Fixture(true, false)) {
            var decoder = f.channel.pipeline().get("decoder");
            var encoder = f.channel.pipeline().get("encoder");
            f.connection.resolveOwner();
            assertSame(f.owner, f.connection.owner());
            f.routes.receive(ServerboundPackets.PONG, event -> f.assertOwner());
            f.channel.writeInbound(f.pong(PLAY, 1));
            f.pump();
            ((ByteBuf) f.channel.readInbound()).release();
            f.connection.resolveOwner();
            assertEquals(1, f.ownerLookups.get());
            assertSame(decoder, f.channel.pipeline().get("decoder"));
            assertSame(encoder, f.channel.pipeline().get("encoder"));
        }
    }

    @FunctionalInterface
    private interface ConfigurationTask {
        void configure(ChannelHandlerContext context);
    }

    /** Downstream transport installs its next decoder through an ordered pipeline write. */
    private static final class ConfigurationInbound extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (message instanceof ByteBuf) {
                io.netty.util.ReferenceCountUtil.release(message);
                throw new io.netty.handler.codec.DecoderException("Packet reached an unconfigured decoder");
            }
            context.fireChannelRead(message);
        }

        @Override
        public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
            if (message instanceof ConfigurationTask task) {
                task.configure(context);
                promise.setSuccess();
            } else context.write(message, promise);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"login,false", "login,true", "respawn,false", "respawn,true"})
    void structuralPacketsResumeHostBundlesAfterTheirStandaloneFrame(String name, boolean hostStartedFirst) {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            if (hostStartedFirst) f.channel.write(f.delimiter());
            f.channel.write(wireCamera(f, 1));
            if (!hostStartedFirst) f.channel.write(f.delimiter());
            ByteBuf structural = structuralFrame(f, name);
            var sent = f.channel.write(structural);
            assertFalse(f.connection.flushBundleOpen());
            f.channel.write(wireCamera(f, 2));
            f.channel.write(f.delimiter());
            f.channel.writeAndFlush(wireCamera(f, 3));
            f.pump();
            var emitted = f.output();
            assertEquals(
                    List.of(
                            "D",
                            "P41",
                            "minecraft:set_camera",
                            "D",
                            "minecraft:" + name,
                            "D",
                            "P42",
                            "minecraft:set_camera",
                            "minecraft:set_camera",
                            "D"),
                    emitted);
            assertStructuralOutsideBundles(emitted);
            assertEquals(List.of(41, 42, 42), proofs);
            assertTrue(sent.isSuccess());
            assertEquals(0, structural.refCnt());
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "login,false,false",
        "login,true,false",
        "respawn,false,false",
        "respawn,true,false",
        "login,false,true",
        "login,true,true",
        "respawn,false,true",
        "respawn,true,true"
    })
    void structuralPacketsStayStandaloneInAutomaticAndRequestedBundles(String name, boolean requested, boolean prove) {
        try (var f = new Fixture(false)) {
            var proofs = new ArrayList<Integer>();
            var next = new AtomicInteger(40);
            if (prove)
                f.routes.send(ClientboundPackets.ENTITY_MOTION, event -> {
                    int proof = event.flushPing();
                    if (proof == 0) {
                        proof = next.incrementAndGet();
                        event.leadWith(new CultWrite(new ClientboundPing(proof), false), proof);
                    }
                    proofs.add(proof);
                });
            Consumer<ac.cult.cultac.network.event.PacketSendEvent<?>> expand = event -> {
                assertEquals(0, event.flushPing());
                event.getWritesBeforeSend()
                        .add(new CultWrite(new ClientboundEntityMotion(1, new Vec3d(0, 0, 0)), false));
                event.getWritesAfterSend()
                        .add(new CultWrite(new ClientboundEntityMotion(2, new Vec3d(0, 0, 0)), false));
                if (requested) event.bundle();
            };
            if (name.equals("login")) f.routes.send(ClientboundPackets.LOGIN, expand::accept);
            else f.routes.send(ClientboundPackets.RESPAWN, expand::accept);
            var sent = f.channel.writeAndFlush(structuralFrame(f, name));
            f.pump();
            var emitted = f.output();
            assertEquals(
                    prove
                            ? List.of(
                                    "D",
                                    "P41",
                                    "minecraft:set_entity_motion",
                                    "D",
                                    "minecraft:" + name,
                                    "D",
                                    "P42",
                                    "minecraft:set_entity_motion",
                                    "D")
                            : List.of(
                                    "D",
                                    "minecraft:set_entity_motion",
                                    "D",
                                    "minecraft:" + name,
                                    "D",
                                    "minecraft:set_entity_motion",
                                    "D"),
                    emitted);
            assertStructuralOutsideBundles(emitted);
            assertEquals(prove ? List.of(41, 42) : List.of(), proofs);
            assertTrue(sent.isSuccess(), () -> String.valueOf(sent.cause()));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"login", "respawn"})
    void reentrantUnlistenedStructuralPacketsKeepTheirWirePosition(String name) {
        try (var f = new Fixture(false)) {
            proveCameras(f);
            var promises = new ArrayList<ChannelFuture>();
            f.channel.pipeline().addFirst(new ChannelOutboundHandlerAdapter() {
                boolean injected;

                @Override
                public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                    if (!injected && f.name((ByteBuf) message).equals("D")) {
                        injected = true;
                        promises.add(f.channel.write(structuralFrame(f, name)));
                    }
                    ctx.write(message, promise);
                }
            });
            f.channel.writeAndFlush(wireCamera(f, 1));
            f.pump();
            var emitted = f.output();
            assertEquals(List.of("D", "P41", "minecraft:set_camera", "D", "minecraft:" + name), emitted);
            assertStructuralOutsideBundles(emitted);
            assertEquals(1, promises.size());
            assertTrue(promises.getFirst().isSuccess());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"login,false", "login,true", "respawn,false", "respawn,true"})
    void structuralTrailingProofDoesNotClaimBundleAtomicity(String name, boolean translated) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11)
                        : new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            services.useNetwork(f.manager);
            f.user.bind(mock(ac.cult.cultac.platform.api.player.PlatformPlayer.class));
            f.player.nettyScheduler.removeScheduler();
            var claims = new ArrayList<Boolean>();
            var tasks = new AtomicInteger();
            f.registrar.register(routes -> {
                routes.registerSendListener(
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        new ac.cult.cultac.events.packets.listeners.PacketPingListener());
                routes.send(
                        ClientboundPackets.SET_CAMERA,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) -> player.appendFlushProofTransaction(event));
                routes.send(
                        ClientboundPackets.LOGIN,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) ->
                                claims.add(player.runAtTrailingProof(event, tasks::incrementAndGet)));
                routes.send(
                        ClientboundPackets.RESPAWN,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) ->
                                claims.add(player.runAtTrailingProof(event, tasks::incrementAndGet)));
                // An ordinary inert packet retains the helper's bundle-atomic guarantee.
                routes.send(
                        ClientboundPackets.ENTITY_MOTION,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) ->
                                claims.add(player.runAtTrailingProof(event, tasks::incrementAndGet)));
            });
            f.channel.write(f.id(ClientboundPackets.BUNDLE_DELIMITER, "bundle_delimiter"));
            ByteBuf camera = f.id(ClientboundPackets.SET_CAMERA, "set_camera");
            Wire.writeVarInt(camera, 1);
            f.channel.write(camera);
            var type = name.equals("login") ? ClientboundPackets.LOGIN : ClientboundPackets.RESPAWN;
            ByteBuf structural = structuralPayload(f.id(type, name), name, !translated);
            var sent = f.channel.write(structural);
            f.connection.write(new CultWrite(new ClientboundEntityMotion(2, new Vec3d(0, 0, 0)), false));
            f.channel.writeAndFlush(f.id(ClientboundPackets.BUNDLE_DELIMITER, "bundle_delimiter"));
            for (int i = 0; i < 8; i++) f.channel.runPendingTasks();
            f.channel.checkException();
            var emitted = new ArrayList<String>();
            var pingIds = new HashSet<Integer>();
            ByteBuf frame;
            while ((frame = f.channel.readOutbound()) != null) {
                try {
                    String packet = f.data.packets(PLAY, CLIENTBOUND).name(Wire.readVarInt(frame));
                    if (packet.equals("minecraft:ping")) {
                        assertTrue(pingIds.add(frame.readInt()));
                        emitted.add("P");
                    } else emitted.add(packet.equals("minecraft:bundle_delimiter") ? "D" : packet);
                } finally {
                    frame.release();
                }
            }
            assertEquals(
                    List.of(
                            "D",
                            "P",
                            "minecraft:set_camera",
                            "D",
                            "minecraft:" + name,
                            "D",
                            "P",
                            "minecraft:set_entity_motion",
                            "P",
                            "D"),
                    emitted);
            assertStructuralOutsideBundles(emitted);
            assertEquals(List.of(false, true), claims);
            assertEquals(3, pingIds.size());
            assertEquals(0, tasks.get(), "Outbound proofs must not acknowledge or execute their receive tasks");
            assertEquals(0, f.player.lastTransactionReceived.get());
            assertTrue(sent.isSuccess());
            assertEquals(0, structural.refCnt());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void protocolTerminalRetiresOnlyItsKnownOldScopeDelimiter(boolean queuedOldClose) {
        try (var f = new Fixture(false)) {
            proveCameras(f);
            var emitted = new ArrayList<String>();
            var oldClose = f.delimiter();
            var promises = new ArrayList<ChannelFuture>();
            f.channel.pipeline().addFirst(new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                    var bytes = ((ByteBuf) message).duplicate();
                    var phase = f.connection.phase(CLIENTBOUND);
                    String name = RUNTIME.data().packets(phase, CLIENTBOUND).name(Wire.readVarInt(bytes));
                    emitted.add(name.equals("minecraft:bundle_delimiter") ? "D" : name);
                    if (queuedOldClose && name.equals("minecraft:start_configuration"))
                        promises.add(f.channel.write(oldClose));
                    ctx.write(message, promise);
                }
            });
            f.channel.write(f.delimiter());
            f.channel.write(wireCamera(f, 1));
            var terminal = f.channel.writeAndFlush(f.frame(CLIENTBOUND, PLAY, "start_configuration"));
            assertEquals(CONFIGURATION, f.connection.phase(CLIENTBOUND));
            assertFalse(f.connection.flushBundleOpen());
            assertFalse(f.connection.clientHasLevel());
            var proofsAfterTerminal = new ArrayList<Integer>();
            f.connection.executeAfterWrites(() -> proofsAfterTerminal.add(f.connection.provingPing()));
            assertEquals(List.of(0), proofsAfterTerminal);
            // Configuration ID zero is a different packet, not an old PLAY bundle marker.
            ByteBuf config = Unpooled.buffer();
            Wire.writeVarInt(config, 0);
            Wire.writeString(config, "minecraft:test", 32767);
            f.channel.write(config);
            f.channel.writeAndFlush(f.frame(CLIENTBOUND, CONFIGURATION, "finish_configuration"));
            assertEquals(PLAY, f.connection.phase(CLIENTBOUND));
            f.channel.write(structuralFrame(f, "login"));
            f.channel.write(f.delimiter());
            f.channel.write(wireCamera(f, 2));
            f.channel.writeAndFlush(f.delimiter());
            f.pump();
            assertEquals(
                    List.of(
                            "D",
                            "minecraft:ping",
                            "minecraft:set_camera",
                            "D",
                            "minecraft:start_configuration",
                            RUNTIME.data().packets(CONFIGURATION, CLIENTBOUND).name(0),
                            "minecraft:finish_configuration",
                            "minecraft:login",
                            "D",
                            "minecraft:ping",
                            "minecraft:set_camera",
                            "D"),
                    emitted);
            assertStructuralOutsideBundles(emitted);
            assertTrue(terminal.isSuccess());
            if (queuedOldClose) {
                assertEquals(1, promises.size());
                assertTrue(promises.getFirst().isSuccess());
                assertEquals(0, oldClose.refCnt());
            } else oldClose.release();
            ByteBuf output;
            while ((output = f.channel.readOutbound()) != null) output.release();
        }
    }

    @Test
    void cancellingRespawnDoesNotSplitOrLeakTheFlushBundle() {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            f.routes.send(ClientboundPackets.RESPAWN, event -> event.setCancelled(true));
            f.channel.write(wireCamera(f, 1));
            ByteBuf structural = structuralFrame(f, "respawn");
            var sent = f.channel.write(structural);
            f.channel.writeAndFlush(wireCamera(f, 2));
            f.pump();
            assertEquals(List.of("D", "P41", "minecraft:set_camera", "minecraft:set_camera", "D"), f.output());
            assertEquals(List.of(41, 41), proofs);
            assertTrue(sent.isSuccess());
            assertEquals(0, structural.refCnt());
        }
    }

    @Test
    void aProtocolTerminalCannotAllocateAnOldPhaseTrailingProof() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            services.useNetwork(f.manager);
            f.user.bind(mock(ac.cult.cultac.platform.api.player.PlatformPlayer.class));
            f.player.nettyScheduler.removeScheduler();
            var calls = new AtomicInteger();
            f.registrar.register(routes -> routes.send(
                    ClientboundPackets.START_CONFIGURATION,
                    ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                    (event, player, packet) -> {
                        assertEquals(-1, player.appendFlushProofTransaction(event));
                        assertNull(player.appendTrailingProofTransaction(event));
                        calls.incrementAndGet();
                    }));
            assertTrue(f.channel
                    .writeAndFlush(f.id(ClientboundPackets.START_CONFIGURATION, "start_configuration"))
                    .isSuccess());
            for (int i = 0; i < 8; i++) f.channel.runPendingTasks();
            f.channel.checkException();
            assertEquals(1, calls.get());
            assertEquals(CONFIGURATION, f.connection.phase(CLIENTBOUND));
            assertEquals(0, f.player.lastTransactionSent.get());
            ByteBuf terminal = f.channel.readOutbound();
            try {
                assertEquals(
                        "minecraft:start_configuration",
                        f.data.packets(PLAY, CLIENTBOUND).name(Wire.readVarInt(terminal)));
                assertNull(f.channel.readOutbound());
            } finally {
                terminal.release();
            }
        }
    }

    private static ByteBuf structuralFrame(Fixture f, String name) {
        return structuralPayload(f.frame(CLIENTBOUND, PLAY, name), name, true);
    }

    private static ByteBuf structuralPayload(ByteBuf frame, String name, boolean modern) {
        if (name.equals("login")) {
            frame.writeInt(1).writeBoolean(false);
            Wire.writeVarInt(frame, 1);
            Wire.writeString(frame, "minecraft:overworld", 32767);
            Wire.writeVarInt(frame, 20);
            Wire.writeVarInt(frame, 10);
            Wire.writeVarInt(frame, 10);
            frame.writeBoolean(false).writeBoolean(true).writeBoolean(false);
        }
        Wire.writeVarInt(frame, 0);
        Wire.writeString(frame, "minecraft:overworld", 32767);
        frame.writeLong(0);
        if (modern) {
            Wire.writeVarInt(frame, 0);
            Wire.writeVarInt(frame, 0);
        } else frame.writeByte(0).writeByte(-1);
        frame.writeBoolean(false).writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 0);
        Wire.writeVarInt(frame, 63);
        if (name.equals("respawn")) frame.writeByte(0);
        else {
            if (modern) frame.writeBoolean(false); // 26.3 online mode.
            frame.writeBoolean(false); // Enforces secure chat.
        }
        return frame;
    }

    private static void assertStructuralOutsideBundles(List<String> emitted) {
        boolean inside = false;
        for (String name : emitted) {
            if (name.equals("D")) inside = !inside;
            else if (List.of(
                            "minecraft:login",
                            "minecraft:respawn",
                            "minecraft:start_configuration",
                            "minecraft:finish_configuration",
                            "minecraft:login_finished")
                    .contains(name)) assertFalse(inside, name + " must be outside a physical bundle: " + emitted);
        }
        assertFalse(inside, "Every resumed source bundle must have its closer: " + emitted);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void keepAliveClosesAFlushWaveAndStartsAFreshProofScope(boolean listened) {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            if (listened) f.routes.send(ClientboundPackets.KEEP_ALIVE, event -> assertEquals(0, event.flushPing()));
            var proving = new ArrayList<Integer>();
            f.channel.write(wireCamera(f, 1));
            ByteBuf keepAlive = f.keepAlive(101);
            var sent = f.channel.write(keepAlive);
            f.channel.write(new CultConnection.WriteTask(() -> proving.add(f.connection.provingPing())));
            f.channel.write(wireCamera(f, 2));
            f.channel.flush();
            f.pump();
            var emitted = f.output();
            assertEquals(
                    List.of("D", "P41", "minecraft:set_camera", "D", "K101", "D", "P42", "minecraft:set_camera", "D"),
                    emitted);
            assertKeepAlivesOutsideBundles(emitted);
            assertEquals(List.of(41, 42), proofs);
            assertEquals(List.of(0), proving);
            assertTrue(sent.isSuccess());
            assertEquals(0, keepAlive.refCnt());
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void keepAliveResumesAHeldHostBundleOnlyAfterItsStandaloneFrame(boolean hostStartedFirst) {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            if (hostStartedFirst) f.channel.write(f.delimiter());
            f.channel.write(wireCamera(f, 1));
            if (!hostStartedFirst) f.channel.write(f.delimiter());
            f.channel.write(f.keepAlive(101));
            assertFalse(f.connection.flushBundleOpen());
            f.channel.write(wireCamera(f, 2));
            f.channel.write(f.delimiter());
            f.channel.write(wireCamera(f, 3));
            f.channel.flush();
            f.pump();
            var emitted = f.output();
            assertEquals(
                    List.of(
                            "D",
                            "P41",
                            "minecraft:set_camera",
                            "D",
                            "K101",
                            "D",
                            "P42",
                            "minecraft:set_camera",
                            "minecraft:set_camera",
                            "D"),
                    emitted);
            assertKeepAlivesOutsideBundles(emitted);
            assertEquals(List.of(41, 42, 42), proofs);
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void keepAliveSplitsAnExplicitlyRequestedBundleWithoutSharingAcrossTheBoundary(boolean prove) {
        try (var f = new Fixture(false)) {
            var proofs = new ArrayList<Integer>();
            var next = new AtomicInteger(40);
            if (prove)
                f.routes.send(ClientboundPackets.ENTITY_MOTION, event -> {
                    int proof = event.flushPing();
                    if (proof == 0) {
                        proof = next.incrementAndGet();
                        event.leadWith(new CultWrite(new ClientboundPing(proof), false), proof);
                    }
                    proofs.add(proof);
                });
            f.routes.send(ClientboundPackets.KEEP_ALIVE, event -> {
                event.getWritesBeforeSend()
                        .add(new CultWrite(new ClientboundEntityMotion(1, new Vec3d(0, 0, 0)), false));
                event.getWritesAfterSend()
                        .add(new CultWrite(new ClientboundEntityMotion(2, new Vec3d(0, 0, 0)), false));
                event.bundle();
            });
            // KEEP_ALIVE is read-only: the real host frame, not an unsupported CultWrite, enters the wrapper.
            var sent = f.channel.writeAndFlush(f.keepAlive(101));
            f.pump();
            var emitted = f.output();
            assertEquals(
                    prove
                            ? List.of(
                                    "D",
                                    "P41",
                                    "minecraft:set_entity_motion",
                                    "D",
                                    "K101",
                                    "D",
                                    "P42",
                                    "minecraft:set_entity_motion",
                                    "D")
                            : List.of(
                                    "D",
                                    "minecraft:set_entity_motion",
                                    "D",
                                    "K101",
                                    "D",
                                    "minecraft:set_entity_motion",
                                    "D"),
                    emitted);
            assertKeepAlivesOutsideBundles(emitted);
            assertEquals(prove ? List.of(41, 42) : List.of(), proofs);
            assertTrue(sent.isSuccess(), () -> String.valueOf(sent.cause()));
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    @Test
    void keepAliveContinuationResetsThePhysicalMemberCountBeforeAFreshProof() {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            f.channel.write(f.delimiter());
            for (int i = 0; i < 4094; i++) {
                f.channel.write(
                        f.frame(CLIENTBOUND, PLAY, "game_event").writeByte(7).writeFloat(1));
            }
            f.channel.write(f.keepAlive(101));
            f.channel.write(wireCamera(f, 1));
            f.channel.writeAndFlush(f.delimiter());
            f.pump();
            var emitted = f.output();
            assertKeepAlivesOutsideBundles(emitted);
            assertEquals(4101, emitted.size());
            assertEquals(
                    List.of("D", "K101", "D", "P41", "minecraft:set_camera", "D"),
                    emitted.subList(4095, emitted.size()));
            assertEquals(List.of(41), proofs);
        }
    }

    @Test
    void cancellingKeepAliveDoesNotSplitTheFlushBundleOrLeakItsFrame() {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            f.routes.send(ClientboundPackets.KEEP_ALIVE, event -> event.setCancelled(true));
            f.channel.write(wireCamera(f, 1));
            ByteBuf keepAlive = f.keepAlive(101);
            var sent = f.channel.write(keepAlive);
            f.channel.writeAndFlush(wireCamera(f, 2));
            f.pump();
            assertEquals(List.of("D", "P41", "minecraft:set_camera", "minecraft:set_camera", "D"), f.output());
            assertEquals(List.of(41, 41), proofs);
            assertTrue(sent.isSuccess());
            assertEquals(0, keepAlive.refCnt());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void productionKeepAliveProcessorKeepsItsDistinctPingBracketAroundAStandaloneChallenge(boolean translated)
            throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11)
                        : new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            services.useNetwork(f.manager);
            f.user.bind(mock(ac.cult.cultac.platform.api.player.PlatformPlayer.class));
            f.player.nettyScheduler.removeScheduler();
            var processor = new ac.cult.cultac.utils.latency.KeepAliveProcessor(f.player);
            var keepAliveCheck =
                    f.player.checkManager.getCheck(ac.cult.cultac.checks.impl.badpackets.BadPacketsO.class);
            f.registrar.register(routes -> {
                routes.registerSendListener(ac.cult.cultac.network.event.PacketListenerPriority.NORMAL, processor);
                routes.registerSendListener(ac.cult.cultac.network.event.PacketListenerPriority.NORMAL, keepAliveCheck);
                routes.registerSendListener(
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        new ac.cult.cultac.events.packets.listeners.PacketPingListener());
                routes.send(
                        ClientboundPackets.SET_CAMERA,
                        ac.cult.cultac.network.event.PacketListenerPriority.NORMAL,
                        (event, player, packet) -> player.appendFlushProofTransaction(event));
            });
            assertEquals(translated, f.connection.packets().translated());
            ByteBuf before = f.id(ClientboundPackets.SET_CAMERA, "set_camera");
            Wire.writeVarInt(before, 1);
            f.channel.write(before);
            var sent = f.channel.write(
                    f.id(ClientboundPackets.KEEP_ALIVE, "keep_alive").writeLong(101));
            ByteBuf after = f.id(ClientboundPackets.SET_CAMERA, "set_camera");
            Wire.writeVarInt(after, 2);
            f.channel.writeAndFlush(after);
            for (int i = 0; i < 8; i++) f.channel.runPendingTasks();
            f.channel.checkException();
            var emitted = new ArrayList<String>();
            var pingIds = new ArrayList<Integer>();
            ByteBuf frame;
            while ((frame = f.channel.readOutbound()) != null) {
                try {
                    String name = f.data.packets(PLAY, CLIENTBOUND).name(Wire.readVarInt(frame));
                    if (name.equals("minecraft:ping")) {
                        pingIds.add(frame.readInt());
                        emitted.add("P");
                    } else if (name.equals("minecraft:bundle_delimiter")) emitted.add("D");
                    else if (name.equals("minecraft:keep_alive")) emitted.add("K" + frame.readLong());
                    else emitted.add(name);
                } finally {
                    frame.release();
                }
            }
            assertEquals(
                    List.of(
                            "D",
                            "P",
                            "minecraft:set_camera",
                            "P",
                            "D",
                            "K101",
                            "P",
                            "D",
                            "P",
                            "minecraft:set_camera",
                            "D"),
                    emitted);
            assertKeepAlivesOutsideBundles(emitted);
            assertEquals(4, new HashSet<>(pingIds).size());
            assertEquals(0, f.player.lastTransactionReceived.get(), "Outbound KA must not acknowledge a transaction");
            assertNotNull(processor.getPingMap().get(101L));
            assertTrue(sent.isSuccess());

            var pendingField = ac.cult.cultac.checks.impl.badpackets.BadPacketsO.class.getDeclaredField("keepalives");
            pendingField.setAccessible(true);
            var pending = (java.util.Collection<?>) pendingField.get(keepAliveCheck);
            var pongListener = new ac.cult.cultac.events.packets.listeners.PacketPingListener();
            var tickEnd = new ac.cult.cultac.protocol.packet.Opaque(ServerboundPackets.CLIENT_TICK_END);
            var tickEvent = new ac.cult.cultac.network.event.PacketReceiveEvent<>(
                    f.user, PLAY, ServerboundPackets.CLIENT_TICK_END, tickEnd);
            for (int i = 0; i < 3; i++) {
                var pong = new ac.cult.cultac.protocol.packet.serverbound.ServerboundPong(pingIds.get(i));
                pongListener.onPong(
                        new ac.cult.cultac.network.event.PacketReceiveEvent<>(
                                f.user, PLAY, ServerboundPackets.PONG, pong),
                        f.player,
                        pong);
                assertEquals(1, pending.size(), "a pong alone cannot retire a deferred reply");
                if (i == 1) {
                    keepAliveCheck.onClientTickEnd(tickEvent, f.player, tickEnd);
                    assertEquals(1, pending.size(), "the leading ping does not prove the standalone challenge");
                }
            }
            keepAliveCheck.onClientTickEnd(tickEvent, f.player, tickEnd);
            assertEquals(0, pending.size(), "the tick after the actual trailing pong retires the challenge");
            assertEquals(0, keepAliveCheck.getViolations());
        }
    }

    private static void assertKeepAlivesOutsideBundles(List<String> emitted) {
        boolean inside = false;
        int members = 0;
        for (String name : emitted) {
            if (name.equals("D")) {
                inside = !inside;
                members = 0;
            } else {
                if (name.startsWith("K")) assertFalse(inside, "Keepalive must retain its standalone dispatch path");
                if (inside) assertTrue(++members <= 4096, "A physical bundle holds at most 4,096 packets");
            }
        }
        assertFalse(inside, "All host and generated bundle continuations must close");
    }

    @Test
    void aBundledWriteGroupJoinsTheOpenFlushBundle() {
        try (var f = new Fixture(false)) {
            proveCameras(f);
            f.channel.write(wireCamera(f, 1));
            f.pump();
            var group = f.connection.write(List.of(new CultWrite(new ClientboundPing(9), false)), true);
            f.pump();
            f.channel.flush();
            f.pump();
            assertTrue(group.isSuccess());
            assertEquals(List.of("D", "P41", "minecraft:set_camera", "P9", "D"), f.output());
        }
    }

    @Test
    void removingTheEncoderClosesAnOpenFlushBundle() {
        try (var f = new Fixture(false)) {
            proveCameras(f);
            f.channel.write(wireCamera(f, 1));
            f.pump();
            CultEncoder.uninstall(f.channel);
            assertEquals(List.of("D", "P41", "minecraft:set_camera", "D"), f.output());
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    /**
     * Each camera is proven as CultPlayer#appendFlushProofTransaction proves an update: it shares the bundle's
     * ping, or leads with a new one. Returns the transactions in packet order.
     */
    private static List<Integer> proveCameras(Fixture f) {
        var proofs = new ArrayList<Integer>();
        var next = new AtomicInteger(40);
        f.routes.send(ClientboundPackets.SET_CAMERA, event -> {
            int proof = event.flushPing();
            if (proof == 0) {
                proof = next.incrementAndGet();
                event.leadWith(new CultWrite(new ClientboundPing(proof), false), proof);
            }
            proofs.add(proof);
        });
        return proofs;
    }

    private static ByteBuf wireCamera(Fixture f, int entityId) {
        ByteBuf buffer = f.frame(CLIENTBOUND, PLAY, "set_camera");
        Wire.writeVarInt(buffer, entityId);
        return buffer;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aReentrantWriteDuringFlushClosureGetsANewProof(boolean standalone) {
        try (var f = new Fixture(false)) {
            var proofs = proveCameras(f);
            var delimiters = new AtomicInteger();
            f.channel.pipeline().addBefore(CultEncoder.NAME, "reentrant-close", new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                    boolean closing = message instanceof ByteBuf bytes
                            && f.name(bytes).equals("D")
                            && delimiters.incrementAndGet() == 2;
                    ctx.write(message, promise);
                    if (closing) f.channel.write(wireCamera(f, 2));
                }
            });
            f.channel.write(wireCamera(f, 1));
            if (standalone) f.channel.write(f.keepAlive(101));
            f.channel.flush();
            f.pump();
            f.channel.flush();
            f.pump();
            assertEquals(List.of(41, 42), proofs);
            var emitted = f.output();
            assertEquals(
                    2,
                    emitted.stream()
                            .filter(name -> name.equals("P41") || name.equals("P42"))
                            .count());
            assertKeepAlivesOutsideBundles(emitted);
            assertFalse(f.connection.flushBundleOpen());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final TestTransportRoutes routes = new TestTransportRoutes(RUNTIME);
        final io.netty.util.concurrent.EventExecutor owner;
        final AtomicInteger ownerLookups = new AtomicInteger();
        final CultConnection connection;
        final User user;

        Fixture(boolean owned) {
            this(owned, true);
        }

        Fixture(boolean owned, boolean selectOwner) {
            owner = channel.eventLoop();
            connection = new CultConnection(channel, routes.dispatcher, ignored -> {
                ownerLookups.incrementAndGet();
                return owner == null ? null : new PacketOwner(owner, null);
            });
            connection.phase(SERVERBOUND, PLAY);
            connection.phase(CLIENTBOUND, PLAY);
            user = new User(new User.Profile(UUID.randomUUID(), "TransportTest"), connection);
            channel.pipeline().addLast("flow", new FlowControlHandler());
            channel.pipeline().addLast("decoder", nativeDecoder());
            channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
            CultDecoder.install(connection);
            CultEncoder.install(connection);
            // Match production: select the owner once when the first configuration frame arrives.
            if (owned && selectOwner) {
                connection.phase(SERVERBOUND, CONFIGURATION);
                channel.writeInbound(pong(CONFIGURATION, 0));
                pump();
                ((ByteBuf) channel.readInbound()).release();
                connection.phase(SERVERBOUND, PLAY);
            }
        }

        void assertOwner() {
            assertTrue(owner == null ? channel.eventLoop().inEventLoop() : owner.inEventLoop());
        }

        void pump() {
            for (int i = 0; i < 8; i++) {
                channel.runPendingTasks();
            }
            channel.checkException();
        }

        ChannelInboundHandlerAdapter nativeDecoder() {
            return new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object message) {
                    assertOwner();
                    if (message instanceof ByteBuf frame) {
                        ByteBuf view = frame.duplicate();
                        int id = Wire.readVarInt(view);
                        ConnectionPhase phase = connection.phase(SERVERBOUND);
                        String name = RUNTIME.data().packets(phase, SERVERBOUND).name(id);
                        boolean terminal = List.of(
                                        "minecraft:login_acknowledged",
                                        "minecraft:finish_configuration",
                                        "minecraft:configuration_acknowledged")
                                .contains(name);
                        // Vanilla has decoded the bytes before its listener changes the pipeline.
                        ctx.fireChannelRead(message);
                        if (terminal) {
                            ctx.pipeline().replace(ctx.name(), "inbound_config", new ConfigurationInbound());
                            ctx.channel().config().setAutoRead(false);
                        }
                    } else ctx.fireChannelRead(message);
                }
            };
        }

        void configureInbound() {
            if (channel.pipeline().get("inbound_config") == null) return;
            ConfigurationTask task = ctx -> {
                ctx.pipeline().replace(ctx.name(), "decoder", nativeDecoder());
                ctx.channel().config().setAutoRead(true);
            };
            assertTrue(channel.writeAndFlush(task).isSuccess());
        }

        ByteBuf frame(PacketDirection direction, ConnectionPhase phase, String name) {
            ByteBuf frame = Unpooled.buffer();
            Wire.writeVarInt(
                    frame,
                    RUNTIME.data()
                            .packets(phase, direction)
                            .id(name.startsWith("minecraft:") ? name : "minecraft:" + name));
            return frame;
        }

        ByteBuf ping(ConnectionPhase phase, int id) {
            return frame(CLIENTBOUND, phase, "ping").writeInt(id);
        }

        ByteBuf keepAlive(long id) {
            return frame(CLIENTBOUND, PLAY, "keep_alive").writeLong(id);
        }

        ByteBuf pong(ConnectionPhase phase, int id) {
            return frame(SERVERBOUND, phase, "pong").writeInt(id);
        }

        ByteBuf delimiter() {
            return frame(CLIENTBOUND, PLAY, "bundle_delimiter");
        }

        String name(ByteBuf frame) {
            ByteBuf view = frame.duplicate();
            String name = RUNTIME.data().packets(PLAY, CLIENTBOUND).name(Wire.readVarInt(view));
            return name.equals("minecraft:bundle_delimiter")
                    ? "D"
                    : name.equals("minecraft:ping")
                            ? "P" + view.readInt()
                            : name.equals("minecraft:keep_alive") ? "K" + view.readLong() : name;
        }

        String hex(ByteBuf frame) {
            try {
                return ByteBufUtil.hexDump(frame);
            } finally {
                frame.release();
            }
        }

        List<String> output() {
            var names = new ArrayList<String>();
            ByteBuf frame;
            while ((frame = channel.readOutbound()) != null) {
                try {
                    names.add(name(frame));
                } finally {
                    frame.release();
                }
            }
            return names;
        }

        @Override
        public void close() {
            channel.finishAndReleaseAll();
            channel.runPendingTasks();
            channel.finishAndReleaseAll();
        }
    }
}
