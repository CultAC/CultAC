package ac.cult.cultac.utils.latency;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * A block section's 4096 palette codes in a smaller, exact form that any cell is read from directly. The section is
 * split into 64 cubes of 4x4x4 cells. The array starts with a 16-bit header per cube: the cube's entry in the low six
 * bits and the index of its first plane above them. Entries follow: the number of planes in the high half, and in the
 * low half the codes that occur in the cube, ascending, four bits each for a section of four bits and eight bits each,
 * continued in the next entry, for a wider one. A cell's position in that list is spread over the cube's planes, one
 * bit per plane and cell; a cube of more than eight codes has a plane per bit of the code itself and no list.
 *
 * <p>Equal codes give equal arrays, and an array is never written after {@link #pack} returns it.
 */
final class PackedCells {
    private static final int CUBES = 64, HEADERS = CUBES / 4, MAX_LISTED_PLANES = 3;
    private static final int MAX_ENTRIES = 64;
    /** Scratch of {@link #pack}: the entries, the headers, a cube, its codes, the cells of each, then the planes. */
    private static final int HEADERS_AT = MAX_ENTRIES, CUBE_AT = HEADERS_AT + CUBES, CODES_AT = CUBE_AT + 8;

    private static final int CELLS_AT = CODES_AT + 8, PLANES_AT = CELLS_AT + 8;
    static final int SCRATCH_CODES = 4096, SCRATCH_WORDS = PLANES_AT + 512 * 3 / 4;
    /** Bit {@code i} of the index at bit {@code 4 * i}: times a code, that code in the nibbles the index selects. */
    private static final int[] NIBBLES = new int[16];
    /** As {@link #NIBBLES}, for bytes. */
    private static final int[] BYTES = new int[16];

    private static final long LOW_NIBBLES = 0x1111111111111111L, LOW_BYTES = 0x0101010101010101L;
    private static final VarHandle ROWS = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    static {
        for (int bits = 0; bits < 16; bits++) {
            NIBBLES[bits] = bits & 1 | (bits & 2) << 3 | (bits & 4) << 6 | (bits & 8) << 9;
            BYTES[bits] = bits & 1 | (bits & 2) << 7 | (bits & 4) << 14 | (bits & 8) << 21;
        }
    }

    private PackedCells() {}

    /** The code of a cell at {@code y << 8 | z << 4 | x} of a section of {@code bits} bits. */
    static int code(long[] packed, int bits, int index) {
        int cube = index >> 6 & 0x30 | index >> 4 & 0xC | index >> 2 & 3;
        int header = (int) (packed[cube >> 2] >>> (cube << 4)) & 0xFFFF;
        int entry = HEADERS + (header & 63);
        int planes = (int) (packed[entry] >>> 32);
        if (planes == 0) return (int) packed[entry];
        int cell = index >> 4 & 0x30 | index >> 2 & 0xC | index & 3;
        int first = header >>> 6, code = 0;
        for (int plane = 0; plane < planes; plane++) code |= (int) (packed[first + plane] >>> cell & 1) << plane;
        if (planes > MAX_LISTED_PLANES) return code;
        return bits == 4
                ? (int) packed[entry] >>> (code << 2) & 15
                : (int) packed[entry + (code >> 2)] >>> ((code & 3) << 3) & 255;
    }

    /**
     * {@code words}, which hold 4096 codes of {@code bits} bits from four to eight, in packed form; null when that is
     * not at least a quarter smaller or a word has a bit set outside its codes. {@code codes} and {@code scratch} are
     * the caller's, of at least {@link #SCRATCH_CODES} and {@link #SCRATCH_WORDS} elements of any value.
     */
    static long[] pack(long[] words, int bits, byte[] codes, long[] scratch) {
        boolean narrow = bits == 4;
        if (!narrow && !readCodes(words, bits, codes)) return null;
        int limit = words.length * 3 / 4, perEntry = narrow ? 8 : 4, codeBits = narrow ? 4 : 8;
        int entryCount = 0, planeCount = 0;
        for (int cube = 0; cube < CUBES; cube++) {
            if (narrow) readCube(words, cube, scratch);
            else readCube(codes, cube, scratch);
            int distinct = listCodes(narrow, scratch);
            int width = distinct == 1 ? 0 : distinct == 2 ? 1 : distinct <= 4 ? 2 : distinct <= 8 ? 3 : bits;
            boolean listed = width <= MAX_LISTED_PLANES;
            long entry = (long) width << 32, second = 0;
            if (listed) {
                for (int position = 0; position < distinct; position++) {
                    long code = scratch[CODES_AT + position];
                    if (position < perEntry) entry |= code << position * codeBits;
                    else second |= code << (position - perEntry) * codeBits;
                }
            }
            boolean continued = listed && distinct > perEntry;
            int found = 0;
            while (found < entryCount
                    && (scratch[found] != entry
                            || continued && (found + 1 == entryCount || scratch[found + 1] != second))) found++;
            if (found == entryCount) {
                if (entryCount + (continued ? 2 : 1) > MAX_ENTRIES) return null;
                scratch[entryCount++] = entry;
                if (continued) scratch[entryCount++] = second;
            }
            if (HEADERS + entryCount + planeCount + width > limit) return null;
            scratch[HEADERS_AT + cube] = planeCount << 6 | found;
            for (int plane = 0; plane < width; plane++) {
                long cells = 0;
                if (listed) {
                    for (int position = 1 << plane; position < distinct; position++)
                        if ((position >> plane & 1) != 0) cells |= scratch[CELLS_AT + position];
                } else cells = narrow ? nibbleBit(scratch, plane) : byteBit(scratch, plane);
                scratch[PLANES_AT + planeCount++] = cells;
            }
        }
        int firstPlane = HEADERS + entryCount;
        long[] packed = new long[firstPlane + planeCount];
        for (int cube = 0; cube < CUBES; cube++)
            packed[cube >> 2] |= (scratch[HEADERS_AT + cube] + (firstPlane << 6)) << (cube << 4);
        System.arraycopy(scratch, 0, packed, HEADERS, entryCount);
        System.arraycopy(scratch, PLANES_AT, packed, firstPlane, planeCount);
        return packed;
    }

    /** The cube's codes in cell order, four bits each, a layer of 16 cells a long. */
    private static void readCube(long[] words, int cube, long[] scratch) {
        int corner = (cube & 0x30) << 2 | cube & 0xC, shift = (cube & 3) << 4;
        for (int y = 0; y < 4; y++) {
            int row = corner + (y << 4);
            scratch[CUBE_AT + y] = words[row] >>> shift & 0xFFFF
                    | (words[row + 1] >>> shift & 0xFFFF) << 16
                    | (words[row + 2] >>> shift & 0xFFFF) << 32
                    | (words[row + 3] >>> shift) << 48;
        }
    }

    /** The cube's codes in cell order, eight bits each, two rows of four cells a long. */
    private static void readCube(byte[] codes, int cube, long[] scratch) {
        int corner = (cube & 0x30) << 6 | (cube & 0xC) << 4 | (cube & 3) << 2;
        for (int half = 0; half < 8; half++) {
            int row = corner + (half >> 1 << 8) + ((half & 1) << 5);
            scratch[CUBE_AT + half] =
                    (int) ROWS.get(codes, row) & 0xFFFFFFFFL | (long) (int) ROWS.get(codes, row + 16) << 32;
        }
    }

    /**
     * Lists the cube's codes, ascending, each with the cells that hold it, and returns how many there are; nine, with
     * the list unfinished, when there are more than eight.
     */
    private static int listCodes(boolean narrow, long[] scratch) {
        int count = 0;
        for (long left = -1L; left != 0; count++) {
            if (count == 8) return 9;
            int cell = Long.numberOfTrailingZeros(left);
            int code = narrow
                    ? (int) (scratch[CUBE_AT + (cell >> 4)] >>> (cell << 2)) & 15
                    : (int) (scratch[CUBE_AT + (cell >> 3)] >>> (cell << 3)) & 255;
            long cells = narrow ? nibblesEqual(scratch, code) : bytesEqual(scratch, code);
            left &= ~cells;
            int at = count;
            for (; at > 0 && scratch[CODES_AT + at - 1] > code; at--) {
                scratch[CODES_AT + at] = scratch[CODES_AT + at - 1];
                scratch[CELLS_AT + at] = scratch[CELLS_AT + at - 1];
            }
            scratch[CODES_AT + at] = code;
            scratch[CELLS_AT + at] = cells;
        }
        return count;
    }

    private static long nibblesEqual(long[] scratch, int code) {
        long cells = 0;
        for (int i = 0; i < 4; i++) {
            long other = scratch[CUBE_AT + i] ^ code * LOW_NIBBLES;
            cells |= nibbleCells(~(other | other >>> 1 | other >>> 2 | other >>> 3) & LOW_NIBBLES) << (i << 4);
        }
        return cells;
    }

    private static long nibbleBit(long[] scratch, int bit) {
        long cells = 0;
        for (int i = 0; i < 4; i++) cells |= nibbleCells(scratch[CUBE_AT + i] >>> bit & LOW_NIBBLES) << (i << 4);
        return cells;
    }

    /** Bits 0, 4, 8 and so on of {@code low}, which holds no other, next to each other. */
    private static long nibbleCells(long low) {
        long rows = (low | low >>> 3 | low >>> 6 | low >>> 9) & 0x000F000F000F000FL;
        return (rows | rows >>> 12 | rows >>> 24 | rows >>> 36) & 0xFFFF;
    }

    private static long bytesEqual(long[] scratch, int code) {
        long cells = 0;
        for (int i = 0; i < 8; i++) {
            long other = scratch[CUBE_AT + i] ^ code * LOW_BYTES;
            long differs = (other & ~(LOW_BYTES << 7)) + ~(LOW_BYTES << 7) | other;
            cells |= byteCells(~differs >>> 7 & LOW_BYTES) << (i << 3);
        }
        return cells;
    }

    private static long byteBit(long[] scratch, int bit) {
        long cells = 0;
        for (int i = 0; i < 8; i++) cells |= byteCells(scratch[CUBE_AT + i] >>> bit & LOW_BYTES) << (i << 3);
        return cells;
    }

    /** Bits 0, 8, 16 and so on of {@code low}, which holds no other, next to each other. */
    private static long byteCells(long low) {
        return low * 0x0102040810204080L >>> 56;
    }

    /** Whether every cell holds the same code. */
    static boolean uniform(long[] packed) {
        long first = packed[0] & 0xFFFF;
        if (packed[HEADERS + (int) (first & 63)] >>> 32 != 0) return false;
        for (int i = 0; i < HEADERS; i++) if (packed[i] != first * 0x0001000100010001L) return false;
        return true;
    }

    /** The cells' codes by index; false when a word has a bit set outside its codes. */
    private static boolean readCodes(long[] words, int bits, byte[] codes) {
        int perWord = 64 / bits, index = 0;
        int mask = (1 << bits) - 1;
        for (long word : words) {
            for (int slot = 0; slot < perWord && index < 4096; slot++, word >>>= bits)
                codes[index++] = (byte) (word & mask);
            if (word != 0) return false;
        }
        return true;
    }

    /**
     * Writes the words {@code packed} was made from into {@code words} from index zero. {@code codes} is the caller's
     * scratch of at least {@link #SCRATCH_CODES} elements of any value, unused for four bits.
     */
    static void unpack(long[] packed, int bits, long[] words, byte[] codes) {
        if (bits == 4) unpackNibbles(packed, words);
        else unpackWide(packed, bits, words, codes);
    }

    private static void unpackNibbles(long[] packed, long[] words) {
        Arrays.fill(words, 0, 256, 0);
        for (int cube = 0; cube < CUBES; cube++) {
            int header = (int) (packed[cube >> 2] >>> (cube << 4)) & 0xFFFF;
            long entry = packed[HEADERS + (header & 63)];
            int planes = (int) (entry >>> 32), codes = (int) entry, first = header >>> 6;
            int corner = (cube & 0x30) << 2 | cube & 0xC, shift = (cube & 3) << 4;
            if (planes == 0) {
                if (codes != 0) put(words, corner, shift, -1L, codes);
            } else if (planes > MAX_LISTED_PLANES) {
                for (int plane = 0; plane < planes; plane++)
                    put(words, corner, shift, packed[first + plane], 1 << plane);
            } else {
                long low = packed[first], middle = planes > 1 ? packed[first + 1] : 0;
                long high = planes > 2 ? packed[first + 2] : 0;
                for (int position = 0; position < 1 << planes; position++) {
                    int code = codes >>> (position << 2) & 15;
                    if (code == 0) continue;
                    long cells = ((position & 1) != 0 ? low : ~low)
                            & ((position & 2) != 0 ? middle : ~middle)
                            & ((position & 4) != 0 ? high : ~high);
                    if (cells != 0) put(words, corner, shift, cells, code);
                }
            }
        }
    }

    /** Adds {@code code} at the cells of a cube that {@code cells} selects; those bits are zero before. */
    private static void put(long[] words, int corner, int shift, long cells, int code) {
        for (int y = 0; y < 4; y++) {
            int layer = corner + (y << 4);
            for (int z = 0; z < 4; z++, cells >>>= 4)
                words[layer + z] |= (NIBBLES[(int) cells & 15] * (long) code) << shift;
        }
    }

    private static void unpackWide(long[] packed, int bits, long[] words, byte[] codes) {
        Arrays.fill(codes, 0, 4096, (byte) 0);
        for (int cube = 0; cube < CUBES; cube++) {
            int header = (int) (packed[cube >> 2] >>> (cube << 4)) & 0xFFFF;
            int entry = HEADERS + (header & 63), first = header >>> 6;
            int planes = (int) (packed[entry] >>> 32);
            int corner = (cube & 0x30) << 6 | (cube & 0xC) << 4 | (cube & 3) << 2;
            if (planes > MAX_LISTED_PLANES) {
                for (int plane = 0; plane < planes; plane++) put(codes, corner, packed[first + plane], 1 << plane);
                continue;
            }
            long low = planes > 0 ? packed[first] : 0, middle = planes > 1 ? packed[first + 1] : 0;
            long high = planes > 2 ? packed[first + 2] : 0;
            for (int position = 0; position < 1 << planes; position++) {
                int code = (int) packed[entry + (position >> 2)] >>> ((position & 3) << 3) & 255;
                if (code == 0) continue;
                long cells = ((position & 1) != 0 ? low : ~low)
                        & ((position & 2) != 0 ? middle : ~middle)
                        & ((position & 4) != 0 ? high : ~high);
                if (cells != 0) put(codes, corner, cells, code);
            }
        }
        int perWord = 64 / bits;
        for (int word = 0, index = 0; index < 4096; word++) {
            long value = 0;
            int end = Math.min(perWord, 4096 - index) * bits;
            for (int shift = 0; shift < end; shift += bits) value |= (codes[index++] & 255L) << shift;
            words[word] = value;
        }
    }

    private static void put(byte[] codes, int corner, long cells, int code) {
        for (int row = 0; row < 16; row++, cells >>>= 4) {
            int selected = (int) cells & 15;
            if (selected == 0) continue;
            int at = corner + (row >> 2 << 8) + ((row & 3) << 4);
            ROWS.set(codes, at, (int) ROWS.get(codes, at) | BYTES[selected] * code);
        }
    }
}
