package ac.cult.cultac.utils.data.webhook.discord;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class DiscordLayoutTest {
    private static final String BACKUP = """
            {"webhooks":["https://example.org"],"messages":[
              {"data":{"username":"Cult","content":"Test %player%","attachments":[],"allowed_mentions":{"parse":["everyone"]},
                       "embeds":[{"title":"%check%","color":16711680,"thumbnail":{"url":"https://example.org/%uuid%"},
                       "fields":[{"name":"VL","value":"%vl%","inline":true}]}]}},
              {"data":{"content":"⚡ Проверка","components":[{"type":1}]}}]}
            """;

    private static List<JsonObject> render(DiscordLayout layout, boolean bot) {
        return layout.render(
                t -> t.render(
                        null,
                        Map.of(
                                "%player%",
                                "Alex_1",
                                "%check%",
                                "Reach",
                                "%vl%",
                                "5",
                                "%uuid%",
                                "a-b",
                                "%world%",
                                "world",
                                "%server%",
                                "test",
                                "%ping%",
                                "50",
                                "%tps%",
                                "20",
                                "%version%",
                                "1",
                                "%verbose%",
                                "test"),
                        Map.of(),
                        'ˋ'),
                bot,
                "");
    }

    @Test
    void supportsBothBase64AlphabetsAndRawJsonAndIgnoresUntrustedEditorState() {
        String data = Base64.getUrlEncoder().withoutPadding().encodeToString(BACKUP.getBytes(StandardCharsets.UTF_8));
        var messages = render(DiscordLayout.compile("DISCOHOOK", "https://discohook.org/?x=y&data=" + data), false);
        assertEquals(2, messages.size());
        assertEquals(messages, render(DiscordLayout.compile("JSON", BACKUP), false));
        assertEquals(
                messages,
                render(
                        DiscordLayout.compile(
                                "DISCOHOOK",
                                Base64.getEncoder().encodeToString(BACKUP.getBytes(StandardCharsets.UTF_8))),
                        false));
        assertEquals("Test Alex\\_1", messages.getFirst().get("content").getAsString());
        assertFalse(messages.get(1).has("components"));
        assertFalse(messages.getFirst().has("webhooks"));
        assertTrue(messages.getFirst()
                .getAsJsonObject("allowed_mentions")
                .getAsJsonArray("parse")
                .isEmpty());
        assertFalse(
                render(DiscordLayout.compile("JSON", BACKUP), true).getFirst().has("username"));
        var embed = messages.getFirst().getAsJsonArray("embeds").get(0).getAsJsonObject();
        assertEquals(
                "https://example.org/a-b",
                embed.getAsJsonObject("thumbnail").get("url").getAsString());
        assertEquals(
                "5",
                embed.getAsJsonArray("fields")
                        .get(0)
                        .getAsJsonObject()
                        .get("value")
                        .getAsString());
    }

    @Test
    void realEditorRoundTripsRenderInBothLanguages() {
        for (String lang : List.of("ru", "en")) {
            Map<String, Object> yaml = new Yaml().load(getClass().getResourceAsStream("/discord/" + lang + ".yml"));
            Map<?, ?> template = (Map<?, ?>) ((Map<?, ?>) yaml.get("templates")).get("violation");
            var messages = render(DiscordLayout.compile("DISCOHOOK", template.get("data")), true);
            var embed = messages.getFirst().getAsJsonArray("embeds").get(0).getAsJsonObject();
            assertTrue(embed.get("title").getAsString().contains("Reach"));
            assertEquals(4, embed.getAsJsonArray("fields").size());
        }
    }

    @Test
    void clipsAcrossEmbedsAndSupportsYamlRgb() {
        var embed = Map.of("color", "#1234AB", "description", "x".repeat(5000));
        var message = render(DiscordLayout.compile("YAML", Map.of("embeds", List.of(embed, embed))), true)
                .getFirst();
        var embeds = message.getAsJsonArray("embeds");
        assertEquals(0x1234ab, embeds.get(0).getAsJsonObject().get("color").getAsInt());
        assertEquals(
                1904,
                embeds.get(1).getAsJsonObject().get("description").getAsString().length());
    }

    @Test
    void rejectsBrokenImportsAndUnsupportedAttachments() {
        for (String data : List.of("!!!", "https://example.org/?data=e30", "https://discohook.org/abc"))
            assertThrows(RuntimeException.class, () -> DiscordLayout.compile("DISCOHOOK", data));
        assertThrows(
                RuntimeException.class,
                () -> DiscordLayout.compile("JSON", "{\"attachments\":[{}],\"content\":\"file\"}"));
        assertThrows(RuntimeException.class, () -> DiscordLayout.compile("JSON", "{\"messages\":[]}"));
    }
}
