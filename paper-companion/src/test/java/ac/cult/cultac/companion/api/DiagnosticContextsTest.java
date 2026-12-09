package ac.cult.cultac.companion.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendContext;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.companion.FakeBridge;
import ac.cult.cultac.companion.FakeSession;
import ac.cult.cultac.companion.Stubs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class DiagnosticContextsTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private final FakeBridge bridge = new FakeBridge();
    private final List<Runnable> ticks = new ArrayList<>();
    private final DiagnosticContexts contexts = new DiagnosticContexts();

    private void tick() {
        List<Runnable> due = List.copyOf(ticks);
        ticks.clear();
        due.forEach(Runnable::run);
    }

    @Test
    void keysAndValuesAreValidatedAndSpacesBecomeDashes() {
        assertTrue(contexts.set(PLAYER, "scenario", "Flower Power"));
        assertTrue(contexts.set(PLAYER, "kit", "NoDebuff_1.8:v2+"));
        assertEquals(Map.of("scenario", "Flower-Power", "kit", "NoDebuff_1.8:v2+"), contexts.get(PLAYER));

        for (String key : new String[] {"Map", "1map", "-map", "map_name", "", "a-very-long-key-x", "ma p"}) {
            assertFalse(contexts.set(PLAYER, key, "x"), key);
        }
        assertFalse(contexts.set(PLAYER, null, "x"));
        assertTrue(contexts.set(PLAYER, "a-very-long-key", "x"));
        for (String value : new String[] {"", "a,b", "a=b", "é", "x".repeat(33), "tab\tbed"}) {
            assertFalse(contexts.set(PLAYER, "map", value), value);
        }
        assertTrue(contexts.set(PLAYER, "map", "x".repeat(32)));
        assertFalse(contexts.set(PLAYER, "Bad", null));
    }

    @Test
    void atMostSixKeysAndReplacingOrRemovingStillWorksAtTheCap() {
        for (int i = 0; i < BackendContext.MAX_ENTRIES; i++) assertTrue(contexts.set(PLAYER, "k" + i, "v"));
        assertFalse(contexts.set(PLAYER, "seventh", "v"));
        assertTrue(contexts.set(PLAYER, "k0", "changed"));
        assertTrue(contexts.set(PLAYER, "k1", null));
        assertTrue(contexts.set(PLAYER, "seventh", "v"));
        assertEquals(BackendContext.MAX_ENTRIES, contexts.get(PLAYER).size());
        assertTrue(contexts.set(PLAYER, "absent", null));
        contexts.clear(PLAYER);
        assertEquals(Map.of(), contexts.get(PLAYER));
    }

    @Test
    void changesWithinATickGoOutAsOneMessageAndOnlyWhenTheyChange() {
        contexts.attach(bridge, ticks::add);
        assertTrue(ServerCapability.has(bridge.capabilities, ServerCapability.BACKEND_CONTEXT));
        FakeSession session = bridge.open(PLAYER);

        contexts.set(PLAYER, "mode", "br-solo");
        contexts.set(PLAYER, "map", "highland");
        contexts.set(PLAYER, "map", "highland");
        assertEquals(1, ticks.size());
        tick();
        assertEquals(
                List.<BridgeMessage>of(new BackendContext(Map.of("map", "highland", "mode", "br-solo"))), session.sent);

        contexts.set(PLAYER, "map", "highland");
        assertTrue(ticks.isEmpty());
        contexts.clear(PLAYER);
        tick();
        assertEquals(new BackendContext(Map.of()), session.sent.getLast());
        assertEquals(2, session.sent.size());
    }

    @Test
    void aSessionThatOpensGetsTheContextSetBeforeItUnlessEmpty() {
        contexts.attach(bridge, ticks::add);
        contexts.set(PLAYER, "mode", "duels");
        tick();
        FakeSession session = bridge.open(PLAYER);
        bridge.handlers.forEach(handler -> handler.onOpened(session));
        assertEquals(List.<BridgeMessage>of(new BackendContext(Map.of("mode", "duels"))), session.sent);

        UUID other = UUID.randomUUID();
        FakeSession empty = bridge.open(other);
        bridge.handlers.forEach(handler -> handler.onOpened(empty));
        assertTrue(empty.sent.isEmpty());
    }

    @Test
    void aContextSetBeforeTheBridgeIsReadyIsDeliveredWholeOnceItIsAndOnEveryReopen() {
        contexts.attach(bridge, ticks::add);
        contexts.set(PLAYER, "mode", "br-solo");
        contexts.set(PLAYER, "map", "vanilla-hv");
        tick();
        contexts.set(PLAYER, "scenario", "flower-power+timber+backpacks");

        FakeSession first = bridge.open(PLAYER);
        bridge.handlers.forEach(handler -> handler.onOpened(first));
        tick();
        BackendContext whole = new BackendContext(
                Map.of("mode", "br-solo", "map", "vanilla-hv", "scenario", "flower-power+timber+backpacks"));
        assertEquals(whole, first.sent.getFirst());

        contexts.set(PLAYER, "map", "highland");
        tick();
        assertEquals(
                new BackendContext(
                        Map.of("mode", "br-solo", "map", "highland", "scenario", "flower-power+timber+backpacks")),
                first.sent.getLast());

        FakeSession reopened = bridge.open(PLAYER);
        bridge.handlers.forEach(handler -> handler.onOpened(reopened));
        assertEquals(List.<BridgeMessage>of(first.sent.getLast()), reopened.sent);
    }

    @Test
    void aPlayerNoLongerOnlineGetsNoContext() {
        UUID gone = UUID.randomUUID();
        Player player = Stubs.stub(Player.class, (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> gone;
            case "isOnline" -> false;
            default -> null;
        });
        assertFalse(DiagnosticContext.set(player, "mode", "civ"));
        assertEquals(Map.of(), DiagnosticContexts.INSTANCE.get(gone));
    }

    @Test
    void aPlayerWhoLeavesIsForgottenWithoutAMessage() {
        contexts.attach(bridge, ticks::add);
        FakeSession session = bridge.open(PLAYER);
        contexts.set(PLAYER, "mode", "civ");
        contexts.forget(PLAYER);
        tick();
        assertTrue(session.sent.isEmpty());
        assertEquals(Map.of(), contexts.get(PLAYER));
    }
}
