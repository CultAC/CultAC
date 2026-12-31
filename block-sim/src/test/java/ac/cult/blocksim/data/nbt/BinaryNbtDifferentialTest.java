package ac.cult.blocksim.data.nbt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BinaryNbtDifferentialTest {
    // Keys sharing one bin of a 128-bin HashMap, enough to treeify that bin once the table reaches 64.
    private static final List<String> SAME_BIN = sameBinKeys(16);

    @Test
    void readsAsTheFrozenReaderForGeneratedAndTruncatedPayloads() {
        var random = new Random(0xb1a2);
        int compared = 0;
        for (int trial = 0; trial < 4_000; trial++) {
            byte[] bytes = payload(random, trial);
            compare(bytes, Long.MAX_VALUE);
            long need = minimumQuota(bytes);
            if (need >= 0) {
                compare(bytes, need);
                if (need > 0) compare(bytes, need - 1);
            }
            compare(Arrays.copyOf(bytes, random.nextInt(bytes.length + 1)), Long.MAX_VALUE);
            byte[] flipped = bytes.clone();
            flipped[random.nextInt(flipped.length)] ^= (byte) (1 << random.nextInt(8));
            compare(flipped, Long.MAX_VALUE);
            compared += 4;
        }
        assertTrue(compared > 10_000);
    }

    private static void compare(byte[] bytes, long quota) {
        NbtValue expected, actual;
        String expectedFailure = null, actualFailure = null;
        try {
            expected = FrozenBinaryNbt.read(bytes, quota);
        } catch (IllegalArgumentException failure) {
            expected = null;
            expectedFailure = failure.getMessage() + " / " + String.valueOf(failure.getCause());
        }
        try {
            actual = BinaryNbt.read(bytes, quota);
        } catch (IllegalArgumentException failure) {
            actual = null;
            actualFailure = failure.getMessage() + " / " + String.valueOf(failure.getCause());
        }
        assertEquals(expectedFailure, actualFailure);
        if (expected == null) return;
        assertEquals(expected, actual);
        assertEquals(expected.hashCode(), actual.hashCode());
        assertEquals(shape(expected), shape(actual));
        assertArrayEquals(BinaryNbt.write(expected), BinaryNbt.write(actual));
    }

    /** Keys in iteration order with every container's class, recursively. */
    private static String shape(NbtValue value) {
        var out = new StringBuilder();
        shape(value, out);
        return out.toString();
    }

    private static void shape(NbtValue value, StringBuilder out) {
        if (value instanceof NbtValue.Compound compound) {
            out.append('{').append(compound.values().getClass().getName()).append(':');
            compound.values().forEach((key, child) -> {
                out.append(key).append('=');
                shape(child, out);
                out.append(',');
            });
            out.append('}');
        } else if (value instanceof NbtValue.Sequence sequence) {
            out.append('[').append(sequence.values().getClass().getName()).append(':');
            for (var child : sequence.values()) {
                shape(child, out);
                out.append(',');
            }
            out.append(']');
        } else {
            out.append(value);
        }
    }

    private static long minimumQuota(byte[] bytes) {
        try {
            FrozenBinaryNbt.read(bytes);
        } catch (IllegalArgumentException failure) {
            return -1;
        }
        long low = 0, high = 1L << 32;
        while (low < high) {
            long middle = (low + high) >>> 1;
            boolean fits;
            try {
                FrozenBinaryNbt.read(bytes, middle);
                fits = true;
            } catch (IllegalArgumentException failure) {
                fits = false;
            }
            if (fits) high = middle;
            else low = middle + 1;
        }
        return low;
    }

    private static byte[] payload(Random random, int trial) {
        try (var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes)) {
            int type = trial % 5 == 1 ? 9 : 10;
            output.writeByte(type);
            value(output, random, type, 0, trial % 50 == 0);
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void value(DataOutputStream output, Random random, int type, int depth, boolean large)
            throws IOException {
        switch (type) {
            case 1 -> output.writeByte(random.nextInt());
            case 2 -> output.writeShort(random.nextInt());
            case 3 -> output.writeInt(random.nextInt(5) - 2);
            case 4 -> output.writeLong(random.nextLong());
            case 5 -> output.writeFloat(random.nextInt(4) == 0 ? -0F : random.nextFloat());
            case 6 -> output.writeDouble(random.nextInt(4) == 0 ? -0D : random.nextDouble());
            case 7, 11, 12 -> {
                int count = random.nextInt(4);
                output.writeInt(count);
                for (int i = 0; i < count; i++) {
                    if (type == 7) output.writeByte(random.nextInt());
                    else if (type == 11) output.writeInt(random.nextInt());
                    else output.writeLong(random.nextLong());
                }
            }
            case 8 -> output.writeUTF(key(random));
            case 9 -> {
                int count = depth > 3 ? 0 : random.nextInt(6) == 0 ? 3 + random.nextInt(6) : random.nextInt(4);
                int elementType = count == 0 && random.nextBoolean() ? 0 : childType(random, depth);
                output.writeByte(elementType);
                output.writeInt(count);
                for (int i = 0; i < count; i++) {
                    if (elementType == 10 && random.nextInt(3) == 0) {
                        // A heterogeneous element, wrapped under the empty key; sometimes a wrapper of a wrapper.
                        output.writeByte(random.nextBoolean() ? 10 : 8);
                        output.writeUTF("");
                        value(output, random, random.nextBoolean() ? 10 : 8, depth + 2, false);
                        output.writeByte(0);
                    } else {
                        value(output, random, elementType, depth + 1, false);
                    }
                }
            }
            case 10 -> {
                int count = large ? 60 + random.nextInt(40) : depth > 3 ? random.nextInt(3) : random.nextInt(14);
                List<String> keys = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    String key = !keys.isEmpty() && random.nextInt(6) == 0
                            ? keys.get(random.nextInt(keys.size()))
                            : large || random.nextInt(3) == 0 ? SAME_BIN.get(random.nextInt(SAME_BIN.size())) + i
                            : key(random);
                    if (large && i % 2 == 0) key = SAME_BIN.get(i / 2 % SAME_BIN.size());
                    keys.add(key);
                    int childType = childType(random, depth);
                    output.writeByte(childType);
                    output.writeUTF(key);
                    value(output, random, childType, depth + 1, false);
                }
                output.writeByte(0);
            }
            default -> throw new IllegalArgumentException(String.valueOf(type));
        }
    }

    private static int childType(Random random, int depth) {
        int type = 1 + random.nextInt(12);
        return depth > 4 && (type == 9 || type == 10) ? 8 : type;
    }

    private static String key(Random random) {
        return switch (random.nextInt(5)) {
            case 0 -> "";
            case 1 -> "minecraft:" + (char) ('a' + random.nextInt(26));
            case 2 -> "k" + random.nextInt(20);
            case 3 -> Map.of(0, "Aa", 1, "BB").get(random.nextInt(2));
            default -> Integer.toString(random.nextInt(1000), 36);
        };
    }

    private static List<String> sameBinKeys(int count) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; keys.size() < count; i++) {
            String key = "s" + i;
            int hash = key.hashCode();
            if (((hash ^ hash >>> 16) & 127) == 5) keys.add(key);
        }
        return keys;
    }
}
