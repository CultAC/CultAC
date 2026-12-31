package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.diag.CaptureClient;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class CultCaptureTest {
    private static CultCapture.Message failure(int status, String body) {
        return CultCapture.failure(new CaptureClient.Reply(status, body), UnaryOperator.identity());
    }

    @Test
    void aLeadingNumberIsTheMinutesAndTheRestTheReason() {
        assertEquals(new CultCapture.Options(10, null), CultCapture.options(null));
        assertEquals(new CultCapture.Options(30, null), CultCapture.options("30"));
        assertEquals(new CultCapture.Options(5, "flies near spawn"), CultCapture.options(" 5  flies near spawn "));
        assertEquals(new CultCapture.Options(10, "flies 5 blocks"), CultCapture.options("flies 5 blocks"));
        assertTrue(CultCapture.options("60").valid());
        assertFalse(CultCapture.options("61").valid());
        assertFalse(CultCapture.options("0 x").valid());
        assertEquals(new CultCapture.Options(30, "flying"), CultCapture.options("30m flying"));
        assertEquals(new CultCapture.Options(60, null), CultCapture.options("1h"));
        assertFalse(CultCapture.options("2h").valid());
        assertFalse(CultCapture.options("999999999h").valid());
        assertEquals(new CultCapture.Options(0, "flying"), CultCapture.options("30s flying"));
        assertFalse(CultCapture.options("3rd report").valid());
    }

    @Test
    void eachRefusalHasItsOwnMessage() {
        assertEquals(
                "capture-invalid", failure(400, "{\"message\":\"minutes\"}").key());
        assertEquals(
                Map.of("reason", "minutes"),
                failure(400, "{\"message\":\"minutes\"}").values());
        assertEquals("capture-key-refused", failure(401, "").key());
        assertEquals(
                "capture-forbidden", failure(403, "{\"detail\":\"diag off\"}").key());
        assertEquals("capture-failed", failure(404, "").key());
        CultCapture.Message global = failure(409, "{\"error\":\"global-limit\"}");
        assertEquals("capture-global-limit", global.key());
        assertEquals(Map.of(), global.values());
        CultCapture.Message limit = failure(409, "{\"error\":\"limit\",\"active\":[\"a\",\"b\",\"c\"]}");
        assertEquals("capture-limit", limit.key());
        assertEquals(Map.of("players", "a, b, c"), limit.values());
        assertEquals(
                Map.of("status", "500", "reason", "no reason given"),
                failure(500, "").values());
    }

    @Test
    void timeLeftReadsInstantsAndEpochs() {
        long now = 1_765_282_200_000L;
        assertEquals("10m", CultCapture.left("2025-12-09T12:20:00Z", now));
        assertEquals("1m", CultCapture.left(String.valueOf(now + 1), now));
        assertEquals("2m", CultCapture.left(String.valueOf(now / 1000 + 120), now));
        assertEquals("0m", CultCapture.left(String.valueOf(now - 1), now));
        assertEquals("soon", CultCapture.left("soon", now));
    }
}
