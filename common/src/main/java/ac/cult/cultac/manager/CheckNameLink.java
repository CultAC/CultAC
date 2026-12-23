package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.command.CloudCommandService;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.event.ClickEvent;
import org.jetbrains.annotations.Nullable;

/** Makes a check's name in an alert run {@code /cult info check} for it when clicked. */
final class CheckNameLink {
    private record Key(String name, String shown, String command) {}

    private static final Map<Key, Optional<TextReplacementConfig>> LINKS = new ConcurrentHashMap<>();

    private CheckNameLink() {}

    /** {@code alert} with the check's shown name, wherever it stands as a word, linked to its explanation. */
    static Component link(Component alert, Check check) {
        return link(alert, check, null);
    }

    /** {@link #link(Component, Check)} for an alert that names {@code cloudCheck}, an exact cloud check or null. */
    static Component link(Component alert, Check check, @Nullable String cloudCheck) {
        String name = query(check);
        String shown = cloudCheck != null ? cloudCheck : check.getDisplayName();
        if (name == null || shown == null || shown.isBlank()) return alert;
        Key key = new Key(name, shown, CloudCommandService.command("info check " + name));
        return LINKS.computeIfAbsent(key, CheckNameLink::replacement)
                .map(replacement -> linkText(alert, replacement))
                .orElse(alert);
    }

    // Two checks the file names alike and lists apart still each link to their own explanation.
    private static @Nullable String query(Check check) {
        ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
        int nameVersion = CheckNames.version(config, CheckNames.CONFIG_KEY);
        String name = check.getCheckName();
        String listed = check.nameIn(CheckNames.listed(nameVersion));
        return name == null || listed == null ? listed : CheckCatalog.query(name, listed, nameVersion);
    }

    private static Component linkText(Component component, TextReplacementConfig replacement) {
        if (component.clickEvent() != null) return component;
        Component linked = component.children(List.of()).replaceText(replacement);
        for (Component child : component.children()) linked = linked.append(linkText(child, replacement));
        return linked;
    }

    private static Optional<TextReplacementConfig> replacement(Key key) {
        if (CheckCatalog.find(key.name()) == null) return Optional.empty();
        ClickEvent click = ClickEvent.runCommand(key.command());
        return Optional.of(TextReplacementConfig.builder()
                .match(Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(key.shown()) + "(?![\\p{L}\\p{N}_])"))
                .replacement(text -> text.clickEvent(click))
                .build());
    }
}
