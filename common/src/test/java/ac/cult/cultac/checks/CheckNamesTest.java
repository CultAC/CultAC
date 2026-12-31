package ac.cult.cultac.checks;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.badpackets.FreecamA;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsC;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsI;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsJ;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsK;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsL;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractPlayerVisibility;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CheckNamesTest {
    @Test
    void forClassCachesNamesPerAnnotatedClass() {
        CheckNames first = CheckNames.forClass(AttackEntityVisibility.class);
        assertNotNull(first);
        assertSame(first, CheckNames.forClass(AttackEntityVisibility.class));
        assertEquals("AttackMobVisibility", first.in(1));
        assertEquals("AttackEntityVisibility", first.in(2));
        assertNull(CheckNames.forClass(Object.class));
    }

    @Test
    void aCheckKeepsAFormerNameUpToTheVersionItWasRenamedAfter() {
        CheckNames names = CheckNames.of("AttackEntityVisibility").formerly(1, "AttackMobVisibility");
        assertEquals("AttackMobVisibility", names.in(1));
        assertEquals("AttackEntityVisibility", names.in(2));
        assertEquals("AttackEntityVisibility", names.latest());
    }

    @Test
    void aFormerNameCannotReachTheNewestVersionOrShareOne() {
        CheckNames names = CheckNames.of("New");
        assertThrows(IllegalArgumentException.class, () -> names.formerly(CheckNames.LATEST, "Old"));
        assertThrows(IllegalArgumentException.class, () -> names.formerly(0, "Old"));
        assertThrows(IllegalArgumentException.class, () -> names.formerly(1, "Old").formerly(1, "Older"));
    }

    @Test
    void aFileWithoutAStampIsWrittenInTheFirstVersion() {
        assertEquals(CheckNames.FIRST, CheckNames.version(StampedConfig.of(Map.of()), CheckNames.CONFIG_KEY));
        assertEquals(CheckNames.FIRST, CheckNames.version(StampedConfig.of(Map.of()), CheckNames.PUNISHMENTS_KEY));
        assertDoesNotThrow(() -> CheckNames.validate(StampedConfig.of(Map.of())));
    }

    @Test
    void eachFileIsReadInItsOwnVersion() {
        var config = StampedConfig.of(Map.of(CheckNames.PUNISHMENTS_KEY, 2));
        assertEquals(1, CheckNames.version(config, CheckNames.CONFIG_KEY));
        assertEquals(2, CheckNames.version(config, CheckNames.PUNISHMENTS_KEY));
        assertDoesNotThrow(() -> CheckNames.validate(config));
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
    void aCheckReportsTheNameOfTheVersionConfigYmlIsWrittenIn() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Names"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            Check attack = player.checkManager.getCheck(AttackEntityVisibility.class);
            Check players = player.checkManager.getCheck(InteractPlayerVisibility.class);
            Check entities = player.checkManager.getCheck(InteractEntityVisibility.class);

            // The punishments.yml stamp does not move the names a check reports.
            for (ConfigManager config : new ConfigManager[] {
                StampedConfig.of(Map.of()), StampedConfig.of(Map.of(CheckNames.PUNISHMENTS_KEY, 2))
            }) {
                attack.reload(config);
                players.reload(config);
                entities.reload(config);
                assertEquals("AttackMobVisibility", attack.getCheckName());
                assertEquals("AttackMobVisibility", attack.getConfigName());
                assertEquals("AttackMobVisibility", attack.getDisplayName());
                assertEquals("InteractEntityVisibility", players.getCheckName());
                assertEquals("InteractEntityVisibility", players.getConfigName());
                assertEquals("InteractEntityVisibility", entities.getCheckName());
            }

            var renamed = StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, 2));
            attack.reload(renamed);
            players.reload(renamed);
            entities.reload(renamed);
            assertEquals("AttackEntityVisibility", attack.getCheckName());
            assertEquals("AttackEntityVisibility", attack.getConfigName());
            assertEquals("AttackEntityVisibility", attack.getDisplayName());
            assertEquals("InteractPlayerVisibility", players.getCheckName());
            assertEquals("InteractPlayerVisibility", players.getConfigName());
            assertEquals("InteractEntityVisibility", entities.getCheckName());

            // What history and the cloud key a check by never moves.
            assertEquals("cult.attack.mob.visibility", attack.getStableKey());
            assertEquals("AttackEntityVisibility", attack.getLatestName());
            assertEquals("InteractPlayerVisibility", players.getLatestName());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void permissionNodesCarryTheNamesOfThatVersionSoTheSplitChecksAreExemptedApart() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Nodes"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            PlatformPlayer platform = mock(PlatformPlayer.class);
            when(platform.hasPermission("cult.exempt.interactentityvisibility")).thenReturn(true);
            when(platform.hasPermission("cult.exempt.attackmobvisibility")).thenReturn(true);
            player.platformPlayer = platform;
            Check attack = player.checkManager.getCheck(AttackEntityVisibility.class);
            Check players = player.checkManager.getCheck(InteractPlayerVisibility.class);
            Check entities = player.checkManager.getCheck(InteractEntityVisibility.class);
            List<Check> checks = List.of(attack, players, entities);

            // One check up to name version 1: its node exempts both halves.
            checks.forEach(check -> check.reload(StampedConfig.of(Map.of())));
            checks.forEach(Check::updatePermissions);
            assertTrue(attack.isExemptPermission());
            assertTrue(players.isExemptPermission());
            assertTrue(entities.isExemptPermission());

            // The reload that moves config.yml to version 2 reads the nodes of version 2 at once.
            checks.forEach(check -> check.reload(StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, 2))));
            assertFalse(attack.isExemptPermission());
            assertFalse(players.isExemptPermission());
            assertTrue(entities.isExemptPermission());

            when(platform.hasPermission("cult.exempt.interactplayervisibility")).thenReturn(true);
            when(platform.hasPermission("cult.exempt.interactentityvisibility")).thenReturn(false);
            when(platform.hasPermission("cult.exempt.attackentityvisibility")).thenReturn(true);
            checks.forEach(Check::updatePermissions);
            assertTrue(attack.isExemptPermission());
            assertTrue(players.isExemptPermission());
            assertFalse(entities.isExemptPermission());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void version3MovesTheInventoryChecksOutOfMultiActionsAndNamesFiveOfThemInventoryD() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Inv"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            PlatformPlayer platform = mock(PlatformPlayer.class);
            when(platform.hasPermission("cult.exempt.multiactionsj")).thenReturn(true);
            player.platformPlayer = platform;
            Check swing = player.checkManager.getCheck(MultiActionsE.class);
            Check click = player.checkManager.getCheck(MultiActionsC.class);
            List<Check> merged = merged(player);

            for (int version = CheckNames.FIRST; version <= 2; version++) {
                var config = StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, version));
                swing.reload(config);
                click.reload(config);
                merged.forEach(check -> check.reload(config));
                merged.forEach(Check::updatePermissions);
                assertEquals("MultiActionsE", swing.getCheckName());
                assertEquals("MultiActionsC", click.getConfigName());
                assertEquals(
                        List.of("MultiActionsI", "MultiActionsJ", "MultiActionsK", "MultiActionsL", "MultiActionsS"),
                        merged.stream().map(Check::getCheckName).toList());
                assertEquals(
                        List.of(false, true, false, false, false),
                        merged.stream().map(Check::isExemptPermission).toList());
            }

            var renamed = StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, 3));
            swing.reload(renamed);
            click.reload(renamed);
            merged.forEach(check -> check.reload(renamed));
            assertEquals("MultiActionsC", swing.getCheckName());
            assertEquals("InventoryA", click.getConfigName());
            for (Check check : merged) {
                assertEquals("InventoryD", check.getCheckName());
                assertEquals("InventoryD", check.getConfigName());
                assertFalse(check.isExemptPermission());
            }
            when(platform.hasPermission("cult.exempt.inventoryd")).thenReturn(true);
            merged.forEach(Check::updatePermissions);
            assertTrue(merged.stream().allMatch(Check::isExemptPermission));

            // Each action's flags stay keyed by its own stable key.
            assertEquals(
                    List.of(
                            "cult.multiactions.inventory_attack",
                            "cult.multiactions.inventory_use",
                            "cult.multiactions.inventory_place",
                            "cult.multiactions.inventory_break",
                            "cult.multiactions.inventory_swing"),
                    merged.stream().map(Check::getStableKey).toList());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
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
    void version4NamesFreecamFreecamA() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Cam"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            PlatformPlayer platform = mock(PlatformPlayer.class);
            when(platform.hasPermission("cult.exempt.freecam")).thenReturn(true);
            player.platformPlayer = platform;
            Check freecam = player.checkManager.getCheck(FreecamA.class);

            for (int version = CheckNames.FIRST; version <= 3; version++) {
                freecam.reload(StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, version)));
                freecam.updatePermissions();
                assertEquals("Freecam", freecam.getCheckName());
                assertEquals("Freecam", freecam.getConfigName());
                assertTrue(freecam.isExemptPermission());
            }

            freecam.reload(StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, 4)));
            freecam.updatePermissions();
            assertEquals("FreecamA", freecam.getCheckName());
            assertEquals("FreecamA", freecam.getConfigName());
            assertEquals("FreecamA", freecam.getLatestName());
            assertFalse(freecam.isExemptPermission());
            when(platform.hasPermission("cult.exempt.freecama")).thenReturn(true);
            freecam.updatePermissions();
            assertTrue(freecam.isExemptPermission());
            assertEquals("cult.badpackets.repeated_position", freecam.getStableKey());

            player.punishmentManager.reload(punishments(3, "Freecam"));
            assertTrue(freecam.isEnabled());
            player.punishmentManager.reload(punishments(4, "FreecamA"));
            assertTrue(freecam.isEnabled());
            player.punishmentManager.reload(punishments(3, "FreecamA"));
            assertFalse(freecam.isEnabled());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void version5NamesTheSwingOfInventoryDInventoryL() {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(uuid, ".Check_Swing"), channel);
        CultPlayer player = new CultPlayer(user);
        try {
            PlatformPlayer platform = mock(PlatformPlayer.class);
            when(platform.hasPermission("cult.exempt.inventoryd")).thenReturn(true);
            player.platformPlayer = platform;
            Check swing = player.checkManager.getCheck(MultiActionsS.class);
            List<String> names = new ArrayList<>();
            List<Boolean> exempt = new ArrayList<>();
            for (int version = CheckNames.FIRST; version <= 5; version++) {
                swing.reload(StampedConfig.of(Map.of(CheckNames.CONFIG_KEY, version)));
                swing.updatePermissions();
                assertEquals(swing.getCheckName(), swing.getConfigName());
                names.add(swing.getCheckName());
                exempt.add(swing.isExemptPermission());
            }
            assertEquals(List.of("MultiActionsS", "MultiActionsS", "InventoryD", "InventoryD", "InventoryL"), names);
            assertEquals(List.of(false, false, true, true, false), exempt);
            when(platform.hasPermission("cult.exempt.inventoryl")).thenReturn(true);
            swing.updatePermissions();
            assertTrue(swing.isExemptPermission());
            assertEquals("cult.multiactions.inventory_swing", swing.getStableKey());

            assertEquals(
                    List.of("cult.multiactions.inventory_swing"),
                    CheckCatalog.ENTRIES.stream()
                            .filter(entry -> !entry.name(4).equals(entry.name(5)))
                            .map(CheckCatalog.Entry::stableKey)
                            .toList());
        } finally {
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void anInventoryDInChecksOffLeavesTheSwingOn() {
        for (int version = CheckNames.FIRST; version <= 5; version++) {
            BaseConfigManager config = new BaseConfigManager();
            config.load(StampedConfig.of(
                    Map.of(CheckNames.CONFIG_KEY, version, BaseConfigManager.CHECKS_OFF_KEY, List.of("InventoryD"))));
            assertFalse(config.getChecksOff().contains("cult.multiactions.inventory_swing"), "version " + version);
            for (String name : List.of("MultiActionsS", "InventoryL")) {
                config.load(StampedConfig.of(
                        Map.of(CheckNames.CONFIG_KEY, version, BaseConfigManager.CHECKS_OFF_KEY, List.of(name))));
                assertTrue(config.getChecksOff().contains("cult.multiactions.inventory_swing"), name);
            }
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
