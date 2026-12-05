package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ProtocolVersionTest {
    @Test
    void bothNumbersOf26_4ResolveToIt() {
        assertSame(ProtocolVersion.V26_4, ProtocolVersion.of(778));
        assertSame(ProtocolVersion.V26_4, ProtocolVersion.of(ProtocolVersion.V26_4_SECOND_PROTOCOL));
        assertEquals(778, ProtocolVersion.canonical(ProtocolVersion.V26_4_SECOND_PROTOCOL));
    }

    @Test
    void noNumberBeside26_4sTwoResolves() {
        for (int offset : new int[] {-2, -1, 1}) {
            int other = ProtocolVersion.V26_4_SECOND_PROTOCOL + offset;
            assertEquals(other, ProtocolVersion.canonical(other));
            assertThrows(ProtocolResolutionException.class, () -> ProtocolVersion.of(other));
        }
        assertThrows(ProtocolResolutionException.class, () -> ProtocolVersion.of(779));
    }

    @Test
    void everyVersionKeepsItsOwnNumber() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            assertEquals(version.protocol(), ProtocolVersion.canonical(version.protocol()));
            assertSame(version, ProtocolVersion.of(version.protocol()));
        }
    }
}
