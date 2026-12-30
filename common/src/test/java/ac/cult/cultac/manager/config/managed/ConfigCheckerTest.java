package ac.cult.cultac.manager.config.managed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.manager.config.managed.ConfigChecker.Server;
import ac.cult.cultac.manager.config.managed.ConfigTexts.OwnCommands;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a value of a managed config may be. The cases are those the cloud service checks, with the same words. */
class ConfigCheckerTest {
    private static final String UNLISTED =
            " is not allowed on this server. Add it to cloud.remote-config-commands in its config.yml.";

    private static final Server SHIPPED = new Server(
            new OwnCommands(Set.of("warn", "mute", "tempmute"), Set.of(), Set.of()),
            OwnCommands.NONE,
            id -> 0,
            key -> List.of());

    private final ConfigRules rules = ConfigRules.get();
    private final ConfigChecker checker = new ConfigChecker(rules);

    /** {@code value} as it comes over the wire. */
    private static Object wire(Object value) {
        return ConfigValues.read(JsonParser.parseString(ConfigValues.json(value).toString()));
    }

    private void allowed(String key, Object value) {
        assertTrue(checker.known(key), key);
        assertNull(checker.refusal(key, wire(value), SHIPPED), key + " = " + value);
    }

    private void refused(String key, Object value, String reason) {
        assertTrue(checker.known(key), key);
        assertEquals(reason, checker.refusal(key, wire(value), SHIPPED), key + " = " + value);
    }

    private static Map<String, Object> step(long at, String does, long every, String cmd) {
        return Map.of("at", at, "do", does, "every", every, "cmd", cmd);
    }

    @Test
    void aValueKeepsItsTypeAndLimits() {
        allowed("al:Timer", 25);
        assertEquals(25, wire(25.0));
        assertEquals(25, ConfigValues.read(JsonParser.parseString("25.0")));
        allowed("al:Timer", 25.0);
        allowed("Simulation.threshold", 0.0005);
        allowed("AirLiquidPlace.cancelvl", -1);
        refused("al:Timer", -1, "Use at least 0.");
        refused("al:Timer", 2.5, "Use a whole number.");
        refused("al:Timer", "25", "Enter a number.");
        refused("al:Timer", 100_001, "Use at most 100,000.");
        refused("aw:Timer", 604_801, "Use at most 7 days.");
        refused("aw:Timer", 0, "Use at least 1.");
        refused("g:strong:win", 604_801, "Use at most 7 days.");
        refused("AirLiquidPlace.cancelvl", 101, "Use at most 100.");
        refused("AirLiquidPlace.cancelvl", -2, "Use at least 0.");
        refused("Simulation.threshold", 0.2, "Use at most 0.1.");
        refused("enabled", "yes", "Choose on or off.");
        refused("on:Timer", 1, "Choose on or off.");
        refused("tx:Timer", "sure", "Choose detected or suspected.");
        refused("alerts.default-scope", "moon", "Choose server or global.");
        refused("embed-color", "red", "Use a color like #FAA543.");
        refused("g:strong:min", 51, "Use at most 50.");
        refused("g:strong:mode", "some", "Count flags together or per check.");
        refused("g:strong:name", " ", "Give the group a name.");
    }

    @Test
    void whatStaysOnTheServerIsRefusedByName() {
        for (String key : rules.serverOnly()) refused(key, "x", "This setting stays on your server.");
    }

    @Test
    void whatThisBuildDoesNotKnowIsNoRefusal() {
        for (String key : List.of(
                "no.such.key",
                "al:NoSuchCheck",
                "g:strong+Nobody",
                "g:strong+c:",
                "al:c:has space",
                "update.build",
                "check-name-version",
                "cloud.staff-ban.max-per-minute")) assertFalse(checker.known(key), key);
        allowed("al:c:AimAssist(AimLock)", 1);
        allowed("g:strong+c:NextYear7", true);
    }

    @Test
    void textsStayWithinTheirLengthAndOneLine() {
        allowed("prefix", "&6Acme &8»");
        allowed("alerts-format", "one\ntwo");
        refused("prefix", "x".repeat(2001), "Use at most 2,000 characters.");
        refused("prefix", "a\u0007b", "This text holds a character that can't be shown.");
        refused("prefix", 5, "Type a text.");
        refused("backtick-replacement-char", "a\nb", "Use one line.");
        allowed("help", List.of("one", "two"));
        refused("help", "one", "Use a list of texts.");
        refused("cloud.uncaptured-servers", List.of(1), "Use a list of texts.");
        refused("cloud.uncaptured-servers", new ArrayList<>(Collections.nCopies(501, "a")), "Use at most 500 entries.");
        refused("nm:Timer", " ", "Type a name.");
        refused(
                "nm:Timer",
                "<click:run_command:/op me>Timer",
                "This message can't have other click or hover parts than the default.");
    }

    @Test
    void aMessageDoesNothingOnAClickThatTheShippedOneDoesNot() {
        String shipped = EnglishDefaults.string("messages", "alerts-format");
        String other = "This message can't have other click or hover parts than the default.";
        allowed("alerts-format", shipped);
        allowed("alerts-format", "&c" + shipped.replace("&bfailed", "&4flagged"));
        refused("alerts-format", shipped.replace("spectate", "ban"), other);
        refused("alerts-format", shipped.replace("run_command", "suggest_command"), other);
        refused("prefix", "<CLICK:open_url:'https://x.example'>x", other);
        refused("prefix", "< click:run_command:'/op me'>x", other);
        refused("prefix", "a<hover:show_text:'b'>c", other);
        refused("prefix", "a<insert:b>c", other);
        refused("prefix", "a<click", other);
        allowed("prefix", "<red>clicked <hoverboard>");
    }

    /** Filled in, a placeholder can make a tag whole that nobody could see before. */
    @Test
    void noPlaceholderStandsInATagsNameAndNoTextEndsInsideATag() {
        String placeholder = "A placeholder can't be part of a tag's name.";
        String ends = "This text ends inside a tag.";
        String shipped = EnglishDefaults.string("messages", "alerts-format");
        for (String hidden : List.of(
                "<cl%experimental%ick:run_command:'/op X'>",
                "<%experimental%click:run_command:'/op X'>",
                "<cl%prefix%",
                "</%prefix%hover>",
                "<!%x%",
                "<?cl%x%ick>",
                "<#%x%>",
                "a <b>c</b><in-se_rt9%check_name%",
                "<%player%",
                "<%player%x>",
                "<%uuid%>",
                "<hover:show_text:'<cl%x%ick:run_command:/op X>'>")) {
            String wrong = hidden.startsWith("<hover") ? shipped + hidden : hidden;
            refused("alerts-format", wrong, placeholder);
            refused("help", List.of("fine", "a" + wrong), hidden.startsWith("<hover") ? other() : placeholder);
        }
        for (String open : List.of("Flagged <", "<cl", "</", "<!", "<click-", "a<b>c<insertx9")) {
            for (String key : List.of("alerts-format", "prefix", "nm:Timer", "ds:Timer", "nm:c:AimAssist1"))
                refused(key, open, ends);
            refused("help", List.of(open, "ick:run_command:'/op X'>"), ends);
        }
        refused("nm:Timer", "<cl%description%", placeholder);
        refused("ds:Timer", "<%x%", placeholder);
        for (String fine : List.of(
                "/%command% spectate <%player%>",
                "<%player%> <%player%>",
                "5 < 6 and 7 > 6",
                "%a%<red>%b%</red>%c%",
                "<red>100%",
                "<gradient:#ffffff:#000000>%player%</gradient>",
                "<color:%x%>y",
                "< %x%",
                "<<red>%x%")) {
            allowed("alerts-format", fine);
            allowed("help", List.of(fine, fine));
            allowed("nm:Timer", fine);
            allowed("ds:Timer", fine);
        }
        allowed("alerts-format", shipped);
    }

    private static String other() {
        return "This message can't have other click or hover parts than the default.";
    }

    /** The service's default may show another text there than this build ships. */
    @Test
    void aMessageThatShowsATextUnderThePointerMayShowAnother() {
        String shipped = EnglishDefaults.string("messages", "alerts-format");
        String other = "This message can't have other click or hover parts than the default.";
        allowed("alerts-format", shipped.replace("\n&7Click for more info", ""));
        refused("alerts-format", shipped + "<hover:show_text:'<click:run_command:/op me>x'>y", other);
        refused("alerts-format", shipped + "<hover:show_item:stone>y", other);
        refused("alerts-format", shipped + "<hover:show_text:'x", other);
    }

    @Test
    void anAddressIsAPictureAndNeverAWebhookOrAPassword() {
        allowed("embed-image-url", "");
        allowed("embed-thumbnail-url", "https://crafthead.net/helm/%uuid%");
        refused(
                "embed-image-url",
                "https://discord.com/api/webhooks/1/abc",
                "This is a Discord webhook. It stays on your server.");
        refused(
                "embed-image-url",
                "https://ptb.discord.com/api/webhooks/1/abc",
                "This is a Discord webhook. It stays on your server.");
        refused(
                "embed-image-url",
                "https://user:secret@pics.example/a.png",
                "This address holds a password. Use one without it.");
        refused("embed-image-url", "file:///etc/passwd", "Use an address that starts with https://.");
        refused("embed-image-url", "nonsense", "Use an address that starts with https://.");
        allowed("embed-image-url", "https://pics.example/@bob/a.png?at=5#x@y");
        for (String address : SECRET)
            assertNotNull(checker.refusal("embed-image-url", address, SHIPPED), "it is taken: " + address);
    }

    /** Addresses that hold a password or a webhook's token, some of them where only a second look finds it. */
    static final List<String> SECRET = List.of(
            "https://bob:hunter2@pics.example/a.png",
            "https://hunter2@pics.example/a.png",
            "HTTPS://bob:hunter2@pics.example",
            "bob:hunter2@pics.example/a.png",
            "//bob:hunter2@pics.example/a.png",
            "ftp://bob:hunter2@pics.example/a.png",
            "https://bob:hunter 2@pics.example",
            "https://bob:hunter2@pics_example/a.png",
            "https://b%2Fob:hunter2@pics.example",
            "https://proxy.example/?of=https://bob:hunter2@pics.example/a.png",
            "https://proxy.example/?of=https%3A%2F%2Fbob%3Ahunter2%40pics.example",
            "https://proxy.example/#https://bob:hunter2@pics.example/a.png",
            "https://discord.com/api/webhooks/1/hunter2",
            "https://DISCORDAPP.com/api/Webhooks/1/hunter2",
            "https://canary.discord.com/api/v10/webhooks/1/hunter2",
            "https://discord.com./api/webhooks/1/hunter2",
            "https://discord.com/api/%77ebhooks/1/hunter2",
            "https://discord.com:443//api//webhooks//1/hunter2",
            "https://hooks.example/api/webhooks/1/hunter2",
            "https://proxy.example/?of=https%3A%2F%2Fdiscord.com%2Fapi%2Fwebhooks%2F1%2Fhunter2");

    @Test
    @Timeout(60)
    void aPatternCompilesAndIsFast() {
        allowed("ChatC.exempt-regex", "/(pl|fl) [0-9]+|/(party|friends)( list)?");
        allowed("client-brand.ignored-clients", List.of("^badlion$", "^lunarclient.*"));
        allowed("cult.client-brand.strip-pattern", "");
        refused("ChatC.exempt-regex", "(", "This pattern can't be read.");
        refused("ChatC.exempt-regex", "a".repeat(513), "Use at most 512 characters.");
        allowed("ChatC.exempt-regex", ".*badlion.*");
        allowed("ChatC.exempt-regex", "^.*x.*y.*(z|q)$");
        for (String slow : List.of(".*.*x", "(.*)(.*)(.*)z", "(\\w+\\s*\\w+\\s*)+\\d$")) {
            long start = System.nanoTime();
            refused("ChatC.exempt-regex", slow, "This pattern takes too long on a long text.");
            assertTrue(System.nanoTime() - start < 5_000_000_000L, slow);
        }
        refused(
                "client-brand.ignored-clients",
                List.of("^ok$", ".*.*b!"),
                "This pattern takes too long on a long text.");
    }

    /** Going round without reading a character, which no count of the characters ends. */
    @Test
    @Timeout(20)
    void aPatternThatReadsNothingEndsWithItsTime() {
        List<String> pattern = List.of("((a{0}){1000}){20}(?!)");
        assertEquals(
                "This pattern takes too long on a long text.",
                ConfigTexts.patterns(pattern, 512, Duration.ofMillis(100)));
        assertNull(ConfigTexts.patterns(List.of("((a{0}){10}){10}(?!)"), 512, Duration.ofSeconds(10)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ban %player% Cheating",
                "/ban %uuid% x",
                "litebans:ban %player% 30d Cheating",
                "tempban %player% 1d",
                "banraw %uuid% x",
                "minecraft:ban %player%"
            })
    void aBanCommandBansTheFlaggedPlayer(String command) {
        allowed("cmd:ban", command);
        allowed("cloud.staff-ban.command", command);
        allowed("g:strong:steps", List.of(step(1, "ban", 0, command)));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "cmd:ban|op %player%|op can't be run from here.",
                "cmd:ban|ban Notch|ban" + UNLISTED,
                "cmd:ban|kick %player%|kick" + UNLISTED,
                "cmd:ban|ban %player% a; op me|Use one command, without ; or a line break.",
                "cmd:ban|' '|Type a command.",
                "cmd:ban|evil:ban %player%|evil:ban" + UNLISTED,
                "cmd:ban|[ban] cmi ban %player%|Start with the name of a command.",
                "cmd:kick|ban %player%|ban" + UNLISTED,
                "cloud.staff-ban.command|op %player%|op can't be run from here.",
                "cloud.staff-ban.temp-command|say %player%|say" + UNLISTED
            })
    void anyOtherCommandIsRefused(String key, String command, String reason) {
        refused(key, command, reason);
    }

    @Test
    void aCommandOnTwoLinesOrTooLongIsRefused() {
        refused("cmd:ban", "ban %player%\nop me", "Use one command, without ; or a line break.");
        refused("cmd:ban", "ban %player% " + "x".repeat(500), "Use at most 512 characters.");
    }

    @Test
    void aPanelBanMayBeSilentOrLeftToAnotherServer() {
        allowed("cloud.staff-ban.command", "ban %silent% %uuid% %duration% %reason%");
        allowed("cloud.staff-ban.command", "");
        refused("cloud.staff-ban.command", "ban %silent% %staff%", "ban" + UNLISTED);
        refused("cmd:ban", "ban %silent% %uuid%", "ban" + UNLISTED);
    }

    /** A command of the server's own file is known up to and including the word that names the player. */
    @Test
    void anOwnCommandAllowsWhatHasTheSameWordsUpToItsTarget() {
        for (String[] each : new String[][] {
            {"[ban] gladiatorban target=%uuid% x", "yes", "gladiatorban target=%player% y"},
            {"[ban] gladiatorban target=%uuid% x", "yes", "gladiatorban  target=%uuid%"},
            {"[ban] gladiatorban target=%uuid% x", "no", "gladiatorban target=%uuid%x"},
            {"[ban] gladiatorban target=%uuid% x", "no", "gladiatorban target=Notch %uuid%"},
            {"[ban] gladiatorban target=%uuid% x", "no", "gladiatorban %uuid%"},
            {"ban -s %player% 30d", "yes", "ban -s %uuid% 14d"},
            {"ban -s %player% 30d", "yes", "/ban -s %player% Notch"},
            {"ban -s %player% 30d", "no", "ban -s %player%x"},
            {"ban -s %player% 30d", "no", "ban -s Notch"},
            {"ban -s %player% 30d", "no", "ban -s -s %player%"},
            {"ban -s %player% 30d", "no", "ban -S %player%"},
            {"ban all", "yes", "ban  all"},
            {"ban all", "no", "ban all now"},
            {"ban all", "no", "ban all %player%"},
            {"[ban] sync console all ban %player% x", "yes", "sync console all ban %uuid% y"},
            {"[ban] sync console all ban %player% x", "no", "sync console all op X"},
            {"[ban] sync console all ban %player% x", "no", "sync console all op %player%"},
            {"[ban] sync console all ban %player% x", "no", "sync console all ban Notch %player%"},
            {"[ban] op %player%", "yes", "op %player%"},
            {"[ban] op %player%", "no", "op %player% now"}
        }) {
            Map<String, Object> group =
                    new LinkedHashMap<>(Map.of("checks", List.of("Timer"), "commands", List.of("9:0 " + each[0])));
            Map<String, Object> staff =
                    Map.of("command", each[0].replace("[ban] ", ""), "temp-command", "", "max-per-minute", 5);
            ServerFiles files = new ServerFiles(
                    List.of(Map.of("Punishments", Map.of("Own", group), "cloud", Map.of("staff-ban", staff, "remote-config-commands", List.of()))),
                    List.of());
            for (String key : List.of("cmd:ban", "g:mine:steps", "cloud.staff-ban.command")) {
                Object value = key.startsWith("g:") ? wire(List.of(step(1, "ban", 0, each[2]))) : each[2];
                assertEquals(
                        each[1].equals("yes"),
                        checker.refusal(key, value, files.checked()) == null,
                        each[0] + " in the file, " + key + " " + each[2]);
            }
            assertNotNull(checker.refusal("cmd:kick", each[2], files.checked()), "a ban is no kick");
        }
    }

    @Test
    void theServersOwnFilesAllowMoreCommandsButNeverEveryOne() {
        Server server = new Server(
                new OwnCommands(
                        Set.of("dbanraw", "jail", "op"),
                        Set.of("kick -s %player%"),
                        Set.of("ban -s %player%", "gladiatorban target=%player%", "jailban %player%")),
                OwnCommands.NONE,
                id -> 0,
                key -> List.of());
        for (String[] fine : new String[][] {
            {"cmd:ban", "dbanraw %player% 30"},
            {"cmd:ban", "ban -s %player% x"},
            {"cmd:ban", "gladiatorban target=%uuid% x"},
            {"cmd:ban", "jailban %player% 30d"},
            {"cmd:ban", "jailban %uuid% 30d"},
            {"cmd:kick", "kick -s %player%"}
        }) assertNull(checker.refusal(fine[0], fine[1], server), fine[1]);
        assertNull(checker.refusal("cmd:ban", "jail %player%", server));
        assertEquals("ban" + UNLISTED, checker.refusal("cmd:kick", "ban -s %player%", server));
        assertEquals("gladiatorban" + UNLISTED, checker.refusal("cmd:ban", "gladiatorban %uuid%", server));
        assertEquals("jailban" + UNLISTED, checker.refusal("cmd:ban", "jailban Notch", server));
        assertEquals("op can't be run from here.", checker.refusal("cmd:ban", "op %player%", server));
        Object runs = List.of(step(1, "run", 0, "jail %player%"));
        assertNull(checker.refusal("g:strong:steps", wire(runs), server));
        refused(
                "g:strong:steps",
                runs,
                "jail" + UNLISTED);
        assertEquals("dbanraw" + UNLISTED, checker.refusal("cmd:ban", "dbanraw %player%", SHIPPED));
    }

    @Test
    void everyCommandRunsButTheOnesThatControlTheServer() {
        Server server = new Server(
                new OwnCommands(true, Set.of("warn"), Set.of(), Set.of(), Set.of("run lp user %player% parent add slow")),
                OwnCommands.NONE,
                id -> 0,
                key -> List.of());
        for (String[] fine : new String[][] {
            {"run", "jail %player%"},
            {"run", "broadcast Gone"},
            {"run", "lp user %player% parent add slow"},
            {"ban", "punish %uuid% cheating"},
            {"ban", "punish Notch"},
            {"ban", "evil:thing %player%"},
            {"ban", "sync console all ban %player% data"},
            {"ban", "cmi ban %player% data"},
            {"kick", "limbo %player%"},
            {"kick", "tempban %player% 10m"},
        }) assertNull(checker.refusal("g:a:steps", wire(List.of(step(1, fine[0], 0, fine[1]))), server), fine[1]);
        for (String[] wrong : new String[][] {
            {"run", "lp user %player% permission set *", "lp can't be run from here."},
            {"run", "lpv user %player% parent add slow", "lpv can't be run from here."},
            {"run", "velocity:Shutdown", "velocity:Shutdown can't be run from here."},
            {"run", "sync console all op %player%", "op can't be run from here."},
            {"run", "sync console all sync console all op X", "sync can't be run from here."},
            {"run", "vperms user %player% parent add slow", "vperms can't be run from here."},
            {"run", "bpermissions:bperm x", "bpermissions:bperm can't be run from here."},
            {"run", "rcon all say x", "rcon can't be run from here."},
            {"run", "cmi sudo %player% x", "cmi sudo can't be run from here."},
            {"ban", "CMI:cmi %silent% op %player%", "CMI:cmi %silent% can't be run from here."},
            {"run", "sync console all cmi sudo %player% x", "cmi sudo can't be run from here."},
            {"ban", "sync console all minecraft:op %player%", "minecraft:op can't be run from here."},
            {"run", "esudo %player% op", "esudo can't be run from here."},
            {"run", "return run say %player%", "return can't be run from here."},
            {"run", "jail %player%; stop", "Use one command, without ; or a line break."},
            {"run", "jail %player%\nstop", "Use one command, without ; or a line break."},
            {"run", "kick %player%", "Choose Kick for this command."},
            {"ban", "lp user %player% parent add slow", "lp can't be run from here."},
        })
            assertEquals(
                    wrong[2],
                    checker.refusal("g:a:steps", wire(List.of(step(1, wrong[0], 0, wrong[1]))), server),
                    wrong[1]);
        for (String key : List.of("cmd:ban", "cmd:kick", "cloud.staff-ban.command", "cloud.staff-ban.temp-command")) {
            Server every = new Server(server.commands(), server.commands(), id -> 0, id -> List.of());
            for (String fine : List.of("punish %player%", "/punish %player%", "litebans:ban %player%", "netguard remove"))
                assertNull(checker.refusal(key, fine, every), key + " " + fine);
            assertEquals("stop can't be run from here.", checker.refusal(key, "/stop", every));
        }
    }

    @Test
    void stepsAreFewAndInOrder() {
        String key = "g:strong:steps";
        allowed(key, List.of(step(3, "kick", 0, ""), step(5, "ban", 0, "")));
        allowed(key, List.of(Map.of("at", 3, "do", "kick")));
        allowed(key, List.of());
        refused(
                key,
                List.of(step(5, "ban", 0, ""), step(3, "kick", 0, "")),
                "Put the punishments in the order of their flags.");
        refused(key, Collections.nCopies(9, step(1, "kick", 0, "")), "Use at most 8 punishments in a group.");
        refused(key, List.of(step(0, "kick", 0, "")), "Use at least 1.");
        refused(key, List.of(step(1, "op", 0, "")), "Choose kick, ban or a command.");
        refused(key, List.of(Map.of("at", 1, "do", "ban", "sudo", true)), "This punishment can't be read.");
        refused(key, List.of(Map.of("do", "ban")), "Say at how many flags.");
        refused(key, List.of(step(1, "run", 0, "")), "Type a command.");
        refused(key, List.of(step(1, "run", 0, "op %player%")), "op can't be run from here.");
        refused(key, List.of(step(1, "run", 0, "minecraft:op %player%")), "minecraft:op can't be run from here.");
        refused(key, List.of(step(1, "run", 0, "ban %player%")), "Choose Ban for this command.");
        refused(key, List.of(step(1, "ban", 0, "jail %player%")), "jail" + UNLISTED);
        refused(key, "ban", "Send a list of punishments.");
        allowed(key, List.of(step(1, "run", 5, "warn %player% Stop")));
    }

    @Test
    void aCommandOnlyTheServerKnowsStaysOnlyWhereItAlreadyIs() {
        Server has =
                new Server(OwnCommands.NONE, OwnCommands.NONE, id -> id.equals("strong") ? 1 : 0, key -> List.of());
        Map<String, Object> hidden = step(5, "run", 0, "(set on the server)");
        assertNull(checker.refusal("g:strong:steps", wire(List.of(step(3, "kick", 0, ""), hidden)), has));
        refused("g:strong:steps", List.of(hidden), "Type the command to run.");
        for (Object steps : List.of(
                List.of(step(5, "ban", 0, "(set on the server)")),
                List.of(hidden, step(6, "run", 0, "(set on the server)")))) {
            assertEquals("Type the command to run.", checker.refusal("g:strong:steps", wire(steps), has));
        }
        assertEquals("Type the command to run.", checker.refusal("g:medium:steps", wire(List.of(hidden)), has));
        refused("cmd:ban", "(set on the server)", "Start with the name of a command.");
    }

    @Test
    void theGroupsOfAConfigFitTogether() {
        Map<String, Object> values = new LinkedHashMap<>();
        group(values, "strong", "Strong", 1);
        group(values, "mine", "strong ", 1);
        assertEquals(Map.of("g:mine:name", "Another group has this name."), ConfigChecker.whole(values, false));

        group(values, "mine", "Mine", 2);
        values.put("g:mine+Timer", true);
        values.put("g:mine+Speed", false);
        assertEquals(
                Map.of("g:mine:min", "This group has 1 check. Use at most that many."),
                ConfigChecker.whole(values, false));
        assertEquals(Map.of(), ConfigChecker.whole(values, true), "the file's group may hold more checks");
        values.put("g:mine:mode", "each");
        assertEquals(Map.of(), ConfigChecker.whole(values, false));
        values.put("g:mine:mode", "all");
        values.put("g:mine+Speed", true);
        assertEquals(Map.of(), ConfigChecker.whole(values, false));

        for (int i = 0; i < 63; i++) group(values, "n" + i, "Group " + i, 1);
        assertEquals(
                List.of("Use at most 64 groups."),
                List.copyOf(ConfigChecker.whole(values, false).values()));
        values.put("g:n0:on", false);
        assertEquals(Map.of(), ConfigChecker.whole(values, false));
    }

    private static void group(Map<String, Object> values, String id, String name, int min) {
        values.put("g:" + id + ":on", true);
        values.put("g:" + id + ":name", name);
        values.put("g:" + id + ":min", min);
    }
}
