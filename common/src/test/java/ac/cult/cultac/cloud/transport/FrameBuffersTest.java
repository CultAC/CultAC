package ac.cult.cultac.cloud.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FrameBuffersTest {
    private final FrameBuffers frames = new FrameBuffers();

    @Test
    void anArrayGivenBackIsTakenAgainOnce() {
        byte[] array = frames.take(3000);
        frames.give(array);
        Map<byte[], Boolean> taken = new IdentityHashMap<>();
        List<byte[]> held = new ArrayList<>();
        for (int i = 0; i < FrameBuffers.KEPT_BYTES / 4096 + 1; i++) {
            byte[] next = frames.take(2049);
            assertEquals(null, taken.put(next, true));
            held.add(next);
        }
        assertSame(array, held.get(0));
        held.forEach(frames::give);
    }

    @Test
    void poolsShareNoArrays() {
        byte[] array = frames.take(600);
        frames.give(array);
        assertNotSame(array, new FrameBuffers().take(600));
        assertSame(array, frames.take(600));
    }
}
