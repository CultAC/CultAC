package ac.cult.cultac.codec;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.DuplicatedByteBuf;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * A {@link ByteBuf#duplicate()} whose reads into a byte array copy through {@link ByteBuf#getLong} and
 * {@link ByteBuf#getByte}. A direct buffer without a memory address answers {@code getBytes} into an array through a
 * fresh NIO view on every call, and the NBT readers make one such call per string.
 */
@SuppressWarnings("deprecation")
final class ArrayReadView extends DuplicatedByteBuf {
    private static final VarHandle BIG_ENDIAN_LONGS =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    private ArrayReadView(ByteBuf buffer) {
        super(buffer);
    }

    /**
     * {@code input.duplicate()} at {@code input}'s own indices. Netty can duplicate a slice onto its root buffer, at the
     * root's indices, so positions read through a plain duplicate are not positions in {@code input}.
     */
    static ByteBuf duplicate(ByteBuf input) {
        ByteBuf duplicate = input.duplicate();
        return duplicate.readerIndex() == input.readerIndex()
                ? duplicate
                : input.slice(0, input.capacity()).setIndex(input.readerIndex(), input.writerIndex());
    }

    /** {@link #duplicate}, reading into byte arrays without an NIO view when its buffer is direct. */
    static ByteBuf of(ByteBuf input) {
        ByteBuf duplicate = duplicate(input);
        if (!(duplicate instanceof DuplicatedByteBuf) || !duplicate.isDirect() || duplicate.hasMemoryAddress())
            return duplicate;
        // Built from a duplicate, it takes that duplicate's buffer, indices and marks.
        return new ArrayReadView(duplicate);
    }

    @Override
    public ByteBuf getBytes(int index, byte[] dst, int dstIndex, int length) {
        checkDstIndex(index, length, dstIndex, dst.length);
        ByteBuf source = unwrap();
        int copied = 0;
        for (; copied + Long.BYTES <= length; copied += Long.BYTES) {
            BIG_ENDIAN_LONGS.set(dst, dstIndex + copied, source.getLong(index + copied));
        }
        for (; copied < length; copied++) dst[dstIndex + copied] = source.getByte(index + copied);
        return this;
    }
}
