package ac.cult.cultac.manager.config.managed;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jetbrains.annotations.Nullable;

/**
 * What a text, command, pattern or address of a managed config may hold. Every method answers null for one that is
 * fine, else what is wrong with it in one short sentence for a server owner.
 */
final class ConfigTexts {
    /** Stands for a command only this server's own punishments.yml holds. */
    static final String ON_SERVER = "(set on the server)";

    private static final String PLUGIN = "(?:(?:minecraft|litebans|libertybans|advancedban|banmanager|essentials):)?";
    private static final Pattern BAN = Pattern.compile(PLUGIN + "(?:ban|tempban|banraw)");
    private static final Pattern KICK = Pattern.compile(PLUGIN + "kick");
    private static final Set<String> TARGETS = Set.of("%player%", "%uuid%");
    /** The flag a panel ban may carry before its target; empty unless staff asked for a silent ban. */
    private static final String SILENT = "%silent%";
    /** What the website may never run, but for a command the server's own files run word for word. */
    private static final Set<String> NEVER = Set.of(
            "op",
            "deop",
            "stop",
            "restart",
            "reload",
            "rl",
            "lp",
            "luckperms",
            "perms",
            "perm",
            "permission",
            "permissions",
            "pex",
            "whitelist",
            "execute",
            "function",
            "plugman",
            "sudo",
            "js",
            "eval",
            "script",
            "save-all",
            "save-off",
            "save-on",
            "pl",
            "plugins",
            "data",
            "give",
            "gamemode",
            "setblock",
            "fill",
            "console",
            "cmd",
            "command",
            "run",
            "gladiator",
            "cult",
            "cultac",
            "grim",
            "grimac",
            "lpv",
            "lpb",
            "luckpermsvelocity",
            "luckpermsbungee",
            "end",
            "shutdown",
            "velocity",
            "paper",
            "spigot",
            "schedule",
            "skript",
            "sk",
            "ex",
            "return",
            "esudo",
            "egive",
            "gm",
            "egamemode",
            "vperm",
            "vperms",
            "vpermission",
            "vpermissions",
            "bperm",
            "bperms",
            "bpermission",
            "bpermissions",
            "rcon");
    /** {@code sync console all x} runs {@code x} on other servers. */
    private static final String SYNC = "sync";
    /** {@code cmi sudo x} runs what {@code sudo x} does. */
    private static final String CMI = "cmi";

    private static final Pattern UNSAFE = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp};]");
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_:.-]{1,64}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cs}\\p{Co}\\p{Cn}\\u2028\\u2029&&[^\\n]]");
    /** The tags that make a text do something when it is clicked, pointed at or shift-clicked. */
    private static final Pattern ACTS = Pattern.compile("(?i)<[\\s/!?#]*(click|hover|insertion|insert)(?![a-z_-])");

    /**
     * A tag's name that goes on in what a placeholder puts there or in the text after this one. {@code <%player%>} stands
     * for an argument of a command.
     */
    private static final Pattern OPEN = Pattern.compile("<(?!%player%>)[/!?#]?[A-Za-z0-9_-]*(%|\\z)");

    /** The start of a tag that only shows a text under the pointer. */
    private static final Pattern POINTED = Pattern.compile("<hover:show_text:");

    private static final Pattern PLACEHOLDER = Pattern.compile("%[a-z_]+%");
    /** An address with somebody's name or password before its host. */
    private static final Pattern NAMED = Pattern.compile("://[^/?#\\s]*@");

    /** How many characters a pattern may read of one sample: past a quadratic one, below a cubic one. */
    static final int PATTERN_READS = 1_000_000;
    /** How many characters all patterns of one value may read together. */
    static final int VALUE_READS = 200_000_000;
    /** How long they may take: one that goes round without reading a character never uses up its reads. */
    private static final Duration PATTERN_TIME = Duration.ofSeconds(5);

    private static final String SLOW = "This pattern takes too long on a long text.";

    /** As long as a chat message gets. */
    private static final int SAMPLE = 256;

    private ConfigTexts() {}

    /** One line, no control characters, at most {@code max}. */
    static @Nullable String line(String text, int max) {
        return text.indexOf('\n') >= 0 ? "Use one line." : text(text, max);
    }

    static @Nullable String text(String text, int max) {
        if (text.length() > max) return "Use at most " + number(max) + " characters.";
        return CONTROL.matcher(text).find() ? "This text holds a character that can't be shown." : null;
    }

    /** The command as a console takes it, without the slash a player types. */
    static String bare(String command) {
        String text = command.strip();
        return text.startsWith("/") ? text.substring(1).strip() : text;
    }

    /**
     * What a server's own files let the website run beside a plain kick and ban of the flagged player.
     *
     * @param any whether {@code cloud.remote-config-commands} allows every command but {@link #NEVER}
     * @param words the first words it allows, or without a list of its own the ones every build takes
     * @param kicks the {@linkplain #head heads} of the kick commands the files themselves run
     * @param bans the same of their ban commands
     * @param whole every command the files run, its kind before it
     */
    record OwnCommands(boolean any, Set<String> words, Set<String> kicks, Set<String> bans, Set<String> whole) {
        static final OwnCommands NONE = new OwnCommands(Set.of(), Set.of(), Set.of());

        OwnCommands(Set<String> words, Set<String> kicks, Set<String> bans) {
            this(false, words, kicks, bans, Set.of());
        }

        /** The same without {@link #any} and {@link #whole}: what stands in a report as it is. */
        OwnCommands listed() {
            return new OwnCommands(words, kicks, bans);
        }

        /**
         * The words of {@code command} up to and including the first that names the player, which say what it does and to
         * whom; %uuid% names them as %player% does. All words of a command that names nobody.
         */
        static String head(String command) {
            List<String> head = new ArrayList<>();
            for (String word : command.strip().split(" +")) {
                String named = word.replace("%uuid%", "%player%");
                head.add(named);
                if (named.contains("%player%")) break;
            }
            return String.join(" ", head);
        }
    }

    /** A command as a step or a shared command runs it; {@code kind} is {@code kick}, {@code ban} or {@code run}. */
    static @Nullable String command(String kind, String command, int max, OwnCommands own) {
        return command(kind, command, max, own, false);
    }

    /** {@link #command} for a panel ban, which may have the flag of a silent ban before its target. */
    static @Nullable String staffBan(String command, int max, OwnCommands own) {
        return command("ban", command, max, own, true);
    }

    private static @Nullable String command(String kind, String command, int max, OwnCommands own, boolean silent) {
        if (command.isBlank()) return "Type a command.";
        if (own.whole().contains(kind + " " + command)) return null;
        if (command.length() > max) return "Use at most " + number(max) + " characters.";
        if (UNSAFE.matcher(command).find()) return "Use one command, without ; or a line break.";
        List<String> words = List.of(command.strip().split(" +"));
        String first = words.getFirst();
        if (!WORD.matcher(first).matches()) return "Start with the name of a command.";
        String controls = controls(words);
        if (controls != null) return controls + " can't be run from here.";
        boolean ban = BAN.matcher(first).matches();
        boolean kick = KICK.matcher(first).matches();
        if (kind.equals("run")) {
            if (ban) return "Choose Ban for this command.";
            if (kick) return "Choose Kick for this command.";
        }
        if (own.any() || own.words().contains(first)) return null;
        int target = silent && words.size() > 1 && words.get(1).equals(SILENT) ? 2 : 1;
        boolean plain = (kind.equals("kick") ? kick : ban)
                && words.size() > target
                && TARGETS.contains(words.get(target));
        boolean known = (kind.equals("kick") ? own.kicks() : own.bans()).contains(OwnCommands.head(command));
        return !kind.equals("run") && (plain || known)
                ? null
                : first + " is not allowed on this server. Add it to cloud.remote-config-commands in its config.yml.";
    }

    /** The word with which a command controls a server; null for one that does not. */
    private static @Nullable String controls(List<String> words) {
        String first = words.getFirst();
        if (!name(first).equals(SYNC)) return controls(words, 0);
        // A placeholder can be empty or hold several words, which moves the command that runs.
        List<String> all =
                words.stream().skip(1).filter(word -> !word.equals(SILENT)).toList();
        for (int i = 0; i < Math.min(3, all.size()); i++) {
            if (all.get(i).contains("%")) return all.get(i);
            if (i == 0) continue;
            String controls = name(all.get(i)).equals(SYNC) ? all.get(i) : controls(all, i);
            if (controls != null) return controls;
        }
        return null;
    }

    /** {@link #controls(List)} for the command that starts at {@code words.get(at)}. */
    private static @Nullable String controls(List<String> words, int at) {
        String word = words.get(at);
        if (NEVER.contains(name(word))) return word;
        if (!name(word).equals(CMI) || at + 1 == words.size()) return null;
        String next = words.get(at + 1);
        return next.contains("%") || NEVER.contains(name(next)) ? word + " " + next : null;
    }

    private static String name(String word) {
        String name = word.startsWith("/") ? word.substring(1) : word;
        return name.substring(name.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
    }

    /** What kind of step runs {@code command}: {@code kick}, {@code ban}, or {@code run} for any other. */
    static String kind(String command, boolean bans) {
        String first = command.strip().split(" +", 2)[0];
        if (KICK.matcher(first).matches()) return "kick";
        return bans || BAN.matcher(first).matches() ? "ban" : "run";
    }

    /**
     * A message may do something on a click or under the pointer only where one of {@code shipped}, the shipped message or
     * the server's own, does the same: a click or an insertion exactly what that one does, a text under the pointer any
     * where that one shows one.
     */
    static @Nullable String tags(List<String> lines, List<String> shipped) {
        Set<String> allowed = new LinkedHashSet<>();
        for (String line : shipped) allowed.addAll(acts(line));
        boolean points = allowed.stream().anyMatch(tag -> POINTED.matcher(tag).lookingAt());
        for (String line : lines) {
            for (String tag : acts(line)) {
                if (!allowed.contains(tag) && !(points && POINTED.matcher(tag).lookingAt() && tag.endsWith(">")))
                    return "This message can't have other click or hover parts than the default.";
            }
        }
        return null;
    }

    /** Every tag's name stands whole in its line, so what a line does shows before its placeholders are filled. */
    static @Nullable String names(List<String> lines) {
        for (String line : lines) {
            Matcher open = OPEN.matcher(line);
            if (open.find())
                return open.group(1).isEmpty()
                        ? "This text ends inside a tag."
                        : "A placeholder can't be part of a tag's name.";
        }
        return null;
    }

    /** Every tag of the text that acts, whole: from its {@code <} to the {@code >} that ends it outside quotes. */
    static List<String> acts(String text) {
        List<String> tags = new ArrayList<>();
        Matcher matcher = ACTS.matcher(text);
        int from = 0;
        while (matcher.find(from)) {
            tags.add(text.substring(matcher.start(), end(text, matcher.start())));
            from = matcher.end();
        }
        return tags;
    }

    private static int end(String text, int start) {
        char quote = 0;
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') i++;
            else if (quote != 0) quote = c == quote ? 0 : quote;
            else if (c == '\'' || c == '"') quote = c;
            else if (c == '>') return i + 1;
        }
        return text.length();
    }

    /** A picture's or page's address: empty, or http(s) without a user's name and no webhook, nor one in a part of it. */
    static @Nullable String url(String url, int max) {
        if (url.isEmpty()) return null;
        String wrong = line(url, max);
        if (wrong != null) return wrong;
        URI uri;
        try {
            uri = new URI(PLACEHOLDER.matcher(url).replaceAll("x"));
        } catch (URISyntaxException malformed) {
            return "Use an address that starts with https://.";
        }
        if (uri.getHost() == null
                || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
            return "Use an address that starts with https://.";
        String whole = ":" + uri.getSchemeSpecificPart() + "#" + uri.getFragment();
        if (uri.getRawUserInfo() != null || NAMED.matcher(whole).find())
            return "This address holds a password. Use one without it.";
        return whole.toLowerCase(Locale.ROOT).contains("/webhooks/")
                ? "This is a Discord webhook. It stays on your server."
                : null;
    }

    /** Every regular expression of a value: each compiles and answers fast on long texts made to slow it down. */
    static @Nullable String patterns(List<String> patterns, int max) {
        return patterns(patterns, max, PATTERN_TIME);
    }

    static @Nullable String patterns(List<String> patterns, int max, Duration time) {
        if (patterns.stream().allMatch(String::isEmpty)) return null;
        FutureTask<String> trial = new FutureTask<>(() -> tried(patterns, max));
        Thread thread = new Thread(trial, "CultAC pattern trial");
        thread.setDaemon(true);
        thread.start();
        try {
            return trial.get(time.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            return SLOW;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return SLOW;
        } catch (ExecutionException impossible) {
            throw new IllegalStateException(impossible.getCause());
        }
    }

    private static @Nullable String tried(List<String> patterns, int max) {
        int[] left = {VALUE_READS};
        for (String pattern : patterns) {
            String wrong = pattern(pattern, max, left);
            if (wrong != null) return wrong;
        }
        return null;
    }

    private static @Nullable String pattern(String pattern, int max, int[] left) {
        String wrong = line(pattern, max);
        if (wrong != null || pattern.isEmpty()) return wrong;
        Pattern compiled;
        try {
            compiled = Pattern.compile(pattern);
        } catch (PatternSyntaxException | StackOverflowError malformed) {
            return "This pattern can't be read.";
        }
        for (String sample : samples(pattern)) {
            try {
                int given = Math.min(PATTERN_READS, left[0]);
                int[] reads = {given};
                compiled.matcher(new Counted(sample, reads)).find();
                left[0] -= given - reads[0];
            } catch (TooSlow | StackOverflowError slow) {
                return SLOW;
            }
        }
        return null;
    }

    /** Long texts of the pattern's own characters, each ended by one that lets no greedy match stand. */
    private static List<String> samples(String pattern) {
        Set<Character> own = new LinkedHashSet<>();
        for (char c : pattern.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == ' ' || c == '/' || c == '-' || c == '_') own.add(c);
        }
        StringBuilder mixed = new StringBuilder();
        own.forEach(mixed::append);
        List<String> units = new ArrayList<>(List.of("a", "0", " ", "a ", "a1", "aA", "/a", "ab"));
        own.stream().limit(16).forEach(c -> units.add(String.valueOf(c)));
        if (mixed.length() > 1) units.add(mixed.toString());
        List<String> samples = new ArrayList<>();
        for (String unit : units) samples.add(unit.repeat(SAMPLE / unit.length() + 1) + "\u0001!");
        return samples;
    }

    /** Ends a pattern that read its sample too often. */
    private static final class TooSlow extends RuntimeException {
        TooSlow() {
            super(null, null, false, false);
        }
    }

    /** A text that may be read so often and no more, so a slow pattern ends at the same place on every machine. */
    private record Counted(CharSequence text, int[] reads) implements CharSequence {
        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            if (--reads[0] < 0) throw new TooSlow();
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new Counted(text.subSequence(start, end), reads);
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    static String number(double number) {
        return number == Math.rint(number) && Math.abs(number) < 1e15
                ? String.format(Locale.US, "%,d", (long) number)
                : BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
    }
}
