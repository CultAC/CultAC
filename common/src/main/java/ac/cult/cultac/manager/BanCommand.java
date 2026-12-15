package ac.cult.cultac.manager;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Whether a punishments.yml command bans, read from its template before player-controlled text is filled in. A
 * console command bans when its name, read without a leading {@code /} and a {@code plugin:} prefix, contains
 * {@code ban} and not {@code unban}, so {@code ban}, {@code litebans:ipban} and {@code tempban} ban and
 * {@code litebans:kick} or {@code say banned %player%} do not. A command whose name names no ban, such as
 * {@code cmi ban}, takes {@code [ban]} in front, which is removed before it runs. Built-in actions ({@code [alert]},
 * {@code [proxy]} and the like) never ban.
 */
public record BanCommand(String command, boolean ban) {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public static BanCommand parse(String template) {
        String line = template.strip();
        if (line.isEmpty()) return new BanCommand(template, false);
        String first = WHITESPACE.split(line, 2)[0];
        if (first.equalsIgnoreCase("[ban]")) {
            String rest = line.substring(first.length()).strip();
            return rest.isEmpty() || rest.startsWith("[") ? new BanCommand(template, false) : new BanCommand(rest, true);
        }
        String name = name(first);
        boolean ban = !first.startsWith("[")
                && name.indexOf('%') < 0
                && name.contains("ban")
                && !name.contains("unban");
        return new BanCommand(template, ban);
    }

    /** {@code word} in lowercase without a leading {@code /} and a {@code plugin:} prefix. */
    private static String name(String word) {
        String name = word.toLowerCase(Locale.ROOT);
        if (name.startsWith("/")) name = name.substring(1);
        return name.substring(name.lastIndexOf(':') + 1);
    }
}
