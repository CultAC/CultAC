package ac.cult.cultac.platform.geyser;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.ByteToMessageDecoder;
import java.lang.reflect.Field;
import java.util.function.Consumer;

/**
 * Reports where the server's bursts end on Geyser's downstream connection, just after Geyser's frame decoder: each
 * read that the decoder finished is a burst end, partial when the decoder still holds the start of a frame.
 */
final class GeyserTickObserver extends ChannelInboundHandlerAdapter {
    static final String NAME = "cult-backend-ticks";
    private static final Field CUMULATION = cumulation();

    private final Consumer<Boolean> burstEnd;
    private final ChannelHandlerContext sizer;

    GeyserTickObserver(ChannelHandlerContext sizer, Consumer<Boolean> burstEnd) {
        this.sizer = sizer;
        this.burstEnd = burstEnd;
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        try {
            burstEnd.accept(insideFrame());
        } finally {
            ctx.fireChannelReadComplete();
        }
    }

    private boolean insideFrame() {
        if (CUMULATION == null || !(sizer.handler() instanceof ByteToMessageDecoder decoder)) return false;
        try {
            return CUMULATION.get(decoder) instanceof ByteBuf pending && pending.isReadable();
        } catch (IllegalAccessException unreadable) {
            return false;
        }
    }

    private static Field cumulation() {
        try {
            Field field = ByteToMessageDecoder.class.getDeclaredField("cumulation");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException | RuntimeException absent) {
            return null;
        }
    }
}
