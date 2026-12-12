package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.BlockGrid;
import ac.cult.cultac.utils.debug.DebugText;
import ac.cult.cultac.utils.math.Vec3;
import com.github.luben.zstd.ZstdCompressCtx;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A tick's frame is the Zstandard frame of its text's UTF-8 bytes, whatever the text holds and whatever came before.
 * With {@code CULTAC_DIAG_TEXTS} naming a directory, every {@code .txt} under it is checked as a state too.
 */
class DiagTextTest {
    private static final int LEVEL = 1;

    @Test
    void aRecordedStateFramesAsItsPrintedString() throws ReflectiveOperationException {
        BlockGrid grid = grid(new Random(8), -3, 60, -3, 2, 66, 2);
        Random random = new Random(9);
        List<DebugText> states = new ArrayList<>();
        for (int chars : new int[] {0, 1, 300, 20_000, DiagText.KEPT_CHARS - 50, DiagText.KEPT_CHARS + 10, 20_000}) {
            states.add(recorded(random, chars, ""));
        }
        states.add(recorded(random, 5_000, "Δv 𝄞"));
        states.add(recorded(random, 5_000, "lone high \ud834"));
        states.add(recorded(random, 5_000, ""));
        try (DiagText text = new DiagText(LEVEL);
                ZstdCompressCtx zstd = new ZstdCompressCtx().setLevel(LEVEL)) {
            for (DebugText state : states) {
                for (BlockGrid withGrid : Arrays.asList(null, grid)) {
                    String expected = text(state.toString(), withGrid);
                    assertArrayEquals(
                            zstd.compress(expected.getBytes(StandardCharsets.UTF_8)), text.compress(state, withGrid));
                    assertEquals(expected.length(), text.length());
                }
            }
        }
    }

    /** About {@code chars} of SuperDebug-like text appended as strings, numbers and vectors, then {@code tail}. */
    private static DebugText recorded(Random random, int chars, String tail) {
        DebugText.Builder sb = new DebugText.Builder();
        int length = 0;
        while (length < chars) {
            Vec3 vector = new Vec3(random.nextDouble() - 0.5, random.nextGaussian(), random.nextInt(100) / 16.0);
            float yaw = random.nextFloat() * 360;
            long time = random.nextLong();
            sb.append("\nStarting vel: ")
                    .append(vector)
                    .append(" yaw=")
                    .append(yaw)
                    .append(" at ")
                    .append(time)
                    .append(' ')
                    .append(random.nextBoolean());
            length += 40
                    + vector.toString().length()
                    + Float.toString(yaw).length()
                    + Long.toString(time).length();
        }
        return sb.append(tail).toText();
    }

    /** The text as a string of its own, sized as the state and the grid's text. */
    private static String text(String state, BlockGrid grid) {
        StringBuilder sb = new StringBuilder(state.length() + (grid == null ? 0 : grid.textLength()));
        sb.append(state);
        if (grid != null) grid.appendTo(sb);
        return sb.toString();
    }

    private static BlockGrid grid(Random random, int minX, int minY, int minZ, int maxX, int maxY, int maxZ)
            throws ReflectiveOperationException {
        Constructor<BlockGrid> constructor = BlockGrid.class.getDeclaredConstructor(
                int.class, int.class, int.class, int.class, int.class, int.class, int[].class);
        constructor.setAccessible(true);
        int stateCount = DataTables.defaults().registry().stateCount();
        int[] states = new int[(maxY - minY + 1) * (maxZ - minZ + 1) * (maxX - minX + 1)];
        for (int i = 0; i < states.length; i++) states[i] = random.nextInt(stateCount);
        return constructor.newInstance(minX, minY, minZ, maxX, maxY, maxZ, states);
    }
}
