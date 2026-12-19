package ac.cult.cultac.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The companion declares Folia support, and Folia's CraftScheduler throws UnsupportedOperationException for every
 * legacy task: the companion and the bridge it bundles schedule only on Paper's region-aware schedulers.
 */
class FoliaSafetyTest {
    private static final Pattern LEGACY = Pattern.compile(
            "(Bukkit|getServer\\(\\))\\s*\\.\\s*getScheduler\\(\\)|\\bBukkitRunnable\\b|\\bBukkitTask\\b"
                    + "|\\bBukkitScheduler\\b");

    @Test
    void theCompanionDeclaresFoliaSupport() throws IOException {
        String descriptor = Files.readString(Path.of("src", "main", "resources", "plugin.yml"));
        assertTrue(descriptor.lines().anyMatch("folia-supported: true"::equals), descriptor);
    }

    @Test
    void nothingUsesTheLegacyScheduler() throws IOException {
        List<Path> offenders = new ArrayList<>();
        for (Path sources :
                List.of(Path.of("src", "main", "java"), Path.of("..", "paper-bridge", "src", "main", "java"))) {
            try (Stream<Path> files = Files.walk(sources)) {
                for (Path file :
                        files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    if (LEGACY.matcher(Files.readString(file)).find()) offenders.add(file);
                }
            }
        }
        assertEquals(List.of(), offenders);
    }
}
