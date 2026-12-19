package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BanCommandTest {
    @Test
    void classifiesTheTemplateAndLeavesTheConsoleCommandIntact() {
        for (String command : List.of(
                "ban %player%",
                "/minecraft:ban %player%",
                "litebans:Ban -s %player% reason",
                "advancedban:ban %player%",
                "banraw %player%",
                "dbanraw %player%",
                "ipban %player%",
                "banip %player%",
                "gban %player% Cheating",
                "TempBan %player% 1d",
                "essentials:tempban %player% 7d",
                "ban another %player%",
                "dbanraw %player% blacklisted_modifications 30 60 %group_flags%")) {
            assertEquals(new BanCommand(command, true), BanCommand.parse(command));
        }
        for (String command : List.of(
                "unban %player%",
                "litebans:unban %player%",
                "kick %player%",
                "litebans:kick %player%",
                "kick %player% You are banned",
                "kick %player% ban evasion",
                "warn %player% [ban]",
                "cmi ban %player% Cheating",
                "say banned %player%",
                "broadcast Cult banned %player%",
                "network ban",
                "[alert]",
                "[proxy] %player% was banned",
                "")) {
            assertEquals(new BanCommand(command, false), BanCommand.parse(command), command);
        }
    }

    @Test
    void onlyMatchingRulesSupplyTheGroupName() {
        var rule = Map.of("checks", List.of("Example"));
        var entries = List.of(Map.entry("Combat", rule));
        assertEquals("Combat", PunishGroup.name(entries, 0, rule));
        assertEquals("Group 1", PunishGroup.name(entries, 0, Map.of()));
        assertEquals("Group 2", PunishGroup.name(List.of(), 1, rule));
    }

    @Test
    void theMarkerCannotTurnBuiltInActionsIntoBans() {
        for (String action : List.of("[alert]", "[alert:custom]", "[proxy]", "[log]", "[webhook]")) {
            assertFalse(BanCommand.parse("[ban] " + action).ban());
        }
        assertFalse(BanCommand.parse("[ban]").ban());
    }

    @Test
    void theMarkerIsNeverExecutedAndWorksWithSubcommands() {
        assertEquals(new BanCommand("moderate remove %player%", true), BanCommand.parse("[ban] moderate remove %player%"));
        assertEquals(new BanCommand("cmi ban %player%", true), BanCommand.parse("[BAN] cmi ban %player%"));
    }
}
