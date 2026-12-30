package ac.cult.cultac.manager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What config.yml says of observe-only and the punishments after the update that sets them apart. */
class PunishmentsApartFileTest {
    @TempDir
    Path folder;

    /** Reads a config.yml of the version before with these values. */
    private ConfigManagerFileImpl updated(boolean observeOnly, boolean paused) throws IOException {
        TestConfigFiles.read(folder, "en");
        Path config = folder.resolve("config.yml");
        String now = Files.readString(config);
        String before = now.replace("config-version: 28", "config-version: 27")
                .replace("\nobserve-only: false", "\nobserve-only: " + observeOnly)
                .replace("\npause-punishments: false", "\npause-punishments: " + paused);
        Files.writeString(config, before);
        return TestConfigFiles.read(folder, "en");
    }

    private static void says(ConfigManagerFileImpl files, boolean observeOnly, boolean paused) {
        assertEquals(observeOnly, files.getBooleanElse("observe-only", !observeOnly));
        assertEquals(paused, files.getBooleanElse("pause-punishments", !paused));
    }

    @Test
    void anObserveOnlyServerIsUpdatedToPunishmentsOff() throws IOException {
        ConfigManagerFileImpl files = updated(true, false);
        says(files, true, true);
        assertTrue(files.raised());
        assertFalse(TestConfigFiles.read(folder, "en").raised(), "once");

        Path config = folder.resolve("config.yml");
        Files.writeString(
                config, Files.readString(config).replace("\npause-punishments: true", "\npause-punishments: false"));
        says(TestConfigFiles.read(folder, "en"), true, false);
    }

    @Test
    void aServerThatPunishesGoesOnAndOneThatPausedStaysOff() throws IOException {
        ConfigManagerFileImpl files = updated(false, false);
        says(files, false, false);
        assertTrue(files.raised());
        says(updated(false, true), false, true);
    }
}
