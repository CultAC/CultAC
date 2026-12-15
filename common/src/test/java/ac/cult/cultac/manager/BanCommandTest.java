package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
                "cmi ban %player% Cheating",
                "say ban %player%",
                "ban another %player%",
                "network ban")) {
            assertEquals(new BanCommand(command, "ban"), BanCommand.parse(command));
        }
        for (String command : List.of(
                "unban %player%",
                "litebans:unban %player%",
                "kick %player%",
                "litebans:kick %player%",
                "kick %player% You are banned",
                "kick %player% ban evasion",
                "warn %player% [ban]",
                "[alert]",
                "[proxy] %player% was banned",
                "")) {
            assertNull(BanCommand.parse(command).type(), command);
        }
    }

    @Test
    void aTempWordOrALengthAfterThePlayerMakesATemporaryBan() {
        for (String command : List.of(
                "TempBan %player% 1d",
                "essentials:tempban %player% 7d",
                "cmi tempban %player%",
                "gtempban %player% reason",
                "ban %player% 30d Cheating",
                "litebans:ban -s %player% -s 12h",
                "ban %player% 1mo",
                "ban %player% 1d12h")) {
            assertEquals("tempban", BanCommand.parse(command).type(), command);
        }
        for (String command :
                List.of("ban %player% Cheating", "ban %player% 30", "ban %player%", "ban %player% perm")) {
            assertEquals("ban", BanCommand.parse(command).type(), command);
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
    void markersCannotTurnBuiltInActionsIntoBanReceipts() {
        for (String action : List.of("[alert]", "[alert:custom]", "[proxy]", "[log]", "[webhook]")) {
            assertNull(BanCommand.parse("[ban] " + action).type());
            assertNull(BanCommand.parse("[tempban] " + action).type());
        }
    }

    @Test
    void markersAreNeverExecutedAndWorkWithSubcommands() {
        assertEquals(
                new BanCommand("moderate remove %player%", "ban"), BanCommand.parse("[ban] moderate remove %player%"));
        assertEquals(
                new BanCommand("network block %player% 1d", "tempban"),
                BanCommand.parse("[tempban] network block %player% 1d"));
    }
}
