package ac.cult.cultac.manager;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Whether a punishments.yml command bans, read from its template before player-controlled text is filled in. A
 * console command bans when a word of its command, before the first word holding a {@code %placeholder%}, contains
 * {@code ban} and none contains {@code unban}; each word is read without a leading {@code /} and a {@code plugin:}
 * prefix, so {@code cmi ban}, {@code litebans:ipban} and {@code gtempban} ban and {@code litebans:kick} does not. It is
 * a temporary ban when such a word contains {@code temp}, or when the first argument after the placeholder is a length
 * such as {@code 30d}. A command that names no ban takes {@code [ban]} or {@code [tempban]} in front, which is removed
 * before it runs. Built-in actions ({@code [alert]}, {@code [proxy]} and the like) never ban.
 */
record BanCommand(String command, @Nullable String type) {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LENGTH = Pattern.compile("(\\d+[a-z]+)+");

    static BanCommand parse(String template) {
        String line = template.strip();
        if (line.isEmpty()) return new BanCommand(template, null);
        String[] words = WHITESPACE.split(line);
        String first = words[0].toLowerCase(Locale.ROOT);
        if (first.equals("[ban]") || first.equals("[tempban]")) {
            String rest = line.substring(words[0].length()).strip();
            if (rest.isEmpty() || rest.startsWith("[")) return new BanCommand(template, null);
            return new BanCommand(rest, first.substring(1, first.length() - 1));
        }
        if (first.startsWith("[")) return new BanCommand(template, null);
        boolean ban = false;
        boolean temp = false;
        int at = 0;
        for (; at < words.length && words[at].indexOf('%') < 0; at++) {
            String word = name(words[at]);
            if (word.contains("unban")) return new BanCommand(template, null);
            if (word.contains("ban")) {
                ban = true;
                temp |= word.contains("temp");
            }
        }
        if (!ban) return new BanCommand(template, null);
        return new BanCommand(template, temp || lengthAfter(words, at) ? "tempban" : "ban");
    }

    /** Whether the first argument after {@code words[at]}, flags left out, is a length such as {@code 30d}. */
    private static boolean lengthAfter(String[] words, int at) {
        for (int i = at + 1; i < words.length; i++) {
            if (words[i].startsWith("-")) continue;
            return LENGTH.matcher(words[i].toLowerCase(Locale.ROOT)).matches();
        }
        return false;
    }

    /** {@code word} in lowercase without a leading {@code /} and a {@code plugin:} prefix. */
    private static String name(String word) {
        String name = word.toLowerCase(Locale.ROOT);
        if (name.startsWith("/")) name = name.substring(1);
        return name.substring(name.lastIndexOf(':') + 1);
    }
}
