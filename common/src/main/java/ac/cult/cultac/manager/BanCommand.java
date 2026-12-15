package ac.cult.cultac.manager;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Whether a punishments.yml command bans, read from its template before player-controlled text is filled in. A
 * console command bans when its name, read without a leading {@code /} and a {@code plugin:} prefix, contains
 * {@code ban} and not {@code unban}, so {@code ban}, {@code litebans:ipban} and {@code gtempban} ban and
 * {@code litebans:kick} or {@code say banned %player%} do not. It is a temporary ban when the name contains
 * {@code temp}, or when a length such as {@code 30d} comes before the first {@code %placeholder%} or as the first
 * argument after it. A command whose name names no ban, such as {@code cmi ban}, takes {@code [ban]} or
 * {@code [tempban]} in front, which is removed before it runs. Built-in actions ({@code [alert]}, {@code [proxy]} and
 * the like) never ban.
 */
public record BanCommand(String command, @Nullable String type) {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LENGTH = Pattern.compile(
            "(\\d+(s|secs?|seconds?|m|mins?|minutes?|h|hrs?|hours?|d|days?|w|wks?|weeks?|mo|mons?|months?|y|yrs?|years?))+");

    public static BanCommand parse(String template) {
        String line = template.strip();
        if (line.isEmpty()) return new BanCommand(template, null);
        String[] words = WHITESPACE.split(line);
        String first = words[0].toLowerCase(Locale.ROOT);
        if (first.equals("[ban]") || first.equals("[tempban]")) {
            String rest = line.substring(words[0].length()).strip();
            if (rest.isEmpty() || rest.startsWith("[")) return new BanCommand(template, null);
            return new BanCommand(rest, first.substring(1, first.length() - 1));
        }
        String name = name(words[0]);
        if (first.startsWith("[") || name.indexOf('%') >= 0 || !name.contains("ban") || name.contains("unban")) {
            return new BanCommand(template, null);
        }
        return new BanCommand(template, name.contains("temp") || hasLength(words) ? "tempban" : "ban");
    }

    /**
     * Whether an argument before the first placeholder, or the first argument after it with flags left out, is a
     * length such as {@code 30d}.
     */
    private static boolean hasLength(String[] words) {
        int at = 1;
        for (; at < words.length && words[at].indexOf('%') < 0; at++) {
            if (isLength(words[at])) return true;
        }
        for (int i = at + 1; i < words.length; i++) {
            if (words[i].startsWith("-")) continue;
            return isLength(words[i]);
        }
        return false;
    }

    private static boolean isLength(String word) {
        return LENGTH.matcher(word.toLowerCase(Locale.ROOT)).matches();
    }

    /** {@code word} in lowercase without a leading {@code /} and a {@code plugin:} prefix. */
    private static String name(String word) {
        String name = word.toLowerCase(Locale.ROOT);
        if (name.startsWith("/")) name = name.substring(1);
        return name.substring(name.lastIndexOf(':') + 1);
    }
}
