package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Revisions for tests outside this package. */
public final class TestRevisions {
    private TestRevisions() {}

    /** Forgets what this process knows of the server in {@code folder}, as its end does. */
    public static void stop(Path folder) {
        RevisionStore.LOCAL.remove(folder.toAbsolutePath());
    }

    /** What a server in {@code folder} saved; null for nothing. */
    public static Revision saved(String text) {
        return Revision.read(text);
    }

    /** Sets the dotted {@code key} in {@code file}. */
    public static void write(Path file, String key, Object value) throws IOException {
        FilesReportTest.set(file, key, value);
    }

    /** Lets {@code config} answer {@code value} for {@code key}, whatever its files and the website say. */
    public static void put(ConfigManagerFileImpl config, String key, Object value) {
        try {
            var tree = ConfigManagerFileImpl.class.getDeclaredMethod("put", String.class, Object.class);
            tree.setAccessible(true);
            tree.invoke(config, key, value);
        } catch (ReflectiveOperationException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** The answer of the service that hands out {@code values}. */
    public static String config(String id, int number, boolean files, Map<String, Object> values) {
        return "{\"revision\":\"" + id + "\",\"number\":" + number + ",\"base\":\"" + (files ? "files" : "default")
                + "\",\"values\":" + ConfigValues.json(values) + "}";
    }

    /**
     * Writes {@code marker} into the files in {@code folder} for every key that stays on the server but {@code left};
     * answers those keys.
     */
    public static Set<String> mark(Path folder, String marker, Set<String> left) throws Exception {
        Set<String> marked = new TreeSet<>();
        for (Map.Entry<Path, Set<String>> file : ConfigRulesTest.shippedKeys().entrySet()) {
            String name = file.getKey().getName(0).toString();
            Path target = folder.resolve(
                    name.equals("databases") ? "databases/" + file.getKey().getName(1) + ".yml" : name + ".yml");
            for (String key : file.getValue()) {
                // The versions a file is read by have to stay readable.
                if (!ConfigRules.get().serverOnly(key) || key.startsWith("config-") || left.contains(key)) continue;
                FilesReportTest.set(target, key, marker);
                marked.add(key);
            }
        }
        return marked;
    }

    /** Another value than {@code value} the website may set {@code key} to. */
    public static Object other(String key, Object value) {
        return ConfigValues.read(ConfigValues.json(FilesReportTest.other(key, value)));
    }
}
