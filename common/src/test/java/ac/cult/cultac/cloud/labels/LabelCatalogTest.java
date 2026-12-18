package ac.cult.cultac.cloud.labels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.info.CheckCategory;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class LabelCatalogTest {
    /** A catalog unlike the bundled one, as the service would serve it. */
    public static LabelCatalog swapped() {
        return LabelCatalog.parse(object("{\"version\":\"0123456789abcdef\",\"cheats\":["
                + "{\"id\":\"aimassist\",\"name\":\"AimAssist\"},{\"id\":\"newcheat\",\"name\":\"New Cheat\"},"
                + "{\"id\":\"other\",\"name\":\"Other\"}],\"legacy\":[{\"id\":\"reach\",\"name\":\"Reach\"}]}"));
    }

    @AfterEach
    void restore() {
        LabelCatalog.use(LabelCatalog.bundled());
    }

    @Test
    void theBundledCatalogListsThePickableCheatsInOrderWithOtherLast() {
        LabelCatalog bundled = LabelCatalog.bundled();
        assertEquals(16, bundled.version().length());
        assertEquals(
                List.of(
                        "triggerbot",
                        "aimassist",
                        "autoclicker",
                        "autototem",
                        "crystalaura",
                        "autoanchor",
                        "automace",
                        "shieldbreaker",
                        "autostunslam",
                        "jumpreset",
                        "autoweb",
                        "autocart",
                        "chest-stealer",
                        "inventory-cheats",
                        "scaffold",
                        "fastplace",
                        "latency-abuse",
                        "other"),
                bundled.ids());
        assertEquals(
                new LabelCatalog.Entry("autostunslam", "Auto Stun Slam", null, CheckCategory.AUTOMATION),
                bundled.cheats().get(8));
        assertEquals("Latency Abuse", bundled.name("latency-abuse"));
        assertEquals("Fast Place", bundled.name("fastplace"));
        assertEquals("Inventory Cheats", bundled.name("inventory-cheats"));
        assertEquals("Auto Web", bundled.name("autoweb"));
        assertEquals("Auto Cart", bundled.name("autocart"));
        assertTrue(bundled.pickable("inventory-cheats"));
        assertEquals(bundled.ids(), LabelCatalog.current().ids());
    }

    @Test
    void thePickerListsTheCheatsByCategoryWithOtherLast() {
        List<String> picker = new ArrayList<>();
        for (LabelCatalog.Entry cheat : LabelCatalog.bundled().picker()) {
            picker.add((cheat.category() == null ? "-" : cheat.category().id()) + " " + cheat.id());
        }
        assertEquals(
                List.of(
                        "aim triggerbot",
                        "aim aimassist",
                        "clicking autoclicker",
                        "knockback jumpreset",
                        "explosives crystalaura",
                        "explosives autoanchor",
                        "explosives autocart",
                        "automation autototem",
                        "automation automace",
                        "automation shieldbreaker",
                        "automation autostunslam",
                        "automation autoweb",
                        "building scaffold",
                        "building fastplace",
                        "inventory chest-stealer",
                        "inventory inventory-cheats",
                        "packets latency-abuse",
                        "- other"),
                picker);
    }

    @Test
    void aCheatWithoutAKnownCategoryIsListedAfterTheCategoriesAndBeforeOther() {
        LabelCatalog catalog = LabelCatalog.parse(object("{\"cheats\":["
                + "{\"id\":\"other\",\"name\":\"Other\"},{\"id\":\"newcheat\",\"name\":\"New\",\"category\":\"x\"},"
                + "{\"id\":\"aimassist\",\"name\":\"AimAssist\",\"category\":\"AIM\",\"description\":\" Aims. \"},"
                + "{\"id\":\"oldcheat\",\"name\":\"Old\",\"category\":7,\"description\":\"\"}]}"));
        assertEquals(List.of("other", "newcheat", "aimassist", "oldcheat"), catalog.ids());
        assertEquals(
                List.of(
                        new LabelCatalog.Entry("aimassist", "AimAssist", "Aims.", CheckCategory.AIM),
                        new LabelCatalog.Entry("newcheat", "New", null, null),
                        new LabelCatalog.Entry("oldcheat", "Old", null, null),
                        new LabelCatalog.Entry("other", "Other", null, null)),
                catalog.picker());
        assertEquals(swapped().cheats(), swapped().picker());
    }

    @Test
    void legacyCheatsHaveNamesButAreNotPickable() {
        LabelCatalog bundled = LabelCatalog.bundled();
        assertEquals("Reach", bundled.name("reach"));
        assertEquals("Bad Packets", bundled.name("badpackets"));
        assertFalse(bundled.pickable("reach"));
        assertFalse(bundled.ids().contains("crystal-aura"));
        assertTrue(bundled.pickable("other"));
        assertFalse(bundled.pickable("all"));
        assertEquals("speed", bundled.name("speed"));
    }

    @Test
    void aServiceAnswerWithUnknownFieldsParses() {
        LabelCatalog catalog = LabelCatalog.parse(object("{\"version\":\"9f86d081884c7d65\",\"generatedAt\":12,"
                + "\"cheats\":[{\"id\":\"AimAssist\",\"name\":\"AimAssist\",\"checks\":[\"AimA\"]},"
                + "{\"id\":\"other\",\"name\":\"Other\"}],\"legacy\":[{\"id\":\"reach\",\"name\":\"Reach\",\"x\":1}],"
                + "\"extra\":{\"a\":[1]}}"));
        assertEquals("9f86d081884c7d65", catalog.version());
        assertEquals(List.of("aimassist", "other"), catalog.ids());
        assertEquals("Reach", catalog.name("reach"));
    }

    @Test
    void eitherIdOfAimAssistResolvesToTheOneTheCatalogLists() {
        LabelCatalog bundled = LabelCatalog.bundled();
        assertEquals("aimassist", bundled.resolve("killaura"));
        assertEquals("aimassist", bundled.resolve("aimassist"));
        assertEquals("speed", bundled.resolve("speed"));
        LabelCatalog previous = LabelCatalog.parse(object(
                "{\"cheats\":[{\"id\":\"killaura\",\"name\":\"KillAura\"},{\"id\":\"other\",\"name\":\"Other\"}]}"));
        assertEquals("killaura", previous.resolve("aimassist"));
    }

    @Test
    void aBodyWithoutPickableCheatsOrOtherIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> LabelCatalog.parse(object("{\"version\":\"v\"}")));
        assertThrows(
                IllegalArgumentException.class,
                () -> LabelCatalog.parse(object("{\"cheats\":[],\"legacy\":[{\"id\":\"reach\",\"name\":\"Reach\"}]}")));
        assertThrows(
                IllegalArgumentException.class,
                () -> LabelCatalog.parse(object("{\"cheats\":[{\"id\":\"aimassist\",\"name\":\"AimAssist\"}]}")));
        assertThrows(IllegalArgumentException.class, () -> LabelCatalog.parse(object("{\"cheats\":{\"other\":1}}")));
    }

    @Test
    void aBadAnswerKeepsTheCurrentCatalog() {
        LabelCatalog current = LabelCatalog.current();
        assertNull(LabelClient.catalog(new LabelClient.Reply(200, "{\"cheats\":[]}")));
        assertNull(LabelClient.catalog(new LabelClient.Reply(200, "[]")));
        assertNull(LabelClient.catalog(new LabelClient.Reply(200, "<html>")));
        assertNull(LabelClient.catalog(new LabelClient.Reply(404, "{\"detail\":\"not found\"}")));
        assertSame(current, LabelCatalog.current());
    }

    private static JsonObject object(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
