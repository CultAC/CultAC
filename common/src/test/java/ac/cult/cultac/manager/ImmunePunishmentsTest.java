package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import ac.grim.grimac.api.plugin.GrimPlugin;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A player with cult.immune is checked and alerted on as usual, but no punishment command runs for them. */
class ImmunePunishmentsTest {
    private static final List<String> COMMANDS = List.of(
            "1:1 [alert]",
            "1:1 [log]",
            "1:1 [webhook]",
            "1:1 [proxy]",
            "1:0 ban probe",
            "1:1 kick probe",
            "2:0 banraw probe");
    private static final List<String> BUILTINS = List.of("alert", "[log]", "[webhook]", "proxy");

    private final ConfigManagerFileImpl config = mock(ConfigManagerFileImpl.class);
    private final CultPlayer player = mock(CultPlayer.class);
    private final GrimPlugin plugin = mock(GrimPlugin.class);
    private final List<String> fired = new ArrayList<>();
    private final List<String> ran = new ArrayList<>();
    private final AtomicBoolean reachable = new AtomicBoolean(true);
    private final Check check;

    ImmunePunishmentsTest() {
        when(config.alertModules()).thenReturn(AlertModules.EMPTY);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse("test-mode", false)).thenReturn(true);
        when(config.getStringElse(eq("alerts-format"), anyString())).thenReturn("alert");
        when(config.getStringElse(eq("alerts-format-proxy"), anyString())).thenReturn("proxy");
        check = new Check(
                player,
                CheckInfo.builder()
                        .name("ImmuneProbe")
                        .stableKey("cult.test.immune_probe")
                        .build()) {};
        check.setEnabled(true);
        doReturn(List.of(check)).when(player).getChecks();
        // Alerts and console commands go on; the other built-in actions are recorded here and go no further.
        CultAPI.INSTANCE
                .getEventBus()
                .get(CommandExecuteEvent.class)
                .onCommandExecuteSupplier(plugin, (user, flagged, verbose, command, cancelled) -> {
                    fired.add(command);
                    return cancelled || !(command.equals("alert") || command.endsWith(" probe"));
                });
    }

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @AfterEach
    void unregister() {
        CultAPI.INSTANCE.getEventBus().unregisterAllListeners(plugin);
    }

    @Test
    void moduleExpandsAtItsThresholdAndUnknownKeysNeverReachTheConsole() throws Exception {
        when(config.alertModules()).thenReturn(AlertModules.read("""
                TEXT:
                  actions:
                    - {type: COMMAND, command: "kick probe"}
                    - {type: LOG}
                """, error -> {
            throw new AssertionError(error);
        }));
        try (var ignored = platform()) {
            var manager = punishments(List.of("2:1 [TEXT]", "1:1 [MISSING]"));
            flag(manager);
            assertTrue(fired.isEmpty());
            when(player.isImmune()).thenReturn(true);
            flag(manager);
            assertEquals(List.of("[log]"), fired);
            when(player.isImmune()).thenReturn(false);
            flag(manager);
            assertEquals(List.of("[log]", "kick probe", "[log]"), fired);
            assertEquals(List.of("kick probe"), ran);
        }
    }

    @Test
    void anImmunePlayerIsAlertedOnButNoPunishmentCommandRuns() throws Exception {
        when(player.isImmune()).thenReturn(true);
        try (var ignored = platform()) {
            PunishmentManager punishments = punishments(COMMANDS);
            flag(punishments);
            flag(punishments);
            punishments.deliverWaiting();
        }

        List<String> builtinsTwice = new ArrayList<>(BUILTINS);
        builtinsTwice.addAll(BUILTINS);
        assertEquals(builtinsTwice, fired);
        assertEquals(List.of(), ran);
        verify(player, times(2)).sendMessage(any(Component.class));
    }

    @Test
    void aPlayerWithoutItIsPunishedAsBefore() throws Exception {
        try (var ignored = platform()) {
            PunishmentManager punishments = punishments(COMMANDS);
            flag(punishments);
            flag(punishments);
        }

        List<String> expected = new ArrayList<>(BUILTINS);
        expected.addAll(List.of("ban probe", "kick probe"));
        expected.addAll(BUILTINS);
        expected.addAll(List.of("kick probe", "banraw probe"));
        assertEquals(expected, fired);
        assertEquals(List.of("ban probe", "kick probe", "kick probe", "banraw probe"), ran);
        verify(player, times(2)).sendMessage(any(Component.class));
    }

    @Test
    void aCommandWaitingForAServerDoesNotRunOnceThePlayerIsImmune() throws Exception {
        reachable.set(false);
        try (var ignored = platform()) {
            PunishmentManager punishments = punishments(List.of("1:0 ban probe"));
            flag(punishments);
            assertEquals(List.of(), ran);

            when(player.isImmune()).thenReturn(true);
            reachable.set(true);
            punishments.deliverWaiting();
            flag(punishments);
        }

        assertEquals(List.of(), ran);
    }

    @Test
    void aCloudFlagOnAnImmunePlayerAlertsButBansNot() throws Exception {
        assertEquals(List.of(), cloudFlag(true));
        assertEquals(List.of("ban probe"), cloudFlag(false));
    }

    /** The console commands a stable cloud flag runs on a connected player whose permissions grant cult.immune or not. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private List<String> cloudFlag(boolean immune) throws Exception {
        fired.clear();
        ran.clear();
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(UUID.randomUUID(), "Immune"), channel);
        CultPlayer connected = new CultPlayer(user);
        try (var ignored = platform()) {
            when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List) List.of(new LinkedHashMap<>(
                    Map.of("checks", List.of("CloudCombat"), "commands", List.of("1:0 [alert]", "1:0 ban probe")))));
            connected.punishmentManager.reload(config);
            PlatformPlayer platformPlayer = mock(PlatformPlayer.class);
            when(platformPlayer.hasPermission("cult.immune")).thenReturn(immune);
            connected.platformPlayer = platformPlayer;
            connected.updatePermissions();
            assertEquals(immune, connected.isImmune());

            CloudCombat cloud = connected.checkManager.getCheck(CloudCombat.class);
            assertTrue(cloud.raise());
            assertEquals(1, cloud.violations, 0);
            assertEquals("alert", fired.get(0));
        } finally {
            connected.onRemove();
            channel.finishAndReleaseAll();
        }
        return List.copyOf(ran);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private PunishmentManager punishments(List<String> commands) {
        when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List)
                List.of(new LinkedHashMap<>(Map.of("checks", List.of("immuneprobe"), "commands", commands))));
        PunishmentManager punishments = new PunishmentManager(player, () -> 1_000_000L, new PunishmentLedger(4));
        punishments.reload(config);
        return punishments;
    }

    private void flag(PunishmentManager punishments) {
        punishments.handleViolation(check);
        punishments.handleAlert(player, "verbose", check);
    }

    /** Runs global tasks at once and records each console command into {@link #ran} while a server can run it. */
    private AutoCloseable platform() throws ReflectiveOperationException {
        PlatformServer server = mock(PlatformServer.class);
        when(server.dispatchCommand(any(), anyString(), any(), any(), anyDouble(), anyString()))
                .thenAnswer(invocation -> {
                    if (reachable.get()) ran.add(invocation.getArgument(1));
                    return reachable.get();
                });
        GlobalRegionScheduler global = mock(GlobalRegionScheduler.class);
        when(global.run(any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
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
}
