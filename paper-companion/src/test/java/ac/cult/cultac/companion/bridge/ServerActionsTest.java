package ac.cult.cultac.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ClearActiveItem;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CloseInventory;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ConsoleExec;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerState;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerStateResult;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.BridgeMessage.SetGameMode;
import ac.cult.cultac.companion.Stubs;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ServerActionsTest {
    private static final UUID NETHER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final String SHIELD = "minecraft:shield";

    private final World nether = world();

    @Test
    void playerStateCarriesTheGameModeAndTheLocationWithItsWorld() {
        Location location = new Location(nether, 12.5, 70, -3.25, 45f, -10f);

        assertEquals(
                new PlayerStateResult(4, 3, NETHER_ID, 12.5, 70, -3.25, 45f, -10f),
                ServerActions.state(4, GameMode.SPECTATOR, location));
        assertEquals(1, ServerActions.state(5, GameMode.CREATIVE, location).gameMode());
    }

    @Test
    void clearAndCloseRunInPacketOrder() {
        QueueEndpoint endpoint = new QueueEndpoint(true);
        List<String> calls = new ArrayList<>();
        BridgeSession session = session(endpoint, calls);

        actions().onMessage(session, new ClearActiveItem(ClearActiveItem.OFF_HAND, SHIELD));
        actions().onMessage(session, new CloseInventory());
        actions().onMessage(session, new ClearActiveItem(ClearActiveItem.OFF_HAND, SHIELD));

        assertEquals(3, endpoint.queued.size());
        assertEquals(List.of(), calls);
        endpoint.queued.forEach(Runnable::run);
        assertEquals(List.of("isHandRaised", "closeInventory", "isHandRaised"), calls);
    }

    @Test
    void clearIsDroppedWhenTheConnectionCannotQueueIt() {
        QueueEndpoint endpoint = new QueueEndpoint(false);
        List<String> calls = new ArrayList<>();

        actions().onMessage(session(endpoint, calls), new ClearActiveItem(ClearActiveItem.OFF_HAND, SHIELD));

        assertEquals(List.of(), endpoint.queued);
        assertEquals(List.of(), calls);
    }

    @Test
    void clearMatchesOnlyAUseOfTheSameTypeInTheSameHand() {
        var offhandShield = new ClearActiveItem(ClearActiveItem.OFF_HAND, SHIELD);
        var mainBread = new ClearActiveItem(ClearActiveItem.MAIN_HAND, "minecraft:bread");

        assertTrue(ServerActions.matches(offhandShield, EquipmentSlot.OFF_HAND, SHIELD));
        assertTrue(ServerActions.matches(mainBread, EquipmentSlot.HAND, "minecraft:bread"));
        assertFalse(ServerActions.matches(offhandShield, EquipmentSlot.HAND, SHIELD));
        assertFalse(ServerActions.matches(offhandShield, EquipmentSlot.OFF_HAND, "minecraft:bread"));
        assertFalse(ServerActions.matches(offhandShield, null, null));
        assertFalse(ServerActions.matches(offhandShield, EquipmentSlot.OFF_HAND, null));
        assertFalse(ServerActions.matches(new ClearActiveItem(7, SHIELD), EquipmentSlot.OFF_HAND, SHIELD));
    }

    @Test
    void anUnqueuedCloseAndAGameModeRunOnThePlayersThread() {
        RecordingScheduler scheduler = new RecordingScheduler();
        QueueEndpoint endpoint = new QueueEndpoint(false);
        List<String> calls = new ArrayList<>();
        BridgeSession session = session(endpoint, calls);

        actions(scheduler).onMessage(session, new CloseInventory());
        actions(scheduler).onMessage(session, new SetGameMode(SetGameMode.CREATIVE));

        assertEquals(List.of(), scheduler.global);
        assertEquals(2, scheduler.player.size());
        assertTrue(scheduler.player.stream().allMatch(task -> task.player == session.player()));
        scheduler.player.forEach(task -> task.task.run());
        assertEquals(List.of("closeInventory", "setGameMode"), calls);
    }

    @Test
    void consoleCommandsRunOnTheGlobalRegion() {
        RecordingScheduler scheduler = new RecordingScheduler();
        BridgeSession session = session(new QueueEndpoint(false), new ArrayList<>());

        actions(scheduler).onMessage(session, new ConsoleExec(9, "say hi"));

        assertEquals(1, scheduler.global.size());
        assertEquals(List.of(), scheduler.player);
    }

    @Test
    void aConsoleCommandThatThrewIsNotRefused() {
        RecordingScheduler scheduler = new RecordingScheduler();
        QueueEndpoint endpoint = new QueueEndpoint(false);

        actions(scheduler).onMessage(session(endpoint, new ArrayList<>()), new ConsoleExec(9, "say hi"));
        scheduler.global.getFirst().run();

        assertEquals(List.of(), endpoint.sent, "without a server the dispatch throws");
    }

    @Test
    void aRequestFailsWhenItsPlayerIsGoneOrRemovedBeforeItRuns() {
        RecordingScheduler scheduler = new RecordingScheduler();
        QueueEndpoint endpoint = new QueueEndpoint(false);
        BridgeSession session = session(endpoint, new ArrayList<>());

        actions(scheduler).onMessage(session, new PlayerState(3));
        assertEquals(1, scheduler.player.size());
        Runnable retired = scheduler.player.getFirst().retired;
        assertNotNull(retired);
        retired.run();
        assertEquals(List.of(new Result(3, false)), endpoint.sent);

        session.player = null;
        actions(scheduler).onMessage(session, new PlayerState(4));
        assertEquals(1, scheduler.player.size());
        assertEquals(List.of(new Result(3, false), new Result(4, false)), endpoint.sent);
    }

    private static ServerActions actions() {
        return actions(null);
    }

    private static ServerActions actions(@Nullable BridgeScheduler scheduler) {
        return new ServerActions(
                scheduler, new BridgeService(new byte[] {1}, null, Logger.getLogger("actions-test"), false));
    }

    private static BridgeSession session(BridgeEndpoint endpoint, List<String> calls) {
        BridgeSession session = new BridgeSession(endpoint, UUID.randomUUID(), new byte[0], new byte[0]);
        session.state = BridgeSession.READY;
        session.player = player(calls);
        return session;
    }

    private static Player player(List<String> calls) {
        return Stubs.stub(Player.class, (proxy, method, args) -> switch (method.getName()) {
            case "isOnline" -> true;
            case "isHandRaised" -> {
                calls.add(method.getName());
                yield false;
            }
            case "clearActiveItem", "closeInventory", "setGameMode" -> {
                calls.add(method.getName());
                yield null;
            }
            default -> null;
        });
    }

    private record PlayerTask(
            Player player, Runnable task, @Nullable Runnable retired, long delayTicks) {}

    private static final class RecordingScheduler implements BridgeScheduler {
        private final List<Runnable> global = new ArrayList<>();
        private final List<PlayerTask> player = new ArrayList<>();

        @Override
        public void global(Runnable task) {
            global.add(task);
        }

        @Override
        public void player(Player player, Runnable task, @Nullable Runnable retired, long delayTicks) {
            this.player.add(new PlayerTask(player, task, retired, delayTicks));
        }

        @Override
        public void region(Location location, Runnable task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Runnable repeat(Runnable task, long delayTicks, long periodTicks) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class QueueEndpoint extends BridgeEndpoint {
        private final List<Runnable> queued = new ArrayList<>();
        private final List<BridgeMessage> sent = new ArrayList<>();
        private final boolean accepts;

        QueueEndpoint(boolean accepts) {
            this.accepts = accepts;
        }

        @Override
        @Nullable
        UUID playerId() {
            return null;
        }

        @Override
        void send(BridgeMessage message) {
            sent.add(message);
        }

        @Override
        void execute(Runnable task) {
            task.run();
        }

        @Override
        boolean runInPacketOrder(Runnable task) {
            return accepts && queued.add(task);
        }
    }

    private static World world() {
        return Stubs.stub(World.class, (proxy, method, args) -> switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "getUID" -> NETHER_ID;
            default -> null;
        });
    }
}
