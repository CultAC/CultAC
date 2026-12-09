package ac.cult.cultac.checks.impl.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PredictionResultVerboseTest {
    @Test
    void numbersKeepThreeSignificantDigits() {
        assertEquals("0", PredictionResult.compact(0));
        assertEquals("0.0313", PredictionResult.compact(0.031254));
        assertEquals("-1.25", PredictionResult.compact(-1.2504));
        assertEquals("1230", PredictionResult.compact(1234.5));
        assertEquals("0.0000123", PredictionResult.compact(0.0000123));
        assertEquals("1.23E-9", PredictionResult.compact(0.00000000123));
        assertEquals("NaN", PredictionResult.compact(Double.NaN));
    }
}
