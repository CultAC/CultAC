package ac.cult.loader.geyser;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

/**
 * Sits in Geyser's downstream pipeline where frames are plain packets (after decryption and decompression, before
 * Geyser's packet codec) and routes them through a {@link ServerSideChannel}.
 */
final class DownstreamTap extends ChannelDuplexHandler {
    static final String NAME = "cult-geyser-tap";
    /** LOGIN packet IDs that switch Geyser's transport at once: login_compression and key (encryption response). */
    private static final int SET_COMPRESSION = 0x03, KEY = 0x01, LOGIN_FINISHED = 0x02, LOGIN_ACKNOWLEDGED = 0x03;
    /** The LOGIN packet of 26.4 that confirms new transport options. */
    private static final int OPTIONS_APPLIED = 0x05;

    private ServerSideChannel view;
    private boolean clientboundLogin = true, serverboundLogin = true;

    void view(ServerSideChannel view) {
        this.view = view;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
        var current = view;
        if (current == null || !(message instanceof ByteBuf) || !current.isOpen()) {
            ctx.write(message, promise);
            return;
        }
        if (serverboundLogin) {
            int id = packetId((ByteBuf) message);
            if (id == LOGIN_ACKNOWLEDGED) serverboundLogin = false;
            // Geyser enables encryption as soon as it writes its key; the frame must reach the encrypter first.
            else if (id == KEY) {
                ctx.write(message, promise);
                return;
            }
            // Since 26.4 Geyser enables compression and encryption once either frame is written, and the server
            // reads it without them. CultAC hands frames back later, so the frame leaves now and CultAC only
            // observes a copy.
            if (id == LOGIN_ACKNOWLEDGED || id == OPTIONS_APPLIED) {
                current.observed(id);
                current.fromClient(((ByteBuf) message).copy());
                ctx.write(message, promise);
                return;
            }
        }
        // CultAC orders, holds or drops it now; Geyser's write is done once CultAC has taken it.
        promise.trySuccess();
        current.fromClient(message);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) {
        var current = view;
        if (current == null || !(message instanceof ByteBuf) || !current.isOpen()) {
            ctx.fireChannelRead(message);
            return;
        }
        if (clientboundLogin) {
            int id = packetId((ByteBuf) message);
            if (id == LOGIN_FINISHED) clientboundLogin = false;
            // The server compresses everything after this; Geyser's codec must enable it before the next frame.
            else if (id == SET_COMPRESSION) {
                ctx.fireChannelRead(message);
                return;
            }
        }
        current.fromServer(message);
    }

    static int packetId(ByteBuf frame) {
        int value = 0, index = frame.readerIndex();
        for (int shift = 0; shift < 35 && index < frame.writerIndex(); shift += 7) {
            byte next = frame.getByte(index++);
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) return value;
        }
        return -1;
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        var current = view;
        if (current != null && current.isOpen()) current.flushToClient();
        ctx.fireChannelReadComplete();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        var current = view;
        if (current != null) current.transportClosed();
        super.channelInactive(ctx);
    }
}
