package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.ByteBuffer;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ArrayReadViewTest {
    @Test
    void readsLikeADuplicateOfADirectBufferWithoutAnAddress() {
        var random = new SplittableRandom(0xA77AL);
        byte[] content = new byte[256];
        random.nextBytes(content);
        ByteBuf input = Unpooled.wrappedBuffer(
                ByteBuffer.allocateDirect(content.length).put(content).flip().asReadOnlyBuffer());
        assertFalse(input.hasArray() || input.hasMemoryAddress());
        input.readerIndex(5).writerIndex(200).markReaderIndex().markWriterIndex();
        input.readerIndex(9).writerIndex(180);

        ByteBuf expected = input.duplicate();
        ByteBuf actual = ArrayReadView.of(input);
        assertInstanceOf(ArrayReadView.class, actual);
        for (int round = 0; round < 2000; round++) {
            int length = random.nextInt(41);
            int index = random.nextInt(content.length - length + 1);
            int dstIndex = random.nextInt(8);
            byte[] expectedBytes = new byte[dstIndex + length + random.nextInt(8)];
            byte[] actualBytes = new byte[expectedBytes.length];
            expected.getBytes(index, expectedBytes, dstIndex, length);
            actual.getBytes(index, actualBytes, dstIndex, length);
            assertArrayEquals(expectedBytes, actualBytes, "index " + index + ", length " + length);
        }

        Exception expectedFailure =
                assertThrows(IndexOutOfBoundsException.class, () -> expected.getBytes(250, new byte[16], 0, 11));
        Exception actualFailure =
                assertThrows(IndexOutOfBoundsException.class, () -> actual.getBytes(250, new byte[16], 0, 11));
        assertEquals(expectedFailure.getClass(), actualFailure.getClass());
        assertEquals(expectedFailure.getMessage(), actualFailure.getMessage());

        for (ByteBuf view : new ByteBuf[] {input, expected, actual}) {
            assertEquals(9, view.readerIndex());
            assertEquals(180, view.writerIndex());
        }
        assertEquals(expected.resetReaderIndex().readerIndex(), actual.resetReaderIndex().readerIndex());
        assertEquals(expected.resetWriterIndex().writerIndex(), actual.resetWriterIndex().writerIndex());
        assertEquals(5, input.resetReaderIndex().readerIndex());
        assertEquals(200, input.resetWriterIndex().writerIndex());
    }
}
