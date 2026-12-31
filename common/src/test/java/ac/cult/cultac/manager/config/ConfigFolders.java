package ac.cult.cultac.manager.config;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/** Loads whole config folders through the plugin's own loader, for tests outside this package. */
public final class ConfigFolders {
    private ConfigFolders() {}

    /** The folder's config as a start loads it, read from a copy so the upgrade steps leave the folder alone. */
    public static Recorded load(Path folder) {
        try {
            Path copy = Files.createTempDirectory("config-folder-");
            try {
                copy(folder, copy);
                Recorded config = new Recorded(copy.toFile());
                config.reload();
                return config;
            } finally {
                delete(copy);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** The config of the folder itself, as a start loads it, its files upgraded where they are. */
    public static Recorded open(Path folder) {
        Recorded config = new Recorded(folder.toFile());
        config.reload();
        return config;
    }

    private static void copy(Path from, Path to) throws IOException {
        try (var files = Files.walk(from)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
    }

    private static void delete(Path folder) throws IOException {
        try (var files = Files.walk(folder)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    /** The plugin's file config, keeping what every getter answered: {@code getter key (default)} to the answer. */
    public static final class Recorded extends ConfigManagerFileImpl {
        private final File folder;
        public final Map<String, String> reads = new TreeMap<>();

        private Recorded(File folder) {
            super(null);
            this.folder = folder;
        }

        @Override
        File getDataFolder() {
            return folder;
        }

        private <T> T read(String getter, String key, @Nullable Object otherwise, Supplier<T> value) {
            T answer = value.get();
            synchronized (reads) {
                reads.put(getter + " " + key + " (" + otherwise + ")", String.valueOf(answer));
            }
            return answer;
        }

        @Override
        public String getStringElse(String key, String otherwise) {
            return read("string", key, otherwise, () -> super.getStringElse(key, otherwise));
        }

        @Override
        public List<String> getStringListElse(String key, List<String> otherwise) {
            return read("strings", key, otherwise, () -> super.getStringListElse(key, otherwise));
        }

        @Override
        public int getIntElse(String key, int otherwise) {
            return read("int", key, otherwise, () -> super.getIntElse(key, otherwise));
        }

        @Override
        public long getLongElse(String key, long otherwise) {
            return read("long", key, otherwise, () -> super.getLongElse(key, otherwise));
        }

        @Override
        public double getDoubleElse(String key, double otherwise) {
            return read("double", key, otherwise, () -> super.getDoubleElse(key, otherwise));
        }

        @Override
        public boolean getBooleanElse(String key, boolean otherwise) {
            return read("boolean", key, otherwise, () -> super.getBooleanElse(key, otherwise));
        }
    }
}
