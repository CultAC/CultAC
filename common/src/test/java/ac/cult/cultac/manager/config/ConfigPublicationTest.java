package ac.cult.cultac.manager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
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
    void aMissingLinkTargetIsNotAFreshInstallation() throws IOException {
        assumeTrue(Files.getFileStore(folder).supportsFileAttributeView(PosixFileAttributeView.class));
        Path file = folder.resolve("config.yml");
        Files.delete(file);
        Files.createSymbolicLink(file, Path.of("mounted.yml"));
        assertThrows(IllegalStateException.class, () -> read("missing"));
        assertThrows(IllegalStateException.class, () -> TestConfigFiles.read(folder));
        assertTrue(Files.isSymbolicLink(file));
        assertTrue(Files.notExists(folder.resolve("mounted.yml")));
    }

    @Test
    void aTruncatedConfigCannotLoadTheShippedPunishmentSwitch() throws IOException {
        Path file = folder.resolve("config.yml");
        Files.writeString(file, "");
        assertThrows(IllegalStateException.class, () -> read("empty"));
        assertEquals("", Files.readString(file));
    }

    @Test
    void aConfigOfCommentsAloneHasEveryDefault() throws IOException {
        Files.writeString(folder.resolve("config.yml"), "# nothing set here\n");
        assertEquals(false, read("comments").getBooleanElse("pause-punishments", true));
    }

    @Test
    void anUnreadablePunishmentSwitchCannotLoadAsOff() throws IOException {
        Path file = folder.resolve("config.yml");
        String before = Files.readString(file);
        for (String invalid : List.of("unknown", "null", "[]")) {
            Files.writeString(file, before.replace("pause-punishments: false", "pause-punishments: " + invalid));
            assertThrows(IllegalStateException.class, () -> read("bad-" + invalid), invalid);
        }
    }

    @Test
    void whatStaffSaveWhileAReloadRunsStays() throws IOException {
        ConfigManagerFileImpl reload = read("reload");
        Path file = folder.resolve("config.yml");
        String edited = Files.readString(file).replace("  remote-config: true", "  remote-config: false");
        Files.writeString(file, edited);
        publish(reload.publication());
        assertEquals(edited, Files.readString(file));
        assertEquals(false, read("next").getBooleanElse("cloud.remote-config", true));
    }

    /** They hold the key of the cloud service and the passwords of databases. */
    @Test
    void theCopyAReloadReadsIsAsPrivateAsTheFile() throws IOException {
        assumeTrue(Files.getFileStore(folder).supportsFileAttributeView(PosixFileAttributeView.class));
        Set<PosixFilePermission> owner = PosixFilePermissions.fromString("rw-------");
        for (String file : List.of("config.yml", "databases/mysql.yml"))
            Files.setPosixFilePermissions(folder.resolve(file), owner);
        read("reload");
        for (String file : List.of("config.yml", "databases/mysql.yml"))
            assertEquals(
                    owner,
                    Files.getPosixFilePermissions(directory.resolve("reload").resolve(file)),
                    file);
    }

    @Test
    void aFileAReloadUpdatesIsPublishedAndNoOther() throws IOException {
        assertEquals(Set.of(), read("same").publication().keySet());
        Files.writeString(folder.resolve("discord.yml"), "config-flavor: V2\nconfig-version: 4\n");
        assertEquals(Set.of("discord.yml"), read("updated").publication().keySet());
        assertTrue(Files.exists(folder.resolve("discord.yml.v4.bak")), "the backup outlives the reload");
    }

    /** Before version 28 observe-only withheld the punishments too. */
    @Test
    void aQuotedObserveSwitchStillPausesPunishmentsOnUpgrade() throws IOException {
        Path file = folder.resolve("config.yml");
        Files.writeString(file, "observe-only: \"true\"\nconfig-flavor: V2\nconfig-version: 27\n");
        ConfigManagerFileImpl config = read("quoted-observe");
        assertTrue(config.getBooleanElse("observe-only", false));
        assertTrue(config.getBooleanElse("pause-punishments", false));
    }

    @Test
    void anUnreadableLegacyObserveSwitchCannotBeUpgradedToPunishmentsOn() throws IOException {
        Path file = folder.resolve("config.yml");
        String before = "observe-only: unknown\nconfig-flavor: V2\nconfig-version: 27\n";
        Files.writeString(file, before);
        assertThrows(IllegalStateException.class, () -> read("invalid-observe"));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void anObserveOnlyServerWhoseUpdateFailsKeepsItsFileAndPunishesNobody() throws IOException {
        String before = """
                observe-only: true
                spectators:
                    allowed-worlds:
                        world: true
                config-flavor: V2
                config-version: 27
                """;
        Path file = folder.resolve("config.yml");
        Files.writeString(file, before);
        ConfigManagerFileImpl config = read("failed");
        assertTrue(config.getBooleanElse("observe-only", false));
        assertTrue(config.getBooleanElse("pause-punishments", false));
        publish(config.publication());
        assertEquals(before, Files.readString(file));
    }

    /** There the website's observe-only withheld the punishments, and config.yml says nothing of it. */
    @Test
    void aServerTheWebsiteMadeObserveOnlyWhoseUpdateFailsPunishesNobody() throws IOException {
        String before = """
                observe-only: false
                cloud:
                    enabled: true
                    remote-config: true
                    url: "http://127.0.0.1:1"
                    api-key: "gla_made-up"
                spectators:
                    allowed-worlds:
                        world: true
                config-flavor: V2
                config-version: 27
                """;
        Path file = folder.resolve("config.yml");
        Files.writeString(file, before);
        Files.writeString(
                folder.resolve(RevisionStore.FILE),
                "{\"format\":1,\"revision\":\"" + "a".repeat(64)
                        + "\",\"number\":1,\"base\":\"files\",\"values\":{\"observe-only\":true}}");
        TestRevisions.stop(folder);
        ConfigManagerFileImpl config = read("failed");
        assertTrue(config.getBooleanElse("observe-only", false));
        assertTrue(config.getBooleanElse("pause-punishments", false));
        publish(config.publication());
        assertEquals(before, Files.readString(file));
    }

    @Test
    void cultYmlIsStillReadWhereStaffSavedConfigYmlDuringItsMerge() throws IOException {
        Files.writeString(folder.resolve("cult.yml"), "cult:\n  exempt-java-players: true\nconfig-version: 3\n");
        ConfigManagerFileImpl merge = read("merge");
        assertTrue(merge.getBooleanElse("cult.exempt-java-players", false));
        Path file = folder.resolve("config.yml");
        String edited = Files.readString(file).replace("max-transaction-time: 60", "max-transaction-time: 61");
        Files.writeString(file, edited);
        publish(merge.publication());
        assertEquals(edited, Files.readString(file));
        ConfigManagerFileImpl next = read("next");
        assertTrue(next.getBooleanElse("cult.exempt-java-players", false));
        assertEquals(61, next.getIntElse("max-transaction-time", 0));
    }

    @Test
    void whatStaffSaveWhileAReloadUpdatesTheFileStays() throws IOException {
        Path file = folder.resolve("discord.yml");
        Files.writeString(file, "config-flavor: V2\nconfig-version: 4\n");
        ConfigManagerFileImpl update = read("update");
        String edited = "config-flavor: V2\nconfig-version: 4\nembed-color: \"#123456\"\n";
        Files.writeString(file, edited);
        publish(update.publication());
        assertEquals(edited, Files.readString(file));
        ConfigManagerFileImpl next = read("next");
        assertEquals(Set.of("discord.yml"), next.publication().keySet());
        assertEquals("#123456", next.getStringElse("embed-color", ""));
    }

    @Test
    void aFileReadWhileStaffWriteItIsNotFilledUpWithDefaults() throws IOException {
        Path file = folder.resolve("config.yml");
        String whole = Files.readString(file).replace("max-transaction-time: 60", "max-transaction-time: 61");
        assertTrue(whole.contains("max-transaction-time: 61"));
        Files.writeString(file, whole.substring(0, whole.indexOf("max-transaction-time")));
        ConfigManagerFileImpl reload = read("half");
        assertEquals(Set.of("config.yml"), reload.publication().keySet());
        Files.writeString(file, whole);
        publish(reload.publication());
        assertEquals(whole, Files.readString(file));
    }
}
