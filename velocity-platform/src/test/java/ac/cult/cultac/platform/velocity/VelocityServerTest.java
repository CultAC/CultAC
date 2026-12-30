package ac.cult.cultac.platform.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ConsoleExec;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.ListenerKind;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.velocity.bridge.BridgeFrames;
import ac.cult.cultac.platform.velocity.bridge.BridgeMessageListener;
import ac.cult.cultac.platform.velocity.bridge.BridgeSession;
import ac.cult.cultac.platform.velocity.bridge.BridgeSessions;
import ac.cult.cultac.platform.velocity.bridge.VelocityBridge;
import ac.cult.cultac.platform.velocity.bridge.api.BridgeApiService;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.AbstractCheck;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntFunction;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class VelocityServerTest {
    private static final String BAN = "ban Notch cheating";

    private final ProxyServer proxy = mock(ProxyServer.class, RETURNS_DEEP_STUBS);
    private final VelocitySenders senders = new VelocitySenders(proxy, new VelocityPermissions());
    private final VelocityServer server = new VelocityServer(proxy, senders, id -> Double.NaN);
    private final BridgeSession session = mock(BridgeSession.class);
    private final Player velocityPlayer = mock(Player.class);
    private final Sender console = senders.wrap(proxy.getConsoleCommandSource());
    private final AbstractCheck check = mock(AbstractCheck.class);
    private static final UUID OFFLINE = UUID.randomUUID();

    private VelocityPlayer subject;
    private UUID player;
    private String last;
    /** The READY sessions of other players. */
    private List<BridgeSession> others = List.of();

    private boolean absent;

    @BeforeEach
    void bridge() {
        UUID id = UUID.randomUUID();
        player = id;
        when(velocityPlayer.getUniqueId()).thenReturn(id);
        subject = new VelocityPlayer(velocityPlayer, senders);
        when(session.isReady()).thenReturn(true);
        when(session.has(ServerCapability.CONSOLE_EXEC)).thenReturn(true);
        when(session.serverName()).thenReturn("survival");
        reply(new Result(1, true));
        when(proxy.getCommandManager().hasCommand(anyString())).thenReturn(false);
        when(proxy.getCommandManager().executeAsync(any(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(false));
        VelocityBridge.install(new BridgeSessions() {
            @Override
            public @Nullable BridgeSession current(UUID player) {
                return id.equals(player) ? session : null;
            }

            @Override
            public List<BridgeSession> ready() {
                return others;
            }

            @Override
            public String lastServer(UUID player) {
                return OFFLINE.equals(player) ? last : null;
            }

            @Override
            public boolean absent() {
                return absent;
            }

            @Override
            public void addListener(BridgeMessageListener listener) {}

            @Override
            public void removeListener(BridgeMessageListener listener) {}
        });
    }

    @AfterEach
    void reset() {
        VelocityBridge.install(BridgeSessions.NONE);
    }

    private void reply(@Nullable BridgeMessage message) {
        when(session.exchange(any(), anyLong())).thenReturn(CompletableFuture.completedFuture(message));
        when(session.exchangeNow(any(), anyLong())).thenReturn(CompletableFuture.completedFuture(message));
    }

    private void listensForCommandExecute() {
        when(session.has(ServerCapability.FLAG_VERDICT)).thenReturn(true);
        when(session.listeners()).thenReturn(ListenerKind.COMMAND_EXECUTE.flag());
    }

    /** The request the session was asked to send, built for {@code requestId}. */
    @SuppressWarnings("unchecked")
    private BridgeMessage sentRequest(int requestId) {
        ArgumentCaptor<IntFunction<BridgeMessage>> request = ArgumentCaptor.forClass(IntFunction.class);
        verify(session).exchange(request.capture(), anyLong());
        return request.getValue().apply(requestId);
    }

    @Test
    void refusedConsoleExecSaysTheCommandDidNotRun() {
        reply(new Result(1, false));
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            server.dispatchCommand(console, BAN, subject);

            log.verify(() -> LogUtil.warn("Command did not run on survival: " + BAN));
            log.verifyNoMoreInteractions();
        }
    }

    @Test
    void aPunishmentIsDispatchedOnlyOnceTheProxyOrAReadyCompanionCanRunIt() {
        when(session.isReady()).thenReturn(false);
        assertFalse(server.dispatchCommand(console, BAN, subject, check, 4.0, "verbose"));
        verify(session, never()).exchange(any(), anyLong());

        when(session.isReady()).thenReturn(true);
        assertTrue(server.dispatchCommand(console, BAN, subject, check, 4.0, "verbose"));
        assertEquals(new ConsoleExec(3, BAN), sentRequest(3));
        verify(proxy.getCommandManager(), never()).executeAsync(any(), anyString());
    }

    @Test
    void aProxyCommandReportsWhetherVelocityKnewIt() throws Exception {
        VelocityBridge.install(BridgeSessions.NONE);

        assertEquals(
                CommandOutcome.UNKNOWN, server.runCommand(console, BAN, player).get());
        when(proxy.getCommandManager().executeAsync(any(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(true));
        assertEquals(CommandOutcome.RAN, server.runCommand(console, BAN, player).get());
    }

    private static BridgeSession other(String server, @Nullable BridgeMessage answer) {
        BridgeSession other = mock(BridgeSession.class);
        when(other.isReady()).thenReturn(true);
        when(other.has(ServerCapability.CONSOLE_EXEC)).thenReturn(true);
        when(other.serverName()).thenReturn(server);
        when(other.exchangeNow(any(), anyLong())).thenReturn(CompletableFuture.completedFuture(answer));
        return other;
    }

    @Test
    void aBanOfAPlayerWhoIsHereRunsOnNoServerButTheirOwn() throws Exception {
        BridgeSession knows = other("arena-1", new Result(1, true));
        others = List.of(session, knows);
        reply(new Result(1, false));

        assertEquals(
                new CommandOutcome(false, "did not run on survival", true),
                server.runCommand(console, BAN, player).get());
        assertFalse(server.reaches(BAN, player));
        assertTrue(server.reaches("tempban Notch 1d", player));

        verify(session, times(1)).exchangeNow(any(), anyLong());
        verify(knows, never()).exchangeNow(any(), anyLong());
    }

    @Test
    void aBanReachesThePlayersServerThroughAnotherPlayerOnIt() throws Exception {
        ServerConnection arena = mock(ServerConnection.class, RETURNS_DEEP_STUBS);
        when(arena.getServerInfo().getName()).thenReturn("arena-1");
        when(velocityPlayer.getCurrentServer()).thenReturn(Optional.of(arena));
        when(proxy.getPlayer(OFFLINE)).thenReturn(Optional.of(velocityPlayer));
        others = List.of(other("lobby", new Result(1, true)), other("arena-1", new Result(1, true)));

        assertTrue(server.reaches(BAN, OFFLINE));
        assertEquals(
                new CommandOutcome(true, "ran on arena-1"),
                server.runCommand(console, BAN, OFFLINE).get());
    }

    @Test
    void aBanOfAPlayerWhoIsNotHereRunsOnOneBackendThatHasTheCommand() throws Exception {
        BridgeSession without = other("a-lobby", new Result(1, false));
        BridgeSession with = other("arena-1", new Result(1, true));
        BridgeSession more = other("arena-2", new Result(1, true));
        others = List.of(more, with, without);

        assertTrue(server.reaches(BAN, OFFLINE));
        assertEquals(
                new CommandOutcome(true, "ran on arena-1"),
                server.runCommand(console, BAN, OFFLINE).get());
        assertEquals(
                new CommandOutcome(true, "ran on arena-1"),
                server.runCommand(console, BAN, OFFLINE).get());

        verify(without, times(1)).exchangeNow(any(), anyLong());
        verify(with, times(2)).exchangeNow(any(), anyLong());
        verify(more, never()).exchangeNow(any(), anyLong());
        verify(proxy.getCommandManager(), never()).executeAsync(any(), anyString());
    }

    @Test
    void aBanThatMayHaveRunIsSentToNoOtherBackend() throws Exception {
        BridgeSession silent = other("arena-1", null);
        BridgeSession next = other("arena-2", new Result(1, true));
        others = List.of(silent, next);

        assertEquals(
                new CommandOutcome(true, "sent to arena-1, no answer"),
                server.runCommand(console, BAN, OFFLINE).get());

        verify(next, never()).exchangeNow(any(), anyLong());
    }

    @Test
    void aBanNoBackendHasSaysSo() throws Exception {
        others = List.of(other("lobby", new Result(1, false)), other("hub", new Result(1, false)));

        assertEquals(
                new CommandOutcome(false, "did not run on hub, did not run on lobby", true),
                server.runCommand(console, BAN, OFFLINE).get());
        verify(proxy.getCommandManager(), never()).executeAsync(any(), anyString());
    }

    @Test
    void aBanWaitsForTheBackendThePlayerIsJoining() {
        others = List.of(other("arena-1", new Result(1, true)));
        when(session.isReady()).thenReturn(false);
        assertFalse(server.reaches(BAN, player));

        when(session.isReady()).thenReturn(true);
        assertTrue(server.reaches(BAN, player));
    }

    @Test
    void aBanOnAProxyWithoutCompanionsRunsThereAtOnce() throws Exception {
        absent = true;

        assertTrue(server.reaches(BAN, OFFLINE));
        assertEquals(
                CommandOutcome.UNKNOWN, server.runCommand(console, BAN, OFFLINE).get());
    }

    @Test
    void aBanAPluginCancelledRunsNowhereAndOneThatWasNotSentWaitsForTheirBackend() throws Exception {
        listensForCommandExecute();
        others = List.of(other("lobby", new Result(1, true)));
        try (MockedStatic<BridgeApiService> api = mockStatic(BridgeApiService.class)) {
            api.when(() -> BridgeApiService.checkIndex(session, check)).thenReturn(3);
            reply(new Result(1, false));
            assertEquals(
                    new CommandOutcome(false, "a plugin on survival cancelled it, or it did not run there"),
                    server.runCommand(console, BAN, player, subject, check, 4.0, "verbose")
                            .get());
            reply(null);
            assertEquals(
                    new CommandOutcome(true, "sent to survival, no answer"),
                    server.runCommand(console, BAN, player, subject, check, 4.0, "verbose")
                            .get());
            verify(session, times(2)).exchangeNow(any(), anyLong());

            when(session.exchangeNow(any(), anyLong()))
                    .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("closed")));
            assertEquals(
                    new CommandOutcome(false, "could not reach survival", true),
                    server.runCommand(console, BAN, player, subject, check, 4.0, "verbose")
                            .get());
        }
    }

    @Test
    void unansweredCommandExecuteSaysTheCommandMayStillRun() {
        listensForCommandExecute();
        reply(null);
        try (MockedStatic<BridgeApiService> api = mockStatic(BridgeApiService.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            api.when(() -> BridgeApiService.checkIndex(session, check)).thenReturn(3);

            server.dispatchCommand(console, BAN, subject, check, 4.0, "verbose");

            log.verify(() -> LogUtil.warn("No answer from survival within 2 s (the command may still run): " + BAN));
            log.verifyNoMoreInteractions();
        }
        verify(session, times(1)).exchange(any(), anyLong());
    }

    @Test
    void onlyABackendListeningForCommandExecuteGetsAPunishmentsVerbose() {
        when(session.has(ServerCapability.FLAG_VERDICT)).thenReturn(true);
        when(session.listeners()).thenReturn(ListenerKind.FLAG.flag());
        assertFalse(server.dispatchesVerbose(BAN, subject));

        listensForCommandExecute();
        assertTrue(server.dispatchesVerbose(BAN, subject));

        when(proxy.getCommandManager().hasCommand(anyString())).thenReturn(true);
        assertFalse(server.dispatchesVerbose(BAN, subject), "a proxy command runs on the proxy");
    }

    @Test
    void backendWithoutACommandExecuteListenerGetsConsoleExec() {
        when(session.has(ServerCapability.FLAG_VERDICT)).thenReturn(true);
        when(session.listeners()).thenReturn(ListenerKind.FLAG.flag());

        server.dispatchCommand(console, BAN, subject, check, 4.0, "verbose");

        assertEquals(new ConsoleExec(2, BAN), sentRequest(2));
    }

    @Test
    void proxyKnownRootRunsOnTheProxyWithoutTheEvent() {
        listensForCommandExecute();
        when(proxy.getCommandManager().hasCommand("ban")).thenReturn(true);
        when(proxy.getCommandManager().executeAsync(any(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(true));

        server.dispatchCommand(console, BAN, subject, check, 4.0, "verbose");

        verify(session, never()).exchange(any(), anyLong());
        verify(proxy.getCommandManager()).executeAsync(any(), eq(BAN));
    }

    @Test
    void commandExecuteTooLargeFallsBackToConsoleExec() {
        listensForCommandExecute();
        String command = "ban Notch " + "x".repeat(20000);
        String verbose = "é".repeat(BridgeFrames.MAX_VERBOSE_CHARS);
        try (MockedStatic<BridgeApiService> api = mockStatic(BridgeApiService.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            api.when(() -> BridgeApiService.checkIndex(session, check)).thenReturn(3);

            server.dispatchCommand(console, command, subject, check, 4.0, verbose);

            log.verify(() -> LogUtil.warn(
                    "Command is too long for CommandExecuteEvent on survival; dispatching it without the event"));
            log.verifyNoMoreInteractions();
        }
        assertEquals(new ConsoleExec(6, command), sentRequest(6));
    }
}
