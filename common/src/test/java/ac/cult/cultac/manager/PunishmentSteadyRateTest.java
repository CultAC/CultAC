package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.manager.FlagServer.ParsedCommandText;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** How often the repeating commands of a group of punishments.yml run while flags come at a steady rate. */
class PunishmentSteadyRateTest {
    private final ConfigManager config = mock(ConfigManager.class);
    private final CultPlayer player = mock(CultPlayer.class);
    private final Check check;
    private long now = 1_000_000L;
    private int logged;

    PunishmentSteadyRateTest() {
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse("test-mode", false)).thenReturn(true);
        when(config.getStringElse(eq("alerts-format"), anyString())).thenReturn("vl %vl%");
        check = new Check(
                player,
                CheckInfo.builder()
                        .name("RateProbe")
                        .stableKey("cult.test.rate_probe")
                        .build()) {
            /** Only a [log] asks, before it stores the flag's row. */
            @Override
            public boolean isLastFlagStoredBinaryVerbose() {
                logged++;
                return true;
            }
        };
        check.setEnabled(true);
        doReturn(List.of(check)).when(player).getChecks();
    }

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    /**
     * A repeated alert waits for the count's old high while flags leave the window, so a full window at a steady rate
     * brings no further one. Its threshold is reached again only after a flag found the count under it.
     */
    @ParameterizedTest
    @CsvSource({
        "1:1, 5, 40, 40", "1:1, 30, 40, 11", "1:1, 60, 40, 6", "1:1, 61, 40, 5",
        "5:5, 5, 40, 8", "5:5, 30, 40, 2", "5:5, 60, 40, 1", "5:5, 61, 40, 1", "5:5, 75, 40, 1", "5:5, 76, 40, 0",
        "25:25, 5, 40, 1", "25:25, 30, 40, 0", "25:25, 60, 40, 0",
        "100:40, 5, 40, 0", "100:40, 30, 40, 0", "100:40, 60, 40, 0", "100:40, 1, 400, 6", "100:40, 3, 400, 1"
    })
    void anAlertRunsOnlyAtANewHighOfTheWindow(String rule, int seconds, int flags, int runs) {
        flags(rule + " [alert]", seconds, flags);

        assertEquals(
                runs,
                mockingDetails(player).getInvocations().stream()
                        .filter(call -> call.getMethod().getName().equals("sendMessage"))
                        .count());
    }

    @ParameterizedTest
    @CsvSource({"5, 40", "30, 40", "60, 40", "61, 40", "75, 40", "310, 40", "3, 400"})
    void everyFlagIsLogged(int seconds, int flags) {
        flags("1:1 [log]", seconds, flags);

        assertEquals(flags, logged);
    }

    /** A [log] counts on with every flag, however many leave the window. */
    @ParameterizedTest
    @CsvSource({
        "5:5, 5, 40, 8", "5:5, 30, 40, 8", "5:5, 60, 40, 8", "5:5, 61, 40, 8", "5:5, 75, 40, 8", "5:5, 76, 40, 0",
        "1:5, 61, 40, 8", "1:5, 310, 40, 40", "25:25, 5, 40, 1", "2:3, 61, 40, 13", "100:40, 3, 400, 8"
    })
    void aLogOfAnotherIntervalStoresOneRowForEachInterval(String rule, int seconds, int flags, int rows) {
        flags(rule + " [log]", seconds, flags);

        assertEquals(rows, logged);
    }

    /** Every other command of the group beside the alert, whose counts these are. */
    @ParameterizedTest
    @CsvSource({
        "1:1, 5, 40, 40", "1:1, 30, 40, 11", "1:1, 60, 40, 6", "1:1, 61, 40, 5",
        "5:5, 5, 40, 8", "5:5, 30, 40, 2", "5:5, 60, 40, 1", "5:5, 61, 40, 1", "5:5, 75, 40, 1", "5:5, 76, 40, 0",
        "25:25, 5, 40, 1", "25:25, 30, 40, 0", "25:25, 60, 40, 0",
        "100:40, 5, 40, 0", "100:40, 30, 40, 0", "100:40, 60, 40, 0", "100:40, 1, 400, 6", "100:40, 3, 400, 1"
    })
    void everyCommandButALogRunsOnlyAtANewHighOfTheWindow(
            String rule, int seconds, int flags, int runs, @TempDir Path folder) throws Exception {
        TestConfigFiles.read(folder, "en");
        Path messages = folder.resolve("messages.yml");
        TestRevisions.write(messages, "alerts-format", ParsedCommandText.ALERT + "%check_name%");
        TestRevisions.write(messages, "alerts-format-proxy", ParsedCommandText.PROXY + "%check_name%");
        Files.writeString(folder.resolve("punishments.yml"), """
            Punishments:
              Speed:
                checks: ["=Timer"]
                commands: ["%1$s [alert]", "%1$s [webhook]", "%1$s [proxy]", "%1$s kick %%player%%", "1:1 [log]"]
            punishment-check-name-version: 5
            cult-config-version: 7
            """.formatted(rule));
        Map<String, Integer> ran = new HashMap<>();
        try (FlagServer server = new FlagServer(TestConfigFiles.read(folder, "en"))) {
            String timer = CheckCatalog.find("Timer").stableKey();
            for (int flag = 0; flag < flags; flag++) {
                if (flag > 0) server.pass(seconds * 1000L);
                server.flag(timer);
                for (String event : server.take()) ran.merge(event, 1, Integer::sum);
            }
        }
        assertEquals(flags, ran.remove("due [log]"), ran.toString());
        Map<String, Integer> expected = Map.of(
                "due ALERT Timer", runs,
                "due PROXY Timer", runs,
                "due [webhook]", runs,
                "due kick Flagged", runs,
                "ran kick Flagged", runs);
        assertEquals(runs == 0 ? Map.of() : expected, ran);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void flags(String command, int seconds, int flags) {
        when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List) List.of(new LinkedHashMap<>(
                Map.of("checks", List.of("rateprobe"), "commands", List.of(command), "remove-violations-after", 300))));
        PunishmentManager punishments = new PunishmentManager(player, () -> now, new PunishmentLedger(2));
        punishments.reload(config);
        for (int i = 0; i < flags; i++) {
            if (i > 0) now += seconds * 1000L;
            punishments.handleViolation(check);
            punishments.handleAlert(player, "verbose", check);
        }
    }
}
