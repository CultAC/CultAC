package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheckTest;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.network.routing.NetworkService;
import ac.cult.cultac.network.routing.TestNetworks;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.yaml.snakeyaml.Yaml;

class PunishmentThresholdsTest {
    private final ConfigManager config = mock(ConfigManager.class);
    private final CultPlayer player = mock(CultPlayer.class);
    private final PunishmentLedger ledger = new PunishmentLedger(2);
    private final Check check;
    private long now = 1_000_000L;
    // Global tasks held back until the test runs them; null runs them at once.
    private List<Runnable> deferred;
    /** Delayed global tasks. */
    private final List<Runnable> later = new ArrayList<>();

    private PlatformServer server;

    PunishmentThresholdsTest() {
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse("test-mode", false)).thenReturn(true);
        when(config.getStringElse(eq("alerts-format"), anyString())).thenReturn("vl %vl%");
        check = new Check(
                player,
                CheckInfo.builder()
                        .name("ThresholdProbe")
                        .stableKey("cult.test.threshold_probe")
                        .build()) {};
        check.setEnabled(true);
        doReturn(List.of(check)).when(player).getChecks();
    }

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void existingCloudRulesKeepAlertsSeparateFromConsoleCommandsAcrossConnections() throws Exception {
        Map<String, Object> rules = new Yaml().load("""
            Punishments:
              Cloud:
                checks: [Cloud, ThresholdProbe]
                remove-violations-after: 300
                commands:
                  - "1:1 [alert]"
                  - "5:0 [alert]"
                  - "1:1 kick probe"
                  - "2:0 ban probe"
              Custom:
                checks: [Experimental]
                commands:
                  - "1:1 alias probe"
            """);
        Map<String, Object> groups = (Map<String, Object>) rules.get("Punishments");
        when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List) new ArrayList<>(groups.values()));
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        List<CloudFlagCheck> checks = new ArrayList<>();
        for (String id : CloudFlagCheckTest.NAMES) {
            checks.add(CloudFlagCheck.of(id).getConstructor(CultPlayer.class).newInstance(player));
        }
        List<Check> available = new ArrayList<>(checks);
        available.add(check);
        doReturn(available).when(player).getChecks();
        List<String> ran = new ArrayList<>();
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = new PunishmentManager(player, () -> now, ledger);
            first.reload(config);
            for (CloudFlagCheck cloud : checks) {
                if (!cloud.getCheckName().endsWith("Experimental")) continue;
                first.handleViolation(cloud);
                first.handleAlert(player, "", cloud);
            }
            first.deliverWaiting();
            assertEquals(List.of("vl 1", "vl 1", "vl 1", "vl 1"), alerts());
            assertEquals(List.of(), ran);
            first.release();

            PunishmentManager next = new PunishmentManager(player, () -> now, ledger);
            next.reload(config);
            Check stable = checks.stream().filter(CloudCombat.class::isInstance).findFirst().orElseThrow();
            next.handleViolation(stable);
            next.handleAlert(player, "", stable);
            assertEquals(List.of("kick probe"), ran);
            assertEquals(6, alerts().size()); // Both alerts fired on the fifth flag, across the reconnect.
            next.handleViolation(stable);
            next.handleAlert(player, "", stable);
            assertEquals(List.of("kick probe", "kick probe", "ban probe"), ran);
            assertEquals(7, alerts().size());

            ran.clear();
            next.reload(config);
            Check experimental =
                    checks.stream().filter(CloudFlagCheck::alertsOnly).findFirst().orElseThrow();
            next.handleViolation(experimental);
            next.handleAlert(player, "", experimental);
            assertEquals(List.of(), ran);
            flag(next);
            assertEquals(List.of("kick probe"), ran);
            next.handleViolation(stable);
            next.handleAlert(player, "", stable);
            assertEquals(List.of("kick probe", "kick probe", "ban probe"), ran);
            next.release();
        }
    }

    @Test
    void flagsAtOneInstantEachCountTowardTheGroup() {
        PunishmentManager punishments = punishments("3:0 [alert]");

        for (int i = 0; i < 3; i++) flag(punishments);

        assertEquals(List.of("vl 3"), alerts());
    }

    @Test
    void aOneTimeCommandNoServerCouldRunRunsOnceWhenOneCan() throws Exception {
        List<String> ran = new ArrayList<>();
        AtomicBoolean reachable = new AtomicBoolean();
        try (var ignored = platform(ran, reachable)) {
            PunishmentManager punishments = punishments("2:0 ban probe");
            for (int i = 0; i < 3; i++) flag(punishments);
            punishments.deliverWaiting();
            assertEquals(List.of(), ran);

            reachable.set(true);
            punishments.deliverWaiting();
            flag(punishments);
            punishments.deliverWaiting();

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void aWaitingOneTimeCommandIsDroppedOnceItsFlagsLeaveTheWindow() throws Exception {
        List<String> ran = new ArrayList<>();
        AtomicBoolean reachable = new AtomicBoolean();
        try (var ignored = platform(ran, reachable)) {
            PunishmentManager punishments = punishments("2:0 ban probe");
            flag(punishments);
            flag(punishments);

            now += 301_000;
            reachable.set(true);
            punishments.deliverWaiting();

            assertEquals(List.of(), ran);
        }
    }

    @Test
    void aRunThatSettlesAfterThePlayerLeftDoesNotRunOnALaterConnection() throws Exception {
        List<String> ran = new ArrayList<>();
        AtomicBoolean reachable = new AtomicBoolean();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, reachable)) {
            deferred = new ArrayList<>();
            PunishmentManager first = punishments("2:0 ban probe");
            flag(first);
            flag(first);
            first.release();
            deferred.forEach(Runnable::run);
            deferred = null;

            now += 3_600_000;
            reachable.set(true);
            PunishmentManager second = punishments("2:0 ban probe");
            second.deliverWaiting();

            assertEquals(List.of(), ran);
        }
    }

    @Test
    void aBanGoesToTheServerThePlatformPicksAndAnyOtherCommandToThePlayersOwn() throws Exception {
        List<String> ran = new ArrayList<>();
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            routed(true, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager punishments = punishments("2:0 ban probe", "2:0 kick probe");
            for (int i = 0; i < 4; i++) flag(punishments);

            verify(server, times(1)).runCommand(any(), eq("ban probe"), eq(id));
            verify(server, times(1)).runCommand(any(), anyString(), any());
            assertEquals(List.of("kick probe"), ran);
        }
    }

    @Test
    void aWaitingBanRunsOnceWhenThePlayerLeaves() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(false, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager first = punishments("2:0 ban probe", "2:0 lightning probe");
            for (int i = 0; i < 3; i++) flag(first);
            verify(server, never()).runCommand(any(), anyString(), any());

            routed(true, new CommandOutcome(true, "ran on arena-1"));
            connected(false);
            first.release();
            verify(server, times(1)).runCommand(any(), eq("ban probe"), any());

            connected(true);
            PunishmentManager second = punishments("2:0 ban probe", "2:0 lightning probe");
            flag(second);
            verify(server, times(1)).runCommand(any(), anyString(), any());
        }
    }

    @Test
    void aBanOfAPlayerWhoLeftIsTriedAgainForAWhileUntilAServerRanIt() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(true, new CommandOutcome(false, "did not run on arena-1", true));
            connected(true);
            PunishmentManager punishments = punishments("2:0 ban probe");
            flag(punishments);
            connected(false);
            flag(punishments);
            verify(server, times(1)).runCommand(any(), anyString(), any());
            punishments.release();
            verify(server, times(2)).runCommand(any(), anyString(), any());

            later.removeFirst().run();
            verify(server, times(2)).runCommand(any(), anyString(), any());
            later.removeFirst().run();
            verify(server, times(3)).runCommand(any(), anyString(), any());
            routed(true, new CommandOutcome(true, "ran on arena-2"));
            later.removeFirst().run();
            verify(server, times(4)).runCommand(any(), anyString(), any());
            assertEquals(0, later.size());
        }
    }

    @Test
    void aBanWaitsForAnOnlinePlayersServerPastTheWindowOfTheirFlags() throws Exception {
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(false, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager punishments = punishments("2:1 ban probe");
            for (int i = 0; i < 5; i++) flag(punishments);
            now += 900_000;
            for (int i = 0; i < 3 * PunishmentManager.BAN_ATTEMPTS; i++)
                later.removeFirst().run();
            verify(server, never()).runCommand(any(), anyString(), any());

            routed(true, new CommandOutcome(true, "ran on arena-1"));
            connected(false);
            punishments.release();
            verify(server, times(1)).runCommand(any(), eq("ban probe"), eq(id));
            later.removeFirst().run();
            assertEquals(0, later.size());
            verify(server, times(1)).runCommand(any(), anyString(), any());
        }
    }

    @Test
    void aWaitingBanOutlivesAReloadThatKeepsTheCounts() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(false, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager punishments = punishments("2:0 ban probe");
            for (int i = 0; i < 3; i++) flag(punishments);
            PunishmentManager.configChanged();
            punishments.reloadKeepingCounts(config);
            later.removeFirst().run();
            now += 900_000;
            connected(false);
            routed(true, new CommandOutcome(true, "ran on arena-1"));
            punishments.release();
            verify(server, times(1)).runCommand(any(), eq("ban probe"), any());
        }
    }

    @Test
    void aWaitingBanEndsWithAReloadThatStartsOver() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(false, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager startedOver = punishments("2:0 ban probe");
            for (int i = 0; i < 3; i++) flag(startedOver);
            PunishmentManager.configChanged();
            startedOver.reload(config);
            later.removeFirst().run();
            assertEquals(0, later.size());
        }
    }

    @Test
    void aRecurringBanThatWaitsIsNotQueuedAgain() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(true, null);
            CompletableFuture<CommandOutcome> answer = new CompletableFuture<>();
            when(server.runCommand(any(), anyString(), any())).thenReturn(answer);
            connected(true);
            PunishmentManager punishments = punishments("2:1 ban probe");
            for (int i = 0; i < 6; i++) flag(punishments);

            answer.complete(new CommandOutcome(false, "did not run on arena-1", true));
            assertEquals(1, later.size());
            verify(server, times(1)).runCommand(any(), anyString(), any());
        }
    }

    @Test
    void aBanOfAPlayerWhoLeftWaitsAsLongAsTheyAreOnAnotherInstance() throws Exception {
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        TestNetworks networks = new TestNetworks();
        TestNetworks.install(networks.started("p3"));
        NetworkService theirs = networks.service("p7")
                .platform(new TestNetworks.Players().with(id, "Probe", "lobby"))
                .start();
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(true, new CommandOutcome(true, "ran on arena-1"));
            connected(false);
            flag(punishments("1:0 ban probe"));
            for (int i = 0; i < 3 * PunishmentManager.BAN_ATTEMPTS; i++)
                later.removeFirst().run();
            verify(server, never()).runCommand(any(), anyString(), any());

            networks.stop(theirs);
            later.removeFirst().run();
            verify(server, times(1)).runCommand(any(), eq("ban probe"), eq(id));
            assertEquals(0, later.size());
        } finally {
            NetworkModule.stop();
        }
    }

    @Test
    void aBanNoServerRunsIsGivenUpAfterAWhileAndWhilePunishmentsAreWithheld() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(true, new CommandOutcome(false, "did not run on arena-1", true));
            connected(false);
            flag(punishments("1:0 ban probe"));
            int attempts = 1;
            for (; !later.isEmpty(); attempts++) later.removeFirst().run();
            assertEquals(PunishmentManager.BAN_ATTEMPTS, attempts);
            verify(server, times(attempts)).runCommand(any(), anyString(), any());

            flag(punishments("1:0 ban probe"));
            when(player.isImmune()).thenReturn(true);
            later.removeFirst().run();
            assertEquals(0, later.size());
            verify(server, times(attempts + 1)).runCommand(any(), anyString(), any());

            when(player.isImmune()).thenReturn(false);
            flag(punishments("1:0 ban probe"));
            PunishmentManager.configChanged();
            later.removeFirst().run();
            assertEquals(0, later.size());
            verify(server, times(attempts + 2)).runCommand(any(), anyString(), any());

            flag(punishments("1:0 ban probe"));
            PunishmentManager.dropWaitingBans();
            later.removeFirst().run();
            assertEquals(0, later.size());
            verify(server, times(attempts + 3)).runCommand(any(), anyString(), any());
        }
    }

    @Test
    void aBanTriedWhileThePlayerRejoinsWaitsForTheirServer() throws Exception {
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        CultPlayer back = mock(CultPlayer.class);
        PlayerDataManager players = mock(PlayerDataManager.class);
        Field field = CultAPI.class.getDeclaredField("playerDataManager");
        field.setAccessible(true);
        Object original = field.get(CultAPI.INSTANCE);
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            field.set(CultAPI.INSTANCE, players);
            routed(true, new CommandOutcome(false, "did not run on arena-1", true));
            connected(false);
            flag(punishments("1:0 ban probe"));
            verify(server, times(1)).runCommand(any(), anyString(), any());

            when(players.getPlayer(id)).thenReturn(back);
            when(back.isPunishmentsUndecided()).thenReturn(true);
            when(back.isPunishmentsPaused()).thenReturn(true);
            routed(true, new CommandOutcome(true, "ran on arena-1"));
            later.removeFirst().run();
            verify(server, times(1)).runCommand(any(), anyString(), any());

            when(back.isPunishmentsUndecided()).thenReturn(false);
            when(back.isPunishmentsPaused()).thenReturn(false);
            later.removeFirst().run();
            verify(server, times(2)).runCommand(any(), anyString(), any());
            assertEquals(0, later.size());
        } finally {
            field.set(CultAPI.INSTANCE, original);
        }
    }

    @Test
    void aWaitingBanStaysWhenAPluginUpdateTakesTheConnectionOver() throws Exception {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(new ArrayList<>(), new AtomicBoolean())) {
            routed(false, new CommandOutcome(true, "ran on arena-1"));
            connected(true);
            PunishmentManager first = punishments("1:0 ban probe");
            flag(first);
            routed(true, new CommandOutcome(true, "ran on arena-1"));
            first.release();

            verify(server, never()).runCommand(any(), anyString(), any());
        }
    }

    /** A proxy without the commands, whose servers take one now when {@code reaches}. */
    private void routed(boolean reaches, CommandOutcome outcome) {
        when(server.routes(anyString())).thenReturn(true);
        when(server.reaches(anyString(), any())).thenReturn(reaches);
        when(server.runCommand(any(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(outcome));
        when(server.runCommand(any(), anyString(), any(), any(), any(), anyDouble(), anyString()))
                .thenAnswer(asked ->
                        server.runCommand(asked.getArgument(0), asked.getArgument(1), asked.<UUID>getArgument(2)));
    }

    private void connected(boolean open) throws ReflectiveOperationException {
        EmbeddedChannel channel = new EmbeddedChannel();
        if (!open) channel.close();
        CultConnection connection =
                new CultConnection(channel, CultAPI.INSTANCE.getNetworkManager().dispatcher(), ignored -> null);
        Field field = CultPlayer.class.getField("user");
        field.setAccessible(true);
        field.set(player, new User(new User.Profile(UUID.randomUUID(), "Probe"), connection));
    }

    @Test
    void aOneTimeCommandWhoseRunFailedBeforeDispatchRunsOnTheNextFlag() throws Exception {
        List<String> ran = new ArrayList<>();
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            doThrow(new IllegalStateException("probe"))
                    .doReturn(false)
                    .when(server)
                    .dispatchesVerbose(anyString(), any());
            PunishmentManager punishments = punishments("2:0 ban probe");
            flag(punishments);
            flag(punishments);
            assertEquals(List.of(), ran);

            flag(punishments);

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void aOneTimeCommandWithheldAtItsThresholdRunsForTheFlagsAfter() throws Exception {
        List<String> ran = new ArrayList<>();
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager punishments = punishments("2:0 ban probe");
            when(player.isPunishmentsPaused()).thenReturn(true);
            flag(punishments);
            flag(punishments);
            when(player.isPunishmentsPaused()).thenReturn(false);
            flag(punishments);
            assertEquals(List.of(), ran);

            flag(punishments);

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void flagsAndUsedCommandsCarryToTheNextConnectionWhileTheWindowLasts() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("3:0 ban probe");
            flag(first);
            flag(first);
            first.release();

            PunishmentManager second = punishments("3:0 ban probe");
            flag(second);
            assertEquals(List.of("ban probe"), ran);
            second.release();

            now += 60_000;
            PunishmentManager third = punishments("3:0 ban probe");
            for (int i = 0; i < 3; i++) flag(third);

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void aConnectionAfterTheWindowCountsFromNothing() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("3:0 ban probe");
            for (int i = 0; i < 3; i++) flag(first);
            first.release();

            now += 301_000;
            PunishmentManager second = punishments("3:0 ban probe");
            flag(second);
            flag(second);
            assertEquals(List.of("ban probe"), ran);
            flag(second);

            assertEquals(List.of("ban probe", "ban probe"), ran);
        }
    }

    @Test
    void aCommandAvailableAgainAfterItsWindowCountsOnlyLaterFlags() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("3:0 ban probe");
            for (int i = 0; i < 3; i++) flag(first);
            now += 100_000;
            flag(first);
            flag(first);
            first.release();

            now += 201_000;
            PunishmentManager second = punishments("3:0 ban probe");
            flag(second);
            flag(second);
            assertEquals(List.of("ban probe"), ran);
            flag(second);

            assertEquals(List.of("ban probe", "ban probe"), ran);
        }
    }

    @Test
    void overlappingConnectionsCountInOneWindowAndRunACommandOnce() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("2:0 ban probe");
            PunishmentManager second = punishments("2:0 ban probe");

            flag(first);
            flag(second);
            flag(first);
            flag(second);

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void aReloadStartsTheCountOverForConnectedAndDepartedPlayers() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("3:0 ban probe");
            flag(first);
            flag(first);
            first.reload(config);
            flag(first);
            flag(first);
            first.release();

            ledger.clear();
            PunishmentManager second = punishments("3:0 ban probe");
            flag(second);
            flag(second);

            assertEquals(List.of(), ran);
        }
    }

    @Test
    void aConnectionThatEndsDuringAReloadLeavesNothingFromBeforeIt() throws Exception {
        List<String> ran = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            PunishmentManager first = punishments("3:0 ban probe");
            flag(first);
            flag(first);
            ledger.clear();
            first.release();

            PunishmentManager second = punishments("3:0 ban probe");
            flag(second);

            assertEquals(List.of(), ran);
        }
    }

    @Test
    void departedPlayersAreKeptOnlyWithFlagsInTheWindowAndUpToTheCap() {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        punishments("3:0 [alert]").release();
        assertEquals(0, ledger.kept());

        for (int i = 0; i < 3; i++) {
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            PunishmentManager punishments = punishments("3:0 [alert]");
            flag(punishments);
            punishments.release();
        }
        assertEquals(2, ledger.kept());

        now += 301_000;
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        PunishmentManager punishments = punishments("3:0 [alert]");
        flag(punishments);
        punishments.release();

        assertEquals(1, ledger.kept());
    }

    @Test
    void aPlayerWhoseFlagsFeedAConsoleCommandIsKeptBeforeOthersAtTheCap() throws Exception {
        List<String> ran = new ArrayList<>();
        UUID tracked = UUID.randomUUID();
        try (var ignored = platform(ran, new AtomicBoolean(true))) {
            when(player.getUniqueId()).thenReturn(tracked);
            PunishmentManager first = punishments("3:0 ban probe");
            flag(first);
            flag(first);
            first.release();
            for (int i = 0; i < 3; i++) {
                when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                PunishmentManager other = punishments("3:0 [alert]");
                flag(other);
                other.release();
            }
            assertEquals(2, ledger.kept());

            when(player.getUniqueId()).thenReturn(tracked);
            flag(punishments("3:0 ban probe"));

            assertEquals(List.of("ban probe"), ran);
        }
    }

    @Test
    void theCapDropsExpiredPlayersBeforeOnesWhoseWindowLasts() {
        UUID lasting = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(lasting);
        PunishmentManager first = punishments(3600, "3:0 [alert]");
        flag(first);
        flag(first);
        first.release();
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        PunishmentManager expiring = punishments("3:0 [alert]");
        flag(expiring);
        expiring.release();

        now += 301_000;
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        PunishmentManager last = punishments("3:0 [alert]");
        flag(last);
        last.release();
        assertEquals(2, ledger.kept());

        when(player.getUniqueId()).thenReturn(lasting);
        flag(punishments(3600, "3:0 [alert]"));

        assertEquals(List.of("vl 3"), alerts());
    }

    /**
     * Runs global tasks at once and dispatches punishment commands into {@code ran} while {@code reachable} says a
     * server can run them.
     */
    private AutoCloseable platform(List<String> ran, AtomicBoolean reachable) throws ReflectiveOperationException {
        server = mock(PlatformServer.class);
        when(server.dispatchCommand(any(), anyString(), any(), any(), anyDouble(), anyString()))
                .thenAnswer(invocation -> {
                    if (reachable.get()) ran.add(invocation.getArgument(1));
                    return reachable.get();
                });
        GlobalRegionScheduler global = mock(GlobalRegionScheduler.class);
        when(global.run(any(), any())).thenAnswer(invocation -> {
            if (deferred != null) {
                deferred.add(invocation.getArgument(1));
            } else {
                invocation.<Runnable>getArgument(1).run();
            }
            return null;
        });
        when(global.runDelayed(any(), any(), anyLong())).thenAnswer(invocation -> {
            later.add(invocation.getArgument(1));
            return null;
        });
        PlatformScheduler scheduler = mock(PlatformScheduler.class);
        when(scheduler.getGlobalRegionScheduler()).thenReturn(global);

        Field loader = CultAPI.class.getDeclaredField("loader");
        loader.setAccessible(true);
        Object original = loader.get(CultAPI.INSTANCE);
        loader.set(
                CultAPI.INSTANCE,
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {PlatformLoader.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getPlatformServer" -> server;
                            case "getScheduler" -> scheduler;
                            default -> method.invoke(original, args);
                        }));
        return () -> loader.set(CultAPI.INSTANCE, original);
    }

    private PunishmentManager punishments(String... commands) {
        return punishments(300, commands);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private PunishmentManager punishments(int windowSeconds, String... commands) {
        when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List) List.of(new LinkedHashMap<>(Map.of(
                "checks",
                List.of("thresholdprobe"),
                "commands",
                List.of(commands),
                "remove-violations-after",
                windowSeconds))));
        PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        punishments.reload(config);
        return punishments;
    }

    private void flag(PunishmentManager punishments) {
        punishments.handleViolation(check);
        punishments.handleAlert(player, "verbose", check);
    }

    /** The alerts sent so far, as text. */
    private List<String> alerts() {
        ArgumentCaptor<Component> sent = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeast(0)).sendMessage(sent.capture());
        return sent.getAllValues().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
    }
}
