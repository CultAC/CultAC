package ac.cult.cultac.checks.impl.prediction;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.cloud.capture.TickFlags;
import ac.cult.cultac.utils.data.KnownInput;
import org.junit.jupiter.api.Test;

class InputKeysRecordingTest {
    private static String recorded(String compact, int bits) {
        var input = new RecordedInput(0.049145, keys(bits));
        assertEquals(".049145 " + keys(bits), input.getString());
        return input.shorten(PredictionResult.withOwn(compact, input.getString()));
    }

    private static KnownInput keys(int bits) {
        return new KnownInput(
                (bits & 1) != 0,
                (bits & 2) != 0,
                (bits & 4) != 0,
                (bits & 8) != 0,
                (bits & 16) != 0,
                (bits & 32) != 0,
                (bits & 64) != 0);
    }

    @Test
    void recordsEveryKeyWithoutChangingTheOffset() {
        assertEquals("0 0,0,0 .049145 keys=F--RJ-S",
                recorded("0 0,0,0", 89));
    }

    @Test
    void everyMaskAndBudgetPreservesTheOldNumericFieldsAndDuplicateGroups() {
        for (int width = 0; width <= 64; width++) {
            String compact = "0".repeat(width);
            var seen = new java.util.HashMap<String, String>();
            for (int bits = 0; bits < 128; bits++) {
                String own = ".049145 " + keys(bits);
                String kept = PredictionResult.words(own, 63 - width);
                String legacy = kept.isEmpty() ? compact : compact + " " + kept;
                String now = recorded(compact, bits);
                assertTrue(now.length() <= legacy.length());
                int cut = legacy.indexOf("KnownInput[");
                if (cut < 0) {
                    assertEquals(legacy, now);
                } else {
                    StringBuilder suffix = new StringBuilder("keys=");
                    for (int i = 0; i < 7; i++) suffix.append((bits & (1 << i)) == 0 ? '-' : "FBLRJCS".charAt(i));
                    assertEquals(legacy.substring(0, cut) + suffix, now);
                    for (var e : seen.entrySet()) {
                        assertEquals(legacy.equals(e.getKey()), RecordedInput.samePrefix(now, e.getValue()));
                    }
                    seen.putIfAbsent(legacy, now);
                }
            }
        }
    }

    @Test
    void onlyAnOffsetStartingWithADigitCanReplaceAnOversizePrefix() {
        String wide = "0".repeat(60);
        assertEquals(wide, recorded(wide, 89));
        var input = new RecordedInput(1.049145, keys(89));
        assertEquals("1.049145 keys=F--RJ-S", input.shorten(PredictionResult.withOwn(wide, input.getString())));
    }

    @Test
    void aPreviouslySuppressedRepeatDoesNotTakeAnotherSlot() {
        TickFlags flags = new TickFlags();
        for (int bits : new int[] {1, 89, 3}) {
            String text = recorded("0 0,0,0", bits);
            flags.add("InputKeys", 1, text, true);
        }
        var out = flags.drain();
        assertEquals("0 0,0,0 .049145 keys=F------", out.get(0).verbose());
        assertNull(out.get(1).verbose());
        assertEquals("0 0,0,0 .049145 keys=FB-----", out.get(2).verbose());
    }
}
