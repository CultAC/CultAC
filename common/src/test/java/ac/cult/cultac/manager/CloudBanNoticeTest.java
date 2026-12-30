package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.manager.alerts.AlertSubject;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.utils.data.webhook.discord.Embed;
import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/** What staff are told of a ban the cloud service sends, with the shipped messages. */
class CloudBanNoticeTest {
    private static final String PAGE = "https://portal.test/players/0b1c8f0e";
    private static final String REPLAY = "https://portal.test/replay/7";

    @TempDir
    Path folder;

    private final List<Component> lines = new ArrayList<>();
    private DiscordManager discord;
    private FlagServer server;

    @BeforeEach
    void start() throws Exception {
        Files.writeString(
                folder.resolve("discord.yml"),
                shipped()
                        .replace("enabled: false", "enabled: true")
                        .replace("webhook: \"\"", "webhook: \"https://discord.com/api/webhooks/1/a\""));
        server = new FlagServer(TestConfigFiles.read(folder));
        discord = spy(new DiscordManager());
        discord.reload();
        doReturn(CompletableFuture.completedFuture(true)).when(discord).sendWebhookMessage(any());
    }

    private static String shipped() throws Exception {
        try (var file = CloudBanNoticeTest.class.getResourceAsStream("/discord/en.yml")) {
            return new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
    }

    private static BanReason why(String ban) {
        return BanReason.read(JsonParser.parseString(ban).getAsJsonObject(), "CloudCombat");
    }

    private static BanReason group() {
        return why("""
            {"group": "Aim and Triggerbot", "link": "%s", "evidence": "%s"}\
            """.formatted(PAGE, REPLAY));
    }

    private CloudBanNotice notice(BanReason why) {
        return new CloudBanNotice(
                server.player,
                why,
                (about, line) -> {
                    assertEquals("Flagged", about.name());
                    lines.add(line);
                },
                discord);
    }

    /** The one line staff got. */
    private Component line() {
        assertEquals(1, lines.size());
        return lines.get(0);
    }

    private Embed embed() {
        ArgumentCaptor<WebhookMessage> message = ArgumentCaptor.forClass(WebhookMessage.class);
        verify(discord, times(1)).sendWebhookMessage(message.capture());
        assertEquals(1, message.getValue().embeds().length);
        return message.getValue().embeds()[0];
    }

    private static String text(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String hover(Component component) {
        return text((Component) component.hoverEvent().value());
    }

    @Test
    void aBanThatRanIsToldOnceEverywhereAndIsNoFlag() {
        CloudBanNotice notice = notice(group());
        assertEquals(List.of(), lines);
        verify(discord, never()).sendWebhookMessage(any());
        notice.banned("ban Flagged Cheating");

        Component line = line();
        assertTrue(text(line).endsWith("Flagged was banned for Aim and Triggerbot"), text(line));
        assertEquals(ClickEvent.openUrl(PAGE), line.clickEvent());
        String hover = hover(line);
        assertTrue(hover.startsWith("Client: "), hover);
        assertTrue(hover.endsWith("\nClick to open the player page"), hover);
        assertFalse(hover.contains("%"), hover);

        Embed embed = embed();
        assertEquals("Flagged was banned by Gladiator", embed.title());
        List<String> lines = embed.description().lines().toList();
        assertEquals("**Banned for**: `Aim and Triggerbot`", lines.get(0));
        assertEquals("**Player**: `Flagged`", lines.get(1));
        assertTrue(lines.get(2).startsWith("**UUID**"), lines.get(2));
        assertTrue(lines.get(3).startsWith("**Client Version**"), "no check line: " + lines.get(3));
        assertEquals("[Watch replay](" + REPLAY + ") · [Player page](" + PAGE + ")", lines.get(lines.size() - 1));
        assertEquals(0xE5484D, embed.color());
        assertEquals("State", embed.fields()[0].name());
        assertEquals(1, embed.fields().length);

        assertEquals(List.of(), server.take());
        assertEquals(0, server.player.checkManager.getCheck(CloudCombat.class).violations);
    }

    @Test
    void aBanOfAPlayerWhoLeftIsToldWithWhatIsStillKnownOfThem() {
        UUID id = server.player.getUniqueId();
        new CloudBanNotice(
                        null,
                        new AlertSubject(id, "Flagged", "arena-1"),
                        group(),
                        (about, line) -> lines.add(line),
                        discord)
                .banned("ban Flagged Cheating");

        assertTrue(text(line()).endsWith("Flagged was banned for Aim and Triggerbot"), text(line()));
        assertFalse(hover(line()).contains("%"), hover(line()));
        assertTrue(hover(line()).contains("arena-1"), hover(line()));
        Embed embed = embed();
        assertEquals("Flagged was banned by Gladiator", embed.title());
        assertTrue(embed.description().contains(id.toString()), embed.description());
        assertFalse(embed.description().contains("%"), embed.description());
        assertTrue(embed.description().endsWith("[Watch replay](" + REPLAY + ") · [Player page](" + PAGE + ")"));
    }

    @Test
    void aBanThatFailedSaysSoAndWhy() {
        notice(group()).failed("the server does not know the command `ban`");
        assertTrue(text(line()).endsWith("Flagged could not be banned for Aim and Triggerbot: the ban command failed"));
        Embed embed = embed();
        assertEquals("Flagged could not be banned", embed.title());
        List<String> lines = embed.description().lines().toList();
        assertEquals("**Reason it failed**: `the server does not know the command ˋbanˋ`", lines.get(0));
        assertEquals("**Should be banned for**: `Aim and Triggerbot`", lines.get(1));
        assertEquals("**Player**: `Flagged`", lines.get(2));
        assertEquals(0xF5A623, embed.color());
    }

    @Test
    void aBanThatIsWithheldIsALineForStaffAlone() {
        notice(group()).withheld("observe-only");
        assertTrue(text(line()).endsWith("Flagged would have been banned for Aim and Triggerbot (observe-only)"));
        verify(discord, never()).sendWebhookMessage(any());
    }

    @Test
    void staffAreToldNoCheckEvenWhenTheServiceTellsThem() {
        notice(why("{\"group\": \"AimAssist\", \"days\": 7, \"checks\": [{\"name\": \"AimAssist 1\", \"count\": 6}]}"))
                .banned("ban Flagged");
        Component line = line();
        assertNull(line.clickEvent());
        assertTrue(hover(line).startsWith("Client: "), hover(line));
        assertFalse(hover(line).contains("player page"));
        List<String> lines = embed().description().lines().toList();
        assertEquals("**Banned for**: `AimAssist`", lines.get(0));
        assertEquals("**Player**: `Flagged`", lines.get(1));
        assertFalse(String.join("\n", lines).contains("AimAssist 1"));
        assertFalse(lines.get(lines.size() - 1).contains("]("));
    }

    @Test
    void whatTheServiceSendsStaysTextAndUnusableValuesAreLeftOut() {
        BanReason why = why("""
            {"group": " <red>%uuid% &cGroup\\n", "link": "http://portal.test", "evidence": "https://a.test/x)y"}\
            """);
        assertNull(why.player());
        assertNull(why.replay());
        notice(why).banned("ban Flagged");
        assertTrue(text(line()).endsWith("was banned for <red>%uuid% &cGroup"));
        assertEquals("CloudCombat", why("{\"group\": \" \"}").group());
        assertEquals("CloudCombat", why("{}").group());
        assertEquals("A?B", BanReason.read(new JsonObject(), "A\nB").group());
        assertEquals("Cloud", BanReason.read(new JsonObject(), "\n").group());
        for (String url : List.of("https://", "https://a.test/{x}", "https://a.test/%zz", "https:///x")) {
            assertNull(why("{\"link\": \"" + url + "\"}").player(), url);
        }
    }

    @Test
    void discordIsToldEvenWhenStaffCannotBe() {
        CloudBanNotice notice = new CloudBanNotice(
                server.player,
                group(),
                (about, line) -> {
                    throw new NoClassDefFoundError("gone");
                },
                discord);
        notice.banned("ban Flagged Cheating");
        assertEquals("Flagged was banned by Gladiator", embed().title());
    }
}
