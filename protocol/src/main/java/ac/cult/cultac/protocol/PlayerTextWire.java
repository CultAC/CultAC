package ac.cult.cultac.protocol;

import ac.cult.cultac.protocol.wire.NbtSkipper;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;

/**
 * The reads and cuts every player text walk shares: network NBT, strings and counts, each value sent empty or absent,
 * and the cuts of one walk applied to its input.
 */
public final class PlayerTextWire {
    /** Vanilla's limit on NBT nesting: no NBT a client accepts is too deep to walk. */
    public static final int MAX_NBT_DEPTH = 512;
    /** The values and cuts one packet's walk may take; past it, the packet does not read. */
    public static final int MAX_WORK = 65536;

    private static final byte[] EMPTY_TEXT = {8, 0, 0};
    private static final byte[] EMPTY_COMPOUND = {10, 0};
    private static final byte[] ABSENT = {0};
    private static final byte[] EMPTY_STRING = {0};

    private PlayerTextWire() {}

    /** A text component in network NBT, sent as an empty text. */
    public static void text(ByteBuf input, PlayerTextCodec.Cuts cuts) {
        int start = input.readerIndex();
        nbt(input);
        cuts.cut(start, input.readerIndex(), EMPTY_TEXT);
    }

    /** Data in network NBT, sent as an empty compound. */
    public static void compound(ByteBuf input, PlayerTextCodec.Cuts cuts) {
        int start = input.readerIndex();
        nbt(input);
        cuts.cut(start, input.readerIndex(), EMPTY_COMPOUND);
    }

    /** Network NBT that may be absent, sent absent. */
    public static void absent(ByteBuf input, PlayerTextCodec.Cuts cuts) {
        int start = input.readerIndex();
        int type = input.readUnsignedByte();
        if (type == 0) return;
        NbtSkipper.skipPayload(input, type, 0, MAX_NBT_DEPTH);
        cuts.cut(start, input.readerIndex(), ABSENT);
    }

    /** A string, sent empty. */
    public static void emptyString(ByteBuf input, PlayerTextCodec.Cuts cuts) {
        int start = input.readerIndex();
        string(input);
        cuts.cut(start, input.readerIndex(), EMPTY_STRING);
    }

    /** One network NBT value that must be present. */
    public static void nbt(ByteBuf input) {
        int type = input.readUnsignedByte();
        if (type == 0) throw new MalformedPacketException("Required NBT is absent");
        NbtSkipper.skipPayload(input, type, 0, MAX_NBT_DEPTH);
    }

    /** Network NBT that may be absent. */
    public static void optionalNbt(ByteBuf input) {
        NbtSkipper.skip(input, MAX_NBT_DEPTH);
    }

    public static void string(ByteBuf input) {
        input.skipBytes(Wire.readLength(input, input.readableBytes()));
    }

    /** A count of values that each take at least a byte, each charged to the walk. */
    public static int count(ByteBuf input, PlayerTextCodec.Cuts cuts) {
        int count = Wire.readLength(input, input.readableBytes());
        cuts.work(count);
        return count;
    }

    /** {@code spent} after {@code units} more, or a throw past {@link #MAX_WORK}. */
    public static int charge(int spent, int units) {
        int total = spent + units;
        if (units < 0 || total > MAX_WORK) {
            throw new PacketResourceLimitException("Player text walk exceeds its work budget");
        }
        return total;
    }

    /** The cuts of one walk, none overlapping, applied to the input they were found in. */
    public static final class Edits {
        private static final int INITIAL_CAPACITY = 4;
        private static final int MAX_RETAINED_CAPACITY = 128;

        private int[] starts = new int[INITIAL_CAPACITY];
        private int[] ends = new int[INITIAL_CAPACITY];
        private byte[][] replacements = new byte[INITIAL_CAPACITY][];
        private int count;
        private int delta;
        private boolean ordered = true;

        public void add(int start, int end, byte[] replacement) {
            int index = count;
            if (index == starts.length) {
                int grown = starts.length << 1;
                starts = Arrays.copyOf(starts, grown);
                ends = Arrays.copyOf(ends, grown);
                replacements = Arrays.copyOf(replacements, grown);
            }
            if (index > 0 && (start < starts[index - 1] || start < ends[index - 1])) {
                ordered = false;
            }
            starts[index] = start;
            ends[index] = end;
            replacements[index] = replacement;
            delta += replacement.length - (end - start);
            count = index + 1;
        }

        public boolean isEmpty() {
            return count == 0;
        }

        /** Clears recorded cuts while keeping small backing arrays for reuse. */
        public void reset() {
            if (starts.length > MAX_RETAINED_CAPACITY) {
                starts = new int[INITIAL_CAPACITY];
                ends = new int[INITIAL_CAPACITY];
                replacements = new byte[INITIAL_CAPACITY][];
            } else {
                Arrays.fill(replacements, 0, count, null);
            }
            count = 0;
            delta = 0;
            ordered = true;
        }

        /** The input's bytes from {@code start} to {@code end}, with every cut made. */
        public byte[] apply(ByteBuf input, int start, int end) {
            if (count == 0) {
                int length = end - start;
                byte[] out = new byte[length];
                input.getBytes(start, out, 0, length);
                return out;
            }
            int outLength;
            if (ordered && starts[0] >= start && ends[count - 1] <= end) {
                outLength = (end - start) + delta;
            } else {
                if (!ordered) {
                    sort();
                }
                outLength = computeLength(start, end);
                ordered = true;
            }
            byte[] out = new byte[outLength];
            int at = start;
            int pos = 0;
            for (int i = 0; i < count; i++) {
                int gap = starts[i] - at;
                if (gap > 0) {
                    input.getBytes(at, out, pos, gap);
                    pos += gap;
                }
                byte[] replacement = replacements[i];
                if (replacement.length > 0) {
                    System.arraycopy(replacement, 0, out, pos, replacement.length);
                    pos += replacement.length;
                }
                at = ends[i];
            }
            int tail = end - at;
            if (tail > 0) {
                input.getBytes(at, out, pos, tail);
            }
            return out;
        }

        private int computeLength(int start, int end) {
            int outLength = 0;
            int at = start;
            for (int i = 0; i < count; i++) {
                int gap = starts[i] - at;
                if (gap < 0) {
                    throw new IndexOutOfBoundsException("Overlapping or out-of-range edit at " + starts[i]);
                }
                outLength += gap + replacements[i].length;
                at = ends[i];
            }
            int tail = end - at;
            if (tail < 0) {
                throw new IndexOutOfBoundsException("Edit end " + at + " exceeds range end " + end);
            }
            return outLength + tail;
        }

        private void sort() {
            int limit = count << 4;
            int shifts = 0;
            for (int i = 1; i < count; i++) {
                int s = starts[i];
                if (s >= starts[i - 1]) {
                    continue;
                }
                int e = ends[i];
                byte[] r = replacements[i];
                int j = i - 1;
                do {
                    starts[j + 1] = starts[j];
                    ends[j + 1] = ends[j];
                    replacements[j + 1] = replacements[j];
                    j--;
                    shifts++;
                } while (j >= 0 && starts[j] > s);
                starts[j + 1] = s;
                ends[j + 1] = e;
                replacements[j + 1] = r;
                if (shifts > limit) {
                    mergeSort(0, count, new int[count], new int[count], new byte[count][]);
                    return;
                }
            }
        }

        private void mergeSort(int lo, int hi, int[] tmpStarts, int[] tmpEnds, byte[][] tmpReplacements) {
            int len = hi - lo;
            if (len <= 1) {
                return;
            }
            int mid = (lo + hi) >>> 1;
            mergeSort(lo, mid, tmpStarts, tmpEnds, tmpReplacements);
            mergeSort(mid, hi, tmpStarts, tmpEnds, tmpReplacements);
            if (starts[mid - 1] <= starts[mid]) {
                return;
            }
            int i = lo;
            int j = mid;
            int k = lo;
            while (i < mid && j < hi) {
                // <= preserves the relative order of equal starts.
                if (starts[i] <= starts[j]) {
                    tmpStarts[k] = starts[i];
                    tmpEnds[k] = ends[i];
                    tmpReplacements[k] = replacements[i];
                    i++;
                } else {
                    tmpStarts[k] = starts[j];
                    tmpEnds[k] = ends[j];
                    tmpReplacements[k] = replacements[j];
                    j++;
                }
                k++;
            }
            while (i < mid) {
                tmpStarts[k] = starts[i];
                tmpEnds[k] = ends[i];
                tmpReplacements[k] = replacements[i];
                i++;
                k++;
            }
            int copied = k - lo;
            System.arraycopy(tmpStarts, lo, starts, lo, copied);
            System.arraycopy(tmpEnds, lo, ends, lo, copied);
            System.arraycopy(tmpReplacements, lo, replacements, lo, copied);
        }
    }
}
