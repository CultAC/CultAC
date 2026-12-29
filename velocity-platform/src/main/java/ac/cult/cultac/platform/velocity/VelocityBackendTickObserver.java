package ac.cult.cultac.platform.velocity;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

/**
 * Reports where the backend's bursts end, at the head of the backend channel.
 *
 * <p>Velocity's backend connection is unencrypted, so its raw bytes are VarInt-length-prefixed
 * frames. A read that stops inside a frame is a split burst, not the end of one. Velocity flushes
 * the client from {@code BackendPlaySessionHandler#readCompleted}; this handler runs first, so work
 * done on the connection owner here is written before that flush.
 */
final class VelocityBackendTickObserver extends ChannelInboundHandlerAdapter {
    static final String NAME = "cult-backend-ticks";
    private static final int MAX_LENGTH_SHIFT = 21;

    @FunctionalInterface
    interface BurstListener {
        default boolean beforeRead() {
            return false;
        }

        default void afterRead(boolean active) {}

        void onBurstEnd(boolean partial);

        default boolean beforeReadCompleteFlush() {
            return false;
        }

        default void afterReadCompleteFlush(boolean active) {}

        default void onInactive() {}
    }

    private final BurstListener listener;
    private int remaining;
    private int length;
    private int shift;

    VelocityBackendTickObserver(BurstListener listener) {
        this.listener = listener;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof ByteBuf buf) scan(buf);
        boolean coalescing = listener.beforeRead();
        try {
            ctx.fireChannelRead(msg);
        } finally {
            listener.afterRead(coalescing);
        }
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        boolean ending = false;
        try {
            listener.onBurstEnd(insideFrame());
            ending = listener.beforeReadCompleteFlush();
        } finally {
            try {
                ctx.fireChannelReadComplete();
            } finally {
                listener.afterReadCompleteFlush(ending);
            }
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        try {
            listener.onInactive();
        } finally {
            ctx.fireChannelInactive();
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        listener.onInactive();
    }

    boolean insideFrame() {
        return remaining > 0 || shift > 0;
    }

    void scan(ByteBuf buf) {
        int index = buf.readerIndex();
        int end = buf.writerIndex();
        while (index < end) {
            if (remaining > 0) {
                int skipped = Math.min(remaining, end - index);
                remaining -= skipped;
                index += skipped;
                continue;
            }
            byte next = buf.getByte(index++);
            length |= (next & 0x7F) << shift;
            if ((next & 0x80) != 0) {
                shift += 7;
                // Velocity's frame decoder rejects longer prefixes; stop tracking rather than guess.
                if (shift > MAX_LENGTH_SHIFT) reset();
                continue;
            }
            remaining = length;
            length = 0;
            shift = 0;
        }
    }

    private void reset() {
        remaining = 0;
        length = 0;
        shift = 0;
    }
}
