package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.blocksim.engine.BlockSimClientVersion;
import org.junit.jupiter.api.Test;

/** {@link BlockSimClientVersion#of} resolves, and rejects, every protocol as a walk over {@code values()} does. */
class BlockSimClientVersionOfTest {
    private static Object walk(int protocol) {
        for (var version : BlockSimClientVersion.values()) if (version.protocol() == protocol) return version;
        return new IllegalArgumentException("Unsupported client action protocol " + protocol).getMessage();
    }

    private static Object resolve(int protocol) {
        try {
            return BlockSimClientVersion.of(protocol);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    @Test
    void resolvesAsTheWalk() {
        // Release numbers, then each version's own number and its neighbours: a pre-release's lies far above them.
        var protocols = new java.util.TreeSet<Integer>();
        for (int protocol = -2; protocol < 1200; protocol++) protocols.add(protocol);
        for (var version : BlockSimClientVersion.values())
            for (int offset = -1; offset <= 1; offset++) protocols.add(version.protocol() + offset);
        int resolved = 0;
        for (int protocol : protocols) {
            Object expected = walk(protocol);
            Object actual = resolve(protocol);
            if (expected instanceof BlockSimClientVersion) {
                assertSame(expected, actual, "protocol " + protocol);
                resolved++;
            } else assertEquals(expected, actual, "protocol " + protocol);
        }
        assertEquals(BlockSimClientVersion.values().length, resolved);
    }
}
