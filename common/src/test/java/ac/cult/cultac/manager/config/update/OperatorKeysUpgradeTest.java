package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.CheckNames;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

class OperatorKeysUpgradeTest {
    private static final String COMMANDS = "/(party|friends)( list)?|/party (invite|kick) [^ ]+|/p [0-9]+";

    @TempDir
    Path directory;

    @Test
    void checkSettingsTheOperatorAddedSurviveTheUpgrade() throws Exception {
        Map<String, Object> data = upgrade(
                """
                max-transaction-time: 45
                TimerA:
                    setbackvl: 10
                    drift: 120
                NegativeTimer:
                    drift: 1200
                TimerVehicle:
                    setbackvl: 10
                ChatC:
                    exempt-regex: "%1$s"
                ChatD:
                    exempt-regex: "%1$s"
                ChatE:
                    exempt-regex: "%1$s"
                Reach:
                    threshold: 0.0005
                    setbackvl: 4
                """
                        .formatted(COMMANDS),
                20);

        for (String check : new String[] {"ChatC", "ChatD", "ChatE"}) {
            assertEquals(Map.of("exempt-regex", COMMANDS), data.get(check), check);
        }
        assertEquals(Map.of("drift", 1200), data.get("NegativeTimer"));
        assertEquals(Map.of("setbackvl", 10), data.get("TimerVehicle"));
        assertEquals(120, section(data, "TimerA").get("drift"));
        assertEquals(10, section(data, "TimerA").get("setbackvl"));
        assertEquals(4, section(data, "Reach").get("setbackvl"));
        assertEquals(0.0005, section(data, "Reach").get("threshold"));
        assertEquals(45, data.get("max-transaction-time"));
    }

    @Test
    void settingsTheOperatorAddedDeepInsideAShippedSectionSurvive() throws Exception {
        Map<String, Object> data = upgrade(
                """
                cult:
                    checks:
                        fair-reach:
                            reach-leniency: 0.2
                            operator-setting: 7
                """,
                20);
        Map<String, Object> fairReach = section(section(section(data, "cult"), "checks"), "fair-reach");
        assertEquals(7, fairReach.get("operator-setting"));
        assertEquals(0.2, fairReach.get("reach-leniency"));
        assertNotNull(fairReach.get("max-ping-compensation-ms"));
    }

    @Test
    void shippedSettingsTheOperatorLeftAloneTakeTheNewDefault() throws Exception {
        Map<String, Object> bundled;
        try (var source = CultConfigSpecs.class.getResourceAsStream("/config/en.yml")) {
            assertNotNull(source);
            bundled = new Yaml().load(new String(source.readAllBytes(), StandardCharsets.UTF_8));
        }
        Map<String, Object> data = upgrade("ChatC:\n    exempt-regex: \"/p\"\n", 20);
        bundled.forEach((key, value) -> {
            if (!key.equals("config-version") && !key.equals(CheckNames.CONFIG_KEY))
                assertEquals(value, data.get(key), key);
        });
        assertEquals(bundled.size() + 1, data.size());
    }

    @Test
    void aSingleValueTheOperatorSetWhereTheDefaultHasAListIsKept() throws Exception {
        Map<String, Object> data = upgrade(
                """
                spectators:
                    allowed-worlds: ""
                max-transaction-time: 45
                """,
                20);
        assertEquals("", section(data, "spectators").get("allowed-worlds"));
        assertEquals(false, section(data, "spectators").get("hide-regardless"));
        assertEquals(45, data.get("max-transaction-time"));
    }

    @Test
    void anUpgradeThatFailsLeavesTheOperatorsFile() throws Exception {
        String content = """
                spectators:
                    allowed-worlds:
                        world: true
                config-flavor: V2
                config-version: 20
                """;
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content);
        ConfigUpdater updater = new ConfigUpdater(
                CultConfigSpecs.class, Logger.getLogger(getClass().getName()));
        assertThrows(IOException.class, () -> updater.update(file.toFile(), CultConfigSpecs.mainConfig()));
        assertEquals(content, Files.readString(file));
        assertEquals(content, Files.readString(directory.resolve("config.yml.v20.bak")));
    }

    @Test
    void aFileThatCannotBeUpgradedLeavesTheOthersToUpgrade() throws Exception {
        String content = """
                spectators:
                    allowed-worlds:
                        world: true
                history:
                    entries-per-page: 20
                config-flavor: V2
                config-version: 9
                """;
        Path config = directory.resolve("config.yml");
        Files.writeString(config, content);
        Path database = directory.resolve("database.yml");
        Files.writeString(database, "config-version: 0\n");
        Map<File, ConfigUpdater.Spec> batch = new LinkedHashMap<>();
        batch.put(config.toFile(), CultConfigSpecs.mainConfig());
        batch.put(database.toFile(), CultConfigSpecs.database());

        Map<File, ConfigUpdater.Result> results = new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .updateAll(batch, "en");

        assertNotNull(results.get(config.toFile()).failure);
        assertEquals(content, Files.readString(config));
        assertNull(results.get(database.toFile()).failure);
        assertTrue(results.get(database.toFile()).migrated);
        Map<String, Object> upgraded = new Yaml().load(Files.readString(database));
        assertEquals(CultConfigSpecs.database().latestVersion, upgraded.get("config-version"));
        assertNotEquals(20, section(section(upgraded, "database"), "history").get("entries-per-page"));
    }

    private static final String HISTORY_IN_CONFIG = """
            history:
                enabled: false
                entries-per-page: 20
                database:
                    type: POSTGRESQL
                    host: db.example
                    port: 6543
                    database: records
                    username: operator
                    password: "p4ss"
            config-flavor: V2
            config-version: 9
            """;

    @Test
    void theDatabaseSettingsReachTheirFilesBesideADiscordFileWithANumericKey() throws Exception {
        var results = upgradeBatch("""
                1: operator note
                enabled: true
                config-flavor: V2
                config-version: 1
                """, "config-flavor: V2\nconfig-version: 1\n");

        results.forEach((file, result) -> assertNull(result.failure, file.getName()));
        Map<String, Object> routing =
                section(section(read("database.yml"), "database"), "routing");
        for (String category : new String[] {"violation", "session", "player-identity", "setting"}) {
            assertEquals("postgres", routing.get(category), category);
        }
        assertEquals(
                20, section(section(read("database.yml"), "database"), "history").get("entries-per-page"));
        assertEquals(false, section(read("database.yml"), "database").get("enabled"));
        Map<String, Object> postgres = section(read("databases/postgres.yml"), "postgres");
        assertEquals("db.example", postgres.get("host"));
        assertEquals(6543, postgres.get("port"));
        assertEquals("records", postgres.get("database"));
        assertEquals("operator", postgres.get("user"));
        assertEquals("p4ss", postgres.get("password"));
        assertEquals(true, read("discord.yml").get("enabled"));
        assertEquals(CultConfigSpecs.discord().latestVersion, read("discord.yml").get("config-version"));
        assertEquals(CultConfigSpecs.mainConfig().latestVersion, read("config.yml").get("config-version"));
        assertFalse(read("config.yml").containsKey("history"));
    }

    @Test
    void databaseSettingsThatCannotBeWrittenStayInConfigForTheNextStart() throws Exception {
        String discord = "config-flavor: V2\nconfig-version: 1\n";
        var failed = upgradeBatch(discord, "postgres: [unclosed\n");
        assertNotNull(failed.get(directory.resolve("config.yml").toFile()).failure);
        assertEquals(HISTORY_IN_CONFIG, Files.readString(directory.resolve("config.yml")));

        var repaired = upgradeBatch(discord, "config-flavor: V2\nconfig-version: 1\n");
        assertTrue(repaired.get(directory.resolve("config.yml").toFile()).migrated);
        assertEquals("db.example", section(read("databases/postgres.yml"), "postgres").get("host"));
    }

    @Test
    void theHistoryBlockAMigrationMovedOutStaysGone() throws Exception {
        Map<String, Object> data = upgrade(
                """
                history:
                    entries-per-page: 20
                    database:
                        type: SQLITE
                ChatC:
                    exempt-regex: "/p"
                """,
                9);
        assertFalse(data.containsKey("history"), data.keySet().toString());
        assertEquals(Map.of("exempt-regex", "/p"), data.get("ChatC"));
    }

    @Test
    void networkKeysAMigrationReplacedStayGone() throws Exception {
        Map<String, Object> v15 = section(
                upgrade(
                        """
                        network:
                            transport: redis
                            network: main
                            secret: ""
                            redis:
                                uri: redis://localhost:6380
                            nats:
                                servers: []
                                token: ""
                                credentials-file: ""
                            operator-setting: 3
                        """,
                        15),
                "network");
        for (String gone : new String[] {"transport", "network", "secret", "uri", "nats-credentials-file"}) {
            assertFalse(v15.containsKey(gone), gone + " in " + v15);
        }
        assertFalse(section(v15, "redis").containsKey("uri"), v15.toString());
        assertFalse(section(v15, "nats").containsKey("servers"), v15.toString());
        assertEquals("redis", v15.get("type"));
        assertEquals("localhost:6380", section(v15, "redis").get("address"));
        assertEquals(3, v15.get("operator-setting"));

        Map<String, Object> v16 = section(
                upgrade(
                        """
                        network:
                            uri: nats://localhost:4223
                            nats-credentials-file: /creds/a.creds
                            secret: kept-secret-value
                        """,
                        16),
                "network");
        assertFalse(v16.containsKey("uri"), v16.toString());
        assertFalse(v16.containsKey("nats-credentials-file"), v16.toString());
        assertEquals("kept-secret-value", v16.get("secret"));
        assertEquals("/creds/a.creds", section(v16, "nats").get("credentials-file"));
    }

    @Test
    void aSectionTheOperatorAddedAfterItsMigrationIsKept() throws Exception {
        Map<String, Object> data = upgrade("history:\n    operator-setting: 1\n", 10);
        assertEquals(Map.of("operator-setting", 1), data.get("history"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> data, String key) {
        Object value = data.get(key);
        assertTrue(value instanceof Map<?, ?>, key + " in " + data);
        return (Map<String, Object>) value;
    }

    private Map<File, ConfigUpdater.Result> upgradeBatch(String discord, String postgres) throws Exception {
        Files.createDirectories(directory.resolve("databases"));
        Files.writeString(directory.resolve("config.yml"), HISTORY_IN_CONFIG);
        Files.writeString(directory.resolve("discord.yml"), discord);
        Files.writeString(directory.resolve("database.yml"), "config-version: 0\n");
        Files.writeString(directory.resolve("databases/postgres.yml"), postgres);
        Map<File, ConfigUpdater.Spec> batch = new LinkedHashMap<>();
        batch.put(directory.resolve("config.yml").toFile(), CultConfigSpecs.mainConfig());
        batch.put(directory.resolve("discord.yml").toFile(), CultConfigSpecs.discord());
        batch.put(directory.resolve("database.yml").toFile(), CultConfigSpecs.database());
        batch.put(directory.resolve("databases/postgres.yml").toFile(), CultConfigSpecs.backend("postgres"));
        return new ConfigUpdater(CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .updateAll(batch, "en");
    }

    private Map<String, Object> read(String file) throws IOException {
        return new Yaml().load(Files.readString(directory.resolve(file)));
    }

    private Map<String, Object> upgrade(String content, int version) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content + "config-flavor: V2\nconfig-version: " + version + "\n");
        assertTrue(new ConfigUpdater(CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.mainConfig())
                .migrated);
        Map<String, Object> data = new Yaml().load(Files.readString(file));
        assertEquals(25, data.get("config-version"));
        return data;
    }
}
