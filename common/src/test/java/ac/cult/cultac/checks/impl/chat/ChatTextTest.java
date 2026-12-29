package ac.cult.cultac.checks.impl.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChatTextTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "gg",
                "  two  spaces ",
                "",
                "<red>&c%player% `@everyone` \\n 'x' \"y\"",
                "Grüße 你好 😀",
                "login hunter2",
            })
    void aMessageIsShownExactly(String message) {
        assertEquals(message, ChatText.message(message));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "msg Steve hi",
                "",
                "home  a ",
                "log2 a",
                "pass a",
                "r hi you",
                "r hi",
                "login",
                "l ",
                "execute login x"
            })
    void aCommandIsShownExactly(String command) {
        assertEquals("/" + command, ChatText.command(command));
    }

    @Test
    void thePasswordOfALoginCommandIsHidden() {
        assertEquals("/login ***", ChatText.command("login hunter2"));
        assertEquals("/register ***", ChatText.command("register hunter2 hunter2"));
        assertEquals("/ChangePassword ***", ChatText.command("ChangePassword old new"));
        assertEquals("/r ***", ChatText.command("r hunter2  hunter2 "));
        assertEquals("/l ***", ChatText.command("l hunter2"));
        assertEquals("/autologin ***", ChatText.command("autologin hunter2"));
        assertEquals("/changeemailaddress ***", ChatText.command("changeemailaddress hunter2 a@b.c"));
        assertEquals("/activateSecondFactor ***", ChatText.command("activateSecondFactor hunter2 123456"));
        assertEquals("\u00A0\\u0001/login ***", ChatText.message("\u00A0\u0001/login hunter2"));
        assertEquals("/authme:login ***", ChatText.command("authme:login hunter2"));
        assertEquals("/ login ***", ChatText.command(" login hunter2"));
        assertEquals("//login ***", ChatText.command("/login hunter2"));
        assertEquals("/login ***", ChatText.command("login\u00A0hunter2"));
        assertEquals("/login ***", ChatText.message("/login hunter2"));
        assertEquals(" /login ***", ChatText.message(" /login hunter2"));
    }

    @Test
    void charactersThatBreakHideOrColourALineAreEscaped() {
        assertEquals("a\\nb\\r\\tc", ChatText.message("a\nb\r\tc"));
        assertEquals("\\u001B[31m\\u0000\\u007F", ChatText.message("\u001B[31m\0\u007F"));
        assertEquals("\\u00A7cred", ChatText.message("\u00A7cred"));
        assertEquals("\\u202Eabc\\u200B\\u2028", ChatText.message("\u202Eabc\u200B\u2028"));
        assertEquals("a\\uE464", ChatText.message("a\uE464"));
        assertEquals("\\uFDD0\\uD83D", ChatText.message("\uFDD0\uD83D"));
        assertEquals("\\uDB40\\uDC41", ChatText.message("\uDB40\uDC41"));
        assertEquals("/say a\\nstop", ChatText.command("say a\nstop"));
    }

    @Test
    void onlyATextOverTheLimitIsCutAndEndsInAnEllipsis() {
        String full = "x".repeat(ChatText.MAX_LENGTH);
        assertEquals(full, ChatText.message(full));
        String cut = ChatText.message(full + "x");
        assertEquals("x".repeat(ChatText.MAX_LENGTH - 1) + "…", cut);
        for (String unit : new String[] {"\n", "😀", "a\u202E", "你", "é"}) {
            String shown = ChatText.message(unit.repeat(ChatText.MAX_LENGTH + 1));
            assertTrue(shown.getBytes(StandardCharsets.UTF_8).length <= ChatText.MAX_BYTES + 3, unit);
            assertTrue(shown.length() <= ChatText.MAX_LENGTH, unit);
            assertTrue(shown.endsWith("…"), unit);
            assertFalse(Character.isHighSurrogate(shown.charAt(shown.length() - 2)), unit);
        }
    }
}
