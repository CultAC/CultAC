package ac.cult.cultac.checks.impl.chat;

import ac.cult.cultac.cloud.wire.IntakeWire;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** What a player sent to chat, as one line of verbose text. */
final class ChatText {
    /** With the other fields of a verbose, this stays under the 8191 characters a backend is sent. */
    static final int MAX_LENGTH = 8000;

    /** A backend is sent a punishment command and its verbose, both with this text, in one frame of 32767 bytes. */
    static final int MAX_BYTES = 15_000;

    private static final int ELLIPSIS_BYTES = 3;

    /** What the names of login plugins' commands that take a password or a code contain. */
    private static final List<String> PASSWORD_COMMAND_PARTS =
            List.of("2fa", "email", "login", "passw", "register", "secondfactor");

    /** The other names and aliases of such commands. */
    private static final Set<String> PASSWORD_COMMANDS = Set.of(
            "authme",
            "changepass",
            "changepw",
            "cp",
            "cpw",
            "entrar",
            "fcp",
            "forcechangepass",
            "forcechangepw",
            "forcereg",
            "giris",
            "kayit",
            "l",
            "license",
            "log",
            "logar",
            "logon",
            "passch",
            "premium",
            "reg",
            "registrar",
            "resetpass",
            "setpass",
            "signin",
            "signup",
            "totp",
            "unreg",
            "verification",
            "zaloguj",
            "zarejestruj");

    /** {@link #uploaded} hides what follows a word with one of these in a command, or one in a message's first word. */
    private static final List<String> UPLOAD_SECRET_WORDS = List.of(
            "2fa", "auth", "code", "email", "factor", "login", "logon", "passw", "pwd", "register", "secret", "token");

    /** A command name that says nothing but its name and namespace. */
    private static final Pattern COMMAND_NAME = Pattern.compile("/*(?:[\\w-]+:)?[\\w-]+");

    private ChatText() {}

    /**
     * The verbose the intake service gets for a flagged message or {@code command}, as many bytes as a flag carries at
     * most. It hides more than {@link #message} and {@link #command}: everything after a word that may announce a
     * password, and a short {@code /r}, which replies on some servers and registers on others.
     */
    static String uploaded(String text, boolean command) {
        String line = command ? "/" + text : text;
        int start = nextWord(line, 0);
        boolean asCommand = command || line.startsWith("/", start);
        String label = command ? "command=" : "message=";
        return label
                + shown(
                        withoutSecrets(line, start, asCommand),
                        MAX_LENGTH,
                        IntakeWire.MAX_VERBOSE_BYTES - label.length() - ELLIPSIS_BYTES);
    }

    private static String withoutSecrets(String line, int start, boolean command) {
        boolean first = true;
        for (int at = start; at < line.length(); ) {
            int end = at;
            while (end < line.length() && !breaksWord(line.charAt(end))) end++;
            String word = line.substring(at, end).toLowerCase(Locale.ROOT);
            // A lone slash before the name is not the name.
            if (first && command && word.chars().allMatch(c -> c == '/')) {
                at = nextWord(line, end);
                continue;
            }
            boolean secret = first || command ? isSecret(word) : word.contains("passw");
            if (first && command) {
                String name = word.substring(Math.max(word.lastIndexOf(':'), word.lastIndexOf('/')) + 1);
                secret |= takesPassword(name) || name.contains("pass") || name.equals("pin");
                secret |= name.equals("r") && wordsFrom(line, end) <= 2;
            }
            if (secret) {
                boolean namesOnly = COMMAND_NAME.matcher(word).matches()
                        && (word.indexOf(':') < 0
                                || first && command && !isSecret(word.substring(0, word.indexOf(':'))));
                if (!namesOnly) return line.substring(0, at) + "***";
                return nextWord(line, end) < line.length() ? line.substring(0, end) + " ***" : line;
            }
            first = false;
            at = nextWord(line, end);
        }
        return line;
    }

    private static boolean isSecret(String word) {
        return UPLOAD_SECRET_WORDS.stream().anyMatch(word::contains);
    }

    private static int wordsFrom(String line, int at) {
        int words = 0;
        for (at = nextWord(line, at); at < line.length(); at = nextWord(line, at)) {
            words++;
            while (at < line.length() && !breaksWord(line.charAt(at))) at++;
        }
        return words;
    }

    private static int nextWord(String line, int at) {
        while (at < line.length() && breaksWord(line.charAt(at))) at++;
        return at;
    }

    private static boolean breaksWord(char c) {
        return isSpace(c) || !isPlain(c) && !Character.isSurrogate(c);
    }

    /** The chat {@code message} as {@link #shown}, which some clients also send a command in. */
    static String message(String message) {
        int start = nextWord(message, 0);
        return shown(
                message.startsWith("/", start)
                        ? message.substring(0, start) + withoutPassword(message.substring(start))
                        : message);
    }

    /** {@code command}, sent without its slash, as {@link #shown} with it. */
    static String command(String command) {
        return shown(withoutPassword("/" + command));
    }

    /** {@code command} with {@code ***} for the arguments of a command that takes a password. */
    private static String withoutPassword(String command) {
        int start = 0;
        while (start < command.length() && (command.charAt(start) == '/' || isSpace(command.charAt(start)))) start++;
        int end = start;
        while (end < command.length() && !isSpace(command.charAt(end))) end++;
        String name = command.substring(start, end).toLowerCase(Locale.ROOT);
        name = name.substring(name.lastIndexOf(':') + 1);
        String arguments = command.substring(end).strip();
        return !arguments.isEmpty() && (takesPassword(name) || name.equals("r") && isRepeated(arguments))
                ? command.substring(0, end) + " ***"
                : command;
    }

    private static boolean takesPassword(String name) {
        return PASSWORD_COMMANDS.contains(name)
                || PASSWORD_COMMAND_PARTS.stream().anyMatch(name::contains);
    }

    /** Whether {@code arguments} are one word twice: /r is a reply, and with a repeated password a registration. */
    private static boolean isRepeated(String arguments) {
        String[] words = arguments.split("\\s+");
        return words.length == 2 && words[0].equals(words[1]);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /**
     * {@code text} as written, except that characters which break a line, hide or reorder text or start a colour code
     * are written as escapes, and that a text over {@link #MAX_LENGTH} or {@link #MAX_BYTES} ends in an ellipsis.
     */
    private static String shown(String text) {
        return shown(text, MAX_LENGTH, MAX_BYTES);
    }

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
