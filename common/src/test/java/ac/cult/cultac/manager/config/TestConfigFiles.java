package ac.cult.cultac.manager.config;

import java.io.File;
import java.nio.file.Path;

/** The config files of a server whose data folder is a test's own. */
public final class TestConfigFiles {
    private TestConfigFiles() {}

    /** Reads the files in {@code folder}, shipped ones where it lacks one, as a reload does. */
    public static ConfigManagerFileImpl read(Path folder) {
        ConfigManagerFileImpl files = in(folder);
        files.reload();
        return files;
    }

    /** {@link #read} by a server whose machine speaks {@code language}. */
    public static ConfigManagerFileImpl read(Path folder, String language) {
        String before = System.setProperty("user.language", language);
        try {
            return read(folder);
        } finally {
            System.setProperty("user.language", before);
        }
    }

    private static ConfigManagerFileImpl in(Path folder) {
        File directory = folder.toFile();
        return new ConfigManagerFileImpl(null) {
            @Override
            File getDataFolder() {
                return directory;
            }
        };
    }
}
