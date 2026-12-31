package ac.cult.cultac.checks.impl.chat;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a player sent to chat, as one line of verbose text. */
final class ChatText {
    /** With the other fields of a verbose, this stays under the 8191 characters a backend is sent. */
    static final int MAX_LENGTH = 8000;

    /** A backend is sent a punishment command and its verbose, both with this text, in one frame of 32767 bytes. */
    static final int MAX_BYTES = 15_000;

    /** What a flag carries to the intake service at most. */
    static final int MAX_UPLOAD_BYTES = 256;

    private static final int ELLIPSIS_BYTES = 3;

    /** What a word that announces a password or a code contains, as {@link #folded} writes it. */
    private static final List<String> SECRET_PARTS = List.of(
            "2fa", "auth", "clave", "code", "connexion", "contrasen", "email", "haslo", "kennwort", "login", "logon", "mfa",
            "otp", "parol", "pass", "pw", "regist", "secondfactor", "secret", "senha", "sifre", "token", "verif", "логин",
            "парол", "регист", "密码");

    /** The other names and aliases of commands that take one. */
    private static final Set<String> SECRET_NAMES = Set.of(
            "changepw",
            "cpw",
            "entrar",
            "forcechangepw",
            "forcereg",
            "giris",
            "kayit",
            "logar",
            "mdp",
            "otp",
            "pin",
            "pw",
            "reg",
            "signin",
            "signup",
            "unreg",
            "zaloguj",
            "zarejestruj",
            "рег");

    /** Such aliases that are also words of a chat: in a message they count when it starts with one or as a command. */
    private static final Set<String> SECRET_ALIASES = Set.of("cp", "fcp", "l", "license", "log", "premium");

    /** Words that match a rule above and announce nothing. */
    private static final Set<String> ORDINARY = Set.of(
            "compass", "pine", "ping", "pinging", "pings", "pink", "pwarp", "pwarps", "regain", "regard", "regards",
            "regen", "region", "regions", "regular");

    /** Words with a {@link #SECRET_PARTS} part that are known to hold nothing else, so they are shown. */
    private static final Set<String> SHOWN_NAMES = Set.of(
            "2fa",
            "auth",
            "authenticate",
            "authme",
            "autologin",
            "changepass",
            "changepassword",
            "code",
            "email",
            "forcelogin",
            "login",
            "logon",
            "mfa",
            "pass",
            "password",
            "passwd",
            "pwd",
            "register",
            "resetpass",
            "resetpassword",
            "secret",
            "setpass",
            "setpassword",
            "token",
            "totp",
            "unregister",
            "verification",
            "verify");

    private static final Pattern MARKS = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern NOT_NAME = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern COMMAND_START = Pattern.compile("[^\\p{L}\\p{N}]+.*");
    /** A command name with its slashes and namespace. */
    private static final Pattern NAMED = Pattern.compile("[/.!]*+(?:([a-z0-9_-]++):)?+([a-z0-9]++)");

    private ChatText() {}

    /** The verbose the intake service gets for a flagged message or {@code command}, cut to what a flag carries. */
    static String uploaded(String text, boolean command) {
        String label = command ? "command=" : "message=";
        String line = command ? "/" + text : text;
        int maxBytes = MAX_UPLOAD_BYTES - label.length() - ELLIPSIS_BYTES;
        return label + shown(withoutSecrets(line, command), MAX_LENGTH, maxBytes);
    }

    /** The chat {@code message} as {@link #shown}, which some clients also send a command in. */
    static String message(String message) {
        return shown(withoutSecrets(message, false), MAX_LENGTH, MAX_BYTES);
    }

    /** {@code command}, sent without its slash, as {@link #shown} with it. */
    static String command(String command) {
        return shown(withoutSecrets("/" + command, true), MAX_LENGTH, MAX_BYTES);
    }

    /**
     * {@code line} with {@code ***} for everything after the first word that may announce a password or a code, and for
     * that word too unless it is a known name. {@code /r} replies on some servers and registers on others, so what
     * follows it is hidden when it is as short as a registration.
     */
    private static String withoutSecrets(String line, boolean command) {
        boolean first = true;
        for (int at = nextWord(line, 0); at < line.length(); ) {
            int end = at;
            while (end < line.length() && !isSpace(line.charAt(end))) end++;
            int next = nextWord(line, end);
            String word = folded(line.substring(at, end));
            boolean named = command || first || COMMAND_START.matcher(word).matches();
            boolean secret = false;
            boolean reply = false;
            boolean empty = true;
            for (String part : NOT_NAME.split(word)) {
                if (part.isEmpty()) continue;
                empty = false;
                secret |= isSecret(part) || named && SECRET_ALIASES.contains(part);
                reply |= part.equals("r") && named;
            }
            secret |= reply && (!hasThreeWords(line, next) || !isKnownName(word));
            // A name written with separators inside it.
            secret |= isSecret(NOT_NAME.matcher(word).replaceAll(""));
            if (secret) {
                if (!isKnownName(word)) return line.substring(0, at) + "***";
                return next < line.length() ? line.substring(0, end) + " ***" : line;
            }
            first &= empty;
            at = next;
        }
        return line;
    }

    private static boolean isSecret(String part) {
        if (ORDINARY.contains(part)) return false;
        // A password typed onto the name without a space counts too.
        return SECRET_NAMES.stream().anyMatch(part::startsWith)
                || SECRET_PARTS.stream().anyMatch(part::contains);
    }

    private static boolean isKnownName(String word) {
        Matcher named = NAMED.matcher(word);
        if (!named.matches()) return false;
        String namespace = named.group(1);
        String name = named.group(2);
        return (namespace == null
                        || namespace.equals("authme")
                        || !isSecret(namespace) && !SECRET_ALIASES.contains(namespace) && !namespace.equals("r"))
                && (name.equals("r")
                        || SHOWN_NAMES.contains(name)
                        || SECRET_NAMES.contains(name)
                        || SECRET_ALIASES.contains(name));
    }

    /** {@code word} in lower case and without accents and invisible characters, to compare it with. */
    private static String folded(String word) {
        // Without its marks first: Normalizer sorts a run of them in quadratic time.
        String bare = MARKS.matcher(word).replaceAll("");
        String plain = Normalizer.normalize(bare, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        return MARKS.matcher(plain)
                .replaceAll("")
                .replace('ı', 'i')
                .replace('ł', 'l');
    }

    private static boolean hasThreeWords(String line, int at) {
        int words = 0;
        while (at < line.length() && ++words < 3) {
            while (at < line.length() && !isSpace(line.charAt(at))) at++;
            at = nextWord(line, at);
        }
        return words == 3;
    }

    private static int nextWord(String line, int at) {
        while (at < line.length() && isSpace(line.charAt(at))) at++;
        return at;
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /**
     * {@code text} as written, except that characters which break a line, hide or reorder text or start a colour code
     * are written as escapes, and that a text over {@code maxLength} or {@code maxBytes} ends in an ellipsis.
     */
    private static String shown(String text, int maxLength, int maxBytes) {
        StringBuilder shown = new StringBuilder(Math.min(text.length(), maxLength));
        int bytes = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            String written = isPlain(c) ? Character.toString(c) : escaped(c);
            i += Character.charCount(c);
            bytes += written.getBytes(StandardCharsets.UTF_8).length;
            int room = maxLength - shown.length() - (i < text.length() ? 1 : 0);
            if (written.length() > room || bytes > maxBytes)
                return shown.append('\u2026').toString();
            shown.append(written);
        }
        return shown.toString();
    }

    private static boolean isPlain(int c) {
        // A resource pack draws private use characters, also backwards over the text before them; the noncharacters are
        // what MessageUtil#plainText writes for characters with a meaning.
        if (c == '§' || c >= 0xFDD0 && c <= 0xFDEF) return false;
        return switch (Character.getType(c)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.PRIVATE_USE,
                    Character.SURROGATE -> false;
            default -> true;
        };
    }

    private static String escaped(int c) {
        return switch (c) {
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> {
                StringBuilder escape = new StringBuilder();
                for (char unit : Character.toChars(c)) escape.append(String.format("\\u%04X", (int) unit));
                yield escape.toString();
            }
        };
    }
}
