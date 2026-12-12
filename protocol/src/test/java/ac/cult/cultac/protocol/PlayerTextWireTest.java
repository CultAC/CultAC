package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.PlayerTextWire.Edits;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PlayerTextWireTest {
    @Test
    void editsApplySortedUnsortedEmptyAdjacentAndSubRange() {
        ByteBuf input = Unpooled.wrappedBuffer("0123456789abcdefghij".getBytes(StandardCharsets.US_ASCII));
        try {
            Edits edits = new Edits();
            assertTrue(edits.isEmpty());
            assertArrayEquals("234567".getBytes(StandardCharsets.US_ASCII), edits.apply(input, 2, 8));

            // Sorted, adjacent, zero-length removal, and zero-length insertion in a sub-range.
            edits.add(3, 5, "XY".getBytes(StandardCharsets.US_ASCII));
            edits.add(5, 7, new byte[0]);
            edits.add(9, 9, "!".getBytes(StandardCharsets.US_ASCII));
            assertFalse(edits.isEmpty());
            byte[] expected = "2XY78!9".getBytes(StandardCharsets.US_ASCII);
            assertArrayEquals(expected, edits.apply(input, 2, 10));
            // Applying twice without reset keeps the same result.
            assertArrayEquals(expected, edits.apply(input, 2, 10));

            // Unsorted edits (component body cut before count cut) match sorted order.
            edits.reset();
            assertTrue(edits.isEmpty());
            edits.add(8, 10, "Q".getBytes(StandardCharsets.US_ASCII));
            edits.add(2, 4, "AB".getBytes(StandardCharsets.US_ASCII));
            edits.add(5, 5, "Z".getBytes(StandardCharsets.US_ASCII));
            assertArrayEquals("01AB4Z567Q".getBytes(StandardCharsets.US_ASCII), edits.apply(input, 0, 10));

            // Equal starts keep insertion order (stable sort).
            edits.reset();
            edits.add(5, 5, "B".getBytes(StandardCharsets.US_ASCII));
            edits.add(2, 2, "1".getBytes(StandardCharsets.US_ASCII));
            edits.add(2, 2, "2".getBytes(StandardCharsets.US_ASCII));
            edits.add(2, 2, "3".getBytes(StandardCharsets.US_ASCII));
            assertArrayEquals("01123234B5".getBytes(StandardCharsets.US_ASCII), edits.apply(input, 0, 6));
        } finally {
            input.release();
        }
    }

    @Test
    void editsMergeSortFallbackPreservesOrderAndResetReusesCleanly() {
        int count = 200;
        byte[] raw = new byte[count * 2];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) i;
        ByteBuf input = Unpooled.wrappedBuffer(raw);
        try {
            Edits edits = new Edits();
            // Reverse order triggers the merge-sort fallback and grows past MAX_RETAINED_CAPACITY.
            for (int i = count - 1; i >= 0; i--) {
                edits.add(i * 2, i * 2 + 1, new byte[] {(byte) (i ^ 0x55)});
            }
            byte[] out = edits.apply(input, 0, raw.length);
            byte[] expected = new byte[raw.length];
            for (int i = 0; i < count; i++) {
                expected[i * 2] = (byte) (i ^ 0x55);
                expected[i * 2 + 1] = raw[i * 2 + 1];
            }
            assertArrayEquals(expected, out);

            // Reset after large growth shrinks and cleanly handles a fresh packet.
            edits.reset();
            assertTrue(edits.isEmpty());
            edits.add(1, 3, new byte[] {42});
            assertArrayEquals(new byte[] {0, 42, 3, 4}, edits.apply(input, 0, 5));
        } finally {
            input.release();
        }
    }

    @Test
    void editsRejectOverlappingAndOutOfRangeCuts() {
        ByteBuf input = Unpooled.wrappedBuffer("0123456789".getBytes(StandardCharsets.US_ASCII));
        try {
            Edits overlapping = new Edits();
            overlapping.add(2, 6, new byte[] {'a'});
            overlapping.add(4, 8, new byte[] {'b'});
            assertThrows(IndexOutOfBoundsException.class, () -> overlapping.apply(input, 0, 10));

            Edits beforeStart = new Edits();
            beforeStart.add(1, 3, new byte[] {'a'});
            assertThrows(IndexOutOfBoundsException.class, () -> beforeStart.apply(input, 2, 10));

            Edits pastEnd = new Edits();
            pastEnd.add(5, 9, new byte[] {'a'});
            assertThrows(IndexOutOfBoundsException.class, () -> pastEnd.apply(input, 0, 8));
        } finally {
            input.release();
        }
    }
}
