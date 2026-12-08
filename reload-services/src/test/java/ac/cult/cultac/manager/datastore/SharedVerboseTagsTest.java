package ac.cult.cultac.manager.datastore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One JVM renders the rows of every engine generation, and a hot update can bring a build of a newer game version. */
class SharedVerboseTagsTest {
    private enum Older {
        START,
        STOP
    }

    private enum Newer {
        START,
        STOP,
        CANCEL
    }

    private enum Reordered {
        START,
        CANCEL,
        STOP
    }

    private static String stored(String tag, int value, boolean unsigned) {
        var bytes = unsigned ? new VerboseBuf().vi(value) : new VerboseBuf().zz(value);
        return Verbose.of("{" + tag + "}").render(bytes.toByteArray(), null);
    }

    @Test
    void aLaterBuildAddsNamesAfterTheStoredOnes() {
        SharedVerboseTags.register("test_grown", List.of("stone", "dirt"), false, "unknown", "air");
        assertEquals("air", stored("test_grown", 2, false));

        SharedVerboseTags.register("test_grown", List.of("stone", "dirt", "snow_bricks"), false, "unknown", "air");

        assertEquals("stone", stored("test_grown", 0, false));
        assertEquals("dirt", stored("test_grown", 1, false));
        assertEquals("snow_bricks", stored("test_grown", 2, false));
        assertEquals("air", stored("test_grown", 3, false));
        assertEquals("unknown", stored("test_grown", -1, false));
    }

    @Test
    void anOlderBuildLoadedAfterANewerOneKeepsTheNewerNames() {
        SharedVerboseTags.register("test_rollback", List.of("pig", "cow", "frostbite"), true, "unknown", "unknown");

        SharedVerboseTags.register("test_rollback", List.of("pig", "cow"), true, "unknown", "unknown");

        assertEquals("frostbite", stored("test_rollback", 2, true));
    }

    @Test
    void aBuildThatMovesAStoredNameIsRefused() {
        SharedVerboseTags.register("test_moved", List.of("stone", "dirt"), false, "unknown", null);

        var refused = assertThrows(
                IllegalStateException.class,
                () -> SharedVerboseTags.register(
                        "test_moved", List.of("stone", "snow_bricks", "dirt"), false, "unknown", null));

        assertTrue(refused.getMessage().contains("index 1 is dirt, not snow_bricks"), refused.getMessage());
        assertEquals("dirt", stored("test_moved", 1, false));
        assertEquals("unknown(2)", stored("test_moved", 2, false));
    }

    @Test
    void anEnumGainsAConstantAtItsEnd() {
        SharedVerboseTags.registerEnum("test_enum", Older.values(), true);
        assertEquals("unknown(3)", stored("test_enum", 3, true));

        SharedVerboseTags.registerEnum("test_enum", Newer.values(), true);

        assertEquals("null", stored("test_enum", 0, true));
        assertEquals("stop", stored("test_enum", 2, true));
        assertEquals("cancel", stored("test_enum", 3, true));
        assertThrows(
                IllegalStateException.class,
                () -> SharedVerboseTags.registerEnum("test_enum", Reordered.values(), true));
    }
}
