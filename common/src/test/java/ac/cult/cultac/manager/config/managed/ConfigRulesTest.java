package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.manager.config.managed.ConfigRules.Rule;
import ac.cult.cultac.manager.config.managed.ConfigRules.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The rules file the plugin shares with the cloud service, and the key vocabulary. */
class ConfigRulesTest {
    private final ConfigRules rules = ConfigRules.get();

    /** Every key each file the jar ships holds, by the file. */
    static Map<Path, Set<String>> shippedKeys() throws Exception {
        Path resources = Path.of(
                        ConfigRulesTest.class.getResource("/config/en.yml").toURI())
                .getParent()
                .getParent();
        Map<Path, Set<String>> keys = new TreeMap<>();
        for (String folder : List.of("config", "messages", "discord", "punishments", "database", "databases")) {
            try (var files = Files.walk(resources.resolve(folder))) {
                for (Path file :
                        files.filter(each -> each.toString().endsWith(".yml")).toList()) {
                    Set<String> found = new TreeSet<>();
                    collect("", new Yaml().load(Files.readString(file)), found);
                    keys.put(resources.relativize(file), found);
                }
            }
        }
        return keys;
    }

    private static void collect(String prefix, Map<?, ?> section, Set<String> keys) {
        section.forEach((name, value) -> {
            String key = prefix + name;
            // The punishment groups have keys of their own.
            if (key.equals("Punishments")) return;
            if (value instanceof Map<?, ?> inner && !inner.isEmpty()) collect(key + ".", inner, keys);
            else keys.add(key);
        });
    }

    @Test
    void aRuleSaysWhatItsTypeNeeds() {
        for (String key : rules.settings()) {
            Rule rule = rules.rule(key);
            if (rule.type() == Type.NUMBER) {
                assertNotNull(rule.min(), key);
                assertNotNull(rule.max(), key);
            }
            assertEquals(rule.type() == Type.CHOICE, !rule.choices().isEmpty(), key);
            assertTrue(Set.of("now", "join", "restart", "start").contains(rule.applies()), key);
            if (rule.type() == Type.MESSAGE) assertNotNull(ConfigChecker.shipped(key), key);
        }
    }

    @Test
    void aKeyReadsAsWhatItNamesAndPrintsAsItWas() {
        Map<String, ConfigKey> keys = Map.of(
                "Timer.setbackvl", new ConfigKey.Setting("Timer.setbackvl"),
                "al:Timer", new ConfigKey.CheckField("al", "Timer"),
                "on:c:AimAssist(AimLock)", new ConfigKey.CheckField("on", "c:AimAssist(AimLock)"),
                "g:strong:steps", new ConfigKey.GroupField("strong", "steps"),
                "g:strong+c:AimAssist1", new ConfigKey.Member("strong", "c:AimAssist1"),
                "g:strong+PlayerReach", new ConfigKey.Member("strong", "PlayerReach"),
                "cmd:ban", new ConfigKey.SharedCommand("ban"));
        keys.forEach((text, key) -> {
            assertEquals(key, ConfigKey.parse(text));
            assertEquals(text, key.text());
        });
        for (String nothing : List.of(
                "g:Strong:steps",
                "g::on",
                "g:" + "a".repeat(25) + ":on",
                "g:strong:checks",
                "g:strong+",
                "cmd:op",
                "staff:reasons",
                "st:c:AimAssist1",
                "auto",
                "xx:Timer",
                "al:",
                "")) {
            assertEquals(new ConfigKey.Setting(nothing), ConfigKey.parse(nothing));
            assertEquals(nothing, ConfigKey.parse(nothing).text());
            assertFalse(new ConfigChecker(rules).known(nothing), nothing);
        }
        assertEquals("strong", ConfigKey.groupOf("g:strong+Timer"));
        assertEquals("strong", ConfigKey.groupOf("g:strong:win"));
        assertNull(ConfigKey.groupOf("al:Timer"));
        assertEquals("c:AimAssist(AimLock)", ConfigKey.cloud("AimAssist (Aim Lock)"));
    }

    @Test
    void aSettingOfARenamedCheckStandsUnderItsNameOfThatVersion() {
        assertEquals(List.of("Reach.threshold"), ServerChecks.settingKeys("Reach.threshold", CheckNames.FIRST));
        assertEquals(List.of("InventoryD.decay"), ServerChecks.settingKeys("InventoryD.decay", CheckNames.LATEST));
        assertEquals(
                List.of("MultiActionsI.decay", "MultiActionsJ.decay", "MultiActionsK.decay", "MultiActionsL.decay"),
                ServerChecks.settingKeys("InventoryD.decay", 2));
        assertEquals(List.of("MultiActionsF.cancelvl"), ServerChecks.settingKeys("MultiActionsD.cancelvl", 2));
        List<String> unmoved = new ArrayList<>(rules.settings());
        unmoved.removeIf(key -> ServerChecks.settingKeys(key, CheckNames.FIRST).equals(List.of(key)));
        assertEquals(
                Set.of(
                        "InventoryD.cancelvl",
                        "InventoryD.decay",
                        "MultiActionsD.cancelvl",
                        "MultiActionsD.decay",
                        "MultiActionsE.cancelvl",
                        "MultiActionsE.decay"),
                Set.copyOf(unmoved));
    }
}
