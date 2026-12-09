package ac.cult.cultac.checks.impl.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PredictionResultVerboseTest {
    @Test
    void numbersKeepThreeSignificantDigits() {
        assertEquals("0", PredictionResult.compact(0));
        assertEquals("0.0313", PredictionResult.compact(0.031254));
        assertEquals("-1.25", PredictionResult.compact(-1.2504));
        assertEquals("1230", PredictionResult.compact(1234.5));
        assertEquals("1.23E-5", PredictionResult.compact(0.0000123));
        assertEquals("1.23E-9", PredictionResult.compact(0.00000000123));
        assertEquals("-1.24E6", PredictionResult.compact(-1_235_000));
        assertEquals("1E300", PredictionResult.compact(1e300));
        assertEquals("NaN", PredictionResult.compact(Double.NaN));
    }

    @Test
    void theCompactFormStaysWithinTheCapForAnyNumbers() {
        double[] values = {Double.NaN, Double.NEGATIVE_INFINITY, -1.2345e300, -1.2345e-300, Double.MIN_VALUE};
        for (double value : values) {
            String text = PredictionResult.recordedVerbose(value, value, value, value, 255, 256, Integer.MIN_VALUE);
            assertTrue(bytes(text) <= PredictionResult.RECORDED_VERBOSE_BYTES, text);
        }
        assertEquals(
                "0.0313 0.0313,0,0 r1/2 #42", PredictionResult.recordedVerbose(0.03125, 0.03125, 0, 0, 1, 2, 42));
        assertEquals("0.0313 0.0313,0,0", PredictionResult.recordedVerbose(0.03125, 0.03125, 0, 0, 0, 1, 0));
    }

    @Test
    void aChecksOwnVerboseFollowsTheCompactFormCutAtAWord() {
        String compact = "0.0313 0.0313,0,0";
        assertEquals(compact, PredictionResult.withOwn(compact, ""));
        assertEquals(compact + " manufactured_collision", PredictionResult.withOwn(compact, "manufactured_collision"));
        assertNotEquals(compact, PredictionResult.withOwn(compact, "true"));

        String own = "mode=a b=" + "x".repeat(30) + " c=" + "y".repeat(30);
        String cut = PredictionResult.withOwn(compact, own);
        assertEquals(compact + " mode=a b=" + "x".repeat(30), cut);
        assertTrue(bytes(cut) <= PredictionResult.RECORDED_VERBOSE_BYTES);

        String wide = "-1.23E-300 -1.23E-300,-1.23E-300,-1.23E-300 r9/10 #-2147483648";
        assertEquals("0.25 offset", PredictionResult.withOwn(wide, "0.25 offset"));
        assertEquals(wide, PredictionResult.withOwn(wide, "reason"));
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
