package ac.cult.loader.geyser;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The serverbound half of the tap, with CultAC handing frames back as late as it does from another thread. */
class DownstreamTapTest {
    private static final byte[] HELLO = {0x00, 1, 'a'};
    private static final byte[] KEY = {0x01, 0, 0};
    private static final byte[] LOGIN_ACKNOWLEDGED = {0x03};
    private static final byte[] OPTIONS_APPLIED = {0x05};
    private static final byte[] FINISH_CONFIGURATION = {0x03};
    private static final byte[] PONG = {0x05, 0, 0, 0, 7};

    private final EmbeddedChannel downstream = new EmbeddedChannel();
    private final Held cult = new Held();

    @BeforeEach
    void open() {
        var tap = new DownstreamTap();
        downstream.pipeline().addLast(DownstreamTap.NAME, tap);
        var view = new ServerSideChannel(downstream, downstream.pipeline().context(DownstreamTap.NAME), "session");
        downstream.eventLoop().register(view);
        view.pipeline().addBefore("decoder", "cult", cult);
        tap.view(view);
    }

    @AfterEach
    void close() {
        downstream.finishAndReleaseAll();
    }

    @Test
    void bothLoginFramesOfAnOnlineModeServerLeaveOnceEach() {
        write(HELLO);
        assertSent();
        cult.handBack();
        assertSent(HELLO);
        write(KEY);
        assertSent(KEY);

        // The server asks for encryption with apply_options, then finishes the login with compression.
        write(OPTIONS_APPLIED);
        assertSent(OPTIONS_APPLIED);
        write(LOGIN_ACKNOWLEDGED);
        assertSent(LOGIN_ACKNOWLEDGED);

        // Both copies are still with CultAC when the configuration packets with the same IDs follow.
        write(PONG);
        write(FINISH_CONFIGURATION);
        assertSent();
        var copies = List.copyOf(cult.frames).subList(0, 2);
        cult.handBack();
        assertSent(PONG, FINISH_CONFIGURATION);
        copies.forEach(copy -> assertEquals(0, copy.refCnt()));
    }

    @Test
    void theLoginFrameOfAnOfflineModeServerLeavesOnce() {
        write(HELLO);
        cult.handBack();
        assertSent(HELLO);

        write(LOGIN_ACKNOWLEDGED);
        assertSent(LOGIN_ACKNOWLEDGED);
        write(FINISH_CONFIGURATION);
        cult.handBack();
        assertSent(FINISH_CONFIGURATION);
    }

    @Test
    void aCopyHandedBackBeforeTheNextLoginFrameEndsAtTheView() {
        write(OPTIONS_APPLIED);
        cult.handBack();
        write(LOGIN_ACKNOWLEDGED);
        cult.handBack();
        assertSent(OPTIONS_APPLIED, LOGIN_ACKNOWLEDGED);

        write(PONG);
        cult.handBack();
        assertSent(PONG);
    }

    private void write(byte[] frame) {
        downstream.writeOutbound(Unpooled.copiedBuffer(frame));
    }

    /** Asserts the frames that reached Geyser's transport since the last call, in order. */
    private void assertSent(byte[]... expected) {
        var sent = new ArrayList<byte[]>();
        for (ByteBuf frame; (frame = downstream.readOutbound()) != null; frame.release())
            sent.add(ByteBufUtil.getBytes(frame));
        assertEquals(
                expected.length,
                sent.size(),
                () -> "sent " + sent.stream().map(ByteBufUtil::hexDump).toList());
        for (int i = 0; i < expected.length; i++) assertArrayEquals(expected[i], sent.get(i));
        assertNull(downstream.readOutbound());
    }

    /** Stands where CultAC's decoder does and keeps every frame until told to hand it back. */
    private static final class Held extends ChannelInboundHandlerAdapter {
        private final Queue<ByteBuf> frames = new ArrayDeque<>();
        private ChannelHandlerContext context;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object frame) {
            context = ctx;
            frames.add((ByteBuf) frame);
        }

        void handBack() {
            for (ByteBuf frame; (frame = frames.poll()) != null; ) context.fireChannelRead(frame);
        }
    }
}
