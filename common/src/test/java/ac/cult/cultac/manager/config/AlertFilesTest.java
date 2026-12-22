package ac.cult.cultac.manager.config;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AlertFilesTest {
    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    void malformedModulesLeaveThePreviousPunishmentRulesInPlace(@TempDir Path dir) throws Exception {
        Path generation = dir.resolve("generation");
        var config = new ConfigManagerFileImpl(generation.toFile(), dir);
        config.reload();
        var modules = config.alertModules();
        String rules =
                config.getStringListElse("Punishments", java.util.List.of()).toString();
        Path file = generation.resolve("punishments.yml");
        String changed = Files.readString(file).replace("[alert]", "[NEXT]");
        assertTrue(changed.contains("[NEXT]"));
        Files.writeString(file, changed);
        Files.writeString(generation.resolve("alerts.yml"), "NEXT: [");
        assertThrows(RuntimeException.class, config::reload);
        assertSame(modules, config.alertModules());
        assertEquals(
                rules,
                config.getStringListElse("Punishments", java.util.List.of()).toString());
        Files.writeString(generation.resolve("alerts.yml"), "NEXT: {actions: [{type: LOG}]}");
        config.reload();
        assertNotSame(modules, config.alertModules());
        assertTrue(config.getStringListElse("Punishments", java.util.List.of())
                .toString()
                .contains("[NEXT]"));
    }

    @Test
    void publishesDefaultsAndReloadsCustomModulesWithoutMergingTheirKeys(@TempDir Path dir) throws Exception {
        var fresh = new ConfigManagerFileImpl(dir.resolve("generation").toFile(), dir);
        fresh.reload();
        var publication = fresh.publication();
        assertTrue(publication.containsKey("alerts.yml"));
        assertTrue(((Map<?, ?>) fresh.written("templates")).containsKey("violation"));
        assertTrue(((Map<?, ?>) fresh.written("connections")).containsKey("staff"));
        String alerts = """
                enabled:
                  actions: [{type: CHAT, target: STAFF, message: "Hello"}]
                """;
        Files.writeString(dir.resolve("alerts.yml"), alerts);
        var next = new ConfigManagerFileImpl(dir.resolve("second").toFile(), dir);
        next.reload();
        assertEquals(Boolean.FALSE, next.written("enabled"));
        assertEquals(alerts, new String(next.publication().get("alerts.yml")));
    }
}
