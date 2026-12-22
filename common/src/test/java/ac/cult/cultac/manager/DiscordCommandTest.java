package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import ac.grim.grimac.api.plugin.GrimPlugin;
import java.util.*;
import org.junit.jupiter.api.*;

class DiscordCommandTest {
    private final DiscordButtons bot = new DiscordButtons(null, "guild", "channel");
    private final GrimPlugin plugin = mock(GrimPlugin.class);
    private final PlatformServer server = mock(PlatformServer.class);
    private final PlayerDataManager players = mock(PlayerDataManager.class);
    private final CultPlayer player = mock(CultPlayer.class);
    private final List<Runnable> global = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final UUID id = UUID.randomUUID();
    private final Check check = new Check(
            player,
            CheckInfo.builder().name("Reach").stableKey("cult.test.reach").build()) {};
    private DiscordButtons.Decision click;
    private boolean veto;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void card() {
        when(players.getPlayer(id)).thenReturn(player);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Steve");
        player.platformPlayer = mock(PlatformPlayer.class);
        when(player.platformPlayer.isOnline()).thenReturn(true);
        doReturn(List.of(check)).when(player).getChecks();
        doAnswer(call -> {
                    call.<Runnable>getArgument(0).run();
                    return null;
                })
                .when(player)
                .runSafely(any());
        check.violations = 2.5;
        var subject = DiscordButtons.Subject.flagged(player, check, 7, "distance=4");
        check.violations = 0;
        var button =
                new DiscordButtons.Button("Kick", "", 4, Set.of("role"), "kick", "kick %player% by %moderator%", false);
        var control = bot.controls(subject, List.of(button), false, 0)
                .get(0)
                .getAsJsonObject()
                .getAsJsonArray("components")
                .get(0)
                .getAsJsonObject();
        click = bot.decide(control.get("custom_id").getAsString(), "guild", "channel", "42", Set.of("role"), 1);
        CultAPI.INSTANCE
                .getEventBus()
                .get(CommandExecuteEvent.class)
                .onCommandExecuteSupplier(plugin, (user, flagged, verbose, command, cancelled) -> {
                    assertSame(player, user);
                    assertSame(check, flagged);
                    events.add(command + " " + verbose.get());
                    return cancelled || veto;
                });
    }

    @AfterEach
    void unregister() {
        CultAPI.INSTANCE.getEventBus().unregisterAllListeners(plugin);
    }

    @Test
    void localVetoStopsTheRenderedCommandBeforeScheduling() {
        veto = true;
        var result = bot.executeCommand(click, players, server, global::add);
        assertEquals(List.of("kick Steve by 42 distance=4"), events);
        assertEquals("Cancelled by a plugin.", result.join());
        assertTrue(global.isEmpty());
        verifyNoInteractions(server);
    }

    @Test
    void dispatchUsesTheLiveCheckAndOriginalFlagForTheBackendVeto() {
        when(server.dispatchCommand(null, "kick Steve by 42", player.platformPlayer, check, 2.5, "distance=4"))
                .thenReturn(true);
        var result = bot.executeCommand(click, players, server, global::add);
        assertEquals(List.of("kick Steve by 42 distance=4"), events);
        assertFalse(result.isDone());
        global.getFirst().run();
        assertTrue(result.join().startsWith("Submitted"));
        verify(server).dispatchCommand(null, "kick Steve by 42", player.platformPlayer, check, 2.5, "distance=4");
        verify(server, never()).runCommand(any(), anyString(), any());
    }

    @Test
    void missingCheckCannotFallBackToAConsoleCommand() {
        Check namesake = new Check(
                player,
                CheckInfo.builder().name("Reach").stableKey("cult.test.other").build()) {};
        doReturn(List.of(namesake)).when(player).getChecks();
        var result = bot.executeCommand(click, players, server, global::add);
        assertEquals("Original check unavailable.", result.join());
        assertTrue(events.isEmpty());
        assertTrue(global.isEmpty());
        verifyNoInteractions(server);
    }

    @Test
    void aNewConnectionCannotInheritAnApprovedDispatch() {
        var result = bot.executeCommand(click, players, server, global::add);
        var replacement = mock(CultPlayer.class);
        when(players.getPlayer(id)).thenReturn(replacement);
        global.getFirst().run();
        assertEquals("Player unavailable or protected.", result.join());
        verifyNoInteractions(server);
    }

    @Test
    void protectionEnabledAfterTheEventStillPreventsDispatch() {
        var result = bot.executeCommand(click, players, server, global::add);
        when(player.isObserveOnly()).thenReturn(true);
        global.getFirst().run();
        assertEquals("Player unavailable or protected.", result.join());
        verifyNoInteractions(server);
    }
}
