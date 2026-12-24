package ac.cult.cultac.manager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the loader writes into the server's folder after a reload, while staff write there too. */
class ConfigPublicationTest {
    @TempDir
    Path directory;

    private Path folder;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void files() throws IOException {
        folder = Files.createDirectories(directory.resolve("folder"));
        Map<String, byte[]> made = read("start").publication();
        assertTrue(made.keySet().containsAll(Set.of("config.yml", "punishments.yml", "databases/mysql.yml")));
        publish(made);
    }

    private ConfigManagerFileImpl read(String snapshot) {
        ConfigManagerFileImpl config =
                new ConfigManagerFileImpl(directory.resolve(snapshot).toFile(), folder);
        config.reload();
        return config;
    }

    private void publish(Map<String, byte[]> files) throws IOException {
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            Path target = folder.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
    }

    @Test
    void whatStaffSaveWhileAReloadRunsStays() throws IOException {
        ConfigManagerFileImpl reload = read("reload");
        Path file = folder.resolve("config.yml");
        String edited = Files.readString(file).replace("  remote-config: false", "  remote-config: true");
        Files.writeString(file, edited);
        publish(reload.publication());
        assertEquals(edited, Files.readString(file));
        assertTrue(read("next").getBooleanElse("cloud.remote-config", false));
    }

    @Test
    void aFileAReloadUpdatesIsPublishedAndNoOther() throws IOException {
        assertEquals(Set.of(), read("same").publication().keySet());
        Files.writeString(folder.resolve("discord.yml"), "config-flavor: V2\nconfig-version: 4\n");
        assertEquals(Set.of("discord.yml"), read("updated").publication().keySet());
    }
}
