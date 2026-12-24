package ac.cult.cultac.manager.config.update;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.manager.PunishmentRules;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

class CultPunishmentUpgradeTest {
    @TempDir
    Path directory;

    private static final String ORIGINAL = """
            # Operator comment
            cult-config-version: 1
            custom-setting: keep-me
            Punishments:
              Knockback:
                remove-violations-after: 77
                checks: [Knockback, Explosion]
                commands: ['17:4 custom-knockback %player%']
              Combat:
                checks: [Interact, Aim]
                commands: ['9:2 custom-combat %player%']
              Misc:
                checks: [NoSlow, Sprint, Place, Break]
                commands: ['3:1 custom-misc %player%']
            """;

    @Test
    void addsAllMissingEntriesAndPreservesOperatorSettingsAndBackup() throws Exception {
        Path file = write(ORIGINAL);
        var result = upgrade(file);
        var data = read(file);
        assertTrue(result.migrated);
        assertEquals(1, result.oldVersion);
        assertEquals(7, result.newVersion);
        assertEquals(7, data.get("cult-config-version"));
        assertEquals(List.of("Knockback", "Explosion", "KeepSprint"), checks(data, "Knockback"));
        assertEquals(
                List.of("Interact", "Aim", "AttackPlayerVisibility", "AttackMobVisibility"), checks(data, "Combat"));
        assertEquals(List.of("NoSlow", "NoSneakSlow", "Sprint", "Place", "Break", "SkinBlinker"), checks(data, "Misc"));
        assertEquals(List.of("Cloud"), checks(data, "Cloud"));
        assertEquals(1800, group(data, "Cloud").get("remove-violations-after"));
        assertEquals(List.of("Crystal"), checks(data, "Crystal"));
        assertEquals(77, group(data, "Knockback").get("remove-violations-after"));
        assertEquals(
                List.of("17:4 custom-knockback %player%"),
                group(data, "Knockback").get("commands"));
        assertEquals(
                List.of("9:2 custom-combat %player%"), group(data, "Combat").get("commands"));
        assertEquals("keep-me", data.get("custom-setting"));
        // The updater writes the platform's line separator.
        assertTrue(Files.readString(file).replace("\r\n", "\n").startsWith("# Operator comment\n"));
        assertEquals(ORIGINAL, Files.readString(directory.resolve("punishments.yml.cult-v1.bak")));
    }

    @Test
    void runsOnlyOnceAndDoesNotDuplicateManuallyAddedEntries() throws Exception {
        Path file = write(ORIGINAL.replace("[Interact, Aim]", "[Interact, Aim, AttackMobVisibility]"));
        upgrade(file);
        String migrated = Files.readString(file);
        assertFalse(upgrade(file).migrated);
        assertEquals(migrated, Files.readString(file));
        assertEquals(
                List.of("Interact", "Aim", "AttackMobVisibility", "AttackPlayerVisibility"),
                checks(read(file), "Combat"));
        assertFalse(Files.exists(directory.resolve("punishments.yml.cult-v2.bak")));
    }

    @Test
    void respectsExplicitExclusionsAcrossGroupsIncludingBroadSelectors() throws Exception {
        Path file = write(ORIGINAL.replace(
                "[NoSlow, Sprint, Place, Break]", "[NoSlow, Sprint, Place, Break, '!AttackMob', '!KeepSprint']"));
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Knockback", "Explosion"), checks(data, "Knockback"));
        assertEquals(List.of("Interact", "Aim", "AttackPlayerVisibility"), checks(data, "Combat"));
        assertEquals(
                List.of(
                        "NoSlow",
                        "NoSneakSlow",
                        "Sprint",
                        "Place",
                        "Break",
                        "!AttackMob",
                        "!KeepSprint",
                        "SkinBlinker"),
                checks(data, "Misc"));
    }

    @Test
    void existingBroadSelectorsCoverNewChecksWithoutExtraEntries() throws Exception {
        Path file = write(ORIGINAL.replace("[Interact, Aim]", "[Interact, Aim, aTtAcK]")
                .replace("[Knockback, Explosion]", "[Knockback, Explosion, sPrInT]"));
        upgrade(file);
        assertEquals(List.of("Interact", "Aim", "aTtAcK"), checks(read(file), "Combat"));
        assertEquals(List.of("Knockback", "Explosion", "sPrInT"), checks(read(file), "Knockback"));
    }

    @Test
    void anEntryForExactlyOneCheckMeansNothingInAFileBeforeTheUpgrade() throws Exception {
        Path file = write(ORIGINAL.replace("[Knockback, Explosion]", "[Knockback, Explosion, '=KeepSprint']")
                .replace("[Interact, Aim]", "[Interact, Aim, '=Attack', '!=AttackPlayerVisibility']")
                .replace("[NoSlow, Sprint, Place, Break]", "[NoSlow, Sprint, Place, Break, '=Phase']"));
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Knockback", "Explosion", "=KeepSprint", "KeepSprint"), checks(data, "Knockback"));
        assertEquals(
                List.of(
                        "Interact",
                        "Aim",
                        "=Attack",
                        "!=AttackPlayerVisibility",
                        "AttackPlayerVisibility",
                        "AttackMobVisibility"),
                checks(data, "Combat"));
    }

    @Test
    void extendsRenamedGroupsWithTheirExistingCommands() throws Exception {
        Path file = write(ORIGINAL.replace("  Knockback:", "  VelocityRules:").replace("  Combat:", "  FightRules:"));
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Knockback", "Explosion", "KeepSprint"), checks(data, "VelocityRules"));
        assertEquals(
                List.of("Interact", "Aim", "AttackPlayerVisibility", "AttackMobVisibility"),
                checks(data, "FightRules"));
        assertEquals(
                List.of("9:2 custom-combat %player%"), group(data, "FightRules").get("commands"));
        assertNull(group(data, "Combat"));
        assertNull(group(data, "Knockback"));
    }

    @Test
    void createsMissingGroupsWithDefaultPunishmentCommands() throws Exception {
        Path file = write(
                "cult-config-version: 1\nPunishments:\n  Custom:\n    checks: [Reach]\n    commands: ['1:1 custom']\n");
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("KeepSprint"), checks(data, "Knockback"));
        assertEquals(List.of("AttackPlayerVisibility", "AttackMobVisibility"), checks(data, "Combat"));
        assertEquals(
                List.of("20:40 [alert]", "1:1 [log]"), group(data, "Combat").get("commands"));
        assertEquals(List.of("1:1 custom"), group(data, "Custom").get("commands"));
    }

    @Test
    void legacyBedrockUpgradeAndNewEntriesStackInOneUpdate() throws Exception {
        Path file = write(ORIGINAL.replace("cult-config-version: 1", "cult-config-version: 0")
                + "  Simulation:\n    checks: [Simulation, Timer]\n    commands: ['1:1 [log]']\n");
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Simulation", "Timer", "BedrockMovement", "Phase"), checks(data, "Simulation"));
        assertEquals(List.of("Knockback", "Explosion", "KeepSprint"), checks(data, "Knockback"));
        assertEquals(
                List.of("Interact", "Aim", "AttackPlayerVisibility", "AttackMobVisibility"), checks(data, "Combat"));
    }

    private static final String REVISION_2 = """
            cult-config-version: 2
            Punishments:
              Misc:
                remove-violations-after: 300
                checks:
                  - "Vehicle"
                  - "NoSlow"
                  - "Sprint"
                commands:
                  - "10:5 [alert]"
            """;

    @Test
    void insertsNoSneakSlowDirectlyBelowNoSlow() throws Exception {
        Path file = write(REVISION_2);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(2, result.oldVersion);
        assertEquals(7, result.newVersion);
        assertEquals(List.of("Vehicle", "NoSlow", "NoSneakSlow", "Sprint", "SkinBlinker"), checks(read(file), "Misc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "es", "fr", "it", "ja", "nl", "pt", "ru", "tr", "uk", "zh"})
    void bundledLanguagesAreAlreadyAtTheNewCultRevision(String language) throws Exception {
        try (var source = CultConfigSpecs.class.getResourceAsStream("/punishments/" + language + ".yml")) {
            assertNotNull(source);
            Map<String, Object> data = new Yaml().load(source);
            assertEquals(7, data.get("cult-config-version"));
            assertTrue(checks(data, "Knockback").contains("KeepSprint"));
            assertTrue(checks(data, "Combat").containsAll(List.of("AttackPlayerVisibility", "AttackEntityVisibility")));
            List<?> misc = checks(data, "Misc");
            assertEquals("NoSneakSlow", misc.get(misc.indexOf("NoSlow") + 1));
            assertEquals("SkinBlinker", misc.get(misc.indexOf("Exploit") + 1));
            assertTrue(misc.contains("!Cloud"));
            assertEquals(List.of("Cloud"), checks(data, "Cloud"));
            assertEquals(List.of("Crystal"), checks(data, "Crystal"));
            List<?> simulation = checks(data, "Simulation");
            assertEquals("Phase", simulation.get(simulation.indexOf("NoFall") + 1));
        }
    }

    private static final String REVISION_3 = """
            cult-config-version: 3
            Punishments:
              Misc:
                checks:
                  - "Chat"
                  - "Exploit"
                  - "Vehicle"
                commands:
                  - "10:5 [alert]"
            """;

    @Test
    void insertsSkinBlinkerBelowExploitAndAddsTheCloudGroup() throws Exception {
        Path file = write(REVISION_3);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(3, result.oldVersion);
        var data = read(file);
        assertEquals(List.of("Chat", "Exploit", "SkinBlinker", "Vehicle"), checks(data, "Misc"));
        assertEquals(List.of("Cloud"), checks(data, "Cloud"));
        assertEquals(
                List.of("1:1 [alert]", "1:1 [log]", "3:3 [webhook]", "3:3 [proxy]"),
                group(data, "Cloud").get("commands"));
        assertEquals(1800, group(data, "Cloud").get("remove-violations-after"));
    }

    @Test
    void keepsAnOperatorsCloudGroupAsItIs() throws Exception {
        Path file = write(
                REVISION_3
                        + "  Bans:\n    remove-violations-after: 600\n    checks: [Cloud]\n    commands: ['2:0 ban %player%']\n");
        upgrade(file);
        var data = read(file);
        assertNull(group(data, "Cloud"));
        assertEquals(List.of("Cloud"), checks(data, "Bans"));
        assertEquals(600, group(data, "Bans").get("remove-violations-after"));
        assertEquals(List.of("2:0 ban %player%"), group(data, "Bans").get("commands"));
    }

    private static final String REVISION_4 = """
            cult-config-version: 4
            Punishments:
              Simulation:
                checks:
                  - "Simulation"
                  - "BedrockMovement"
                  - "GroundSpoof"
                  - "Timer"
                  - "NoFall"
                commands:
                  - "100:40 [alert]"
              Misc:
                remove-violations-after: 300
                checks:
                  - "Vehicle"
                  - "NoSlow"
                  - "NoSneakSlow"
                  - "Sprint"
                  - "MultiActions"
                  - "Place"
                  - "Baritone"
                  - "Break"
                  - "TransactionOrder"
                  - "Elytra"
                  - "Chat"
                  - "Exploit"
                  - "SkinBlinker"
                commands:
                  - "10:5 [alert]"
                  - "1:1 [log]"
                  - "20:10 [webhook]"
                  - "20:10 [proxy]"
              Cloud:
                remove-violations-after: 1800
                checks:
                  - "Cloud"
                commands:
                  - "1:1 [alert]"
            """;

    @Test
    void addsPhaseToTheSimulationGroupAfterNoFall() throws Exception {
        Path file = write(REVISION_4);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(4, result.oldVersion);
        assertEquals(7, result.newVersion);
        assertEquals(
                List.of("Simulation", "BedrockMovement", "GroundSpoof", "Timer", "NoFall", "Phase"),
                checks(read(file), "Simulation"));
    }

    @Test
    void leavesPhaseToAGroupThatAlreadySelectsOrExcludesIt() throws Exception {
        Path own = write(REVISION_4 + "  Movement:\n    checks: [Phase]\n    commands: ['1:1 [alert]']\n");
        upgrade(own);
        assertEquals(
                List.of("Simulation", "BedrockMovement", "GroundSpoof", "Timer", "NoFall"),
                checks(read(own), "Simulation"));
        assertEquals(List.of("Phase"), checks(read(own), "Movement"));

        Path excluded = write(REVISION_4.replace("      - \"NoFall\"", "      - \"NoFall\"\n      - \"!Phase\""));
        upgrade(excluded);
        assertEquals(
                List.of("Simulation", "BedrockMovement", "GroundSpoof", "Timer", "NoFall", "!Phase"),
                checks(read(excluded), "Simulation"));
    }

    private static final String DOTTED_GROUP = """
            cult-config-version: 5
            Punishments:
              Movement.Java:
                remove-violations-after: 300
                checks:
                  - Simulation
                  - GroundSpoof
                  - Timer
                  - NoFall
                commands:
                  - "100:40 [alert]"
            """;

    @ParameterizedTest
    @ValueSource(strings = {"Movement.Java", "\"Movement.Java\"", "'Movement.Java'"})
    void extendsAGroupWhoseNameHasDotsWithoutLosingItsChecks(String key) throws Exception {
        Path file = write(DOTTED_GROUP.replace("Movement.Java", key));
        upgrade(file);
        var data = read(file);
        Map<?, ?> groups = (Map<?, ?>) data.get("Punishments");
        assertEquals(Set.of("Movement.Java", "Crystal"), groups.keySet());
        assertEquals(List.of("Simulation", "GroundSpoof", "Timer", "NoFall", "Phase"), checks(data, "Movement.Java"));
        assertEquals(List.of("100:40 [alert]"), group(data, "Movement.Java").get("commands"));
        // PunishmentManager reads the groups as Configuralize's list of their values.
        var rules = PunishmentRules.parse(new ArrayList<>(groups.values()));
        assertNull(rules.failure());
        var movement = rules.groups().get(List.copyOf(groups.keySet()).indexOf("Movement.Java"));
        for (String check : List.of("simulation", "groundspoof", "timer", "nofall", "phase")) {
            assertTrue(movement.holds(check, null), check);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "  Simulation: {checks: [Simulation, GroundSpoof, Timer, NoFall], commands: ['100:40 [alert]']}\n",
                "  Simulation: {\n    checks: [Simulation, GroundSpoof,\n      Timer, NoFall],\n"
                        + "    commands: ['100:40 [alert]']\n  }\n",
                "  Simulation:\n    checks: [Simulation, GroundSpoof,\n      Timer, NoFall]\n"
                        + "    commands: ['100:40 [alert]']\n"
            })
    void extendsAFlowStyleGroupAsValidYaml(String simulation) throws Exception {
        Path file = write("cult-config-version: 5\nPunishments:\n" + simulation
                + "  Misc:\n    checks: [Vehicle]  # kept\n    commands: ['1:1 [log]']\n");
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Simulation", "GroundSpoof", "Timer", "NoFall", "Phase"), checks(data, "Simulation"));
        assertEquals(List.of("100:40 [alert]"), group(data, "Simulation").get("commands"));
        assertEquals(List.of("Vehicle"), checks(data, "Misc"));
        assertTrue(Files.readString(file).contains("# kept"));
        assertNull(PunishmentRules.parse(new ArrayList<>(((Map<?, ?>) data.get("Punishments")).values()))
                .failure());
    }

    @Test
    void addsGroupsInsideAFlowStylePunishmentsMap() throws Exception {
        Path file = write("cult-config-version: 1\n"
                + "Punishments: {Custom: {checks: [Reach], commands: ['1:1 custom']}}  # compact\n");
        upgrade(file);
        var data = read(file);
        assertEquals(List.of("Reach"), checks(data, "Custom"));
        assertEquals(List.of("1:1 custom"), group(data, "Custom").get("commands"));
        assertEquals(List.of("KeepSprint"), checks(data, "Knockback"));
        assertEquals(List.of("Cloud"), checks(data, "Cloud"));
        assertEquals(1800, group(data, "Cloud").get("remove-violations-after"));
        assertEquals(7, data.get("cult-config-version"));
        assertTrue(Files.readString(file).contains("# compact"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // Block-style selectors aliasing a list written elsewhere, in either style.
                "base-checks: &checks\n  - Simulation\nPunishments:\n  Simulation:\n    checks: *checks\n"
                        + "    commands: ['1:1 [alert]']\n",
                "base-checks: &checks [Simulation]\nPunishments:\n  Simulation:\n    checks: *checks\n"
                        + "    commands: ['1:1 [alert]']\n",
                // A flow-style group holding an anchor another group aliases.
                "Punishments:\n  Simulation: {checks: [Simulation], commands: &commands ['1:1 [alert]']}\n"
                        + "  Combat: {checks: [Reach], commands: *commands}\n",
                // An anchored flow-style group, and anchored inline selectors.
                "Punishments:\n  Simulation: &sim {checks: [Simulation], commands: ['1:1 [alert]']}\n  Copy: *sim\n",
                "Punishments:\n  Simulation:\n    checks: &sim [Simulation]\n    commands: ['1:1 [alert]']\n"
                        + "  Copy:\n    checks: *sim\n    commands: ['1:1 [log]']\n"
            })
    void extendsAGroupAsYamlWhoseAnchorsAndAliasesStillResolve(String punishments) throws Exception {
        Path file = write("cult-config-version: 5\n" + punishments);
        assertTrue(upgrade(file).migrated);
        var data = read(file);
        assertEquals(7, data.get("cult-config-version"));
        assertEquals(List.of("Simulation", "Phase"), checks(data, "Simulation"));
        assertEquals(List.of("1:1 [alert]"), group(data, "Simulation").get("commands"));
    }

    @Test
    void extendsAGroupThatAliasesAWholeGroupWrittenElsewhere() throws Exception {
        Path file = write("""
                cult-config-version: 5
                base-group: &rules
                  checks: [Simulation, NoFall]
                  commands: ['1:1 [alert]']
                Punishments:
                  Simulation: *rules  # shared
                  Copy: *rules
                """);
        assertTrue(upgrade(file).migrated);
        var data = read(file);
        assertEquals(7, data.get("cult-config-version"));
        assertEquals(List.of("Simulation", "NoFall", "Phase"), checks(data, "Simulation"));
        assertEquals(List.of("1:1 [alert]"), group(data, "Simulation").get("commands"));
        // The anchor and the other group naming it keep their own selectors.
        assertEquals(List.of("Simulation", "NoFall"), ((Map<?, ?>) data.get("base-group")).get("checks"));
        assertEquals(List.of("Simulation", "NoFall"), checks(data, "Copy"));
        assertTrue(Files.readString(file).contains("# shared"));
    }

    @Test
    void leavesTheFileAndItsVersionAsTheyWereWhenAPatchWouldBreakIt() throws Exception {
        // The new Simulation group rewrites the one-line Punishments map, which cannot keep the anchor `other` names.
        String original = """
                cult-config-version: 5
                Punishments: {Custom: {checks: [Reach], commands: &cmds ['1:1 custom']}}
                other: *cmds
                """;
        Path file = write(original);
        assertThrows(IOException.class, () -> upgrade(file));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void excludesTheCloudChecksFromAnUnmodifiedDefaultMisc() throws Exception {
        Path file = write(REVISION_4);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(4, result.oldVersion);
        var data = read(file);
        List<?> misc = checks(data, "Misc");
        assertEquals("!Cloud", misc.get(misc.size() - 1));
        assertEquals(14, misc.size());
        assertEquals(List.of("Cloud"), checks(data, "Cloud"));
    }

    @Test
    void leavesAnEditedMiscAsItIs() throws Exception {
        Path selectors = write(REVISION_4.replace("      - \"Chat\"\n", ""));
        upgrade(selectors);
        assertFalse(checks(read(selectors), "Misc").contains("!Cloud"));

        Path commands = write(REVISION_4.replace("\"20:10 [proxy]\"", "\"20:10 kick %player%\""));
        upgrade(commands);
        assertFalse(checks(read(commands), "Misc").contains("!Cloud"));

        Path decay = write(REVISION_4.replace("remove-violations-after: 300", "remove-violations-after: 600"));
        upgrade(decay);
        assertFalse(checks(read(decay), "Misc").contains("!Cloud"));
    }

    private static final String REVISION_5 = """
            cult-config-version: 5
            Punishments:
              Misc:
                checks: [MultiActions, PacketOrder]
                commands: ['10:5 [alert]']
              Combat:
                checks: [Interact, Aim]
                commands: ['20:40 [alert]']
            """;

    @Test
    void addsTheCrystalGroupWithoutABanCommand() throws Exception {
        Path file = write(REVISION_5);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(5, result.oldVersion);
        assertEquals(7, result.newVersion);
        var data = read(file);
        assertEquals(List.of("Crystal"), checks(data, "Crystal"));
        assertEquals(
                List.of("10:5 [alert]", "1:1 [log]", "20:10 [webhook]", "20:10 [proxy]"),
                group(data, "Crystal").get("commands"));
        assertEquals(300, group(data, "Crystal").get("remove-violations-after"));
        assertEquals(List.of("MultiActions", "PacketOrder"), checks(data, "Misc"));
        assertEquals(List.of("Interact", "Aim"), checks(data, "Combat"));
        for (String check : List.of("CrystalA", "CrystalB", "CrystalC", "CrystalD")) {
            assertTrue(PunishmentRules.holds(List.of("Crystal"), check, null), check);
        }
    }

    @Test
    void keepsAnOperatorsCrystalSelectorAsItIs() throws Exception {
        Path held = write(REVISION_5 + "  Bans:\n    checks: [Crystal]\n    commands: ['5:0 ban %player%']\n");
        upgrade(held);
        assertNull(group(read(held), "Crystal"));

        Path excluded = write(REVISION_5.replace("[MultiActions, PacketOrder]", "[MultiActions, PacketOrder, '!Crystal']"));
        upgrade(excluded);
        assertNull(group(read(excluded), "Crystal"));
    }

    private static final String REVISION_6 = """
            cult-config-version: 6
            Punishments:
              Simulation:
                checks: [Simulation, GroundSpoof, Timer, NoFall]
                commands: ['100:40 [alert]']
              Crystal:
                remove-violations-after: 300
                checks: [Crystal]
                commands: ['10:5 [alert]']
            """;

    @Test
    void addsPhaseToAFileTheCrystalRevisionStamped() throws Exception {
        Path file = write(REVISION_6);
        var result = upgrade(file);
        assertTrue(result.migrated);
        assertEquals(6, result.oldVersion);
        assertEquals(7, result.newVersion);
        var data = read(file);
        assertEquals(List.of("Simulation", "GroundSpoof", "Timer", "NoFall", "Phase"), checks(data, "Simulation"));
        assertEquals(List.of("Crystal"), checks(data, "Crystal"));
        assertEquals(List.of("10:5 [alert]"), group(data, "Crystal").get("commands"));
    }

    private Path write(String content) throws Exception {
        Path file = directory.resolve("punishments.yml");
        Files.writeString(file, content);
        return file;
    }

    private ConfigUpdater.Result upgrade(Path file) throws Exception {
        return new ConfigUpdater(
                        CultConfigSpecs.class, Logger.getLogger(getClass().getName()))
                .update(file.toFile(), CultConfigSpecs.cultConfig("/punishments/"));
    }

    private Map<String, Object> read(Path file) throws Exception {
        return new Yaml().load(Files.readString(file));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> group(Map<String, Object> data, String name) {
        return (Map<String, Object>) ((Map<?, ?>) data.get("Punishments")).get(name);
    }

    private static List<?> checks(Map<String, Object> data, String name) {
        return (List<?>) group(data, name).get("checks");
    }
}
