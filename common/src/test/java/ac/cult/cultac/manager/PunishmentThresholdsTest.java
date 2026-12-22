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
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
            Check stable = checks.stream()
                    .filter(CloudCombat.class::isInstance)
                    .findFirst()
                    .orElseThrow();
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
            Check experimental = checks.stream()
                    .filter(CloudFlagCheck::alertsOnly)
                    .findFirst()
                    .orElseThrow();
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
            when(player.isObserveOnly()).thenReturn(true);
            flag(punishments);
            flag(punishments);
            when(player.isObserveOnly()).thenReturn(false);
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
    void aRecurringCommandRunsForFlagsAfterTheWindowEmptied() {
        PunishmentManager punishments = punishments("1:1 [alert]");
        for (int i = 0; i < 3; i++) flag(punishments);

        now += 301_000;
        flag(punishments);

        assertEquals(List.of("vl 1", "vl 2", "vl 3", "vl 1"), alerts());
    }

    @Test
    void aRecurringCommandRunsAgainAtABoundaryTheCountFellBackTo() {
        PunishmentManager punishments = punishments("2:3 [alert]");
        for (int i = 0; i < 5; i++) flag(punishments);
        now += 200_000;
        flag(punishments);
        flag(punishments);

        now += 101_000;
        for (int i = 0; i < 3; i++) flag(punishments);

        assertEquals(List.of("vl 2", "vl 5", "vl 5"), alerts());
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

    private PunishmentManager staffModule(boolean testMode) {
        var files = mock(ConfigManagerFileImpl.class);
        when(files.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(files.getBooleanElse("test-mode", false)).thenReturn(testMode);
        when(files.alertModules())
                .thenReturn(AlertModules.read("""
                TEXT:
                  cooldown: 10000
                  actions: [{type: CHAT, target: STAFF, message: "flag %vl%"}]
                """, warning -> org.junit.jupiter.api.Assertions.fail(warning)));
        doReturn(List.of(new LinkedHashMap<>(
                        Map.of("checks", List.of("thresholdprobe"), "commands", List.of("2:1 [TEXT]")))))
                .when(files)
                .getStringListElse(eq("Punishments"), any());
        PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        punishments.reload(files);
        return punishments;
    }

    @Test
    void staffChatReachesVerboseSubscribersBeforeThresholdAndDuringCooldownWithoutDuplicates() throws Exception {
        var manager = CultAPI.INSTANCE.getAlertManager();
        PlatformPlayer verbose = mock(PlatformPlayer.class);
        PlatformPlayer regular = mock(PlatformPlayer.class);
        for (var listener : List.of(verbose, regular)) {
            when(listener.getUniqueId()).thenReturn(UUID.randomUUID());
            when(listener.getNative()).thenReturn(new Object());
            when(listener.hasPermission(anyString())).thenReturn(true);
        }
        var channel = new EmbeddedChannel();
        try {
            Field user = CultPlayer.class.getDeclaredField("user");
            user.setAccessible(true);
            user.set(player, TestUsers.create(new User.Profile(UUID.randomUUID(), "probe"), channel));
            manager.setVerboseEnabled(verbose, true, true);
            manager.setAlertsEnabled(regular, true, true);
            var punishments = staffModule(false);
            flag(punishments);
            flag(punishments);
            flag(punishments);
            verify(verbose, times(3)).sendMessage(any(Component.class));
            verify(regular, times(1)).sendMessage(any(Component.class));
        } finally {
            manager.handlePlayerQuit(verbose);
            manager.handlePlayerQuit(regular);
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void redirectedStaffChatRespectsAllPlayerProtectionsWithoutConsumingCooldown() {
        var punishments = staffModule(true);
        flag(punishments);
        when(player.isObserveOnly()).thenReturn(true);
        flag(punishments);
        when(player.isObserveOnly()).thenReturn(false);
        when(player.isImmune()).thenReturn(true);
        flag(punishments);
        when(player.isImmune()).thenReturn(false);
        when(player.isPunishmentsPaused()).thenReturn(true);
        flag(punishments);
        when(player.isPunishmentsPaused()).thenReturn(false);
        flag(punishments);
        assertEquals(List.of("flag 5"), alerts());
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
