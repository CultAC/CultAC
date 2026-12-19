package ac.cult.cultac.platform.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Folia's CraftScheduler throws UnsupportedOperationException for every sync task. Only the Bukkit platform scheduler,
 * which CultAC picks off Folia, may use Bukkit's legacy scheduler; everything else in the runtime goes through the
 * platform scheduler or Paper's region-aware ones, which run on Folia too.
 */
class LegacySchedulerGuardTest {
    private static final Pattern LEGACY = Pattern.compile("(Bukkit|getServer\\(\\))\\s*\\.\\s*getScheduler\\(\\)");

    @Test
    void onlyTheBukkitPlatformSchedulerUsesTheLegacyScheduler() throws IOException {
        Path bukkit = Path.of("..", "bukkit", "src", "main", "java");
        Path legacy = bukkit.resolve(Path.of("ac", "cult", "cultac", "platform", "bukkit", "scheduler", "bukkit"));
        List<Path> offenders = new ArrayList<>();
        // The runtime bundles the companion bridge: CultAC serves it to its Geyser extension.
        for (Path sources : List.of(bukkit, Path.of("..", "paper-bridge", "src", "main", "java"))) {
            try (Stream<Path> files = Files.walk(sources)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    if (file.startsWith(legacy)) continue;
                    if (LEGACY.matcher(Files.readString(file)).find()) offenders.add(file);
                }
            }
        }
        assertEquals(List.of(), offenders);
    }
}
