package ac.cult.loader.geyser;

import io.netty.buffer.ByteBuf;
import io.netty.channel.AbstractChannel;
import io.netty.channel.Channel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.EventLoop;
import io.netty.util.ReferenceCountUtil;
import java.net.SocketAddress;
import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Geyser's Java connection seen from the server's side. Geyser is the Java client of its downstream connection, so
 * there serverbound frames are written and clientbound frames are read; CultAC's codec handlers expect the server's
 * orientation. This channel gives them that: frames Geyser writes arrive here as reads and pass the {@code decoder}
 * anchor on to Geyser's own transport; frames the server sends are written here, pass the {@code encoder} anchor and
 * reach Geyser's codec as reads. Its parent is Geyser's downstream channel, which identifies the session.
 */
final class ServerSideChannel extends AbstractChannel {
    private static final ChannelMetadata METADATA = new ChannelMetadata(false);
    private final ChannelConfig config = new DefaultChannelConfig(this);
    private final ChannelHandlerContext transport;
    private final Object session;
    private volatile boolean open = true;
    /** The packet IDs of the login frames that have left already, whose copies end here; oldest first. */
    private final Queue<Integer> observed = new ArrayDeque<>(2);

    /** {@code transport} is the tap's context in Geyser's pipeline, between its flow control and its codec. */
    ServerSideChannel(Channel downstream, ChannelHandlerContext transport, Object session) {
        super(downstream);
        this.transport = transport;
        this.session = session;
        pipeline().addLast("decoder", new ToServer());
        pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
    }

    /** The Geyser session whose Java connection this is. */
    Object session() {
        return session;
    }

    /**
     * The serverbound login frame with this packet ID has left already, and its copy ends here. CultAC hands frames
     * back in the order it took them, so the copies arrive in the order of these calls. An online-mode login of 26.4
     * has two such frames, and the second leaves while CultAC still has the copy of the first. On the event loop.
     */
    void observed(int packetId) {
        observed.add(packetId);
    }

    /** A serverbound frame Geyser wrote. On the event loop. */
    void fromClient(Object frame) {
        pipeline().fireChannelRead(frame);
        pipeline().fireChannelReadComplete();
    }

    /** A clientbound frame the server sent. On the event loop. */
    void fromServer(Object frame) {
        pipeline().write(frame, voidPromise());
    }

    void flushToClient() {
        pipeline().flush();
    }

    /** Geyser's connection closed. */
    void transportClosed() {
        if (open) unsafe().close(voidPromise());
    }

    /** Frames past CultAC's decoder go on to the server through Geyser's transport. */
    private final class ToServer extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object frame) {
            if (!transport.channel().isActive()) {
                ReferenceCountUtil.release(frame);
                return;
            }
            Integer copy = observed.peek();
            if (copy != null && frame instanceof ByteBuf bytes && DownstreamTap.packetId(bytes) == copy) {
                observed.remove();
                ReferenceCountUtil.release(frame);
                return;
            }
            transport.writeAndFlush(frame);
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {}
    }

    @Override
    protected AbstractUnsafe newUnsafe() {
        return new AbstractUnsafe() {
            @Override
            public void connect(SocketAddress remote, SocketAddress local, ChannelPromise promise) {
                promise.setFailure(new UnsupportedOperationException("A server-side view does not connect"));
            }
        };
    }

    @Override
    protected boolean isCompatible(EventLoop loop) {
        return true;
    }

    /** The server's address: the downstream channel's remote end. */
    @Override
    protected SocketAddress localAddress0() {
        return parent().remoteAddress();
    }

    /** The client's address: Geyser's local end. */
    @Override
    protected SocketAddress remoteAddress0() {
        return parent().localAddress();
    }

    @Override
    protected void doBind(SocketAddress localAddress) {}

    @Override
    protected void doDisconnect() {
        doClose();
    }

    @Override
    protected void doClose() {
        if (!open) return;
        open = false;
        if (parent().isOpen()) parent().close();
    }

    @Override
    protected void doBeginRead() {}

    /** Clientbound frames past CultAC's encoder reach Geyser's codec as reads. */
    @Override
    protected void doWrite(ChannelOutboundBuffer outbound) {
        boolean delivered = false;
        for (Object frame; (frame = outbound.current()) != null; ) {
            ReferenceCountUtil.retain(frame);
            outbound.remove();
            if (frame instanceof ByteBuf && transport.channel().isActive()) {
                transport.fireChannelRead(frame);
                delivered = true;
            } else ReferenceCountUtil.release(frame);
        }
        if (delivered) transport.fireChannelReadComplete();
    }

    @Override
    public ChannelConfig config() {
        return config;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    /**
     * Active until closed, which follows Geyser's connection closing at once. In between, flushes reach
     * {@link #doWrite}, which drops the frames: an inactive open channel would fail them instead, and their void
     * promises would raise the failure as an exception.
     */
    @Override
    public boolean isActive() {
        return open;
    }

    @Override
    public ChannelMetadata metadata() {
        return METADATA;
    }
}
