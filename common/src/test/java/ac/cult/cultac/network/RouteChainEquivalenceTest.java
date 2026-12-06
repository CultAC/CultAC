package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import java.lang.StackWalker.Option;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Routes call exactly what a loop over their handlers calls: same order, arguments, event state and failure. */
class RouteChainEquivalenceTest {
    private static final PacketHandlerScanner SCANNER =
            new PacketHandlerScanner(TestProtocolRuntime.create(ProtocolData.load(ProtocolVersion.V26_3)));
    private static final CultPlayer PLAYER = mock(CultPlayer.class);

    @Test
    void routesDoNotKeepTheirHandlerClassesAlive() throws Exception {
        byte[] bytes;
        try (var in = CollectableHandler.class.getResourceAsStream("CollectableHandler.class")) {
            bytes = in.readAllBytes();
        }
        var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
        var type = new WeakReference<Class<?>>(lookup.lookupClass());
        var handler = (PacketReceiveHandler<?>)
                lookup.lookupClass().getDeclaredConstructor().newInstance();
        var route = PacketReceiveRoute.of(new PacketReceiveHandler[] {handler});
        for (int i = 0; i < 3; i++) route.dispatch(null, null, null);
        lookup = null;
        handler = null;
        route = null;
        for (int i = 0; i < 50 && type.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(type.get());
    }

    /** A template that cannot be cloned leaves routes on the loop, with the same calls. */
    @Test
    void routesFallBackToTheLoopWhenATemplateIsUnavailable() throws Exception {
        var field = RouteChains.class.getDeclaredField("GATED_RECEIVE");
        field.setAccessible(true);
        Object segments = field.get(null);
        var available = segments.getClass().getDeclaredField("available");
        available.setAccessible(true);
        available.setBoolean(segments, false);
        try {
            var trace = new Trace();
            List<PacketReceiveHandler<Object>> handlers = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                int id = trace.next++;
                handlers.add(SCANNER.receiveHandlers(new Recorder(trace, id, null), null)
                        .getFirst()
                        .handler());
            }
            var route = PacketReceiveRoute.of(handlers.toArray(PacketReceiveHandler[]::new));
            var chain = PacketReceiveRoute.class.getDeclaredField("chain");
            chain.setAccessible(true);
            assertNull(chain.get(route));
            var packet = new ServerboundPong(3);
            assertEquals(
                    trace.run(false, event -> loop(handlers, event, PLAYER, packet), packet),
                    trace.run(false, event -> route.dispatch(event, PLAYER, packet), packet));
        } finally {
            available.setBoolean(segments, true);
        }
    }

    private static Throwable failure(Random random, int id) {
        return switch (random.nextInt(30)) {
            case 0 -> new Exception("checked " + id);
            case 1 -> new IllegalArgumentException("runtime " + id);
            case 2 -> new AssertionError("error " + id);
            default -> null;
        };
    }

    /** Nothing, or a change of state a later gate or handler reads. */
    private static Consumer<Object> action(Random random, Trace trace) {
        int flag = random.nextInt(trace.open.length);
        return switch (random.nextInt(6)) {
            case 0 -> event -> trace.open[flag] ^= true;
            case 1 -> event -> trace.open[flag] = false;
            case 2 -> RouteChainEquivalenceTest::flipCancelled;
            default -> null;
        };
    }

    private static void flipCancelled(Object event) {
        if (event instanceof PacketReceiveEvent<?> receive) receive.setCancelled(!receive.isCancelled());
        else ((PacketSendEvent<?>) event).setCancelled(!((PacketSendEvent<?>) event).isCancelled());
    }

    private static void receive(PacketRouteBuilder builder, PacketReceiveHandler<? super ServerboundPong> handler) {
        builder.receive(ServerboundPackets.PONG, PacketListenerPriority.NORMAL, handler);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void loop(
            List<? extends PacketReceiveHandler> handlers, PacketReceiveEvent event, CultPlayer p, Object packet) {
        for (PacketReceiveHandler handler : handlers) handler.handle(event, p, packet);
    }

    private static List<PacketReceiveHandler<Object>> receiveHandlers(
            Random random, Trace trace, int count, boolean throwing) {
        List<PacketReceiveHandler<Object>> handlers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = trace.next++;
            int kind = random.nextInt(throwing ? 12 : 9);
            handlers.add(
                    switch (kind) {
                        case 0 -> (event, player, packet) -> trace.call(id, event, player, packet);
                        case 1 ->
                            (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                event.setCancelled(true);
                            };
                        case 2 ->
                            (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                if (event.isCancelled()) event.setCancelled(false);
                            };
                        case 3 ->
                            (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                if (trace.publish != null) trace.publish.run();
                            };
                        case 4 -> scanned(new Recorder(trace, id, null));
                        case 5 -> (event, player, packet) -> trace.calls.add("five " + id);
                        case 6 -> (event, player, packet) -> trace.calls.add("six " + id + event.isCancelled());
                        case 7 -> (event, player, packet) -> trace.call(-id, event, player, packet);
                        case 8 ->
                            (event, player, packet) -> {
                                if (!event.isCancelled()) trace.call(id, event, player, packet);
                            };
                        case 9 -> {
                            var failure = new IllegalArgumentException("runtime " + id);
                            yield (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                throw failure;
                            };
                        }
                        case 10 -> {
                            var failure = new AssertionError("error " + id);
                            yield (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                throw failure;
                            };
                        }
                        default -> scanned(new Recorder(trace, id, new Exception("checked " + id)));
                    });
        }
        return handlers;
    }

    private static List<PacketSendHandler<Object>> sendHandlers(
            Random random, Trace trace, int count, boolean throwing) {
        List<PacketSendHandler<Object>> handlers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int id = trace.next++;
            int kind = random.nextInt(throwing ? 8 : 6);
            handlers.add(
                    switch (kind) {
                        case 0 -> (event, player, packet) -> trace.call(id, event, player, packet);
                        case 1 ->
                            (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                event.setCancelled(true);
                            };
                        case 2 ->
                            (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                if (event.isCancelled()) event.setCancelled(false);
                            };
                        case 3 -> scannedSend(new Recorder(trace, id, null));
                        case 4 -> (event, player, packet) -> trace.calls.add("four " + id + event.isCancelled());
                        case 5 -> (event, player, packet) -> trace.call(-id, event, player, packet);
                        case 6 -> {
                            var failure = new IllegalStateException("runtime " + id);
                            yield (event, player, packet) -> {
                                trace.call(id, event, player, packet);
                                throw failure;
                            };
                        }
                        default -> scannedSend(new Recorder(trace, id, new Exception("checked " + id)));
                    });
        }
        return handlers;
    }

    private static PacketReceiveHandler<Object> scanned(Recorder recorder) {
        return SCANNER.receiveHandlers(recorder).getFirst().handler();
    }

    private static PacketSendHandler<Object> scannedSend(Recorder recorder) {
        return SCANNER.sendHandlers(recorder).getFirst().handler();
    }

    record Outcome(List<String> calls, boolean cancelled, String failure) {}

    static final class Trace {
        final List<String> calls = new ArrayList<>();
        int next;
        Object expectedPacket;
        Runnable publish;
        /** What the gates read; reset to {@link #initial} before every run. */
        final boolean[] open = new boolean[4];

        final boolean[] initial = new boolean[4];

        void call(int id, Object event, CultPlayer player, Object packet) {
            boolean cancelled = event instanceof PacketReceiveEvent<?> receive
                    ? receive.isCancelled()
                    : ((PacketSendEvent<?>) event).isCancelled();
            calls.add(id
                    + (cancelled ? " c" : " -")
                    + (player == PLAYER ? " p" : player == null ? " n" : " ?")
                    + (packet == expectedPacket ? "" : " wrong packet"));
        }

        Outcome run(boolean cancelled, Consumer<PacketReceiveEvent<ServerboundPong>> path, ServerboundPong packet) {
            var event = new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.PONG, packet);
            event.setCancelled(cancelled);
            return outcome(() -> path.accept(event), event::isCancelled, packet);
        }

        private Outcome outcome(Runnable path, BooleanSupplier cancelled, Object packet) {
            calls.clear();
            System.arraycopy(initial, 0, open, 0, open.length);
            expectedPacket = packet;
            String failure = null;
            try {
                path.run();
            } catch (Throwable thrown) {
                failure = thrown.getClass().getName() + ": " + thrown.getMessage() + " @"
                        + System.identityHashCode(thrown.getCause() == null ? thrown : thrown.getCause());
            }
            return new Outcome(List.copyOf(calls), cancelled.getAsBoolean(), failure);
        }
    }

    static final class Recorder {
        private final Trace trace;
        private final int id;
        private final Throwable failure;
        private final Consumer<Object> action;

        Recorder(Trace trace, int id, Throwable failure) {
            this(trace, id, failure, null);
        }

        Recorder(Trace trace, int id, Throwable failure, Consumer<Object> action) {
            this.trace = trace;
            this.id = id;
            this.failure = failure;
            this.action = action;
        }

        @CultPacketHandler
        void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet)
                throws Throwable {
            trace.call(id, event, player, packet);
            if (action != null) action.accept(event);
            if (failure != null) throw failure;
        }

        @CultPacketHandler
        void ping(PacketSendEvent<ClientboundPing> event, CultPlayer player, ClientboundPing packet) throws Throwable {
            trace.call(id, event, player, packet);
            if (action != null) action.accept(event);
            if (failure != null) throw failure;
        }
    }

    /** Records the frames between itself and the route that dispatched it. */
    static final class DepthProbe {
        private final List<List<String>> frames;

        DepthProbe(List<List<String>> frames) {
            this.frames = frames;
        }

        @CultPacketHandler
        void pong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet) {
            frames.add(framesBelowTheRoute());
        }
    }

    /** Class and method of every frame from the caller's down to, not including, the route's dispatch. */
    private static List<String> framesBelowTheRoute() {
        return StackWalker.getInstance(Option.SHOW_HIDDEN_FRAMES)
                .walk(stream -> stream.skip(1)
                        .takeWhile(frame -> !frame.getClassName().equals(PacketReceiveRoute.class.getName()))
                        .map(frame ->
                                frame.getClassName().replaceAll("/0x\\p{XDigit}+", "") + "." + frame.getMethodName())
                        .toList());
    }
}

/** Defined as a hidden class by its test, so nothing but its instances keeps it loaded. */
final class CollectableHandler implements PacketReceiveHandler<Object> {
    @Override
    public void handle(PacketReceiveEvent event, CultPlayer player, Object packet) {}
}
