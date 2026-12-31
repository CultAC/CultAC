package ac.cult.cultac.player;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ForeignPingsTest {

    @Test
    void emptyOperationsDoNotRequireAllocation() {
        var pings = new ForeignPings();
        assertEquals(false, pings.contains(-1));
        pings.remove(-1);
        pings.add(-1);
        assertEquals(true, pings.contains(-1));
        pings.remove(-1);
        assertEquals(false, pings.contains(-1));
    }

    @Test
    void evictionForgetsOnlyTheOldestCopy() {
        var pings = new ForeignPings();
        pings.add(-40_000);
        pings.add(-40_000);
        for (int i = 0; i < ForeignPings.CAPACITY - 2; i++) pings.add(-50_000 - i);
        pings.add(-60_000);
        assertEquals(true, pings.contains(-40_000));
        pings.add(-60_001);
        assertEquals(false, pings.contains(-40_000));
        pings.remove(-50_000);
        assertEquals(false, pings.contains(-50_000));
        assertEquals(true, pings.contains(-50_001));
    }
}
