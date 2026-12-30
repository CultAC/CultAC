package ac.cult.cultac.cloud.labels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LabelRequestTest {
    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    private static final UUID MOD = UUID.fromString("0f0e0d0c-0b0a-4908-8706-050403020100");
    private static final long DAY = 86_400_000L;
    private static final long NOW = 400 * DAY;

    @Test
    void rejectsWhatTheCommandDoesNotOffer() {
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("speed", "high", "24h", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("aimassist", "high", "24h", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("inventory", "high", "24h", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("reach", "high", "24h", null));
        IllegalArgumentException unknown =
                assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("speed", "high", "24h", null));
        assertTrue(unknown.getMessage()
                .endsWith(String.join(", ", LabelCatalog.current().ids())));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("other", "confirmed", "24h", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("other", "high", "day", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.cheat("other", "high", "90d", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.clean("confirmed", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> LabelRequest.cheat("other", "high", "24h", "x".repeat(LabelRequest.MAX_NOTE + 1)));
    }

    @Test
    void theCommandsBodiesAreUnchanged() {
        assertEquals(
                "{\"playerId\":\"6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b\","
                        + "\"cheat\":\"all\",\"value\":\"negative\",\"source\":\"staff\","
                        + "\"confidence\":\"extreme\",\"lookedAtBecause\":\"staff\",\"evidenceIndependent\":false,"
                        + "\"labeller\":\"Mod\",\"labellerId\":\"0f0e0d0c-0b0a-4908-8706-050403020100\","
                        + "\"evidence\":\"in-game label by Mod\"}",
                LabelRequest.clean("extreme", null)
                        .body(PLAYER, NOW, "Mod", MOD)
                        .toString());
        assertEquals(
                "{\"playerId\":\"6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b\",\"fromEpochMillis\":34473600000,"
                        + "\"toEpochMillis\":34560000000,\"cheat\":\"triggerbot\",\"value\":\"positive\","
                        + "\"source\":\"staff\",\"confidence\":\"high\",\"lookedAtBecause\":\"staff\","
                        + "\"evidenceIndependent\":false,\"labeller\":\"Mod\","
                        + "\"labellerId\":\"0f0e0d0c-0b0a-4908-8706-050403020100\",\"evidence\":\"seen\"}",
                LabelRequest.cheat("triggerbot", "high", "24h", "seen")
                        .body(PLAYER, NOW, "Mod", MOD)
                        .toString());
    }

    @Test
    void aSuspectedLabelHasNoConfidence() {
        LabelRequest.Window window = LabelRequest.Window.suspected("autoclicker", NOW - DAY, NOW, null);
        assertNull(window.confidence());
        JsonObject body = window.body(PLAYER, "Mod", MOD);
        assertEquals("suspected", body.get("value").getAsString());
        assertEquals("autoclicker", body.get("cheat").getAsString());
        assertFalse(body.has("confidence"));
        assertEquals("staff", body.get("source").getAsString());
    }

    @Test
    void aWindowRejectsWhatTheMenuDoesNotOffer() {
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.Window.suspected("all", NOW - DAY, NOW, null));
        assertThrows(
                IllegalArgumentException.class, () -> LabelRequest.Window.cheat("speed", "high", NOW - DAY, NOW, null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.Window.clean("confirmed", null));
        assertThrows(IllegalArgumentException.class, () -> LabelRequest.Window.cheat("other", "high", NOW, NOW, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> LabelRequest.Window.cheat(
                        "other", "high", NOW - DAY, NOW, "x".repeat(LabelRequest.MAX_NOTE + 1)));
    }
}
