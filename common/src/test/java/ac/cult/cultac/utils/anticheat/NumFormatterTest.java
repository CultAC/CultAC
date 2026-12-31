package ac.cult.cultac.utils.anticheat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class NumFormatterTest {
    @Test
    void onlyALeadingZeroIsDropped() {
        assertEquals("10.849722", NumFormatter.formatNumberStandard(10.849722));
        assertEquals("-20.657340", NumFormatter.formatNumberStandard(-20.65734));
        assertEquals("100.500000", NumFormatter.formatNumberDebug(100.5));
        assertEquals(".214803", NumFormatter.formatNumberStandard(0.214803));
        assertEquals("-.214803", NumFormatter.formatNumberDebug(-0.214803));
    }
}
