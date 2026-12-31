package ac.cult.cultac.command.commands;

import ac.cult.cultac.checks.info.CheckCategory;
import ac.cult.cultac.checks.info.CheckPolicy;
import ac.cult.cultac.checks.info.CheckTexts;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * What {@code /cult info checks} shows, as text. A comparison loads it into an earlier build as well, so it calls only
 * what both builds have.
 */
public final class CheckListing {
    private CheckListing() {}

    /** The groups with their counts, and every group's checks. */
    public static List<String> lines(Sender sender, ConfigManager config) {
        CheckInfoLines.View view = new CheckInfoLines.View(
                config, CheckPolicy.of(config), CheckTexts.get(), config.getBooleanElse("experimental-checks", false));
        List<String> lines = new ArrayList<>();
        for (Component line : CheckInfoLines.overview(sender, view)) lines.add(text(line));
        for (CheckCategory category : CheckCategory.values()) {
            for (Component line : CheckInfoLines.group(sender, view, category)) lines.add(text(line));
        }
        return lines;
    }

    /** The text of {@code shown}, with what each part of it runs on a click and shows under the pointer. */
    public static String text(Component shown) {
        StringBuilder text = new StringBuilder();
        text.append(PlainTextComponentSerializer.plainText().serialize(shown.children(List.of())));
        if (shown.clickEvent() != null)
            text.append(" {").append(shown.clickEvent()).append('}');
        HoverEvent<?> hover = shown.hoverEvent();
        if (hover != null && hover.value() instanceof Component under)
            text.append(" {")
                    .append(PlainTextComponentSerializer.plainText().serialize(under))
                    .append('}');
        for (Component child : shown.children()) text.append(text(child));
        return text.toString();
    }
}
