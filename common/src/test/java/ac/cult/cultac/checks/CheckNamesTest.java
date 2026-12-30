package ac.cult.cultac.checks;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsI;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsJ;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsK;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsL;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CheckNamesTest {
    @Test
    void aFormerNameCannotReachTheNewestVersionOrShareOne() {
        CheckNames names = CheckNames.of("New");
        assertThrows(IllegalArgumentException.class, () -> names.formerly(CheckNames.LATEST, "Old"));
        assertThrows(IllegalArgumentException.class, () -> names.formerly(0, "Old"));
        assertThrows(IllegalArgumentException.class, () -> names.formerly(1, "Old").formerly(1, "Older"));
    }

    @Test
    void aStampThisBuildCannotReadIsRefused() {
        for (Object stamp : new Object[] {CheckNames.LATEST + 1, 0, -1, "two", 1.5, true}) {
            for (String key : new String[] {CheckNames.CONFIG_KEY, CheckNames.PUNISHMENTS_KEY}) {
                var config = StampedConfig.of(Map.of(key, stamp));
                var refusal = assertThrows(IllegalStateException.class, () -> CheckNames.validate(config));
                assertTrue(refusal.getMessage().contains(key + " is " + stamp), refusal.getMessage());
            }
        }
        assertDoesNotThrow(() -> CheckNames.validate(StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, "2"))));
    }

    @Test
    void punishmentsOfVersion2SelectMultiActionsJAloneAndOfVersion3SelectAllOfInventoryD() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Groups"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            List<Check> merged = merged(player);
            player.punishmentManager.reload(punishments(2, "MultiActionsJ"));
            assertEquals(List.of(false, true, false, false, false), enabled(merged));
            player.punishmentManager.reload(punishments(2, "InventoryD"));
            assertEquals(List.of(false, false, false, false, false), enabled(merged));
            player.punishmentManager.reload(punishments(3, "InventoryD"));
            assertEquals(List.of(true, true, true, true, true), enabled(merged));
            player.punishmentManager.reload(punishments(3, "MultiActionsJ"));
            assertEquals(List.of(false, false, false, false, false), enabled(merged));
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void punishmentsOfEachVersionSelectTheSwingByItsNameThere() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Swings"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            List<Check> merged = merged(player);
            List<Boolean> none = List.of(false, false, false, false, false);
            List<Boolean> swing = List.of(false, false, false, false, true);
            List<Boolean> others = List.of(true, true, true, true, false);
            List<Boolean> all = List.of(true, true, true, true, true);
            Map<String, List<List<Boolean>>> selected = new LinkedHashMap<>();
            selected.put("MultiActionsS", List.of(swing, swing, none, none, none));
            selected.put("InventoryD", List.of(none, none, all, all, others));
            selected.put("InventoryL", List.of(none, none, none, none, swing));
            selected.put("Inventory", List.of(none, none, all, all, all));
            selected.put("=InventoryD", List.of(none, none, none, none, others));
            selected.put("=InventoryL", List.of(none, none, none, none, swing));
            selected.forEach((selector, byVersion) -> {
                for (int version = CheckNames.FIRST; version <= byVersion.size(); version++) {
                    player.punishmentManager.reload(punishments(version, selector));
                    assertEquals(byVersion.get(version - 1), enabled(merged), selector + " in version " + version);
                }
            });
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    private static List<Check> merged(CultPlayer player) {
        return List.of(
                player.checkManager.getCheck(MultiActionsI.class),
                player.checkManager.getCheck(MultiActionsJ.class),
                player.checkManager.getCheck(MultiActionsK.class),
                player.checkManager.getCheck(MultiActionsL.class),
                player.checkManager.getCheck(MultiActionsS.class));
    }

    private static List<Boolean> enabled(List<Check> checks) {
        return checks.stream().map(Check::isEnabled).toList();
    }

    private static ConfigManager punishments(int version, String selector) {
        Map<String, Object> group =
                new LinkedHashMap<>(Map.of("checks", List.of(selector), "commands", List.of("5:5 [alert]")));
        return StampedConfig.of(Map.of(CheckNames.PUNISHMENTS_KEY, version, "Punishments", List.of(group)));
    }

    @Test
    void aChecksOwnSettingsAreReadUnderTheNameOfThatVersion() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Keys"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            Check attack = player.checkManager.getCheck(AttackEntityVisibility.class);
            Map<String, Object> settings =
                    Map.of("AttackMobVisibility.setbackvl", 3.0, "AttackEntityVisibility.setbackvl", 7.0);
            attack.reload(StampedConfig.of(settings));
            assertEquals(3.0, attack.getSetbackVL());

            Map<String, Object> stamped = new HashMap<>(settings);
            stamped.put(CheckNames.CONFIG_KEY, 2);
            attack.reload(StampedConfig.of(stamped));
            assertEquals(7.0, attack.getSetbackVL());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }
}
