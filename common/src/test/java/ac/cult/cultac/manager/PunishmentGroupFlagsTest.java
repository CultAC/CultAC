package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PunishmentGroupFlagsTest {
    private final ConfigManager config = mock(ConfigManager.class);
    private final CultPlayer player = mock(CultPlayer.class);
    private final PunishmentLedger ledger = new PunishmentLedger(2);
    private final Check sprint = check("SprintD", "cult.test.sprint_d");
    private final Check timer = check("Timer", "cult.test.timer");
    private final Check reach = check("Reach", "cult.test.reach");
    private long now = 1_000_000L;

    PunishmentGroupFlagsTest() {
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse("test-mode", false)).thenReturn(true);
        when(config.getStringElse(eq("alerts-format"), anyString())).thenReturn("flags %group_flags%");
        doReturn(List.of(sprint, timer, reach)).when(player).getChecks();
    }

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    void aConsoleCommandListsTheGroupsFlagsMostFirst() throws Exception {
        List<String> ran = new ArrayList<>();
        try (var ignored = platform(ran)) {
            PunishmentManager punishments = punishments("5:0 ban probe %group_flags%");
            flag(punishments, timer);
            flag(punishments, sprint);
            flag(punishments, reach);
            flag(punishments, sprint);
            flag(punishments, sprint);

            assertEquals(List.of("ban probe SprintD x3, Reach x1, Timer x1"), ran);
        }
    }

    @Test
    void anAlertListsTheGroupsFlags() {
        PunishmentManager punishments = punishments("3:0 [alert]");
        flag(punishments, sprint);
        flag(punishments, timer);
        flag(punishments, timer);

        assertEquals(List.of("flags Timer x2, SprintD x1"), alerts());
    }

    @Test
    void aNamedAlertListsTheGroupsFlags() {
        when(config.getStringElse(eq("alerts-format-flags-probe"), any())).thenReturn("named %group_flags%");
        PunishmentManager punishments = punishments("2:0 [alert:alerts-format-flags-probe]");
        flag(punishments, reach);
        flag(punishments, reach);

        assertEquals(List.of("named Reach x2"), alerts());
    }

    @Test
    void flagsThatLeftTheWindowAreNotListed() throws Exception {
        List<String> ran = new ArrayList<>();
        try (var ignored = platform(ran)) {
            PunishmentManager punishments = punishments("2:0 ban probe %group_flags%");
            flag(punishments, timer);
            now += 301_000;
            flag(punishments, sprint);
            flag(punishments, sprint);

            assertEquals(List.of("ban probe SprintD x2"), ran);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBanIsCausedByEveryHeldCheckWithFlagsInTheWindow() throws Exception {
        PunishmentManager punishments = punishments("100:0 [alert]");
        flag(punishments, timer);
        now += 301_000;
        flag(punishments, sprint);
        flag(punishments, reach);
        flag(punishments, sprint);

        Field groups = PunishmentManager.class.getDeclaredField("groups");
        groups.setAccessible(true);
        List<BanCause> causes =
                new ArrayList<>(PunishmentManager.causes(((List<PunishGroup>) groups.get(punishments)).get(0)));
        causes.sort(Comparator.comparing(BanCause::check));
        assertEquals(
                List.of(new BanCause("Reach", "cult.test.reach", 1), new BanCause("SprintD", "cult.test.sprint_d", 2)),
                causes);
    }

    private Check check(String name, String stableKey) {
        Check check = new Check(
                player, CheckInfo.builder().name(name).stableKey(stableKey).build()) {
            @Override
            public String getDisplayName() {
                return name;
            }
        };
        check.setEnabled(true);
        return check;
    }

    /** Runs global tasks at once and dispatches punishment commands into {@code ran}. */
    private AutoCloseable platform(List<String> ran) throws ReflectiveOperationException {
        PlatformServer server = mock(PlatformServer.class);
        when(server.dispatchCommand(any(), anyString(), any(), any(), anyDouble(), anyString()))
                .thenAnswer(invocation -> ran.add(invocation.getArgument(1)));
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

    @SuppressWarnings({"rawtypes", "unchecked"})
    private PunishmentManager punishments(String... commands) {
        when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List) List.of(new LinkedHashMap<>(Map.of(
                "checks",
                List.of("sprintd", "timer", "reach"),
                "commands",
                List.of(commands),
                "remove-violations-after",
                300))));
        PunishmentManager punishments = new PunishmentManager(player, () -> now, ledger);
        punishments.reload(config);
        return punishments;
    }

    private void flag(PunishmentManager punishments, Check check) {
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
