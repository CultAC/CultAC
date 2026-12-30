package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.manager.SpectateManager.Outcome;
import ac.cult.cultac.manager.SpectateManager.ServerState;
import ac.cult.cultac.manager.SpectateManager.SpectateResult;
import ac.cult.cultac.manager.SpectateManager.Target;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Location;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class SpectateManagerTest {
    private static final UUID STAFF = UUID.fromString("2b5f1e7a-6a39-4d63-9a3f-0f1e2d3c4b5a");
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private final PlatformPlayer staff = mock(PlatformPlayer.class);
    private final PlatformPlayer target = mock(PlatformPlayer.class);
    private final PlatformWorld world = mock(PlatformWorld.class);
    private final Location home = new Location(world, 10, 64, -3);
    private final FakeRouter router = new FakeRouter();
    private final SpectateManager manager = new SpectateManager();
    private int returnLinks;

    @BeforeEach
    void setUp() {
        when(staff.getUniqueId()).thenReturn(STAFF);
        when(target.getUniqueId()).thenReturn(TARGET);
        when(staff.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(staff.getLocation()).thenReturn(home);
        when(world.isLoaded()).thenReturn(true);
        capable(staff, true);
        capable(target, true);
        manager.setRouter(router);
    }

    @Test
    void sameServerWithoutCapabilitiesIsUnsupported() {
        capable(staff, false);

        assertEquals(
                new SpectateResult(Outcome.UNSUPPORTED, false), spectate(target).join());
        assertFalse(manager.isSpectating(STAFF));
        verify(staff, never()).setGameMode(any());
    }

    @Test
    void stopRestoresTargetThenOriginGameMode() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        when(staff.getGameMode()).thenReturn(GameMode.CREATIVE, GameMode.ADVENTURE);
        router.teleport.complete(true);
        CompletableFuture<SpectateResult> result = spectate(target);
        router.servers.put(STAFF, "survival");
        router.connect.complete(true);
        assertEquals(new SpectateResult(Outcome.SPECTATING, true), result.join());
        router.connect = new CompletableFuture<>();
        when(staff.teleportAsync(home)).thenReturn(CompletableFuture.completedFuture(true));

        manager.disable(staff, true);
        assertEquals(List.of("survival", "lobby"), router.connects);
        verify(staff, never()).teleportAsync(any());
        verify(staff).setGameMode(GameMode.ADVENTURE);
        verify(staff, never()).setGameMode(GameMode.CREATIVE);

        router.connect.complete(true);
        InOrder order = inOrder(staff);
        order.verify(staff).setGameMode(GameMode.ADVENTURE);
        order.verify(staff).teleportAsync(home);
        order.verify(staff).setGameMode(GameMode.CREATIVE);
        assertFalse(manager.isSpectating(STAFF));
    }

    @Test
    void requestsWhileReturningAreRefused() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        when(staff.getGameMode()).thenReturn(GameMode.CREATIVE, GameMode.ADVENTURE);
        router.connect.complete(true);
        router.teleport.complete(true);
        spectate(target).join();
        router.servers.put(STAFF, "survival");
        router.connect = new CompletableFuture<>();
        CompletableFuture<Boolean> back = new CompletableFuture<>();
        when(staff.teleportAsync(home)).thenReturn(back);

        manager.disable(staff, true);
        assertTrue(manager.isConnecting(STAFF));
        assertEquals(
                new SpectateResult(Outcome.ALREADY_CONNECTING, false),
                spectate(target).join());
        manager.disable(staff, true);
        assertEquals(List.of("survival", "lobby"), router.connects);

        router.servers.put(STAFF, "lobby");
        router.connect.complete(true);
        assertTrue(manager.isConnecting(STAFF));
        back.complete(true);

        verify(staff).setGameMode(GameMode.CREATIVE);
        assertFalse(manager.isSpectating(STAFF));
        assertFalse(manager.isConnecting(STAFF));
    }

    @Test
    void lateReturnConnectAfterAQuitSubmitsNoTeleport() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        router.connect.complete(true);
        router.teleport.complete(true);
        spectate(target).join();
        router.servers.put(STAFF, "survival");
        router.connect = new CompletableFuture<>();

        manager.disable(staff, true);
        manager.onQuit(STAFF);
        router.connect.complete(true);

        verify(staff, never()).teleportAsync(any());
        assertFalse(manager.isConnecting(STAFF));
    }

    @Test
    void failedReconnectLeavesTheTargetServersGameMode() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        when(staff.getGameMode()).thenReturn(GameMode.CREATIVE, GameMode.SURVIVAL);
        router.connect.complete(true);
        router.teleport.complete(true);
        spectate(target).join();
        router.servers.put(STAFF, "survival");
        router.connect = new CompletableFuture<>();

        manager.disable(staff, true);
        router.connect.complete(false);

        verify(staff).setGameMode(GameMode.SURVIVAL);
        verify(staff, never()).setGameMode(GameMode.CREATIVE);
        assertTrue(manager.isSpectating(STAFF));
    }

    @Test
    void singleServerStopKeepsTheWorldLoadedGate() {
        manager.setRouter(null);
        when(staff.teleportAsync(any())).thenReturn(new CompletableFuture<>());
        spectate(target);
        when(world.isLoaded()).thenReturn(false);

        manager.disable(staff, true);

        verify(staff, times(1)).teleportAsync(any());
        verify(staff).setGameMode(GameMode.SURVIVAL);
        assertFalse(manager.isSpectating(STAFF));
    }

    @Test
    void failedConnectAllowsANewAttempt() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        spectate(target);
        router.connect.complete(false);
        router.connect = new CompletableFuture<>();

        spectate(target);

        assertEquals(List.of("survival", "survival"), router.connects);
    }

    @Test
    void stopOnTheSameServerTeleportsBack() {
        router.teleport.complete(true);
        spectate(target).join();
        when(staff.teleportAsync(home)).thenReturn(CompletableFuture.completedFuture(true));

        manager.disable(staff, true);

        verify(staff).teleportAsync(home);
        verify(staff).setGameMode(GameMode.SURVIVAL);
        assertTrue(router.connects.isEmpty());
        assertFalse(manager.isSpectating(STAFF));
    }

    @Test
    void retryOnTheTargetServerRecordsItsGameModeBeforeSpectating() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        router.reply().complete(new ServerState(GameMode.CREATIVE, home));
        router.reply().complete(null);
        router.connect.complete(true);
        router.teleport.complete(true);
        spectate(target).join();
        router.servers.put(STAFF, "survival");
        CompletableFuture<@Nullable ServerState> there = router.reply();

        CompletableFuture<SpectateResult> retry = spectate(target);
        assertTrue(manager.isConnecting(STAFF));
        verify(staff, never()).setGameMode(any());
        there.complete(new ServerState(GameMode.ADVENTURE, home));

        assertEquals(new SpectateResult(Outcome.SPECTATING, false), retry.join());
        verify(staff).setGameMode(GameMode.SPECTATOR);
        manager.disable(staff, false);
        verify(staff).setGameMode(GameMode.ADVENTURE);
        verify(staff, never()).setGameMode(GameMode.CREATIVE);
        assertFalse(manager.isSpectating(STAFF));
    }

    @Test
    void chainStateFailureAfterTheConnectStillReturnsToTheOrigin() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "survival");
        when(staff.getGameMode()).thenReturn(GameMode.SURVIVAL, GameMode.CREATIVE);
        router.teleport.complete(true);
        CompletableFuture<SpectateResult> first = spectate(target);
        router.servers.put(STAFF, "survival");
        router.connect.complete(true);
        assertEquals(new SpectateResult(Outcome.SPECTATING, true), first.join());
        router.connect = new CompletableFuture<>();
        router.servers.put(TARGET, "skyblock");
        router.reply().complete(null);

        CompletableFuture<SpectateResult> second = spectate(target);
        router.servers.put(STAFF, "skyblock");
        router.connect.complete(true);

        assertEquals(new SpectateResult(Outcome.TELEPORT_FAILED, false), second.join());
        assertTrue(manager.isSpectating(STAFF));
        assertEquals(2, returnLinks);
        verify(staff, times(1)).setGameMode(GameMode.SPECTATOR);
        verify(staff, times(1)).setGameMode(GameMode.CREATIVE);

        router.connect = new CompletableFuture<>();
        when(staff.teleportAsync(home)).thenReturn(CompletableFuture.completedFuture(true));
        manager.disable(staff, true);
        router.connect.complete(true);

        assertEquals(List.of("survival", "skyblock", "lobby"), router.connects);
        verify(staff, times(1)).setGameMode(GameMode.CREATIVE);
        verify(staff).setGameMode(GameMode.SURVIVAL);
        assertFalse(manager.isSpectating(STAFF));
    }

    @Test
    void failedTeleportBackThroughAProxyStillRestoresTheGameMode() {
        router.servers.put(STAFF, "lobby");
        router.servers.put(TARGET, "lobby");
        when(staff.getGameMode()).thenReturn(GameMode.CREATIVE);
        router.teleport.complete(true);
        spectate(target).join();
        when(staff.teleportAsync(home)).thenReturn(CompletableFuture.completedFuture(false));

        manager.disable(staff, true);

        verify(staff).setGameMode(GameMode.CREATIVE);
        assertFalse(manager.isSpectating(STAFF));
    }

    private CompletableFuture<SpectateResult> spectate(PlatformPlayer to) {
        return manager.spectate(staff, manager.target(to), () -> returnLinks++);
    }

    private static void capable(PlatformPlayer player, boolean capable) {
        when(player.hasCapability(ServerCapability.TELEPORT)).thenReturn(capable);
        when(player.hasCapability(ServerCapability.GAMEMODE)).thenReturn(capable);
    }

    private static final class FakeRouter implements SpectateManager.Router {
        final Map<UUID, String> servers = new HashMap<>();
        final List<String> connects = new ArrayList<>();
        final List<UUID> teleports = new ArrayList<>();
        final Deque<CompletableFuture<@Nullable ServerState>> states = new ArrayDeque<>();
        CompletableFuture<Boolean> connect = new CompletableFuture<>();
        final CompletableFuture<Boolean> teleport = new CompletableFuture<>();

        @Override
        public @Nullable String serverName(PlatformPlayer player) {
            return servers.get(player.getUniqueId());
        }

        @Override
        public CompletableFuture<Boolean> connect(PlatformPlayer player, String server) {
            connects.add(server);
            return connect;
        }

        @Override
        public CompletableFuture<Boolean> teleportToPlayer(PlatformPlayer spectator, Target target) {
            teleports.add(target.id());
            return teleport;
        }

        /** Queues the reply to the next state read; without one the player's own state answers. */
        CompletableFuture<@Nullable ServerState> reply() {
            CompletableFuture<@Nullable ServerState> reply = new CompletableFuture<>();
            states.addLast(reply);
            return reply;
        }

        @Override
        public CompletableFuture<@Nullable ServerState> playerState(PlatformPlayer player) {
            CompletableFuture<@Nullable ServerState> queued = states.pollFirst();
            if (queued != null) return queued;
            return CompletableFuture.completedFuture(new ServerState(player.getGameMode(), player.getLocation()));
        }
    }
}
