package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

class ConfigPatcherTest {
    @TempDir
    Path directory;

    @Test
    void aMissingKeyTakesItsSiblingsIndent() throws Exception {
        Map<String, Object> patched = insert("alerts:\n    send: false\n", "alerts.default-scope", "global");
        assertEquals(Map.of("send", false, "default-scope", "global"), patched.get("alerts"));
    }

    @Test
    void aDottedTopLevelKeyIsNotTakenForAChild() throws Exception {
        Map<String, Object> patched = insert("a:\na.b: old\n", "a.c", "new");
        assertEquals(Map.of("c", "new"), patched.get("a"));
        assertEquals("old", patched.get("a.b"));
    }

    @Test
    void aReplacedValueKeepsItsLineBreaksTabsQuotesAndBackslashes() throws Exception {
        String value = "a\nb\r\tc \"d\" \\e";
        Path file = directory.resolve("messages.yml");
        Files.writeString(file, "format: \"old\"\nother: kept\n");
        ConfigPatcher patcher = new ConfigPatcher(file.toFile());
        patcher.applyChange(new ConfigPatcher.PendingChange(patcher.getNodePosition(List.of("format")), value));
        patcher.save();
        Map<String, Object> patched = new Yaml().load(Files.readString(file));
        assertEquals(value, patched.get("format"));
        assertEquals("kept", patched.get("other"));
    }

    @Test
    void textThatLooksLikeAnotherTypeStaysText() throws Exception {
        for (String value : List.of("0x1F", "1_000", "010", "1e3", ".5", "2026-12-22", "12:30", "yes", "~", ".inf")) {
            Map<String, Object> patched = insert("password: old\n", "user", value);
            assertEquals(value, patched.get("user"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aReplacedListKeepsTheCommentsAfterIt() throws Exception {
        String yaml = """
                group:
                    checks:
                      - "Simulation"
                      - "NoFall"
                    # Threshold:Interval Command
                    #
                    commands:
                      - "1:1 [log]"
                """;
        String patched =
                replace(yaml, List.of("group", "checks"), List.of("Simulation", "NoFall", "Phase"));
        assertTrue(patched.contains("    # Threshold:Interval Command\n    #\n    commands:"), patched);
        Map<String, Object> group = (Map<String, Object>)
                new Yaml().<Map<String, Object>>load(patched).get("group");
        assertEquals(List.of("Simulation", "NoFall", "Phase"), group.get("checks"));
        assertEquals(List.of("1:1 [log]"), group.get("commands"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aListAtItsKeysIndentIsReplaced() throws Exception {
        String yaml = "group:\n  checks:\n  - Simulation\n  - NoFall\n  commands:\n  - \"1:1 [log]\"\n";
        String patched = replace(yaml, List.of("group", "checks"), List.of("Simulation", "Phase"));
        Map<String, Object> group = (Map<String, Object>)
                new Yaml().<Map<String, Object>>load(patched).get("group");
        assertEquals(List.of("Simulation", "Phase"), group.get("checks"));
        assertEquals(List.of("1:1 [log]"), group.get("commands"));
    }

    private String replace(String yaml, List<String> path, Object value) throws Exception {
        Path file = directory.resolve("punishments.yml");
        Files.writeString(file, yaml);
        ConfigPatcher patcher = new ConfigPatcher(file.toFile());
        patcher.applyChange(new ConfigPatcher.PendingChange(patcher.getNodePosition(path), value));
        patcher.save();
        // The patcher writes the platform's line separator.
        return Files.readString(file).replace("\r\n", "\n");
    }

    @Test
    void aScalarReplacesAWholeBlockAndKeepsTheCommentsAroundIt() throws Exception {
        String after = "# about other\nother: kept\n";
        List<String> key = List.of("a");
        assertEquals("a: x # why\n" + after, replace("a: # why\n  - \"1\"\n\n  - \"2\"\n" + after, key, "x"));
        assertEquals("a: x\n" + after, replace("a:\n- 1\n- 2\n" + after, key, "x"));
        assertEquals("a: x\n" + after, replace("a:\n  b:\n    c: 1\n" + after, key, "x"));
        assertEquals("a: x\n" + after, replace("a: |\n  one\n  two\n" + after, key, "x"));
        assertEquals("a: x\n" + after, replace("a:\n" + after, key, "x"));
    }

    @Test
    void aListReplacesWhateverValueItsKeyHasAndKeepsTheCommentsAroundIt() throws Exception {
        String after = "# about other\nother: kept\n";
        List<String> key = List.of("a");
        String listed = "a:\n  - x\n  - z\n" + after;
        for (String value : List.of(
                " null",
                " ~",
                "",
                " old",
                " 7",
                " \"b # c\"",
                " b#c",
                " [1, 2]",
                " [b#c]",
                " |\n  one\n  two",
                " one\n  two",
                "\n  one",
                "\n  b:\n    c: 1",
                "\n  - 1\n  - 2")) {
            assertEquals(listed, replace("a:" + value + "\n" + after, key, List.of("x", "z")), value);
        }
        assertEquals("a:  # why\n  - x\n" + after, replace("a: null # why\n" + after, key, List.of("x")));
        assertEquals("a: &b\n  - x\nc: *b\n", replace("a: &b\n  - 1\nc: *b\n", key, List.of("x")));
        assertEquals("a:\n" + after, replace("a: null\n" + after, key, List.of()));
    }

    private Map<String, Object> insert(String yaml, String path, Object value) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, yaml);
        ConfigPatcher patcher = new ConfigPatcher(file.toFile());
        patcher.addMissingValue(List.of(path.split("\\.")), value);
        patcher.save();
        return new Yaml().load(Files.readString(file));
    }
}
