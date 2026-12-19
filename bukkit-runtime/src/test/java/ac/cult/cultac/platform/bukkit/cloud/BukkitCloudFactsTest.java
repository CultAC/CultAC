package ac.cult.cultac.platform.bukkit.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.platform.api.scheduler.AsyncScheduler;
import ac.cult.cultac.platform.api.scheduler.EntityScheduler;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.scheduler.RegionScheduler;
import ac.cult.cultac.platform.api.scheduler.TaskHandle;
import ac.grim.grimac.api.plugin.GrimPlugin;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Folia's CraftScheduler throws UnsupportedOperationException for every sync task, so the upload's hooks must schedule
 * through the platform scheduler. No Bukkit server is set here: a hook that reaches {@code Bukkit.getScheduler()} fails.
 */
class BukkitCloudFactsTest {
    private final RecordingScheduler scheduler = new RecordingScheduler();
    private final Plugin plugin = stub(Plugin.class);
    private final GrimPlugin owner = stub(GrimPlugin.class);

    @AfterEach
    void turnOff() {
        BukkitCloudFacts.turnedOff();
    }

    @Test
    void turningOnSchedulesOnTheGlobalRegion() {
        BukkitCloudFacts.turnedOn(plugin, owner, scheduler);
        // Registering the join listener, then reading the server's and online players' facts.
        assertEquals(2, scheduler.global.size());
        assertTrue(scheduler.global.stream().allMatch(task -> task.owner == owner));

        BukkitCloudFacts.turnedOn(plugin, owner, scheduler);
        // Already on: only the facts are read again.
        assertEquals(3, scheduler.global.size());
    }

    @Test
    void turningOffSchedulesOnTheGlobalRegionOnce() {
        BukkitCloudFacts.turnedOn(plugin, owner, scheduler);
        BukkitCloudFacts.turnedOff();
        assertEquals(3, scheduler.global.size());
        BukkitCloudFacts.turnedOff();
        assertEquals(3, scheduler.global.size());
    }

    /** The legacy scheduler is the platform scheduler's to use: everything else must run on Folia too. */
    @Test
    void onlyTheBukkitPlatformSchedulerUsesTheLegacyScheduler() throws IOException {
        Path sources = Path.of("..", "bukkit", "src", "main", "java");
        Path legacy = sources.resolve(Path.of("ac", "cult", "cultac", "platform", "bukkit", "scheduler", "bukkit"));
        List<Path> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (file.startsWith(legacy)) continue;
                if (Files.readString(file).contains("Bukkit.getScheduler()")) offenders.add(file);
            }
        }
        assertEquals(List.of(), offenders);
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> type.getSimpleName();
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }));
    }

    private record Scheduled(GrimPlugin owner, Runnable task) {}

    private static final class RecordingScheduler implements PlatformScheduler, GlobalRegionScheduler {
        final List<Scheduled> global = new ArrayList<>();

        @Override
        public TaskHandle run(@NotNull GrimPlugin plugin, @NotNull Runnable task) {
            global.add(new Scheduled(plugin, task));
            return () -> {};
        }

        @Override
        public TaskHandle runDelayed(@NotNull GrimPlugin plugin, @NotNull Runnable task, long delay) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TaskHandle runAtFixedRate(
                @NotNull GrimPlugin plugin, @NotNull Runnable task, long initialDelayTicks, long periodTicks) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void cancel(@NotNull GrimPlugin plugin) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AsyncScheduler getAsyncScheduler() {
            throw new UnsupportedOperationException();
        }

        @Override
        public GlobalRegionScheduler getGlobalRegionScheduler() {
            return this;
        }

        @Override
        public EntityScheduler getEntityScheduler() {
            throw new UnsupportedOperationException();
        }

        @Override
        public RegionScheduler getRegionScheduler() {
            throw new UnsupportedOperationException();
        }
    }
}
