package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.labels.LabelCatalog;
import ac.cult.cultac.cloud.labels.LabelCatalogTest;
import ac.cult.cultac.cloud.labels.LabelRequest;
import ac.cult.cultac.command.commands.LabelWizard.Page;
import ac.cult.cultac.command.commands.LabelWizard.Verdict;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LabelWizardTest {
    private static final CloudArguments.Target NOTCH =
            new CloudArguments.Target(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), "Notch");
    private static final long DAY = LabelWizard.DAY_MS;
    private static final long NOW = 400 * DAY;

    @Test
    void cleanSkipsTheChecksAndComesBackToTheVerdict() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        wizard.toggle("aimassist");
        assertEquals(Page.SPAN, wizard.choose(Verdict.CLEAN));
        assertEquals(List.of(), wizard.cheats());
        assertTrue(wizard.asksConfidence());
        assertEquals(Page.VERDICT, wizard.back(Page.SPAN));
    }

    @Test
    void cleanTakesOnlyAConfidenceAndPostsNoSpan() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        assertEquals(Page.SPAN, wizard.choose(Verdict.CLEAN));
        assertEquals(Page.REVIEW, wizard.window(LabelWizard.EXTREME, null, NOW));
        List<LabelRequest.Window> labels = wizard.labels("  ");
        assertEquals(List.of(LabelRequest.Window.clean("extreme", null)), labels);
        assertNull(labels.get(0).from());
        assertNull(labels.get(0).to());

        wizard.window(LabelWizard.HIGH, 3f, NOW);
        assertEquals(7, wizard.days());
        assertEquals(List.of(LabelRequest.Window.clean("high", null)), wizard.labels(null));
    }

    @Test
    void suspectedHidesTheConfidence() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        assertEquals(Page.CHEATS, wizard.choose(Verdict.SUSPECTED));
        assertFalse(wizard.asksConfidence());
        wizard.toggle("autoclicker");
        assertEquals(Page.SPAN, wizard.next());
        assertEquals(Page.CHEATS, wizard.back(Page.SPAN));
        wizard.window(LabelWizard.EXTREME, 7f, NOW);
        assertEquals(LabelWizard.HIGH, wizard.confidence());
        LabelRequest.Window label = wizard.labels("seen").get(0);
        assertEquals("suspected", label.value());
        assertNull(label.confidence());
        assertEquals("seen", label.note());
    }

    @Test
    void backShowsThePageBefore() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        assertEquals(Page.VERDICT, wizard.back(Page.CHEATS));
        assertEquals(Page.CHEATS, wizard.back(Page.SPAN));
        assertEquals(Page.SPAN, wizard.back(Page.REVIEW));
        wizard.choose(Verdict.CLEAN);
        assertEquals(Page.VERDICT, wizard.back(Page.SPAN));
    }

    @Test
    void checksToggleInTheOrderPicked() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        assertEquals(Page.CHEATS, wizard.toggle("aimassist"));
        wizard.toggle("triggerbot");
        wizard.toggle("crystalaura");
        wizard.toggle("crystalaura");
        wizard.toggle("speed");
        assertEquals(List.of("aimassist", "triggerbot"), wizard.cheats());
        wizard.window(null, 7f, NOW);
        List<LabelRequest.Window> labels = wizard.labels(null);
        assertEquals(
                List.of(
                        LabelRequest.Window.cheat("aimassist", "high", NOW - 7 * DAY, NOW, null),
                        LabelRequest.Window.cheat("triggerbot", "high", NOW - 7 * DAY, NOW, null)),
                labels);
    }

    @Test
    void nextWithNothingPickedStaysAndSaysSo() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        assertEquals(Page.CHEATS, wizard.next());
        assertTrue(wizard.nothingPicked());
        wizard.toggle("other");
        assertFalse(wizard.nothingPicked());
        assertEquals(Page.SPAN, wizard.next());
    }

    @Test
    void theSpanIsWholeDaysFromOneToThirty() {
        assertEquals(7, LabelWizard.days(6.6f));
        assertEquals(1, LabelWizard.days(0f));
        assertEquals(30, LabelWizard.days(99f));
        assertEquals(LabelWizard.DEFAULT_DAYS, LabelWizard.days(Float.NaN));
        LabelWizard wizard = new LabelWizard(NOTCH, 45);
        assertEquals(30, wizard.days());
        wizard.choose(Verdict.CHEATING);
        wizard.window(LabelWizard.HIGH, null, NOW);
        assertEquals(NOW - 30 * DAY, wizard.from());
        assertEquals(NOW, wizard.to());
    }

    @Test
    void theChecksFollowTheCurrentCatalog() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        wizard.toggle("newcheat");
        assertEquals(List.of(), wizard.cheats());
        assertEquals("Auto Stun Slam", LabelLines.name("autostunslam"));
        try {
            LabelCatalog.use(LabelCatalogTest.swapped());
            wizard.toggle("newcheat");
            wizard.toggle("autostunslam");
            assertEquals(List.of("newcheat"), wizard.cheats());
            assertEquals("New Cheat", LabelLines.name("newcheat"));
            assertEquals("AimAssist", LabelLines.name("aimassist"));
        } finally {
            LabelCatalog.use(LabelCatalog.bundled());
        }
    }

    @Test
    void aCheatPickedUnderBothOfItsIdsIsPostedOnce() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        try {
            LabelCatalog.use(LabelCatalog.parse(JsonParser.parseString("{\"cheats\":[{\"id\":\"killaura\","
                    + "\"name\":\"KillAura\"},{\"id\":\"other\",\"name\":\"Other\"}]}").getAsJsonObject()));
            wizard.toggle("killaura");
            LabelCatalog.use(LabelCatalog.bundled());
            wizard.toggle("aimassist");
            wizard.window(LabelWizard.EXTREME, null, NOW);
            assertEquals(
                    List.of("aimassist"),
                    wizard.labels(null).stream().map(LabelRequest.Window::cheat).toList());
        } finally {
            LabelCatalog.use(LabelCatalog.bundled());
        }
    }

    @Test
    void aCheckTheCatalogDropsWhileTheMenuIsOpenIsNotPosted() {
        LabelWizard wizard = new LabelWizard(NOTCH, 7);
        wizard.choose(Verdict.CHEATING);
        wizard.toggle("aimassist");
        wizard.toggle("autostunslam");
        wizard.window(LabelWizard.EXTREME, null, NOW);
        try {
            LabelCatalog.use(LabelCatalogTest.swapped());
            assertEquals(
                    List.of("aimassist"),
                    wizard.labels(null).stream().map(LabelRequest.Window::cheat).toList());
        } finally {
            LabelCatalog.use(LabelCatalog.bundled());
        }
    }
}
