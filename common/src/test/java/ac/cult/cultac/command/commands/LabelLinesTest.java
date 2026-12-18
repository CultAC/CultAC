package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.cultac.cloud.labels.LabelClient;
import ac.cult.cultac.command.commands.LabelWizard.Verdict;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class LabelLinesTest {
    private static final long DAY = LabelWizard.DAY_MS;
    private static final long TO = Instant.parse("2026-10-15T14:02:00Z").toEpochMilli();
    private static final long FROM = TO - 7 * DAY;
    private static final LabelClient.Reply REPLY = new LabelClient.Reply(200, "");

    @Test
    void aStoredLegacyLabelShowsItsName() {
        assertEquals("Reach", LabelLines.name("reach"));
        assertEquals("Bad Packets", LabelLines.name("badpackets"));
        assertEquals("Clean", LabelLines.name("all"));
        assertEquals("speed", LabelLines.name("speed"));
    }

    @Test
    void aCleanLabelThatMeetsTheWindowClashesWithACheatLabel() {
        JsonObject clean = label("all", "negative", FROM - 3 * DAY, FROM + DAY, null);
        assertSame(clean, LabelLines.conflict(Verdict.CHEATING, List.of(clean), FROM, TO));
        assertSame(clean, LabelLines.conflict(Verdict.SUSPECTED, List.of(clean), FROM, TO));
        assertNull(LabelLines.conflict(Verdict.CLEAN, List.of(clean), FROM, TO));
    }

    @Test
    void cleanClashesWithAnyActiveCheatLabelWhenever() {
        JsonObject old = label("aimassist", "positive", FROM - 300 * DAY, FROM - 299 * DAY, null);
        assertSame(old, LabelLines.conflict(Verdict.CLEAN, List.of(old), FROM, TO));
        JsonObject oldClean = label("all", "negative", FROM - 300 * DAY, FROM - 299 * DAY, null);
        assertNull(LabelLines.conflict(Verdict.CHEATING, List.of(oldClean), FROM, TO));
        JsonObject bySession = JsonParser.parseString(
                        "{\"cheat\":\"aimassist\",\"value\":\"positive\",\"sessionId\":\"x\",\"tickFrom\":1,\"tickTo\":9}")
                .getAsJsonObject();
        assertNull(LabelLines.conflict(Verdict.CLEAN, List.of(bySession), FROM, TO));
    }

    @Test
    void aSpanThatTouchesTheWindowMeetsIt() {
        JsonObject before = label("all", "negative", FROM - 3 * DAY, FROM, null);
        assertSame(before, LabelLines.conflict(Verdict.CHEATING, List.of(before), FROM, TO));
        JsonObject earlier = label("all", "negative", FROM - 3 * DAY, FROM - 1, null);
        assertNull(LabelLines.conflict(Verdict.CHEATING, List.of(earlier), FROM, TO));
    }

    @Test
    void aRevokedLabelOrAnotherCheatDoesNotClash() {
        JsonObject revoked = label("all", "negative", FROM, TO, "2026-10-14T00:00:00Z");
        assertNull(LabelLines.conflict(Verdict.CHEATING, List.of(revoked), FROM, TO));
        JsonObject cheat = label("aimassist", "positive", FROM, TO, null);
        assertNull(LabelLines.conflict(Verdict.CHEATING, List.of(cheat), FROM, TO));
        assertSame(cheat, LabelLines.conflict(Verdict.CLEAN, List.of(revoked, cheat), FROM, TO));
        JsonObject suspected = label("triggerbot", "suspected", FROM, TO, null);
        assertNull(LabelLines.conflict(Verdict.CLEAN, List.of(suspected), FROM, TO));
        JsonObject armed = label("triggerbot", "armed", FROM, TO, null);
        assertSame(armed, LabelLines.conflict(Verdict.CLEAN, List.of(suspected, armed), FROM, TO));
        JsonObject bySession = JsonParser.parseString(
                        "{\"cheat\":\"all\",\"value\":\"negative\",\"sessionId\":\"x\",\"tickFrom\":1,\"tickTo\":9}")
                .getAsJsonObject();
        assertNull(LabelLines.conflict(Verdict.CHEATING, List.of(bySession), FROM, TO));
    }

    @Test
    void aForwardCleanLabelRunsOn() {
        JsonObject forward = JsonParser.parseString("{\"cheat\":\"all\",\"value\":\"negative\",\"forwardClean\":true,"
                        + "\"createdAt\":\"2026-10-01T00:00:00Z\",\"labeller\":\"Alex\"}")
                .getAsJsonObject();
        assertSame(forward, LabelLines.conflict(Verdict.CHEATING, List.of(forward), FROM, TO));
        assertEquals(
                List.of(
                        "⚠ Active Clean label · Alex · Oct 1 → ongoing",
                        "This will be refused; revoke the Clean first."),
                LabelLines.conflictLines(Verdict.CHEATING, forward, REPLY).stream()
                        .map(LabelLinesTest::plain)
                        .toList());
    }

    @Test
    void aSuspectedLabelOverACleanOneIsStillAccepted() {
        JsonObject clean = label("all", "negative", FROM - 5 * DAY, FROM + DAY, null);
        clean.addProperty("labeller", "Alex");
        assertEquals(
                List.of("⚠ Active Clean label · Alex · Oct 3 → 9", "Suspected labels are still accepted."),
                LabelLines.conflictLines(Verdict.SUSPECTED, clean, REPLY).stream()
                        .map(LabelLinesTest::plain)
                        .toList());
        assertEquals(
                NamedTextColor.GRAY,
                LabelLines.conflictLines(Verdict.SUSPECTED, clean, REPLY).get(1).color());
    }

    private static JsonObject label(String cheat, String value, long from, long to, String revokedAt) {
        JsonObject label = new JsonObject();
        label.addProperty("id", "11111111-1111-1111-1111-111111111111");
        label.addProperty("cheat", cheat);
        label.addProperty("value", value);
        label.addProperty("fromEpochMillis", from);
        label.addProperty("toEpochMillis", to);
        label.addProperty("forwardClean", false);
        if (revokedAt != null) label.addProperty("revokedAt", revokedAt);
        return label;
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
