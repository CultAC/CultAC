package ac.cult.cultac.checks.impl.chat;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** What a player sent to chat, as one line of verbose text. */
final class ChatText {
    /** With the other fields of a verbose, this stays under the 8191 characters a backend is sent. */
    static final int MAX_LENGTH = 8000;

    /** A backend is sent a punishment command and its verbose, both with this text, in one frame of 32767 bytes. */
    static final int MAX_BYTES = 15_000;

    /** The commands of common login plugins that take a password. */
    private static final Set<String> PASSWORD_COMMANDS = Set.of(
            "2fa",
            "2faconfirm",
            "addemail",
            "authme",
            "autologin",
            "changeemail",
            "changepass",
            "changepassword",
            "changepw",
            "confirmpasswordrecovery",
            "confirmpasswordreset",
            "cp",
            "cpw",
            "createpassword",
            "email",
            "fcp",
            "forcechangepass",
            "forcechangepassword",
            "forcechangepw",
            "forcecreatepassword",
            "forcelogin",
            "forcereg",
            "forceregister",
            "l",
            "librelogin",
            "license",
            "log",
            "logar",
            "login",
            "logon",
            "nlogin",
            "openlogin",
            "passch",
            "passwd",
            "password",
            "premium",
            "reg",
            "register",
            "registrar",
            "resetpass",
            "resetpassword",
            "setemail",
            "setpass",
            "setpassword",
            "signin",
            "signup",
            "totp",
            "unreg",
            "unregister",
            "verification");

    private ChatText() {}

    /** The chat {@code message} as {@link #shown}, which some clients also send a command in. */
    static String message(String message) {
        return shown(message.stripLeading().startsWith("/") ? withoutPassword(message) : message);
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
        return PASSWORD_COMMANDS.contains(name) && !command.substring(end).isBlank()
                ? command.substring(0, end) + " ***"
                : command;
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /**
     * {@code text} as written, except that characters which break a line, hide or reorder text or start a colour code
     * are written as escapes, and that a text over {@link #MAX_LENGTH} or {@link #MAX_BYTES} ends in an ellipsis.
     */
    private static String shown(String text) {
        StringBuilder shown = new StringBuilder(Math.min(text.length(), MAX_LENGTH));
        int bytes = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            String written = isPlain(c) ? Character.toString(c) : escaped(c);
            i += Character.charCount(c);
            bytes += written.getBytes(StandardCharsets.UTF_8).length;
            int room = MAX_LENGTH - shown.length() - (i < text.length() ? 1 : 0);
            if (written.length() > room || bytes > MAX_BYTES)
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
