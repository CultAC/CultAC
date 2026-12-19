package ac.cult.cultac.player.modprobe;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import org.junit.jupiter.api.Test;

class ModProbeAnswerTest {
    @Test
    void aCompleteAnswerSaysEachKey() {
        assertArrayEquals(new Boolean[] {false, true, false, true}, ModProbe.resolved(4, "|Toggle Freecam||X", false));
        assertArrayEquals(new Boolean[] {false, false, false, false}, ModProbe.resolved(4, "|||", false));
    }

    @Test
    void noAnswerSaysNothing() {
        assertArrayEquals(new Boolean[] {null, null}, ModProbe.resolved(2, null, false));
    }

    @Test
    void aCutAnswerSaysNothingPastTheCut() {
        assertArrayEquals(
                new Boolean[] {false, true, null, null},
                ModProbe.resolved(4, "|A translation that fills the box", true));
        assertArrayEquals(new Boolean[] {true, null, null, null}, ModProbe.resolved(4, "Filled|", true));
        assertArrayEquals(new Boolean[] {false, false, false, null}, ModProbe.resolved(4, "|||", true));
    }

    @Test
    void aTranslationWithASeparatorSaysNothing() {
        assertArrayEquals(new Boolean[] {null, null}, ModProbe.resolved(2, "a|b|c", false));
        assertArrayEquals(new Boolean[] {null, null, null}, ModProbe.resolved(3, "a|b", false));
    }

    @Test
    void aSingleKeyIsResolvedByAnyText() {
        assertArrayEquals(new Boolean[] {true}, ModProbe.resolved(1, "a|b", true));
        assertArrayEquals(new Boolean[] {false}, ModProbe.resolved(1, "", false));
    }

    @Test
    void catalogKeysAreDistinctAndNamed() {
        var keys = new HashSet<String>();
        for (var entry : ModProbeCatalog.ENTRIES) {
            assertTrue(keys.add(entry.key()), entry.key());
            assertTrue(entry.id().matches("[a-z0-9_-]+"), entry.id());
            assertTrue(!entry.name().isBlank() && !entry.key().contains("|"), entry.key());
        }
        assertEquals(ModProbeCatalog.ENTRIES.size(), keys.size());
    }
}
