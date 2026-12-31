package ac.cult.cultac.companion.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bridge.protocol.BridgeMessage.AlertState;
import ac.cult.cultac.bridge.protocol.BridgeMessage.AlertToggle;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CheckCatalog;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CheckInfo;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CommandExecute;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Flag;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.BridgeMessage.UserInfo;
import ac.cult.cultac.bridge.protocol.ListenerKind;
import ac.cult.cultac.companion.FakeBridge;
import ac.cult.cultac.companion.FakeSession;
import ac.grim.grimac.api.GrimUser;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import ac.grim.grimac.api.event.events.FlagEvent;
import ac.grim.grimac.api.event.events.GrimJoinEvent;
import ac.grim.grimac.api.event.events.GrimQuitEvent;
import ac.grim.grimac.api.plugin.BasicGrimPlugin;
import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.internal.event.OptimizedEventBus;
import ac.grim.grimac.internal.plugin.resolver.GrimExtensionManager;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CompanionGrimApiTest {

    private final GrimPlugin plugin =
            new BasicGrimPlugin(Logger.getLogger("test"), new File("."), "1.0", "test", List.of());
    private final FakeBridge bridge = new FakeBridge();
    private final FakeSession session = new FakeSession(UUID.randomUUID());
    private final FakeMainThread mainThread = new FakeMainThread();
    private final List<String> dispatched = new ArrayList<>();
    private CompanionGrimAPI api;
    private GrimApiEvents events;

    @BeforeEach
    void setUp() {
        GrimExtensionManager extensions = new GrimExtensionManager();
        api = new CompanionGrimAPI(
                new OptimizedEventBus(extensions), extensions, "1.0", Logger.getLogger("test"), Runnable::run, () -> 7);
        events = new GrimApiEvents(
                api, plugin, bridge, new LegacyEvents(event -> {}), () -> 1234L, mainThread, command -> {
                    dispatched.add(command);
                    return CompletableFuture.completedFuture(true);
                });
        bridge.addHandler(events);
    }

    private CompanionUser readyUser() {
        events.onReady(session);
        events.onMessage(
                session,
                new CheckCatalog(
                        List.of(
                                new CheckInfo(0, "Reach", "Reach", "Reach", "", "reach", 5, 0.05, false, true),
                                new CheckInfo(1, "Timer", "Timer", "Timer", "", "timer", 10, 0.02, false, true)),
                        true));
        return (CompanionUser) api.getGrimUser(session.playerId());
    }

    @Test
    void userExistsFromJoinWithDefaultsUntilQuit() {
        assertNull(api.getGrimUser(session.playerId()));
        CompanionUser joined = api.join(session.player());
        assertSame(joined, api.getGrimUser(session.player()));
        assertEquals(session.playerId(), joined.getUniqueId());
        assertEquals("Unknown", joined.getBrand());
        assertTrue(joined.getChecks().isEmpty());
        assertEquals(0, joined.getTransactionPing());
        api.getAlertManager().setAlertsEnabled(joined, true, false);
        assertFalse(api.getAlertManager().hasAlertsEnabled(joined));
        assertTrue(session.sent.isEmpty());

        CompanionUser user = readyUser();
        assertSame(joined, user);
        assertEquals(2, user.getChecks().size());
        assertEquals(7, api.getCurrentTick());
        assertEquals("1.0", api.getGrimVersion());

        events.onClosed(session);
        assertSame(joined, api.getGrimUser(session.playerId()));
        assertNull(api.userOf(session));
        api.quit(session.player());
        assertNull(api.getGrimUser(session.playerId()));
    }

    @Test
    void readyBeforeJoinKeepsTheSessionUser() {
        CompanionUser user = readyUser();
        assertSame(user, api.join(session.player()));
        assertSame(user, api.userOf(session));
    }

    @Test
    void quitBeforeSessionCloseStillFiresGrimQuit() {
        List<GrimUser> quit = new ArrayList<>();
        api.getEventBus().get(GrimQuitEvent.class).onQuit(plugin, quit::add);
        CompanionUser user = readyUser();
        events.onMessage(session, new UserInfo("vanilla", "1.21.11", true));

        events.playerQuit(session.player());
        events.onClosed(session);
        assertEquals(List.of(user), quit);
        assertNull(api.getGrimUser(session.playerId()));
    }

    @Test
    void quitBeforeTheJoinFiredSuppressesBoth() {
        List<GrimUser> joined = new ArrayList<>();
        List<GrimUser> quit = new ArrayList<>();
        api.getEventBus().get(GrimJoinEvent.class).onJoin(plugin, joined::add);
        api.getEventBus().get(GrimQuitEvent.class).onQuit(plugin, quit::add);
        events.onReady(session);

        events.playerQuit(session.player());
        mainThread.delayed.getLast().run();
        events.onClosed(session);

        assertTrue(joined.isEmpty());
        assertTrue(quit.isEmpty());
    }

    @Test
    void catalogChunksAccumulateAndARestartKeepsViolations() {
        CompanionUser user = readyUser();
        events.onMessage(session, new Flag(1, 1, 5.0, "", false));
        events.onMessage(
                session,
                new CheckCatalog(
                        List.of(new CheckInfo(2, "Fly", "Fly", "Fly", "", "fly", 5, 0.05, false, true)), true));
        assertEquals(List.of("Reach", "Timer", "Fly"), names(user));

        events.onMessage(
                session,
                new CheckCatalog(
                        List.of(new CheckInfo(0, "Timer", "Timer", "Timer", "", "timer", 10, 0.02, false, true)),
                        false));
        assertEquals(List.of("Timer"), names(user));
        assertEquals(5.0, user.getChecks().iterator().next().getViolations());

        events.onMessage(
                session,
                new CheckCatalog(
                        List.of(new CheckInfo(1, "Reach", "Reach", "Reach", "", "reach", 5, 0.05, false, true)), true));
        assertEquals(List.of("Timer", "Reach"), names(user));
    }

    private static List<String> names(CompanionUser user) {
        return user.getChecks().stream().map(CompanionCheck::getCheckName).toList();
    }

    @Test
    void flagForUnknownCheckIsIgnored() {
        readyUser();
        AtomicReference<GrimUser> seen = new AtomicReference<>();
        api.getEventBus().get(FlagEvent.class).onFlagSupplier(plugin, (u, check, verbose, cancelled) -> {
            seen.set(u);
            return cancelled;
        });
        events.onMessage(session, new Flag(1, 9, 1.0, "", false));
        assertNull(seen.get());
    }

    @Test
    void listenerBitsFollowSubscriptions() {
        assertEquals(0, events.listenerBits());
        events.refreshListeners();
        assertEquals(List.of(0), bridge.listenerBits);

        events.refreshListeners();
        assertEquals(List.of(0), bridge.listenerBits);

        api.getEventBus().get(FlagEvent.class).onFlagSupplier(plugin, (u, check, verbose, cancelled) -> cancelled);
        api.getEventBus().get(GrimJoinEvent.class).onJoin(plugin, user -> {});
        int expected = ListenerKind.FLAG.flag();
        assertEquals(expected, events.listenerBits());
        events.refreshListeners();
        assertEquals(List.of(0, expected), bridge.listenerBits);
    }

    @Test
    void alertSettersSendToggleAndUpdateLocally() {
        CompanionUser user = readyUser();
        events.onMessage(session, new AlertState(AlertState.VERBOSE));
        assertTrue(api.getAlertManager().hasVerboseEnabled(user));
        assertFalse(api.getAlertManager().hasAlertsEnabled(user));

        api.getAlertManager().setAlertsEnabled(user, true, true);
        assertTrue(api.getAlertManager().hasAlertsEnabled(user));
        assertEquals(new AlertToggle(0, true, true), session.sent.getLast());
    }

    @Test
    @SuppressWarnings("removal")
    void legacyJoinPrecedesTheFirstLegacyFlag() {
        List<String> called = new ArrayList<>();
        events = new GrimApiEvents(
                api,
                plugin,
                bridge,
                new LegacyEvents(event -> called.add(event.getEventName())),
                () -> 1234L,
                mainThread,
                command -> CompletableFuture.completedFuture(true));
        bridge.addHandler(events);
        Listener listener = new Listener() {};
        ac.grim.grimac.api.events.GrimJoinEvent.getHandlerList()
                .register(new RegisteredListener(listener, (l, e) -> {}, EventPriority.NORMAL, null, false));
        ac.grim.grimac.api.events.GrimQuitEvent.getHandlerList()
                .register(new RegisteredListener(listener, (l, e) -> {}, EventPriority.NORMAL, null, false));
        ac.grim.grimac.api.events.FlagEvent.getHandlerList()
                .register(new RegisteredListener(listener, (l, e) -> {}, EventPriority.NORMAL, null, false));
        try {
            events.refreshListeners();
            readyUser();
            events.onMessage(session, new UserInfo("vanilla", "1.21.11", true));
            events.onMessage(session, new Flag(1, 1, 3.0, "x", false));
            events.playerQuit(session.player());
            assertEquals(List.of("GrimJoinEvent", "FlagEvent", "GrimQuitEvent"), called);
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }

    @Test
    void joinFallsBackOneSecondAfterReady() {
        List<GrimUser> joined = new ArrayList<>();
        api.getEventBus().get(GrimJoinEvent.class).onJoin(plugin, joined::add);
        events.onReady(session);
        assertEquals(List.of(GrimApiEvents.JOIN_FALLBACK_TICKS), mainThread.ticks);

        mainThread.delayed.getFirst().run();
        assertEquals(1, joined.size());
        assertEquals(1, session.executed.size());
        events.onMessage(session, new UserInfo("vanilla", "1.21.11", true));
        events.onMessage(session, new CheckCatalog(List.of(), true));
        assertEquals(1, joined.size());
    }

    @Test
    @SuppressWarnings("removal")
    void legacyCommandExecuteFiresAtPriorityZeroAndNotAfterACancel() {
        List<String> order = new ArrayList<>();
        useCancellingLegacyEvents(order, command -> {
            dispatched.add(command);
            return CompletableFuture.completedFuture(true);
        });
        HandlerList legacyHandlers = ac.grim.grimac.api.events.CommandExecuteEvent.getHandlerList();
        Listener listener = new Listener() {};
        try {
            assertListenerBitFollows(legacyHandlers, listener, ListenerKind.COMMAND_EXECUTE);

            CommandExecuteEvent.Channel channel = api.getEventBus().get(CommandExecuteEvent.class);
            channel.onCommandExecuteSupplier(
                    plugin,
                    (u, check, verbose, command, cancelled) -> {
                        order.add("early");
                        return command.equals("early-cancel");
                    },
                    -1,
                    false);
            channel.onCommandExecuteSupplier(
                    plugin,
                    (u, check, verbose, command, cancelled) -> {
                        order.add("late");
                        return cancelled;
                    },
                    1,
                    false);
            register(legacyHandlers, listener);
            readyUser();

            events.onMessage(session, new CommandExecute(1, 0, 6.0, "reach=3.4", "kick Steve"));
            assertEquals(List.of("early", "legacy"), order);
            assertEquals(List.of(new Result(1, false)), session.sent);

            order.clear();
            events.onMessage(session, new CommandExecute(2, 0, 6.0, "reach=3.4", "early-cancel"));
            assertEquals(List.of("early"), order);
            assertEquals(new Result(2, false), session.sent.get(1));
            assertEquals(List.of(), dispatched);
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }

    /** Events whose legacy Bukkit events record "legacy" in {@code order} and are cancelled by their listener. */
    private void useCancellingLegacyEvents(List<String> order, GrimApiEvents.ConsoleCommands console) {
        events = new GrimApiEvents(
                api,
                plugin,
                bridge,
                new LegacyEvents(event -> {
                    order.add("legacy");
                    ((Cancellable) event).setCancelled(true);
                }),
                () -> 1234L,
                mainThread,
                console);
        bridge.addHandler(events);
    }

    private void assertListenerBitFollows(HandlerList handlers, Listener listener, ListenerKind kind) {
        register(handlers, listener);
        assertTrue(ListenerKind.has(events.listenerBits(), kind));
        HandlerList.unregisterAll(listener);
        events.refreshListeners();
        assertFalse(ListenerKind.has(events.listenerBits(), kind));
    }

    private void register(HandlerList handlers, Listener listener) {
        handlers.register(new RegisteredListener(listener, (l, e) -> {}, EventPriority.NORMAL, null, false));
        events.refreshListeners();
    }

    @Test
    void commandExecuteLeavesTheCheckAtTheCommittedViolations() {
        CompanionUser user = readyUser();
        List<Double> seen = new ArrayList<>();
        api.getEventBus()
                .get(CommandExecuteEvent.class)
                .onCommandExecute(plugin, (u, check, verbose, command, cancelled) -> {
                    seen.add(check.getViolations());
                    return cancelled;
                });
        events.onMessage(session, new Flag(1, 0, 6.0, "", false));

        events.onMessage(session, new CommandExecute(4, 0, 5.0, "", "say hi"));

        assertEquals(List.of(5.0), seen);
        assertEquals(6.0, user.check(0).getViolations());
    }

    private static final class FakeMainThread implements GrimApiEvents.Later {
        final List<Runnable> delayed = new ArrayList<>();
        final List<Long> ticks = new ArrayList<>();
        boolean cancelled;

        @Override
        public Runnable later(Runnable task, long ticks) {
            delayed.add(task);
            this.ticks.add(ticks);
            return () -> cancelled = true;
        }
    }
}
