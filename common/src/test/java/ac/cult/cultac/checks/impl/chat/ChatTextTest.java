package ac.cult.cultac.checks.impl.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.wire.IntakeWire;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
                "take the l",
                "I will log off",
                "where do I login",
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
                "r how are you",
                "login",
                "l ",
            })
    void aCommandIsShownExactly(String command) {
        assertEquals("/" + command, ChatText.command(command));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {
                "msg Steve hi|/msg Steve hi",
                "home|/home",
                "login|/login",
                "login hunter2|/login ***",
                "  login   hunter2  |/  login ***",
                "/login hunter2|//login ***",
                "/ login hunter2|// login ***",
                "LOGIN hunter2 hunter2|/LOGIN ***",
                "LOGİN hunter2|/LOGİN ***",
                "lo\u200Bgin hunter2|/lo\\u200Bgin ***",
                "login\u00A0hunter2|/login ***",
                "login\u0001hunter2|***",
                "authme:login hunter2|/authme:login ***",
                "plugin:register hunter2|/plugin:register ***",
                "login:hunter2|***",
                "login=hunter2|***",
                "reg:hunter2|***",
                "l:hunter2|***",
                "l/hunter2|***",
                "pass:hunter2|***",
                "log-in hunter2|***",
                "loginhunter2|***",
                "registerhunter2 hunter2|***",
                "msg Steve login_hunter2|/msg Steve ***",
                "l hunter2|/l ***",
                "reg hunter2|/reg ***",
                "r hunter2  hunter2 |/r ***",
                "r hunter2|/r ***",
                "r how are you|/r how are you",
                "ChangePassword old new|/ChangePassword ***",
                "changeemailaddress hunter2 a@b.c|***",
                "setpass hunter2|/setpass ***",
                "authenticate hunter2|/authenticate ***",
                "pin 1234|/pin ***",
                "verify 123456|/verify ***",
                "otp 123456|/otp ***",
                "mfa 123456|/mfa ***",
                "registrarse hunter2 hunter2|***",
                "mudarsenha hunter2|***",
                "sifre hunter2|***",
                "haslo hunter2|***",
                "hasło hunter2|***",
                "giriş hunter2|/giriş ***",
                "kayıt hunter2|/kayıt ***",
                "sudo Steve login hunter2|/sudo Steve login ***",
                "sudo Steve /login hunter2|/sudo Steve /login ***",
                "sudo Steve l hunter2|/sudo Steve l ***",
                "execute as Steve run reg hunter2 hunter2|/execute as Steve run reg ***",
                "msg Steve password:hunter2|/msg Steve ***",
                "msg Steve my pass is hunter2|/msg Steve my pass ***",
                "reghunter2 hunter2|***",
                "unreghunter2|***",
                "signuphunter2|***",
                "mdphunter2|***",
                "entrarhunter2|***",
                "zalogujhunter2|***",
                "регhunter2|***",
                "pin1234|***",
                "pinhunter2|***",
                "otp123456|***",
                "pw1 hunter2|***",
                "setpw hunter2|***",
                "l:pin|***",
                "r:hunter2 how are you|***",
                "msg Steve pin1234|/msg Steve ***",
                "region claim spawn now|/region claim spawn now",
                "ping|/ping",
            })
    void aCommandHidesWhatMayBeAPassword(String command, String shown) {
        assertEquals(shown, ChatText.command(command));
        assertEquals("command=" + shown, ChatText.uploaded(command, true));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {
                "gg well played|gg well played",
                "login hunter2|login ***",
                ".login hunter2|.login ***",
                ".l hunter2|.l ***",
                "l hunter2|l ***",
                "reg hunter2 hunter2|reg ***",
                "logar hunter2|logar ***",
                "pass hunter2|pass ***",
                "gg /login hunter2|gg /login ***",
                "gg /l hunter2|gg /l ***",
                "t /r hunter2 hunter2|t /r ***",
                "/login hunter2|/login ***",
                "password:hunter2|***",
                "my password is hunter2|my password ***",
                "my login is hunter2|my login ***",
                "my code is 123456|my code ***",
                "r hunter2 hunter2|r ***",
                ".r hunter2 hunter2|.r ***",
                "r you coming or not|r you coming or not",
                "mypw: hunter2|***",
            })
    void aMessageHidesWhatMayBeAPassword(String message, String shown) {
        assertEquals(shown, ChatText.message(message));
        assertEquals("message=" + shown, ChatText.uploaded(message, false));
    }

    @Test
    void anUploadedTextFitsAFlag() {
        assertEquals(IntakeWire.MAX_VERBOSE_BYTES, ChatText.MAX_UPLOAD_BYTES);
        assertEquals("message=" + "a".repeat(245), ChatText.uploaded("a".repeat(245), false));
        assertEquals("message=" + "a".repeat(245) + "…", ChatText.uploaded("a".repeat(256), false));
        for (String unit : new String[] {"a", "é", "你", "😀", "\n", "<b>"}) {
            String shown = ChatText.uploaded(unit.repeat(300), true);
            assertTrue(shown.getBytes(StandardCharsets.UTF_8).length <= IntakeWire.MAX_VERBOSE_BYTES, unit);
            assertTrue(shown.endsWith("…"), unit);
        }
    }

    @Test
    void aLongTextIsReadInLinearTime() {
        List<String> texts = List.of(
                "a" + "\u0301".repeat(16_000) + "\u0316".repeat(16_000),
                "/".repeat(16_000) + ".r".repeat(8_000) + " a b c",
                ".r".repeat(16_000) + " a b c",
                "r a b c ".repeat(4_000),
                "a:".repeat(16_000) + " a b c",
                "a-".repeat(16_000),
                "a ".repeat(16_000));
        for (String text : texts) {
            assertTimeout(Duration.ofSeconds(2), () -> {
                for (int i = 0; i < 20; i++) ChatText.uploaded(text, true);
            }, text.substring(0, 8));
        }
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
