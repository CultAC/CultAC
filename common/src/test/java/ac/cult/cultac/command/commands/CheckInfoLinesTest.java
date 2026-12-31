package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckCategory;
import ac.cult.cultac.checks.info.CheckPolicy;
import ac.cult.cultac.checks.info.CheckPolicy.Handling;
import ac.cult.cultac.checks.info.CheckTexts;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckInfoLinesTest {
    private static final CheckCatalog.Entry SPRINT_A = CheckCatalog.find("SprintA");
    private static final CheckCatalog.Entry SPRINT_B = CheckCatalog.find("SprintB");
    private static final CheckCatalog.Entry SPRINT_D = CheckCatalog.find("SprintD");
    private static final CheckCatalog.Entry TIMER = CheckCatalog.find("Timer");

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    /** The default templates without the placeholders that need the platform. */
    private static ConfigManager plainConfig() {
        ConfigManager config = mock(ConfigManager.class);
        when(config.getStringElse(anyString(), anyString()))
                .thenAnswer(invocation -> invocation
                        .<String>getArgument(1)
                        .replace("%prefix% ", "")
                        .replace("%command%", "cult"));
        return config;
    }

    @Test
    void punishmentsAreListedByFlagCount() {
        assertEquals(
                "Alert at 5 flags&7, &f/say at 10 flags&7, &fban at 20 flags",
                CheckInfoLines.punishments(view("5:5 [alert]", "20:0 ban %player%", "10:5 say hi"), SPRINT_A));
    }

    @Test
    void groupsMergeIntoOneListWithTheLowestAlert() {
        CheckInfoLines.View view = viewOf(
                group("10:5 [alert]", "40:0 kick %player%"),
                group("5:5 [alert]", "20:0 ban %player%"),
                group("100:40 [alert]"));
        assertEquals(
                "Alert at 5 flags&7, &fban at 20 flags&7, &fkick at 40 flags",
                CheckInfoLines.punishments(view, SPRINT_A));
    }

    @Test
    void anyBanCommandReadsAsOneBanAtItsFirstCount() {
        assertEquals(
                "Alert on the first flag&7, &fban at 5 flags",
                CheckInfoLines.punishments(
                        viewOf(
                                group("1:1 [alert]", "5:0 dbanraw %player% reason"),
                                group("15:0 litebans:tempban %player% 7d")),
                        SPRINT_A));
    }

    @Test
    void anExperimentalCheckIsOffWhileExperimentalChecksAreOff() {
        assertEquals(
                "None, experimental checks are off", CheckInfoLines.punishments(view(false, "5:5 [alert]"), SPRINT_B));
    }

    @Test
    void aGroupListsItsChecksByHandling() {
        CheckInfoLines.View view = view(false, "20:0 ban %player%");
        Map<Handling, List<CheckCatalog.Entry>> byHandling =
                CheckInfoLines.byHandling(view, List.of(TIMER, SPRINT_B, SPRINT_A));
        assertEquals(List.of(Handling.AUTOMATIC, Handling.NONE, Handling.OFF), List.copyOf(byHandling.keySet()));
        assertEquals(List.of(SPRINT_A), byHandling.get(Handling.AUTOMATIC));
        assertEquals(List.of(TIMER), byHandling.get(Handling.NONE));
        assertEquals(List.of(SPRINT_B), byHandling.get(Handling.OFF));
    }

    @Test
    void aCheckIsFoundByItsDisplayName() {
        ConfigManager config = config();
        when(config.getStringElse("SprintD.displayname", "SprintD")).thenReturn("BlindSprint");
        assertEquals(SPRINT_D, view(config).find("blindsprint"));
    }

    @Test
    void anUnknownQueryIsShownAsPlainText() {
        ConfigManager config = config();
        // The default %prefix% and %command% need the platform's placeholder manager.
        when(config.getStringElse(eq("info-unknown"), anyString())).thenReturn("&cUnknown check: &f%query%");
        when(config.getStringElse(eq("info-see-all"), anyString())).thenReturn("&7See every check.");
        String query = "&k%prefix%<red>\\'\"";
        List<Component> lines = CheckInfoLines.unknown(mock(Sender.class), view(config), query);
        assertEquals(
                "Unknown check: " + query,
                PlainTextComponentSerializer.plainText().serialize(lines.getFirst()));
    }

    @Test
    void aMergedCheckListsEachFormerName() {
        CheckInfoLines.View view = view(stamped(3));
        assertEquals(
                List.of(
                        "Formerly MultiActionsI, MultiActionsJ, MultiActionsK, MultiActionsL, MultiActionsS"
                                + " (check names 1-2)",
                        "Renamed InventoryD, InventoryL (check names 5)"),
                nameLines(view, view.find("InventoryD"), "InventoryD"));
    }

    /** Until name version 5 the check for an arm swing was one of those named InventoryD. */
    @ParameterizedTest
    @CsvSource({"3, 11, 1, 0", "4, 11, 1, 0", "5, 12, 1, 1"})
    void aCheckSplitOffLaterIsListedWithTheOthersUntilTheFileTakesItsName(int version, int count, int d, int l) {
        ConfigManager config = plainConfig();
        when(config.<Object>getElse(CheckNames.CONFIG_KEY, null)).thenReturn(version);
        CheckInfoLines.View view = view(config);
        assertEquals(count, view.count(CheckCatalog.byCategory(CheckCategory.INVENTORY)));
        List<String> lines = CheckInfoLines.group(mock(Sender.class), view, CheckCategory.INVENTORY).stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
        assertEquals("Inventory & Items checks (" + count + ") - click one for info", lines.getFirst());
        String listed = String.join("\n", lines);
        assertEquals(d, listed.split("InventoryD", -1).length - 1, listed);
        assertEquals(l, listed.split("InventoryL", -1).length - 1, listed);
        assertEquals(l == 0 ? "InventoryD" : "InventoryL", view.query(CheckCatalog.find("InventoryL")));
    }

    @Test
    void aCheckTakenOutOfAMergedOneIsNamedWhereItWasOneOfThem() {
        CheckInfoLines.View view = view(stamped(5));
        assertEquals(
                List.of(
                        "Formerly MultiActionsI, MultiActionsJ, MultiActionsK, MultiActionsL (check names 1-2)",
                        "InventoryD (check names 3-4) is InventoryD, InventoryL here"),
                nameLines(view, view.find("InventoryD"), "InventoryD"));
        assertEquals(
                List.of("Formerly MultiActionsS (check names 1-2), InventoryD (check names 3-4)"),
                nameLines(view, view.find("InventoryL"), "InventoryL"));
    }

    @Test
    void aCheckSplitSinceListsBothNamesOnce() {
        CheckInfoLines.View view = view(stamped(1));
        assertEquals(
                List.of("Renamed InteractEntityVisibility, InteractPlayerVisibility (check names 2-5)"),
                nameLines(view, view.find("InteractEntityVisibility"), "InteractEntityVisibility"));
    }

    @Test
    void aNameOfAnotherVersionFindsTheCheckAndSaysItsNameHere() {
        CheckInfoLines.View view = view(stamped(3));
        CheckCatalog.Entry entry = view.find("MultiActionsH");
        assertEquals(
                List.of(
                        "Formerly MultiActionsH (check names 1-2)",
                        "MultiActionsH (check names 1-2) is InventoryC here"),
                nameLines(view, entry, "MultiActionsH"));
    }

    @Test
    void aNameOfThisVersionSaysItMeantAnotherCheckElsewhere() {
        CheckInfoLines.View view = view(stamped(3));
        CheckCatalog.Entry entry = view.find("MultiActionsC");
        assertEquals("MultiActionsE", entry.name(1));
        assertEquals(
                List.of(
                        "Formerly MultiActionsE (check names 1-2)",
                        "MultiActionsC (check names 1-2) is InventoryA here"),
                nameLines(view, entry, "MultiActionsC"));
    }

    private static List<String> nameLines(CheckInfoLines.View view, CheckCatalog.Entry entry, String query) {
        List<String> lines = new ArrayList<>();
        for (Component line : CheckInfoLines.names(mock(Sender.class), view, entry, query)) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(line));
        }
        return lines;
    }

    private static ConfigManager stamped(int nameVersion) {
        ConfigManager config = config();
        when(config.<Object>getElse(CheckNames.CONFIG_KEY, null)).thenReturn(nameVersion);
        return config;
    }

    @SafeVarargs
    private static CheckInfoLines.View viewOf(Map<String, Object>... groups) {
        return new CheckInfoLines.View(config(), CheckPolicy.parse(List.of(groups)), CheckTexts.get(), true);
    }

    private static LinkedHashMap<String, Object> group(String... commands) {
        return new LinkedHashMap<>(Map.of("checks", List.of("Sprint"), "commands", List.of(commands)));
    }

    private static CheckInfoLines.View view(String... commands) {
        return view(true, commands);
    }

    private static CheckInfoLines.View view(boolean experimentalChecks, String... commands) {
        return new CheckInfoLines.View(
                config(), CheckPolicy.parse(List.of(group(commands))), CheckTexts.get(), experimentalChecks);
    }

    private static CheckInfoLines.View view(ConfigManager config) {
        return new CheckInfoLines.View(config, CheckPolicy.parse(List.of()), CheckTexts.get(), true);
    }

    private static ConfigManager config() {
        ConfigManager config = mock(ConfigManager.class);
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        return config;
    }
}
