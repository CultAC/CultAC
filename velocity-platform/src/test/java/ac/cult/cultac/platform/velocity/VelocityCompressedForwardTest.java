package ac.cult.cultac.platform.velocity;

import static ac.cult.cultac.platform.velocity.CompressedFrames.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundCustomPayload;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.proxy.network.limiter.PacketLimiter;
import io.netty.buffer.AbstractByteBuf;
import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.buffer.UnpooledDirectByteBuf;
import io.netty.buffer.UnpooledHeapByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import io.netty.util.IllegalReferenceCountException;
import io.netty.util.ResourceLeakDetector;
import java.io.ByteArrayOutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.Adler32;
import java.util.zip.Deflater;
import net.bytebuddy.description.field.FieldDescription;
import net.bytebuddy.pool.TypePool;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;

/**
 * Real frames through the forwarding handlers between stand-ins for Velocity's own, on two embedded channels. Every
 * case checks what the client inflates, the counters, and that every buffer it can see ends released.
 */
class VelocityCompressedForwardTest {
    private static final ProtocolRuntime RUNTIME = ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.MODEL));
    private static final int THRESHOLD = 256;
    private static final Class<?> DECODER = CompressDecoder.class;
    private static ResourceLeakDetector.Level previousLevel;
    private static final List<String> LEAKS = new ArrayList<>();
    /**
     * Netty's allocators at any leak detection level and {@link RecordingAllocator}, whose hooks stand for the log and
     * leak-listener code netty's allocators run when they report a leak.
     */
    private static final Predicate<ByteBufAllocator> TRUSTED =
            CompressedKeep.NETTY_CLASSES.or(alloc -> alloc instanceof RecordingAllocator);

    @BeforeAll
    static void paranoid() throws Exception {
        previousLevel = ResourceLeakDetector.getLevel();
        drainLeaks();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
        leakDetector().setLeakListener((type, records) -> {
            synchronized (LEAKS) {
                LEAKS.add(type + ": " + records);
            }
        });
    }

    @AfterAll
    static void noLeaks() throws Exception {
        try {
            drainLeaks();
            synchronized (LEAKS) {
                assertEquals(List.of(), LEAKS, "the paranoid leak detector reports nothing");
            }
        } finally {
            leakDetector().setLeakListener(null);
            ResourceLeakDetector.setLevel(previousLevel);
        }
    }

    @SuppressWarnings("unchecked")
    private static ResourceLeakDetector<ByteBuf> leakDetector() throws Exception {
        Field field = AbstractByteBuf.class.getDeclaredField("leakDetector");
        field.setAccessible(true);
        return (ResourceLeakDetector<ByteBuf>) field.get(null);
    }

    /** Collected unreleased buffers are reported on later allocations. */
    private static void drainLeaks() throws InterruptedException {
        for (int round = 0; round < 3; round++) {
            System.gc();
            Thread.sleep(20);
            for (int i = 0; i < 64; i++) {
                ByteBufAllocator.DEFAULT.directBuffer(256).release();
                ByteBufAllocator.DEFAULT.heapBuffer(256).release();
                Unpooled.buffer(16).release();
            }
        }
    }

    @Test
    void largeFrameIsForwardedAsTheBackendSentIt() {
        checkForwarded(packet(64 * 1024, 1));
    }

    @Test
    void frameAtTheThresholdIsForwarded() {
        checkForwarded(packet(THRESHOLD, 2));
    }

    private void checkForwarded(byte[] packet) {
        byte[] body = body(packet, THRESHOLD);
        assertRecompressedDiffers(body);
        try (var f = new Fixture(Options.forwarding())) {
            f.read(frame(body));
            byte[] wire = f.wire();
            var frames = read(wire, THRESHOLD);
            assertPackets(List.of(packet), frames);
            assertTrue(frames.getFirst().compressed());
            assertArrayEquals(body, frames.getFirst().body(), "the backend's frame body, unchanged");
            assertEquals(1, f.forwarder.forwarded());
            String sent = ", forwarded=1 (" + wire.length + " B sent, " + packet.length + " B inflated),";
            assertTrue(f.forwarder.stats().contains(sent), f.forwarder.stats());
            assertEquals(0, f.forwarder.notMarked() + f.forwarder.indicesChanged() + f.forwarder.guardMismatch());
        }
    }

    @Test
    void markedFrameBelowTheClientThresholdIsFramedAsToday() {
        byte[] packet = packet(100, 4);
        var options = Options.forwarding().backendThreshold(64);
        byte[] read = frame(body(packet, 64));
        byte[] today = today(options, read);
        try (var f = new Fixture(options)) {
            f.read(read);
            byte[] wire = f.wire();
            assertSameBytes(today, wire);
            assertPackets(List.of(packet), read(wire, THRESHOLD));
            assertEquals(0, f.forwarder.forwarded());
        }
    }

    @Test
    void replacedPacketIsCompressedAgain() {
        byte[] packet = packet(4000, 5);
        byte[] replacement = packet(4100, 6);
        BiConsumer<Fixture, ByteBuf> replace = (f, buf) -> {
            ByteBuf copy = f.track(Unpooled.directBuffer(replacement.length).writeBytes(replacement));
            buf.release();
            f.client.write(copy);
        };
        byte[] read = frame(body(packet, THRESHOLD));
        byte[] today = today(Options.forwarding().onFrame(replace), read);
        try (var f = new Fixture(Options.forwarding().onFrame(replace))) {
            f.read(read);
            byte[] wire = f.wire();
            assertSameBytes(today, wire);
            assertPackets(List.of(replacement), read(wire, THRESHOLD));
            assertEquals(1, f.forwarder.notMarked());
            assertEquals(0, f.forwarder.forwarded());
        }
    }

    @Test
    void frameWrittenAfterItsReadIsCompressedAgain() {
        byte[] packet = packet(3000, 7);
        var held = new ArrayList<ByteBuf>();
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> held.add(buf)))) {
            f.read(frame(body(packet, THRESHOLD)));
            assertEquals(1, held.size());
            f.client.writeAndFlush(held.getFirst());
            assertPackets(List.of(packet), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.notMarked());
            assertEquals(0, f.forwarder.forwarded());
        }
    }

    @Test
    void severalFramesInOneReadKeepTheirOrder() {
        List<byte[]> packets =
                List.of(packet(70_000, 11), packet(50, 12), packet(300, 13), packet(10, 14), packet(THRESHOLD, 15));
        byte[] read = concat(
                packets.stream().map(packet -> frame(body(packet, THRESHOLD))).toArray(byte[][]::new));
        try (var f = new Fixture(Options.forwarding())) {
            f.read(read);
            assertPackets(packets, read(f.wire(), THRESHOLD));
            assertEquals(3, f.forwarder.forwarded());
            assertEquals(2, f.forwarder.notMarked());
        }
    }

    @Test
    void uncompressedBackendIsNotLinkedAndFramesAsToday() {
        var options = Options.forwarding().backendThreshold(-1);
        List<byte[]> packets = List.of(packet(3000, 16), packet(40, 17));
        byte[] read =
                concat(packets.stream().map(packet -> frame(body(packet, -1))).toArray(byte[][]::new));
        byte[] today = today(options, read);
        try (var f = new Fixture(options)) {
            assertEquals("backend-uncompressed", f.forwarder.linkStatus());
            assertNull(f.backend.pipeline().get(CompressedKeep.NAME));
            f.read(read);
            byte[] wire = f.wire();
            assertSameBytes(today, wire);
            assertPackets(packets, read(wire, THRESHOLD));
            assertEquals(2, f.forwarder.notMarked());
        }
    }

    @Test
    void switchedOffInstallsNothing() {
        assertFalse(Boolean.getBoolean(VelocityCompressedForward.ENABLED_PROPERTY));
        assertNull(VelocityCompressedForward.fromSystemProperties(mock(ProxyServer.class), new Object(), p -> null));
        byte[] read = frame(body(packet(5000, 18), THRESHOLD));
        try (var f = new Fixture(Options.today())) {
            assertNull(f.forwarder);
            for (String name : f.client.pipeline().names()) assertFalse(name.startsWith("cult-compressed"), name);
            for (String name : f.backend.pipeline().names()) assertFalse(name.startsWith("cult-compressed"), name);
            f.read(read);
            assertSameBytes(today(Options.today(), read), f.wire());
        }
    }

    @Test
    void exceptionAfterTheMarkReleasesTheKeptFrameOnce() {
        byte[] packet = packet(3000, 19);
        var held = new ArrayList<ByteBuf>();
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            held.add(buf);
            throw new IllegalStateException("handler failure");
        }))) {
            assertThrows(IllegalStateException.class, () -> f.read(frame(body(packet, THRESHOLD))));
            ByteBuf kept = f.frameDecoder.frames.getFirst();
            assertEquals(0, kept.refCnt(), "the kept frame is released with its read");
            assertNull(f.forwarder.markBuf);
            f.client.writeAndFlush(held.getFirst());
            assertPackets(List.of(packet), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.notMarked());
        }
    }

    @Test
    void clientClosedMidRead() {
        byte[] packet = packet(3000, 20);
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            fixture.client.close();
            fixture.delayedWrite(buf);
        }))) {
            f.read(concat(frame(body(packet, THRESHOLD)), frame(body(packet, THRESHOLD))));
            assertEquals(0, f.wire().length);
        }
    }

    @Test
    void backendClosedMidRead() {
        byte[] packet = packet(3000, 21);
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            fixture.backend.close();
            fixture.delayedWrite(buf);
        }))) {
            f.read(frame(body(packet, THRESHOLD)));
            // A closed channel completes no read, so Velocity's flush on read completion does not run.
            f.client.flush();
            assertPackets(List.of(packet), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.forwarded());
        }
    }

    @Test
    void nestedReadOnASecondBackendRestoresTheOuterMark() {
        byte[] outer = packet(3000, 22);
        byte[] inner = packet(2000, 23);
        var nested = new ArrayList<Fixture.Backend>();
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            if (buf.readableBytes() == outer.length) {
                var inside = nested.getFirst();
                fixture.forwarder.link(inside.channel, (CompressedKeep)
                        inside.channel.pipeline().get(CompressedKeep.NAME));
                inside.read(frame(body(inner, THRESHOLD)));
            }
            fixture.delayedWrite(buf);
        }))) {
            var second = f.backend(Options.forwarding());
            second.channel
                    .pipeline()
                    .addBefore(
                            VelocityCompressedForward.COMPRESSION_DECODER,
                            CompressedKeep.NAME,
                            new CompressedKeep(f.forwarder, TRUSTED));
            var keep = (CompressedKeep) second.channel.pipeline().get(CompressedKeep.NAME);
            var p = second.channel.pipeline();
            keep.attach(
                    p.context(keep),
                    p.context(VelocityCompressedForward.COMPRESSION_DECODER),
                    VelocityCompressedForward.codec(
                            second.decoder,
                            VelocityCompressedForward.limiterReader(second.decoder),
                            COMPRESSORS,
                            VelocityCompressedForward.decode(DECODER)));
            nested.add(second);
            f.read(frame(body(outer, THRESHOLD)));
            assertPackets(List.of(inner, outer), read(f.wire(), THRESHOLD));
            assertEquals(2, f.forwarder.forwarded());
            assertNull(f.forwarder.markBuf);
        }
    }

    @Test
    void removedCompressionEncoderDisablesForwarding() {
        var written = new ArrayList<ByteBuf>();
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            written.add(buf);
            fixture.client.write(buf);
        }))) {
            f.client.pipeline().remove(CompressedForwarder.COMPRESSION_ENCODER);
            f.read(frame(body(packet(400, 24), THRESHOLD)));
            assertEquals("compression-removed", f.forwarder.status());
            ByteBuf out = f.client.readOutbound();
            assertSame(written.getFirst(), out, "the marked buffer passes on untouched");
            out.release();
        }
    }

    /** A translating decoder after the mark frees the inflated buffer; a same-size allocation must not take it over. */
    @Test
    void copyAfterTheMarkCannotRecycleTheMarkedBuffer() {
        var level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        try {
            for (int round = 0; round < 8; round++) {
                byte[] packet = packet(3000, 30 + round);
                byte[] reencoded = packet(3000, 60 + round);
                try (var f = new Fixture(Options.forwarding().copying().onFrame((fixture, buf) -> {
                    ByteBuf fresh = fixture.track(fixture.backend.alloc().directBuffer(reencoded.length));
                    fresh.writeBytes(reencoded);
                    buf.release();
                    fixture.client.write(fresh);
                }))) {
                    f.read(frame(body(packet, THRESHOLD)));
                    assertPackets(List.of(reencoded), read(f.wire(), THRESHOLD));
                    assertEquals(0, f.forwarder.forwarded());
                }
            }
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    @Test
    void positionsAndDetach() {
        for (boolean via : new boolean[] {false, true}) {
            try (var f = new Fixture(Options.forwarding().via(via))) {
                var client = f.client.pipeline().names();
                int at = client.indexOf(CompressedForwarder.COMPRESSION_ENCODER);
                assertEquals(CompressedForwarder.NAME, client.get(at + 1));
                assertTrue(at > client.indexOf("cipher-encoder"));
                assertTrue(client.indexOf(CompressedForwarder.NAME) < client.indexOf(CultEncoder.NAME));
                if (via) assertTrue(client.indexOf(CompressedForwarder.NAME) < client.indexOf("via-encoder"));
                var backend = f.backend.pipeline().names();
                int decoder = backend.indexOf(VelocityCompressedForward.COMPRESSION_DECODER);
                assertEquals(CompressedKeep.NAME, backend.get(decoder - 1));
                assertEquals("minecraft-decoder", backend.get(decoder + 1));
                assertTrue(backend.indexOf("read-timeout") < backend.indexOf(CompressedKeep.NAME));
                assertEquals("linked", f.forwarder.linkStatus());

                VelocityCompressedForward.uninstall(f.client);
                assertNull(f.client.pipeline().get(CompressedForwarder.NAME));
                for (String name : f.backend.pipeline().names()) assertFalse(name.startsWith("cult-compressed"), name);
            }
        }
    }

    @Test
    void secondBackendReplacesTheLink() {
        try (var f = new Fixture(Options.forwarding())) {
            var second = f.backend(Options.forwarding());
            VelocityCompressedForward.place(
                    f.forwarder, f.client.pipeline(), second.channel, DECODER, COMPRESSORS, TRUSTED);
            assertNull(f.backend.pipeline().get(CompressedKeep.NAME));
            assertNotNull(second.channel.pipeline().get(CompressedKeep.NAME));
            byte[] packet = packet(5000, 25);
            second.read(frame(body(packet, THRESHOLD)));
            f.read(frame(body(packet, THRESHOLD)));
            assertPackets(List.of(packet, packet), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.forwarded());
            assertEquals(1, f.forwarder.notMarked());
        }
    }

    @Test
    void backendOnAnotherLoopIsNotLinked() {
        try (var f = new Fixture(Options.forwarding().unlinked())) {
            VelocityCompressedForward.link(f.forwarder, f.client, f.backend, DECODER, COMPRESSORS);
            assertEquals("loop", f.forwarder.linkStatus());
            assertNull(f.backend.pipeline().get(CompressedKeep.NAME));
            byte[] packet = packet(5000, 26);
            byte[] read = frame(body(packet, THRESHOLD));
            f.read(read);
            byte[] wire = f.wire();
            assertSameBytes(today(Options.forwarding(), read), wire);
            assertEquals(1, f.forwarder.notMarked());
        }
    }

    @Test
    void handlerBetweenTheForwarderAndTheEncoderDisablesForwarding() {
        try (var f = new Fixture(Options.forwarding())) {
            var seen = new ArrayList<Integer>();
            f.client
                    .pipeline()
                    .addAfter(CompressedForwarder.COMPRESSION_ENCODER, "tap", new ChannelOutboundHandlerAdapter() {
                        @Override
                        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                            seen.add(((ByteBuf) msg).readableBytes());
                            ctx.write(msg, promise);
                        }
                    });
            byte[] small = packet(30, 27);
            byte[] large = packet(3000, 28);
            f.read(concat(frame(body(small, THRESHOLD)), frame(body(large, THRESHOLD))));
            assertPackets(List.of(small, large), read(f.wire(), THRESHOLD));
            assertEquals(List.of(small.length, large.length), seen, "the inserted handler sees every frame");
            assertEquals("adjacency", f.forwarder.status());
            assertNotNull(
                    f.backend.pipeline().get(CompressedKeep.NAME), "the ended link's keep stays until the next unlink");
            assertEquals(0, f.forwarder.forwarded());
        }
        try (var f = new Fixture(Options.forwarding().unlinked())) {
            f.client
                    .pipeline()
                    .addAfter(CompressedForwarder.COMPRESSION_ENCODER, "tap", new ChannelOutboundHandlerAdapter());
            VelocityCompressedForward.place(f.forwarder, f.client.pipeline(), f.backend, DECODER, COMPRESSORS);
            assertEquals("adjacency", f.forwarder.status());
            assertNull(f.backend.pipeline().get(CompressedKeep.NAME));
        }
    }

    @Test
    void onlyTheNamedEncoderClassGetsAForwarder() {
        Class<?> standIn = CompressEncoder.class;
        var channel = channel();
        try {
            var pipeline = channel.pipeline();
            var compressor = new SharedCompressor();
            pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(512, compressor));
            assertNull(VelocityCompressedForward.thresholdReader(null, standIn), "no encoder");
            assertNull(VelocityCompressedForward.install(pipeline, standIn, DECODER, COMPRESSORS), "no encoder");
            pipeline.addLast(CompressedForwarder.COMPRESSION_ENCODER, new OtherEncoder(512));
            assertNull(
                    VelocityCompressedForward.thresholdReader(
                            pipeline.get(CompressedForwarder.COMPRESSION_ENCODER), standIn),
                    "another class, same field");
            assertNull(VelocityCompressedForward.install(pipeline, standIn, DECODER, COMPRESSORS));
            assertNull(pipeline.get(CompressedForwarder.NAME));
            pipeline.replace(
                    CompressedForwarder.COMPRESSION_ENCODER,
                    CompressedForwarder.COMPRESSION_ENCODER,
                    new CompressEncoder(512, true, compressor));
            assertNull(
                    VelocityCompressedForward.install(pipeline, OtherEncoder.class, DECODER, COMPRESSORS),
                    "the stand-in is not Velocity's encoder");
            assertNull(pipeline.get(CompressedForwarder.NAME));
            var forwarder = VelocityCompressedForward.install(pipeline, standIn, DECODER, COMPRESSORS);
            assertNotNull(forwarder);
            assertEquals(512, forwarder.threshold(), "the encoder's own threshold");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void negativeInstallThresholdInstallsNothing() {
        var channel = channel();
        try {
            var pipeline = channel.pipeline();
            var compressor = new SharedCompressor();
            pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(-1, compressor));
            pipeline.addLast(CompressedForwarder.COMPRESSION_ENCODER, new CompressEncoder(-1, true, compressor));
            assertNull(VelocityCompressedForward.install(pipeline, CompressEncoder.class, DECODER, COMPRESSORS));
            assertNull(pipeline.get(CompressedForwarder.NAME));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void handlerBetweenTheKeepAndTheDecoderUnlinks() {
        byte[] packet = packet(3000, 46);
        byte[] replacement = packet(3000, 47);
        byte[] replacementBody = body(replacement, THRESHOLD);
        BiConsumer<Fixture, ChannelPipeline> replace = (f, pipeline) -> pipeline.addBefore(
                VelocityCompressedForward.COMPRESSION_DECODER, "replace", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ((ByteBuf) msg).release();
                        ByteBuf frame = f.track(ctx.alloc().directBuffer(replacementBody.length));
                        ctx.fireChannelRead(frame.writeBytes(replacementBody));
                    }
                });
        checkDetached(packet, replace, replacement);
    }

    /** Two frames of {@code packet} through {@code insert}'s backend, checked as {@link #checkSubstituted}. */
    private void checkDetached(byte[] packet, BiConsumer<Fixture, ChannelPipeline> insert, byte[] expected) {
        byte[] read = concat(frame(body(packet, THRESHOLD)), frame(body(packet, THRESHOLD)));
        checkSubstituted(read, insert, List.of(expected, expected));
    }

    /** {@code read} through a backend {@code insert} changes after the link decodes as switched off, unforwarded. */
    private void checkSubstituted(byte[] read, BiConsumer<Fixture, ChannelPipeline> insert, List<byte[]> expected) {
        byte[] today;
        try (var f = new Fixture(Options.today())) {
            insert.accept(f, f.backend.pipeline());
            f.read(read);
            today = f.wire();
        }
        assertPackets(expected, read(today, THRESHOLD));
        try (var f = new Fixture(Options.forwarding())) {
            insert.accept(f, f.backend.pipeline());
            f.read(read);
            byte[] wire = f.wire();
            assertSameBytes(today, wire);
            assertPackets(expected, read(wire, THRESHOLD));
            assertEquals(0, f.forwarder.forwarded());
            assertEquals(expected.size(), f.forwarder.notMarked());
            assertEquals("backend-adjacency", f.forwarder.linkStatus());
            assertEquals("on", f.forwarder.status());
            assertNotNull(f.backend.pipeline().get(CompressedKeep.NAME));
        }
    }

    @Test
    void checksumPreservingRewriteFailsTheCheck() {
        byte[] packet = packet(70_000, 40);
        int first = 1000;
        while (packet[first] == packet[first + 65521]) first++;
        int i = first;
        int j = first + 65521;
        byte[] rewritten = packet.clone();
        rewritten[i] = packet[j];
        rewritten[j] = packet[i];
        assertEquals(adler(packet), adler(rewritten), "the swap keeps the Adler-32");
        BiConsumer<Fixture, ByteBuf> swap = (f, buf) -> {
            int at = buf.readerIndex();
            byte a = buf.getByte(at + i);
            buf.setByte(at + i, buf.getByte(at + j));
            buf.setByte(at + j, a);
            f.client.write(buf);
        };
        try (var f = new Fixture(Options.forwarding().onFrame(swap))) {
            f.read(frame(body(packet, THRESHOLD)));
            assertPackets(List.of(rewritten), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.guardMismatch());
            assertEquals(0, f.forwarder.forwarded());
        }
    }

    private static long adler(byte[] bytes) {
        var sum = new Adler32();
        sum.update(bytes);
        return sum.getValue();
    }

    @Test
    void partialLinkInstallLeavesNothingBehind() {
        try (var f = new Fixture(Options.forwarding().unlinked())) {
            ChannelPipeline real = f.backend.pipeline();
            ChannelPipeline failing = delegating(real);
            doAnswer(call -> {
                        real.addBefore((String) call.getArgument(0), (String) call.getArgument(1), (ChannelHandler)
                                call.getArgument(2));
                        throw new IllegalStateException("insert");
                    })
                    .when(failing)
                    .addBefore(
                            eq(VelocityCompressedForward.COMPRESSION_DECODER),
                            eq(CompressedKeep.NAME),
                            any(ChannelHandler.class));
            Channel backend = mock(Channel.class);
            when(backend.pipeline()).thenReturn(failing);
            VelocityCompressedForward.place(f.forwarder, f.client.pipeline(), backend, DECODER, COMPRESSORS);
            assertEquals("backend-install-failed", f.forwarder.linkStatus());
            for (String name : real.names()) assertFalse(name.startsWith("cult-compressed"), name);
            assertFalse(f.forwarder.linkedTo(f.backend));

            VelocityCompressedForward.place(f.forwarder, f.client.pipeline(), f.backend, DECODER, COMPRESSORS, TRUSTED);
            assertEquals("linked", f.forwarder.linkStatus());
            byte[] packet = packet(5000, 44);
            f.read(frame(body(packet, THRESHOLD)));
            assertPackets(List.of(packet), read(f.wire(), THRESHOLD));
            assertEquals(1, f.forwarder.forwarded());
        }
    }

    @Test
    void failedAllocationFinishesTheDecodeAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 79);
        byte[] read = frame(body(packet, THRESHOLD));
        // Direct allocation 1 is the decoder's output, 2 the keep's private frame, which the switch-off read lacks.
        for (int at : new int[] {1, 2}) {
            List<String> seen = new ArrayList<>();
            for (boolean forward : new boolean[] {false, true}) {
                String label = "direct allocation " + at + ", forward " + forward;
                try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
                    var allocator = new RecordingAllocator();
                    allocator.beforeDirect = atDirectAllocation(at, () -> {
                        throw new OutOfMemoryError("direct memory");
                    });
                    if (forward) f.allocator(allocator);
                    else f.backend.config().setAllocator(allocator);
                    Throwable thrown = null;
                    try {
                        f.read(read.clone());
                    } catch (Throwable failure) {
                        thrown = failure;
                    }
                    seen.add((thrown == null ? "none" : thrown.getClass().getName()) + ", " + sent(f.wire()));
                    ByteBuf frame = f.frameDecoder.frames.getFirst();
                    // Velocity's decoder keeps its retained input when its allocation throws; the keep drops its own.
                    assertEquals(!forward && at == 1 ? 1 : 0, frame.refCnt(), label);
                    if (frame.refCnt() > 0) frame.release(frame.refCnt());
                    if (forward) {
                        assertEquals(0, f.forwarder.forwarded(), label);
                        assertEquals(at == 1 ? 0 : 1, f.forwarder.notMarked(), label);
                        assertEquals(List.of(), f.decoder.inflated, "the keep finishes the decode, " + label);
                    }
                    for (ByteBuf buf : allocator.allocated) assertEquals(0, buf.refCnt(), "an allocation, " + label);
                }
            }
            assertEquals(seen.get(0), seen.get(1), "direct allocation " + at);
        }
    }

    /** The packets in {@code wire}, read by the vanilla rule. */
    private static String sent(byte[] wire) {
        return read(wire, THRESHOLD, true).stream()
                .map(frame -> Arrays.toString(frame.packet()))
                .toList()
                .toString();
    }

    @Test
    void bytesAfterTheZlibStreamAreRecompressedUnderTheJavaCompressorAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 83);
        byte[] body = concat(body(packet, THRESHOLD), new byte[] {0x33});
        byte[] read = frame(body);
        byte[] today = today(Options.today(), read);
        assertPackets(List.of(packet), read(today, THRESHOLD));
        try (var f = new Fixture(Options.forwarding())) {
            f.read(read);
            assertSameBytes(today, f.wire());
            assertEquals(0, f.forwarder.forwarded());
            assertEquals(1, f.forwarder.notMarked(), "the decoded packet reaches the encoder unpublished");
            assertEquals("linked", f.forwarder.linkStatus());
        }
        // libdeflate reports no consumed length; a body that does not end with the stream's checksum is recompressed.
        Options libdeflate = Options.forwarding().consume(false);
        byte[] libdeflateToday = today(libdeflate, read);
        assertPackets(List.of(packet), read(libdeflateToday, THRESHOLD));
        try (var f = new Fixture(libdeflate)) {
            replaceFrames(
                    f,
                    frame -> PooledByteBufAllocator.DEFAULT
                            .directBuffer(frame.readableBytes())
                            .writeBytes(frame, frame.readerIndex(), frame.readableBytes()));
            f.read(read);
            assertSameBytes(libdeflateToday, f.wire());
            assertEquals(0, f.forwarder.forwarded());
            assertEquals(1, f.forwarder.notMarked(), "the decoded packet reaches the encoder unpublished");
        }
    }

    @Test
    void packetLimiterOnTheBackendDecoderLeavesEveryReadAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 86);
        byte[] other = packet(3000, 87);
        byte[] flipped = packet.clone();
        flipped[10] ^= 0x5a;
        byte[] read = frame(body(packet, THRESHOLD));
        String decoderName = VelocityCompressedForward.COMPRESSION_DECODER;
        Function<Fixture, Runnable> compressedIntoTheDecoder = f -> once(() -> {
            ChannelPipeline p = f.backend.pipeline();
            ChannelHandlerContext before = p.context(CompressedKeep.NAME);
            if (before == null) before = p.context("read-timeout");
            before.fireChannelRead(f.track(Unpooled.wrappedBuffer(body(other, THRESHOLD))));
        });
        Function<Fixture, Runnable> inflatedFromTheDecoder = f -> once(() -> f.backend
                .pipeline()
                .context(decoderName)
                .fireChannelRead(f.track(Unpooled.directBuffer(other.length).writeBytes(other))));
        Function<Fixture, Runnable> changedAfterTheDecoder =
                f -> once(() -> f.backend.pipeline().addAfter(decoderName, "flip", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ByteBuf buf = (ByteBuf) msg;
                        int at = buf.readerIndex() + 10;
                        buf.setByte(at, buf.getByte(at) ^ 0x5a);
                        ctx.pipeline().remove(this);
                        ctx.fireChannelRead(msg);
                    }
                }));
        var sequences = List.of(compressedIntoTheDecoder, inflatedFromTheDecoder, changedAfterTheDecoder);
        var expected = List.of(List.of(other, packet), List.of(other, packet), List.of(flipped));
        for (int i = 0; i < sequences.size(); i++) {
            byte[] today;
            try (var f = new Fixture(Options.today())) {
                f.decoder.packetLimiter = limiter(sequences.get(i).apply(f));
                f.read(read.clone());
                today = f.wire();
            }
            assertPackets(expected.get(i), read(today, THRESHOLD));
            for (boolean beforeLink : new boolean[] {true, false}) {
                String label = "sequence " + i + ", limiter set before the link " + beforeLink;
                try (var f = new Fixture(beforeLink ? Options.forwarding().unlinked() : Options.forwarding())) {
                    f.decoder.packetLimiter = limiter(sequences.get(i).apply(f));
                    if (beforeLink) {
                        VelocityCompressedForward.place(
                                f.forwarder, f.client.pipeline(), f.backend, DECODER, COMPRESSORS);
                        assertEquals("backend-limiter", f.forwarder.linkStatus(), label);
                        assertNull(f.backend.pipeline().get(CompressedKeep.NAME), label);
                    }
                    f.read(read.clone());
                    assertSameBytes(today, f.wire());
                    assertEquals(0, f.forwarder.forwarded(), label);
                    assertEquals("backend-limiter", f.forwarder.linkStatus(), label);
                    assertEquals(beforeLink, f.backend.pipeline().get(CompressedKeep.NAME) == null, label);
                }
            }
        }
    }

    /** Runs {@code action} on its first call only. */
    private static Runnable once(Runnable action) {
        boolean[] ran = {false};
        return () -> {
            if (ran[0]) return;
            ran[0] = true;
            action.run();
        };
    }

    @Test
    void decoderWithoutALimiterFieldIsNotLinked() {
        try (var f = new Fixture(Options.forwarding().unlinked())) {
            ChannelPipeline pipeline = f.backend.pipeline();
            String name = VelocityCompressedForward.COMPRESSION_DECODER;
            pipeline.replace(name, name, new CopyDecoder());
            assertNull(VelocityCompressedForward.limiterReader(pipeline.get(name)));
            VelocityCompressedForward.place(
                    f.forwarder, f.client.pipeline(), f.backend, CopyDecoder.class, COMPRESSORS);
            assertEquals("backend-limiter", f.forwarder.linkStatus());
            assertNull(pipeline.get(CompressedKeep.NAME));
        }
    }

    /** Runs {@code action} before the {@code n}th direct allocation only. */
    private static Runnable atDirectAllocation(int n, Runnable action) {
        int[] count = {0};
        return () -> {
            if (++count[0] == n) action.run();
        };
    }

    @Test
    void nonMinimalClaimIsDecodedAndRecompressedAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 158);
        byte[] body = body(packet, THRESHOLD);
        assertArrayEquals(new byte[] {(byte) 0xb8, 0x17}, Arrays.copyOf(body, 2), "3000 as a varint");
        byte[] read =
                frame(concat(new byte[] {(byte) 0xb8, (byte) 0x97, 0x00}, Arrays.copyOfRange(body, 2, body.length)));
        byte[] today = today(Options.today(), read);
        assertPackets(List.of(packet), read(today, THRESHOLD));
        try (var f = new Fixture(Options.forwarding())) {
            f.read(read);
            assertSameBytes(today, f.wire());
            assertEquals(0, f.forwarder.forwarded());
            assertEquals(1, f.forwarder.notMarked());
            assertEquals(1, f.decoder.inflated.size(), "the decoder decodes it");
            assertEquals("linked", f.forwarder.linkStatus());
        }
    }

    @Test
    void unwrittenMarkedFrameIsReleasedWithItsRead() {
        byte[] packet = packet(3000, 67);
        var frames = new ArrayList<ByteBuf>();
        try (var f = new Fixture(Options.forwarding().onFrame((fixture, buf) -> {
            frames.add(fixture.forwarder.markFrame());
            buf.release();
        }))) {
            f.read(frame(body(packet, THRESHOLD)));
            assertNotNull(frames.getFirst());
            assertEquals(0, frames.getFirst().refCnt(), "the mark releases a frame no write took");
            assertNull(f.forwarder.markFrame());
            assertEquals(0, f.wire().length);
        }
    }

    /**
     * Unpooled buffers, each recorded, from an allocator these tests let the keep trust; with {@link #failingSlices} a
     * direct buffer's slice throws.
     */
    static final class RecordingAllocator extends AbstractByteBufAllocator {
        final List<ByteBuf> allocated = new ArrayList<>();
        boolean failingSlices;
        // Runs before each direct allocation.
        Runnable beforeDirect;
        // Runs before each heap allocation.
        Runnable beforeHeap;
        // The next this many buffers throw releaseFailure from each release, after releasing.
        int failingReleases;
        RuntimeException releaseFailure;
        // The next this many direct buffers fail the first NIO view the keep's checksum inspection takes.
        int failingViews;

        @Override
        protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
            if (beforeHeap != null) beforeHeap.run();
            ByteBuf buf = failingReleases > 0
                    ? new UnpooledHeapByteBuf(this, initialCapacity, maxCapacity) {
                        private final RuntimeException failure = takeReleaseFailure();

                        @Override
                        public boolean release() {
                            super.release();
                            throw failure;
                        }
                    }
                    : new UnpooledHeapByteBuf(this, initialCapacity, maxCapacity);
            allocated.add(buf);
            return buf;
        }

        @Override
        protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
            if (beforeDirect != null) beforeDirect.run();
            if (failingViews > 0) {
                ByteBuf buf = failingView(initialCapacity, maxCapacity);
                allocated.add(buf);
                return buf;
            }
            if (failingSlices) {
                ByteBuf buf = new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity) {
                    @Override
                    public ByteBuf slice(int index, int length) {
                        throw new IllegalStateException("slice");
                    }
                };
                allocated.add(buf);
                return buf;
            }
            ByteBuf buf = failingReleases > 0
                    ? new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity) {
                        private final RuntimeException failure = takeReleaseFailure();

                        @Override
                        public boolean release() {
                            super.release();
                            throw failure;
                        }
                    }
                    : new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity);
            allocated.add(buf);
            return buf;
        }

        private RuntimeException takeReleaseFailure() {
            failingReleases--;
            return releaseFailure;
        }

        private ByteBuf failingView(int initialCapacity, int maxCapacity) {
            failingViews--;
            return new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity) {
                boolean failed;

                @Override
                public ByteBuffer internalNioBuffer(int index, int length) {
                    if (failed || !inChecksumInspection()) return super.internalNioBuffer(index, length);
                    failed = true;
                    // An Error the test runner does not treat as fatal, as OutOfMemoryError is.
                    throw new InternalError("view");
                }
            };
        }

        private static boolean inChecksumInspection() {
            return StackWalker.getInstance()
                    .walk(frames ->
                            frames.anyMatch(frame -> frame.getMethodName().equals("endsWithChecksum")));
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }
    }

    /** A heap buffer whose first release throws, as releasing a reference the writer does not hold does. */
    static final class FailingRelease extends UnpooledHeapByteBuf {
        final RuntimeException failure;
        private boolean failed;

        FailingRelease(int capacity) {
            this(capacity, new IllegalReferenceCountException(0, -1));
        }

        FailingRelease(int capacity, RuntimeException failure) {
            super(UnpooledByteBufAllocator.DEFAULT, capacity, capacity);
            this.failure = failure;
        }

        /** With {@code encoderFailure}, the release throws an encoder exception caused by the count failure. */
        static FailingRelease of(int capacity, boolean encoderFailure) {
            var failure = new IllegalReferenceCountException(0, -1);
            return new FailingRelease(capacity, encoderFailure ? new EncoderException(failure) : failure);
        }

        @Override
        public boolean release() {
            if (!failed) {
                failed = true;
                throw failure;
            }
            return super.release();
        }
    }

    /**
     * A heap buffer of a class netty does not provide that records the calls it gets, reports {@code nio} NIO buffers,
     * and runs the hook set by {@link #onFirst} once, on the first call of that name.
     */
    static final class Watched extends UnpooledHeapByteBuf {
        private final List<String> calls;
        private final int nio;
        private String hookOn;
        private Runnable hook;

        Watched(int capacity, int nio, List<String> calls) {
            super(UnpooledByteBufAllocator.DEFAULT, capacity, capacity);
            this.nio = nio;
            this.calls = calls;
        }

        Watched onFirst(String call, Runnable hook) {
            hookOn = call;
            this.hook = hook;
            return this;
        }

        private void seen(String call) {
            if (calls == null) return;
            calls.add(call);
            Runnable run = call.equals(hookOn) ? hook : null;
            if (run == null) return;
            hook = null;
            run.run();
        }

        @Override
        public boolean isReadable() {
            seen("isReadable");
            return super.isReadable();
        }

        @Override
        public int readableBytes() {
            seen("readableBytes");
            return super.readableBytes();
        }

        @Override
        public int refCnt() {
            seen("refCnt");
            return super.refCnt();
        }

        @Override
        public int nioBufferCount() {
            seen("nioBufferCount");
            return nio;
        }

        @Override
        public byte getByte(int index) {
            seen("getByte");
            return super.getByte(index);
        }

        @Override
        public ByteBuf getBytes(int index, byte[] dst, int dstIndex, int length) {
            seen("getBytes");
            return super.getBytes(index, dst, dstIndex, length);
        }

        @Override
        public ByteBuf getBytes(int index, ByteBuf dst, int dstIndex, int length) {
            seen("getBytes");
            return super.getBytes(index, dst, dstIndex, length);
        }

        @Override
        public ByteBuf getBytes(int index, ByteBuffer dst) {
            seen("getBytes");
            return super.getBytes(index, dst);
        }

        @Override
        public ByteBuffer nioBuffer(int index, int length) {
            seen("nioBuffer");
            return super.nioBuffer(index, length);
        }

        @Override
        public boolean release() {
            seen("release");
            return super.release();
        }
    }

    /**
     * Unpooled buffers from an allocator netty does not provide: {@link #onHeap} runs before the next heap allocation,
     * and {@link #onSharedRelease} when a release of the next direct buffer leaves it one reference.
     */
    static final class ForeignAllocator extends AbstractByteBufAllocator {
        Runnable onHeap;
        Runnable onSharedRelease;

        @Override
        protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
            Runnable hook = onHeap;
            onHeap = null;
            if (hook != null) hook.run();
            return new UnpooledHeapByteBuf(this, initialCapacity, maxCapacity);
        }

        @Override
        protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
            Runnable[] hook = {onSharedRelease};
            onSharedRelease = null;
            return new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity) {
                @Override
                public boolean release() {
                    boolean released = super.release();
                    Runnable run = hook[0];
                    if (refCnt() == 1 && run != null) {
                        hook[0] = null;
                        run.run();
                    }
                    return released;
                }
            };
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }
    }

    @Test
    void foreignBackendAllocatorLeavesTheReadAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 106);
        byte[] other = packet(3000, 107);
        byte[] read = frame(body(packet, THRESHOLD));
        byte[][] wires = new byte[2][];
        for (boolean forward : new boolean[] {false, true}) {
            try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
                var allocator = new ForeignAllocator();
                allocator.onSharedRelease = () -> f.backend
                        .pipeline()
                        .context(VelocityCompressedForward.COMPRESSION_DECODER)
                        .fireChannelRead(
                                f.track(Unpooled.directBuffer(other.length).writeBytes(other)));
                f.backend.config().setAllocator(allocator);
                f.read(read.clone());
                wires[forward ? 1 : 0] = f.wire();
                if (forward) {
                    assertEquals(0, f.forwarder.forwarded());
                    assertEquals(CompressedKeep.UNTRUSTED, f.forwarder.linkStatus());
                }
            }
        }
        assertSameBytes(wires[0], wires[1]);
        assertPackets(List.of(packet, other), read(wires[1], THRESHOLD));
    }

    /** A handler before the decoder that drops the next frame it gets, fires {@code other} compressed and leaves. */
    private static ChannelInboundHandlerAdapter swap(Fixture f, byte[] other) {
        return new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                ((ByteBuf) msg).release();
                ctx.pipeline().remove(this);
                ctx.fireChannelRead(f.track(Unpooled.wrappedBuffer(body(other, THRESHOLD))));
            }
        };
    }

    /** Replaces each backend frame with what {@code replace} makes of it, and releases the frame. */
    private static void replaceFrames(Fixture f, Function<ByteBuf, ByteBuf> replace) {
        f.backend.pipeline().addAfter("frame-decoder", "replace", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                ByteBuf frame = (ByteBuf) msg;
                ByteBuf replaced;
                try {
                    replaced = replace.apply(frame);
                } finally {
                    frame.release();
                }
                ctx.fireChannelRead(replaced);
            }
        });
    }

    @Test
    void frameAtTheMaximumCountFailsAsWithTheSwitchOff() {
        byte[] read = frame(body(packet(3000, 126), THRESHOLD));
        List<String> seen = new ArrayList<>();
        for (boolean forward : new boolean[] {false, true}) {
            String label = "forward " + forward;
            var frames = new ArrayList<ByteBuf>();
            try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
                replaceFrames(f, frame -> {
                    ByteBuf copy = Unpooled.buffer(frame.readableBytes()).writeBytes(frame);
                    frames.add(saturated(copy));
                    return copy;
                });
                var failure = assertThrows(Exception.class, () -> f.read(read.clone()), label);
                ByteBuf frame = frames.getFirst();
                seen.add(failure.getClass().getName() + " caused by "
                        + (failure.getCause() == null
                                ? null
                                : failure.getCause().getClass().getName())
                        + ", packets " + read(f.wire(), THRESHOLD).size() + ", reader " + frame.readerIndex()
                        + ", count " + frame.refCnt());
                if (forward) assertEquals(0, f.forwarder.forwarded(), label);
                assertTrue(frame.release(frame.refCnt()), label);
            }
        }
        assertEquals(seen.get(0), seen.get(1));
    }

    /** {@code buf} retained to the largest count netty allows, where one more retain throws. */
    private static ByteBuf saturated(ByteBuf buf) {
        for (int step = 1 << 30; step > 0; step >>= 1) {
            try {
                buf.retain(step);
            } catch (IllegalReferenceCountException full) {
                // The count stays where it was.
            }
        }
        int count = buf.refCnt();
        assertThrows(IllegalReferenceCountException.class, buf::retain);
        assertEquals(count, buf.refCnt());
        return buf;
    }

    @Test
    void deflateBoundCoversEveryJavaLevel() {
        var random = new Random(70);
        for (int n : new int[] {0, 1, 255, 65_535, 65_536, 300_000}) {
            byte[] data = new byte[n];
            random.nextBytes(data);
            for (int level = 0; level <= 9; level++)
                assertTrue(
                        zlib(data, level).length <= CompressedForwarder.deflateBound(n), "n " + n + ", level " + level);
            assertTrue(n + n / 8 < CompressedForwarder.deflateBound(n), "an eighth's expansion, n " + n);
        }
        int limit = CompressedForwarder.MAX_FORWARDED_LENGTH;
        assertEquals(1_838_585, limit);
        assertTrue(CompressedForwarder.deflateBound(limit) < 1 << 21);
        assertTrue(CompressedForwarder.deflateBound(limit + 1) >= 1 << 21);
    }

    @Test
    void unknownCompressorInstallsNothing() {
        byte[] large = packet(3000, 113);
        byte[] read = frame(body(large, THRESHOLD));
        byte[][] wires = new byte[2][];
        for (boolean forward : new boolean[] {false, true}) {
            String label = "forward " + forward;
            var refusals = new ArrayList<VelocityCompressedForward.Refusal>();
            try (var f = new Fixture(Options.today())) {
                ChannelPipeline client = f.client.pipeline();
                var other = new TranslatingCompressor();
                var decoder = new CompressDecoder(THRESHOLD, other);
                var encoder = new CompressEncoder(THRESHOLD, true, other);
                assertNull(VelocityCompressedForward.sharedCompressor(encoder, decoder, COMPRESSORS), label);
                client.replace(
                        VelocityCompressedForward.COMPRESSION_DECODER,
                        VelocityCompressedForward.COMPRESSION_DECODER,
                        decoder);
                client.replace(
                        CompressedForwarder.COMPRESSION_ENCODER, CompressedForwarder.COMPRESSION_ENCODER, encoder);
                if (forward) {
                    var forwarder = VelocityCompressedForward.install(
                            client, CompressEncoder.class, DECODER, COMPRESSORS, refusals::add);
                    assertEquals(List.of(VelocityCompressedForward.Refusal.COMPRESSOR), refusals, label);
                    assertNull(forwarder, label);
                    assertNull(client.get(CompressedForwarder.NAME), label);
                }
                f.read(read);
                wires[forward ? 1 : 0] = f.wire();
            }
        }
        assertSameBytes(wires[0], wires[1]);
        assertPackets(List.of(large), read(wires[1], THRESHOLD));
    }

    /** {@code read} through the fixture after {@code setup}, switched off and on: the same failure, nothing sent. */
    private static void checkSameFailure(String label, Options options, Consumer<Fixture> setup, byte[] read) {
        String[] failures = new String[2];
        for (boolean forward : new boolean[] {false, true}) {
            var allocator = new RecordingAllocator();
            try (var f = new Fixture(forward ? options : options.withoutForwarding())) {
                f.allocator(allocator);
                setup.accept(f);
                var failure = assertThrows(DecoderException.class, () -> f.read(read.clone()), label);
                Throwable cause = failure.getCause();
                failures[forward ? 1 : 0] = failure.getClass().getName() + " / "
                        + (cause == null ? null : cause.getClass().getName());
                assertEquals(0, f.wire().length, label);
                if (forward) {
                    assertEquals(0, f.forwarder.forwarded(), label);
                    assertEquals("linked", f.forwarder.linkStatus(), label);
                }
                for (ByteBuf buf : allocator.allocated) assertEquals(0, buf.refCnt(), "an allocation, " + label);
            }
        }
        assertEquals(failures[0], failures[1], label);
    }

    @Test
    void corruptZlibBodyFailsAsWithTheSwitchOff() {
        byte[] body = body(packet(3000, 116), THRESHOLD);
        checkSameFailure("truncated", Options.forwarding(), f -> {}, frame(Arrays.copyOf(body, body.length - 20)));
        byte[] damaged = body.clone();
        for (int i = 10; i < 40; i++) damaged[i] = (byte) 0xff;
        checkSameFailure("damaged", Options.forwarding(), f -> {}, frame(damaged));
    }

    @Test
    void claimedLengthAboveTheInflatedLengthFailsAsWithTheSwitchOff() {
        byte[] body = body(packet(3000, 117), THRESHOLD);
        assertEquals((byte) 0xb8, body[0], "3000 as a varint");
        body[0] = (byte) 0xb9;
        checkSameFailure("claimed 3001", Options.forwarding(), f -> {}, frame(body));
    }

    @Test
    void claimBelowTheBackendDecodersThresholdFailsAsWithTheSwitchOff() {
        byte[] body = body(packet(300, 118), THRESHOLD);
        checkSameFailure("claimed 300 of 512", Options.forwarding().backendThreshold(512), f -> {}, frame(body));
    }

    @Test
    void thresholdsChangedMidConnectionAreReadOnTheNextFrame() {
        byte[] first = packet(4000, 119);
        byte[] second = packet(4000, 120);
        try (var f = new Fixture(Options.forwarding())) {
            f.read(frame(body(first, THRESHOLD)));
            assertEquals(1, f.forwarder.forwarded());
            f.encoder.setThreshold(THRESHOLD * 2);
            f.read(frame(body(second, THRESHOLD)));
            assertEquals(1, f.forwarder.forwarded());
            assertEquals("threshold", f.forwarder.status());
            assertPackets(List.of(first, second), read(f.wire(), THRESHOLD));
        }
        byte[] body = body(packet(300, 121), THRESHOLD);
        checkSameFailure("claimed 300 of 512", Options.forwarding(), f -> f.decoder.threshold = 512, frame(body));
    }

    @Test
    void autoReadOffGetsTheSameReadRequestsAsWithTheSwitchOff() {
        byte[] good = frame(body(packet(3000, 120), THRESHOLD));
        byte[] body = body(packet(3000, 121), THRESHOLD);
        byte[] corrupt = frame(Arrays.copyOf(body, body.length - 20));
        var reads = List.of(good, concat(good, good), corrupt, concat(good, corrupt), concat(corrupt, good));
        for (int i = 0; i < reads.size(); i++) {
            byte[] read = reads.get(i);
            int[] requests = new int[2];
            for (boolean forward : new boolean[] {false, true}) {
                String label = "read " + i + ", forward " + forward;
                try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
                    f.backend.config().setAutoRead(false);
                    int[] count = {0};
                    f.backend.pipeline().addFirst("reads", new ChannelOutboundHandlerAdapter() {
                        @Override
                        public void read(ChannelHandlerContext ctx) {
                            count[0]++;
                            ctx.read();
                        }
                    });
                    if (i >= 2) assertThrows(DecoderException.class, () -> f.read(read.clone()), label);
                    else f.read(read.clone());
                    requests[forward ? 1 : 0] = count[0];
                    if (forward && i < 2) assertEquals(i + 1, f.forwarder.forwarded(), label);
                }
            }
            assertEquals(requests[0], requests[1], "read " + i);
        }
    }

    @Test
    void clientCompressorClosedAfterInstallWritesAsWithTheSwitchOff() {
        byte[] large = packet(3000, 122);
        byte[] small = packet(100, 123);
        byte[] read = concat(frame(body(large, THRESHOLD)), frame(body(small, THRESHOLD)));
        byte[][] wires = new byte[2][];
        List<String> outcomes = new ArrayList<>();
        for (boolean forward : new boolean[] {false, true}) {
            String label = "forward " + forward;
            var writes = new ArrayList<ChannelFuture>();
            Options options = Options.forwarding().onFrame((fixture, buf) -> writes.add(fixture.client.write(buf)));
            try (var f = new Fixture(forward ? options : options.withoutForwarding())) {
                f.compressor.close();
                f.read(read);
                wires[forward ? 1 : 0] = f.wire();
                assertEquals(2, writes.size(), label);
                var outcome = new StringBuilder();
                for (ChannelFuture write : writes)
                    outcome.append(
                                    write.cause() == null
                                            ? "ok"
                                            : write.cause().getClass().getName())
                            .append(' ');
                outcomes.add(outcome.toString());
                if (forward) {
                    assertEquals(0, f.forwarder.forwarded(), label);
                    assertEquals("compression-closed", f.forwarder.status(), label);
                    assertNotNull(f.backend.pipeline().get(CompressedKeep.NAME), label);
                }
            }
        }
        assertEquals(outcomes.get(0), outcomes.get(1));
        assertSameBytes(wires[0], wires[1]);
        assertPackets(List.of(small), read(wires[1], THRESHOLD));
    }

    /** Retains every backend frame into {@code held} before it reaches the keep. */
    private static void hold(Fixture f, List<ByteBuf> held) {
        f.backend.pipeline().addAfter("frame-decoder", "hold", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                held.add(((ByteBuf) msg).retain());
                ctx.fireChannelRead(msg);
            }
        });
    }

    private static byte[] storedBody(byte[] packet) {
        ByteBuf body = Unpooled.buffer();
        Wire.writeVarInt(body, packet.length);
        body.writeBytes(zlib(packet, Deflater.NO_COMPRESSION));
        byte[] bytes = ByteBufUtil.getBytes(body);
        body.release();
        return bytes;
    }

    @Test
    void retainedFrameOverwrittenAtEachKeepAllocationForwardsWhatTheDecoderReads() {
        byte[] packet = packet(3000, 126);
        byte[] other = packet(3000, 127);
        byte[] body = storedBody(packet);
        byte[] replacement = storedBody(other);
        assertEquals(body.length, replacement.length);
        byte[] read = frame(body);
        // At 0 the switch is off and the hook runs at the decoder's one allocation; the keep's third is on the heap.
        for (int k = 0; k <= 3; k++) {
            String label = k == 0 ? "switch off" : "keep allocation " + k;
            try (var f = new Fixture(k == 0 ? Options.today() : Options.forwarding())) {
                var held = new ArrayList<ByteBuf>();
                hold(f, held);
                var allocator = new RecordingAllocator();
                Runnable overwrite = once(() -> {
                    ByteBuf frame = held.getFirst();
                    frame.setBytes(frame.writerIndex() - replacement.length, replacement);
                });
                if (k == 3) allocator.beforeHeap = overwrite;
                else allocator.beforeDirect = atDirectAllocation(Math.max(k, 1), overwrite);
                f.allocator(allocator);
                f.read(read.clone());
                var frames = read(f.wire(), THRESHOLD);
                assertPackets(List.of(other), frames);
                if (k > 0) {
                    assertEquals(1, f.forwarder.forwarded(), label);
                    assertArrayEquals(replacement, frames.getFirst().body(), label);
                }
                assertTrue(held.getFirst().release(), label);
                for (ByteBuf buf : allocator.allocated) assertEquals(0, buf.refCnt(), "an allocation, " + label);
            }
        }
    }

    /** Runs {@code hook} at keep allocation {@code k}, or at the decoder's one allocation when {@code k} is 0. */
    private static void atAllocation(RecordingAllocator allocator, int k, Runnable hook) {
        // The keep's third allocation is its comparison copy, on the heap.
        if (k == 3) allocator.beforeHeap = hook;
        else allocator.beforeDirect = atDirectAllocation(Math.max(k, 1), hook);
    }

    @Test
    void velocityClassesThatCannotBeResolvedInstallNothing() {
        assertNull(VelocityCompressedForward.Codecs.resolve(
                VelocityCompressedForwardTest.class.getClassLoader(), VelocityCompressedForward.Mode.ONE_STREAM));
        String property = VelocityCompressedForward.ENABLED_PROPERTY;
        String previous = System.getProperty(property);
        System.setProperty(property, "true");
        try (var log = mockStatic(LogUtil.class)) {
            assertNull(
                    VelocityCompressedForward.fromSystemProperties(mock(ProxyServer.class), new Object(), p -> null));
            log.verify(
                    () -> LogUtil.warn(
                            "Cannot find Velocity's compression classes; compressed frames are not forwarded"),
                    times(1));
            log.verify(() -> LogUtil.warn(anyString()), times(1));
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test
    void unknownPropertyValueIsOff() {
        String property = VelocityCompressedForward.ENABLED_PROPERTY;
        String previous = System.getProperty(property);
        ProxyServer proxy = mock(ProxyServer.class);
        try (var log = mockStatic(LogUtil.class)) {
            System.setProperty(property, "false");
            assertNull(VelocityCompressedForward.fromSystemProperties(proxy, new Object(), p -> null));
            log.verify(() -> LogUtil.warn(anyString()), never());
            System.setProperty(property, "yes");
            assertNull(VelocityCompressedForward.fromSystemProperties(proxy, new Object(), p -> null));
            log.verify(
                    () -> LogUtil.warn("Unknown value 'yes' of " + property + "; compressed frames are not forwarded"),
                    times(1));
            log.verify(() -> LogUtil.warn(anyString()), times(1));
            verifyNoInteractions(proxy);
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test
    void oneStreamModeStartsOnlyOnTheJavaFactory() {
        String property = VelocityCompressedForward.ENABLED_PROPERTY;
        String previous = System.getProperty(property);
        var codecs = new VelocityCompressedForward.Codecs(CompressEncoder.class, DECODER, ONE_STREAM_COMPRESSORS);
        String libdeflate = "Velocity compresses with libdeflate, whose frames " + property + "=true does not forward;"
                + " compressed frames are not forwarded";
        String unknown = "Cannot tell which compressor Velocity selected, and " + property + "=true forwards only its"
                + " Java compressor's frames; compressed frames are not forwarded";
        System.setProperty(property, "true");
        try {
            for (var selected : VelocityCompressedForward.Selection.values()) {
                ProxyServer proxy = mock(ProxyServer.class);
                try (var log = mockStatic(LogUtil.class)) {
                    var forward = VelocityCompressedForward.fromSystemProperties(
                            proxy, new Object(), p -> null, mode -> codecs, () -> selected);
                    switch (selected) {
                        case JAVA -> {
                            assertNotNull(forward, selected.name());
                            log.verify(() -> LogUtil.warn(anyString()), never());
                        }
                        case LIBDEFLATE -> {
                            assertNull(forward, selected.name());
                            log.verify(() -> LogUtil.warn(libdeflate), times(1));
                            log.verify(() -> LogUtil.warn(anyString()), times(1));
                        }
                        case UNKNOWN -> {
                            assertNull(forward, selected.name());
                            log.verify(() -> LogUtil.warn(unknown), times(1));
                            log.verify(() -> LogUtil.warn(anyString()), times(1));
                        }
                        default -> fail("no expectation for " + selected);
                    }
                    verifyNoInteractions(proxy);
                }
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test
    void oneStreamModeUnderTheLibdeflateCompressorInstallsNothingAndSendsAsWithTheSwitchOff() {
        byte[] packet = packet(3000, 130);
        byte[] body = body(packet, THRESHOLD);
        byte[] suffixed = concat(body, Arrays.copyOfRange(body, body.length - 4, body.length));
        Options options = Options.forwarding().consume(false);
        for (byte[] sent : List.of(body, suffixed)) {
            byte[] read = frame(sent);
            byte[] today = today(options, read);
            assertPackets(List.of(packet), read(today, THRESHOLD));
            for (boolean direct : new boolean[] {false, true}) {
                String label = "direct frame " + direct + ", body " + sent.length;
                try (var f = new Fixture(options, ONE_STREAM_COMPRESSORS)) {
                    if (direct)
                        replaceFrames(
                                f,
                                frame -> PooledByteBufAllocator.DEFAULT
                                        .directBuffer(frame.readableBytes())
                                        .writeBytes(frame, frame.readerIndex(), frame.readableBytes()));
                    f.read(read.clone());
                    assertSameBytes(today, f.wire());
                    assertNull(f.forwarder, label);
                    assertNull(f.client.pipeline().get(CompressedForwarder.NAME), label);
                    assertNull(f.backend.pipeline().get(CompressedKeep.NAME), label);
                    var refusals = new ArrayList<VelocityCompressedForward.Refusal>();
                    assertNull(VelocityCompressedForward.install(
                            f.client.pipeline(),
                            CompressEncoder.class,
                            DECODER,
                            ONE_STREAM_COMPRESSORS,
                            refusals::add));
                    assertEquals(List.of(VelocityCompressedForward.Refusal.LIBDEFLATE), refusals, label);
                }
            }
        }
        var decoder = new CompressDecoder(THRESHOLD, new AddressCompressor());
        MethodHandle limiter = VelocityCompressedForward.limiterReader(decoder);
        var decode = VelocityCompressedForward.decode(DECODER);
        assertNotNull(VelocityCompressedForward.codec(decoder, limiter, COMPRESSORS, decode));
        assertNull(
                VelocityCompressedForward.codec(decoder, limiter, ONE_STREAM_COMPRESSORS, decode),
                "a libdeflate decoder links no keep");
    }

    @Test
    void heapFrameUnderTheLibdeflateCompressorIsPassedOnUnheld() {
        byte[] packet = packet(3000, 130);
        byte[] read = frame(body(packet, THRESHOLD));
        Options options = Options.forwarding().consume(false);
        byte[] today = today(options, read);
        for (boolean direct : new boolean[] {false, true}) {
            String label = "direct frame " + direct;
            try (var f = new Fixture(options)) {
                if (direct)
                    replaceFrames(
                            f,
                            frame -> PooledByteBufAllocator.DEFAULT
                                    .directBuffer(frame.readableBytes())
                                    .writeBytes(frame, frame.readerIndex(), frame.readableBytes()));
                f.read(read.clone());
                byte[] wire = f.wire();
                assertPackets(List.of(packet), read(wire, THRESHOLD));
                assertEquals("linked", f.forwarder.linkStatus(), label);
                assertEquals(direct ? 1 : 0, f.forwarder.forwarded(), label);
                if (direct) continue;
                assertSameBytes(today, wire);
                assertEquals(1, f.forwarder.notMarked(), label);
                assertEquals(1, f.decoder.inflated.size(), "the decoder decodes the backend's frame");
            }
        }
    }

    @Test
    void enabledLeakDetectionPassesFramesOnUnheldAndUnlinksWithOneWarning() {
        byte[] packet = packet(3000, 136);
        byte[] body = body(packet, THRESHOLD);
        byte[] read = frame(body);
        byte[] today = today(Options.forwarding(), read);
        ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        try (var log = mockStatic(LogUtil.class)) {
            var forward = new VelocityCompressedForward(
                    mock(ProxyServer.class),
                    new Object(),
                    p -> null,
                    new VelocityCompressedForward.Codecs(CompressEncoder.class, DECODER, COMPRESSORS));
            for (var enabled : List.of(ResourceLeakDetector.Level.SIMPLE, ResourceLeakDetector.Level.PARANOID)) {
                String label = "level " + enabled;
                ResourceLeakDetector.setLevel(enabled);
                try (var f = new Fixture(Options.forwarding().unlinked())) {
                    VelocityCompressedForward.place(
                            f.forwarder,
                            f.client.pipeline(),
                            f.backend,
                            DECODER,
                            COMPRESSORS,
                            CompressedKeep.NETTY_ALLOCATORS,
                            forward::refused);
                    assertEquals("linked", f.forwarder.linkStatus(), label);
                    f.read(read.clone());
                    assertSameBytes(today, f.wire());
                    assertEquals(0, f.forwarder.forwarded(), label);
                    assertEquals(1, f.forwarder.notMarked(), label);
                    assertEquals(CompressedKeep.UNTRUSTED, f.forwarder.linkStatus(), label);
                    assertNotNull(f.backend.pipeline().get(CompressedKeep.NAME), label);
                }
            }
            ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
            try (var f = new Fixture(Options.forwarding().unlinked())) {
                VelocityCompressedForward.place(
                        f.forwarder,
                        f.client.pipeline(),
                        f.backend,
                        DECODER,
                        COMPRESSORS,
                        CompressedKeep.NETTY_ALLOCATORS,
                        forward::refused);
                f.read(read.clone());
                var frames = read(f.wire(), THRESHOLD);
                assertPackets(List.of(packet), frames);
                assertArrayEquals(body, frames.getFirst().body(), "the backend's frame body, unchanged");
                assertEquals(1, f.forwarder.forwarded());
                assertEquals("linked", f.forwarder.linkStatus());
            }
            log.verify(() -> LogUtil.warn(VelocityCompressedForward.Refusal.UNTRUSTED.warning), times(1));
            log.verify(() -> LogUtil.warn(anyString()), times(1));
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    /**
     * An embedded channel whose pipeline is built with netty's leak detection disabled, as Velocity's default builds
     * it; the level is restored after.
     */
    static EmbeddedChannel channel() {
        ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        try {
            return new EmbeddedChannel();
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    /**
     * A netty pipeline, built with leak detection disabled, that hands every call to {@code real}; its monitor is its
     * own, so an installer's lock on it does not hold off a mutation of {@code real}.
     */
    private static ChannelPipeline delegating(ChannelPipeline real) {
        ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        try {
            return mock(
                    DefaultChannelPipeline.class,
                    withSettings().useConstructor(real.channel()).defaultAnswer(AdditionalAnswers.delegatesTo(real)));
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    /** Runs {@code body} with netty's leak detection disabled, as Velocity sets it, and restores the level after. */
    private static void leakDetectionDisabled(Runnable body) {
        ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        try {
            body.run();
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    /** {@code failure}'s class and its cause's class, or "ok". */
    private static String describe(Throwable failure) {
        if (failure == null) return "ok";
        return failure.getClass().getName() + " / "
                + (failure.getCause() == null
                        ? null
                        : failure.getCause().getClass().getName());
    }

    @Test
    void unmarkedMessageGetsNoCallFromTheForwarder() {
        byte[] packet = packet(3000, 84);
        leakDetectionDisabled(() -> {
            for (boolean throwing : new boolean[] {false, true}) {
                List<String> seen = new ArrayList<>();
                for (boolean forward : new boolean[] {false, true}) {
                    try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
                        ByteBuf real = Unpooled.buffer(packet.length).writeBytes(packet);
                        var delegate = AdditionalAnswers.delegatesTo(real);
                        List<String> calls = new ArrayList<>();
                        ByteBuf msg = mock(ByteBuf.class, call -> {
                            calls.add(call.getMethod().getName());
                            if (throwing)
                                throw new UnsupportedOperationException(
                                        call.getMethod().getName());
                            return delegate.answer(call);
                        });
                        ChannelFuture write =
                                f.client.pipeline().context("minecraft-decoder").write(msg);
                        f.client.flush();
                        seen.add(sent(f.wire()) + ", promise " + describe(write.cause()) + ", calls " + calls
                                + ", count " + real.refCnt());
                        if (real.refCnt() > 0) real.release(real.refCnt());
                        if (forward) assertEquals("linked", f.forwarder.linkStatus());
                    }
                }
                assertTrue(seen.get(0).contains(throwing ? "UnsupportedOperationException" : Arrays.toString(packet)));
                assertEquals(seen.get(0), seen.get(1), "every method throws " + throwing);
            }
        });
    }

    /** A slice of {@code buf} that shares its reference count, so the slice's release is {@code buf}'s. */
    private static ByteBuf slice(ByteBuf buf) {
        return buf.slice();
    }

    /** A limiter that records each count it accounts in the fixture's list and answers {@code allow}. */
    private static PacketLimiter recording(Fixture f, boolean allow) {
        return bytes -> {
            f.accounted.add(bytes);
            return allow;
        };
    }

    /**
     * One read of {@code read} with auto-read off, a plugin retaining the frame, and {@code change} at keep allocation
     * {@code k} (or at the decoder's one allocation, switched off, when {@code k} is 0): what the client receives, the
     * exception, the frame's indices and count, the accounted counts and the read requests. With {@code finalTrust}
     * false the change also enables leak detection, which the keep's predicate reads.
     */
    private static String changedAt(byte[] read, int k, boolean finalTrust, BiConsumer<Fixture, ByteBuf> change) {
        ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
        try (var f = new Fixture(k == 0 ? Options.today() : Options.forwarding().unlinked())) {
            if (k > 0) {
                Predicate<ByteBufAllocator> trust =
                        finalTrust ? TRUSTED : TRUSTED.and(alloc -> !ResourceLeakDetector.isEnabled());
                VelocityCompressedForward.place(
                        f.forwarder, f.client.pipeline(), f.backend, DECODER, COMPRESSORS, trust);
                assertEquals("linked", f.forwarder.linkStatus());
            }
            var held = new ArrayList<ByteBuf>();
            hold(f, held);
            f.backend.config().setAutoRead(false);
            int[] requests = {0};
            f.backend.pipeline().addFirst("reads", new ChannelOutboundHandlerAdapter() {
                @Override
                public void read(ChannelHandlerContext ctx) {
                    requests[0]++;
                    ctx.read();
                }
            });
            var allocator = new RecordingAllocator();
            atAllocation(allocator, k, once(() -> {
                if (!finalTrust) ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
                change.accept(f, held.getFirst());
            }));
            f.allocator(allocator);
            Throwable thrown = null;
            try {
                f.read(read.clone());
            } catch (Throwable failure) {
                thrown = failure;
            }
            ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);
            ByteBuf frame = held.getFirst();
            String seen = sent(f.wire()) + ", " + describe(thrown) + ", reader " + frame.readerIndex() + ", writer "
                    + frame.writerIndex() + ", count " + frame.refCnt() + ", accounted " + f.accounted + ", reads "
                    + requests[0];
            if (k > 0 && !finalTrust)
                assertEquals(0, f.forwarder.forwarded(), "a refused trust check forwards nothing");
            if (frame.refCnt() > 0) frame.release(frame.refCnt());
            for (ByteBuf buf : allocator.allocated) assertEquals(0, buf.refCnt(), "an allocation");
            return seen;
        } finally {
            ResourceLeakDetector.setLevel(level);
        }
    }

    @Test
    void decodeFailureReachesTheHandlersAfterTheDecoderAsWithTheSwitchOff() {
        byte[] body = body(packet(3000, 145), THRESHOLD);
        Map<String, byte[]> reads = new LinkedHashMap<>();
        reads.put("corrupt body", frame(Arrays.copyOf(body, body.length - 20)));
        reads.put("refusing limiter", frame(body));
        for (var read : reads.entrySet()) {
            boolean refuse = read.getKey().equals("refusing limiter");
            String off = caughtAt(read.getValue(), 0, false, refuse);
            assertTrue(off.contains(", caught [last: "), off);
            assertFalse(off.contains("between"), off);
            for (int k = 1; k <= 3; k++)
                for (boolean finalTrust : new boolean[] {false, true})
                    assertEquals(
                            off,
                            caughtAt(read.getValue(), k, finalTrust, refuse),
                            read.getKey() + " at keep allocation " + k + ", final trust " + finalTrust);
        }
    }

    /**
     * {@link #changedAt} with a handler that records each exception it is given inserted between the keep and the
     * decoder and one at the end of the pipeline, and with {@code refuse}, a limiter that refuses; adds what they saw.
     */
    private static String caughtAt(byte[] read, int k, boolean finalTrust, boolean refuse) {
        List<String> caught = new ArrayList<>();
        String seen = changedAt(read, k, finalTrust, (f, frame) -> {
            if (refuse) f.decoder.packetLimiter = recording(f, false);
            f.backend
                    .pipeline()
                    .addBefore(VelocityCompressedForward.COMPRESSION_DECODER, "between", catching("between", caught));
            f.backend.pipeline().addLast("last", catching("last", caught));
        });
        return seen + ", caught " + caught;
    }

    /** Records each exception it is given as {@code name} and its description, and passes it on. */
    private static ChannelInboundHandlerAdapter catching(String name, List<String> caught) {
        return new ChannelInboundHandlerAdapter() {
            @Override
            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                caught.add(name + ": " + describe(cause));
                ctx.fireExceptionCaught(cause);
            }
        };
    }

    /** A forward over the stand-in codecs whose {@link VelocityCompressedForward#refused} logs through LogUtil. */
    private static VelocityCompressedForward forward() {
        return new VelocityCompressedForward(
                mock(ProxyServer.class),
                new Object(),
                p -> null,
                new VelocityCompressedForward.Codecs(CompressEncoder.class, DECODER, COMPRESSORS));
    }

    @Test
    void noStaticClassValueHoldsAPluginType() throws Exception {
        Set<Map.Entry<String, String>> allowed = Set.of(Map.entry(CompressedKeep.class.getName(), "NETTY_BUFFERS"));
        ClassLoader loader = VelocityCompressedForward.class.getClassLoader();
        String pkg = VelocityCompressedForward.class.getPackageName();
        Path dir = Path.of(VelocityCompressedForward.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .resolve(pkg.replace('.', '/'));
        List<String> types = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".class")) types.add(pkg + "." + name.substring(0, name.length() - 6));
            }
        }
        assertTrue(types.contains(CompressedKeep.class.getName()), dir.toString());
        // Read from the class files: some field types in the package are absent from the test classpath.
        TypePool pool = TypePool.Default.of(loader);
        for (String type : types)
            for (FieldDescription field : pool.describe(type).resolve().getDeclaredFields()) {
                if (!field.isStatic() || !field.getType().asErasure().represents(ClassValue.class)) continue;
                assertTrue(
                        allowed.contains(Map.entry(type, field.getName())),
                        type + "." + field.getName() + " is a static ClassValue off the allow-list");
                Field reflected = Class.forName(type, false, loader).getDeclaredField(field.getName());
                for (Class<?> held : classes(reflected.getGenericType()))
                    assertNull(held.getClassLoader(), type + "." + field.getName() + " holds " + held);
            }
    }

    /** Every class {@code type} names, its type arguments included. */
    private static List<Class<?>> classes(Type type) {
        List<Class<?>> found = new ArrayList<>();
        if (type instanceof Class<?> named) found.add(named);
        if (type instanceof ParameterizedType parameterized) {
            found.addAll(classes(parameterized.getRawType()));
            for (Type argument : parameterized.getActualTypeArguments()) found.addAll(classes(argument));
        }
        return found;
    }

    /** An outbound handler with a threshold field that is not the encoder class the forwarder accepts. */
    static final class OtherEncoder extends ChannelOutboundHandlerAdapter {
        final int threshold;

        OtherEncoder(int threshold) {
            this.threshold = threshold;
        }
    }

    @Test
    void reconfigurationSeesAndSendsAsWithTheSwitchOff() {
        List<byte[]> reads = List.of(
                frame(body(payloadPacket(ConnectionPhase.PLAY, 160), THRESHOLD)),
                frame(body(clientbound(ConnectionPhase.PLAY, "start_configuration"), THRESHOLD)),
                frame(body(payloadPacket(ConnectionPhase.CONFIGURATION, 161), THRESHOLD)),
                frame(body(clientbound(ConnectionPhase.CONFIGURATION, "finish_configuration"), THRESHOLD)),
                frame(body(payloadPacket(ConnectionPhase.PLAY, 162), THRESHOLD)));
        var off = differential(false, (event, index) -> {}, reads);
        var on = differential(true, (event, index) -> {}, reads);
        assertEquals(off.seen(), on.seen());
        assertEquals(List.of("PLAY", "CONFIGURATION", "PLAY"), on.phases());
        assertEquals(3, on.forwarded());
    }

    @Test
    void bundleWithItsMiddlePacketCancelledOrRewrittenIsSentAsWithTheSwitchOff() {
        byte[] delimiter = frame(body(clientbound(ConnectionPhase.PLAY, "bundle_delimiter"), THRESHOLD));
        byte[] bundle = concat(
                delimiter,
                frame(body(payloadPacket(ConnectionPhase.PLAY, 163), THRESHOLD)),
                frame(body(payloadPacket(ConnectionPhase.PLAY, 164), THRESHOLD)),
                frame(body(payloadPacket(ConnectionPhase.PLAY, 165), THRESHOLD)),
                delimiter);
        byte[] rewritten = packet(3000, 166);
        for (boolean cancel : new boolean[] {true, false}) {
            Decision middle = (event, index) -> {
                if (index != 1) return;
                if (cancel) event.setCancelled(true);
                else event.replace(new ClientboundCustomPayload(ClientboundPackets.BRIDGE_CHANNEL, rewritten.clone()));
            };
            var off = differential(false, middle, List.of(bundle));
            var on = differential(true, middle, List.of(bundle));
            String label = cancel ? "cancelled" : "rewritten";
            assertEquals(off.seen(), on.seen(), label);
            assertEquals(cancel ? 4 : 5, on.packets(), label);
            assertEquals(2, on.forwarded(), label);
        }
    }

    @Test
    void packetInjectedBetweenForwardedFramesKeepsItsPlaceAsWithTheSwitchOff() {
        byte[] read = concat(
                frame(body(payloadPacket(ConnectionPhase.PLAY, 167), THRESHOLD)),
                frame(body(payloadPacket(ConnectionPhase.PLAY, 168), THRESHOLD)));
        byte[] injected = packet(3000, 169);
        Decision inject = (event, index) -> {
            if (index == 0)
                event.getWritesAfterSend()
                        .add(new CultWrite(
                                new ClientboundCustomPayload(ClientboundPackets.BRIDGE_CHANNEL, injected.clone()),
                                false));
        };
        var off = differential(false, inject, List.of(read));
        var on = differential(true, inject, List.of(read));
        assertEquals(off.seen(), on.seen());
        assertEquals(5, on.packets(), "the first packet and the injected one in a bundle, then the second");
        assertEquals(2, on.forwarded());
    }

    /** What a handler of the anticheat does with the {@code index}th custom payload it decodes. */
    private interface Decision {
        void decide(PacketSendEvent<ClientboundCustomPayload> event, int index);
    }

    /**
     * One run's comparable record ({@code seen}: the payloads the anticheat decoded, the packets the client inflates
     * and the writes and flushes that reach the client's socket), the phases of the decoded payloads, the client's
     * packet count and the frames forwarded.
     */
    private record Differential(String seen, List<String> phases, int packets, long forwarded) {}

    /** {@code reads}, each one backend read, with forwarding on or off, and {@code decision} in the anticheat. */
    private static Differential differential(boolean forward, Decision decision, List<byte[]> reads) {
        var observed = new ArrayList<String>();
        var phases = new ArrayList<String>();
        var socket = new ArrayList<String>();
        try (var f = new Fixture(forward ? Options.forwarding() : Options.today())) {
            new User(new User.Profile(UUID.randomUUID(), "Forwarded"), f.connection);
            f.connection
                    .dispatcher()
                    .register(routes -> routes.sendConnection(
                            ClientboundPackets.CUSTOM_PAYLOAD, PacketListenerPriority.NORMAL, (event, packet) -> {
                                phases.add(event.getPhase().name());
                                observed.add(event.getPhase() + " " + Arrays.hashCode(packet.data()));
                                decision.decide(event, observed.size() - 1);
                            }));
            f.client.pipeline().addFirst("socket", new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                    socket.add("write");
                    ctx.write(msg, promise);
                }

                @Override
                public void flush(ChannelHandlerContext ctx) {
                    socket.add("flush");
                    ctx.flush();
                }
            });
            for (byte[] read : reads) f.read(read.clone());
            var packets = packets(read(f.wire(), THRESHOLD)).stream()
                    .map(packet -> packet.length + ":" + Arrays.hashCode(packet))
                    .toList();
            return new Differential(
                    "seen " + observed + ", client " + packets + ", socket " + socket,
                    phases,
                    packets.size(),
                    forward ? f.forwarder.forwarded() : 0);
        }
    }

    /** A clientbound packet of {@code phase} with no fields. */
    private static byte[] clientbound(ConnectionPhase phase, String name) {
        ByteBuf out = Unpooled.buffer();
        Wire.writeVarInt(
                out, RUNTIME.data().packets(phase, PacketDirection.CLIENTBOUND).id("minecraft:" + name));
        byte[] bytes = ByteBufUtil.getBytes(out);
        out.release();
        return bytes;
    }

    /** A custom payload of {@code phase} on the channel the anticheat decodes, with 3,000 compressible bytes. */
    private static byte[] payloadPacket(ConnectionPhase phase, int seed) {
        ByteBuf out = Unpooled.buffer();
        out.writeBytes(clientbound(phase, "custom_payload"));
        Wire.writeString(out, ClientboundPackets.BRIDGE_CHANNEL, 32767);
        out.writeBytes(packet(3000, seed));
        byte[] bytes = ByteBufUtil.getBytes(out);
        out.release();
        return bytes;
    }

    /** The switch-off path sends another body for the same packet, so only a forwarded frame carries {@code body}. */
    private static void assertRecompressedDiffers(byte[] body) {
        var baseline = read(today(Options.today(), frame(body)), THRESHOLD);
        assertEquals(1, baseline.size());
        assertFalse(Arrays.equals(body, baseline.getFirst().body()), "recompression gives another body");
    }

    /** The client's bytes for {@code read} through the same pipeline without the forwarding handlers. */
    private static byte[] today(Options options, byte[] read) {
        try (var f = new Fixture(options.withoutForwarding())) {
            f.read(read);
            return f.wire();
        }
    }

    record Options(
            boolean forward,
            boolean link,
            int backendThreshold,
            boolean via,
            boolean copyAfterMark,
            BiConsumer<Fixture, ByteBuf> onFrame,
            boolean consume) {
        static Options forwarding() {
            return new Options(true, true, THRESHOLD, false, false, null, true);
        }

        static Options today() {
            return forwarding().withoutForwarding();
        }

        Options withoutForwarding() {
            return new Options(false, false, backendThreshold, via, copyAfterMark, onFrame, consume);
        }

        Options unlinked() {
            return new Options(forward, false, backendThreshold, via, copyAfterMark, onFrame, consume);
        }

        Options backendThreshold(int value) {
            return new Options(forward, link, value, via, copyAfterMark, onFrame, consume);
        }

        Options via(boolean value) {
            return new Options(forward, link, backendThreshold, value, copyAfterMark, onFrame, consume);
        }

        Options copying() {
            return new Options(forward, link, backendThreshold, via, true, onFrame, consume);
        }

        Options onFrame(BiConsumer<Fixture, ByteBuf> value) {
            return new Options(forward, link, backendThreshold, via, copyAfterMark, value, consume);
        }

        Options consume(boolean value) {
            return new Options(forward, link, backendThreshold, via, copyAfterMark, onFrame, value);
        }
    }

    static final class Fixture implements AutoCloseable {
        final EmbeddedChannel client = channel();
        final SharedCompressor compressor;
        final CompressEncoder encoder;
        final EmbeddedChannel backend;
        final FrameDecoder frameDecoder;
        final CompressDecoder decoder;
        final CompressedForwarder forwarder;
        final CultConnection connection;
        private final List<ByteBuf> tracked = new ArrayList<>();
        /** The counts a {@link #recording} limiter accounted. */
        final List<Integer> accounted = new ArrayList<>();

        private final List<Backend> backends = new ArrayList<>();
        private final ByteArrayOutputStream wire = new ByteArrayOutputStream();
        private final Options options;

        Fixture(Options options) {
            this(options, TRUSTED);
        }

        /** As the one-argument fixture; the forwarder forwards only under a client allocator {@code clientTrust} accepts. */
        Fixture(Options options, Predicate<ByteBufAllocator> clientTrust) {
            this(options, clientTrust, COMPRESSORS);
        }

        /** As the one-argument fixture, with the forwarding handlers under {@code compressors}' mode. */
        Fixture(Options options, VelocityCompressedForward.Compressors compressors) {
            this(options, TRUSTED, compressors);
        }

        private Fixture(
                Options options,
                Predicate<ByteBufAllocator> clientTrust,
                VelocityCompressedForward.Compressors compressors) {
            this.options = options;
            compressor = options.consume() ? new SharedCompressor() : new AddressCompressor();
            encoder = new CompressEncoder(THRESHOLD, options.consume(), compressor);
            var pipeline = client.pipeline();
            pipeline.addLast("cipher-encoder", new CipherEncoder());
            pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, new CompressDecoder(THRESHOLD, compressor));
            pipeline.addLast(CompressedForwarder.COMPRESSION_ENCODER, encoder);
            if (options.via()) {
                pipeline.addLast("via-decoder", new ChannelInboundHandlerAdapter());
                pipeline.addLast("via-encoder", new ChannelOutboundHandlerAdapter());
            }
            pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter());
            pipeline.addLast("minecraft-encoder", new ChannelOutboundHandlerAdapter());
            connection = new CultConnection(client, new PacketDispatcher(RUNTIME), ignored -> null);
            connection.phase(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY);
            connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY);
            VelocityPacketPipeline.install(connection);
            forwarder = options.forward()
                    ? VelocityCompressedForward.install(
                            pipeline, CompressEncoder.class, DECODER, compressors, clientTrust, refusal -> {})
                    : null;
            var first = backend(options);
            backend = first.channel;
            frameDecoder = first.frames;
            decoder = first.decoder;
            if (options.link() && (forwarder != null || compressors != ONE_STREAM_COMPRESSORS))
                VelocityCompressedForward.place(forwarder, pipeline, backend, DECODER, compressors, TRUSTED);
        }

        /** A backend channel with the stand-in handlers, writing to this client. */
        Backend backend(Options options) {
            return backend(options, channel());
        }

        /** As {@link #backend(Options)}, on {@code channel}. */
        Backend backend(Options options, EmbeddedChannel channel) {
            var frames = new FrameDecoder();
            var pipeline = channel.pipeline();
            pipeline.addLast("frame-decoder", frames);
            pipeline.addLast("read-timeout", new ChannelInboundHandlerAdapter());
            CompressDecoder decoder = null;
            if (options.backendThreshold() >= 0) {
                decoder = options.consume()
                        ? new CompressDecoder(options.backendThreshold())
                        : new CompressDecoder(options.backendThreshold(), new AddressCompressor());
                pipeline.addLast(VelocityCompressedForward.COMPRESSION_DECODER, decoder);
            }
            if (options.copyAfterMark()) pipeline.addLast("via-decoder", new CopyDecoder());
            pipeline.addLast("minecraft-decoder", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    ByteBuf buf = (ByteBuf) msg;
                    try {
                        ctx.fireChannelRead(buf.retain());
                    } finally {
                        buf.release();
                    }
                }
            });
            pipeline.addLast("handler", new ChannelDuplexHandler() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    ByteBuf buf = (ByteBuf) msg;
                    try {
                        if (options.onFrame() == null) delayedWrite(buf.retain());
                        else options.onFrame().accept(Fixture.this, buf.retain());
                    } finally {
                        buf.release();
                    }
                }

                @Override
                public void channelReadComplete(ChannelHandlerContext ctx) {
                    if (client.isActive()) client.flush();
                }
            });
            var created = new Backend(channel, frames, decoder);
            backends.add(created);
            return created;
        }

        /** Sets {@code alloc} on the backend and the client, which a frame is held only under. */
        void allocator(ByteBufAllocator alloc) {
            backend.config().setAllocator(alloc);
            client.config().setAllocator(alloc);
        }

        /** Velocity's delayed write: written while the client is active, else released. */
        void delayedWrite(ByteBuf buf) {
            if (client.isActive()) client.write(buf);
            else buf.release();
        }

        void read(byte[] bytes) {
            backends.getFirst().read(bytes);
        }

        ByteBuf track(ByteBuf buf) {
            tracked.add(buf);
            return buf;
        }

        /** Everything the client has been sent so far, encrypted; each buffer is released once read. */
        byte[] wire() {
            Object out;
            while ((out = client.readOutbound()) != null) {
                ByteBuf buf = (ByteBuf) out;
                byte[] bytes = new byte[buf.readableBytes()];
                buf.readBytes(bytes);
                wire.writeBytes(bytes);
                assertTrue(buf.release(), "an outbound buffer is released by its reader");
            }
            return wire.toByteArray();
        }

        @Override
        public void close() {
            var failures = new ArrayList<Throwable>();
            List<Runnable> steps = new ArrayList<>();
            steps.add(this::wire);
            steps.add(client::finishAndReleaseAll);
            for (var created : backends) steps.add(created::close);
            steps.add(() -> {
                for (ByteBuf buf : tracked) assertEquals(0, buf.refCnt(), "a test buffer is released");
            });
            steps.add(() -> {
                if (forwarder != null) assertNull(forwarder.markBuf, "no mark outlives its read");
            });
            for (Runnable step : steps) {
                try {
                    step.run();
                } catch (RuntimeException | AssertionError failure) {
                    failures.add(failure);
                }
            }
            if (failures.isEmpty()) return;
            Throwable first = failures.getFirst();
            for (Throwable later : failures.subList(1, failures.size())) first.addSuppressed(later);
            if (first instanceof AssertionError error) throw error;
            throw (RuntimeException) first;
        }

        final class Backend {
            final EmbeddedChannel channel;
            final FrameDecoder frames;
            final CompressDecoder decoder;
            private final List<ByteBuf> inputs = new ArrayList<>();

            Backend(EmbeddedChannel channel, FrameDecoder frames, CompressDecoder decoder) {
                this.channel = channel;
                this.frames = frames;
                this.decoder = decoder;
            }

            void read(byte[] bytes) {
                ByteBuf input = Unpooled.wrappedBuffer(bytes);
                inputs.add(input);
                channel.writeInbound(input);
            }

            void close() {
                channel.finishAndReleaseAll();
                for (ByteBuf input : inputs) assertEquals(0, input.refCnt(), "a backend read is released");
                for (ByteBuf frame : frames.frames) assertEquals(0, frame.refCnt(), "a kept frame is released");
                if (decoder == null) return;
                for (ByteBuf buf : decoder.inflated) assertEquals(0, buf.refCnt(), "an inflated frame is released");
                for (ByteBuf buf : decoder.compressor.destinations)
                    assertEquals(0, buf.refCnt(), "an inflate's destination is released");
            }
        }
    }
}
