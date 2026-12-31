package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.command.CloudCommandService;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import java.nio.file.Path;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

class CheckNameLinkTest {
    @Test
    void linksTheCheckNameInAnAlertByItsCanonicalName() {
        OfflineCultTestBootstrap.installConfig();
        Component alert = MessageUtil.miniMessage("&fSteve <click:suggest_command:'/tp Steve'>&bfailed</click> "
                + "<hover:show_text:'Ground Speed'>&fGround Speed*</hover> &f(x3) &7Ground Speedy Ground Speed_2");

        Component linked = CheckNameLink.link(alert, check("Speed", "Ground Speed"));

        StringBuilder text = new StringBuilder();
        linkedText(linked, null, ClickEvent.runCommand(CloudCommandService.command("info check Speed")), text);
        assertEquals("Ground Speed", text.toString());
        StringBuilder suggested = new StringBuilder();
        linkedText(linked, null, ClickEvent.suggestCommand("/tp Steve"), suggested);
        assertEquals("failed", suggested.toString());
    }

    @Test
    void playerNamedAfterACheckKeepsTheSpectateClick() {
        OfflineCultTestBootstrap.installConfig();
        Component alert = MessageUtil.miniMessage("<click:run_command:'/gladiator spectate Speed'>Speed</click> failed Speed");
        Component linked = CheckNameLink.link(alert, check("Speed", "Speed"));
        StringBuilder spectate = new StringBuilder();
        linkedText(linked, null, ClickEvent.runCommand("/gladiator spectate Speed"), spectate);
        assertEquals("Speed", spectate.toString());
        StringBuilder info = new StringBuilder();
        linkedText(linked, null, ClickEvent.runCommand(CloudCommandService.command("info check Speed")), info);
        assertEquals("Speed", info.toString());
    }

    @Test
    void linksEveryAlertForTheSameCheck() {
        OfflineCultTestBootstrap.installConfig();
        Check check = check("Speed", "Ground Speed");
        ClickEvent command = ClickEvent.runCommand(CloudCommandService.command("info check Speed"));
        for (String flags : new String[] {"(x1)", "(x2)"}) {
            StringBuilder text = new StringBuilder();
            linkedText(
                    CheckNameLink.link(MessageUtil.miniMessage("&fGround Speed " + flags), check), null, command, text);
            assertEquals("Ground Speed", text.toString());
        }
    }

    @Test
    void linksTheExactCloudCheckInAnAlertToItsCategory() {
        OfflineCultTestBootstrap.installConfig();
        Component alert = MessageUtil.miniMessage("&fSteve failed AimAssist 1 (x2), not AimAssist 11 or CloudCombat");
        StringBuilder text = new StringBuilder();
        linkedText(
                CheckNameLink.link(alert, check("CloudCombat", "CloudCombat"), "AimAssist 1"),
                null,
                ClickEvent.runCommand(CloudCommandService.command("info check CloudCombat")),
                text);
        assertEquals("AimAssist 1", text.toString());
    }

    /** The check for an arm swing was one with the others until name version 5. */
    @ParameterizedTest
    @CsvSource({"3, InventoryD", "4, InventoryD", "5, InventoryL"})
    void linksACheckByTheNameItsFileHasForIt(int version, String name, @TempDir Path folder) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        TestConfigFiles.read(folder, "en");
        TestRevisions.write(folder.resolve("config.yml"), CheckNames.CONFIG_KEY, version);
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            Check swing = server.checks().get("cult.multiactions.inventory_swing");
            assertEquals(name, swing.getDisplayName());
            StringBuilder text = new StringBuilder();
            linkedText(
                    CheckNameLink.link(Component.text("failed " + name), swing),
                    null,
                    ClickEvent.runCommand(CloudCommandService.command("info check " + name)),
                    text);
            assertEquals(name, text.toString());
        }
    }

    @Test
    void leavesAnAlertForACheckItCannotExplainAlone() {
        OfflineCultTestBootstrap.installConfig();
        Component alert = Component.text("SomeoneElsesCheck");
        assertEquals(alert, CheckNameLink.link(alert, check("SomeoneElsesCheck", "SomeoneElsesCheck")));
    }

    private static Check check(String name, String displayName) {
        Check check = Mockito.mock(Check.class);
        Mockito.when(check.nameIn(Mockito.anyInt())).thenReturn(name);
        Mockito.when(check.getDisplayName()).thenReturn(displayName);
        return check;
    }

    /** Appends the text of {@code component} whose click, its own or inherited, is {@code command}. */
    private static void linkedText(Component component, ClickEvent inherited, ClickEvent command, StringBuilder text) {
        ClickEvent click = component.clickEvent() != null ? component.clickEvent() : inherited;
        if (component instanceof TextComponent part && command.equals(click)) {
            text.append(part.content());
        }
        for (Component child : component.children()) linkedText(child, click, command, text);
    }
}
