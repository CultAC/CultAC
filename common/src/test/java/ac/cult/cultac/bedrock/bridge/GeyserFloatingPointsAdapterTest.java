package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.DefaultThreadFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket;
import org.geysermc.geyser.session.DownstreamSession;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.UpstreamSession;
import org.geysermc.mcprotocollib.network.ClientSession;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.DisconnectingEvent;
import org.geysermc.mcprotocollib.network.event.session.PacketSendingEvent;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.event.session.SessionListener;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class GeyserFloatingPointsAdapterTest {
    private final EventLoop tickLoop = new DefaultEventLoop(new DefaultThreadFactory("tick", true));
    private final EventLoop channelLoop = new DefaultEventLoop(new DefaultThreadFactory("channel", true));
    private final List<BedrockPacket> written = new CopyOnWriteArrayList<>();
    private final List<SessionListener> listeners = new CopyOnWriteArrayList<>();
    private final Packet packet = mock(Packet.class);

    private volatile Consumer<Packet> translator;
    private GeyserSession session;
    private ClientSession downstream;
    private GeyserFloatingPointsAdapter adapter;

    @Before
    public void attach() throws Exception {
        session = mock(GeyserSession.class, CALLS_REAL_METHODS);
        doReturn(tickLoop).when(session).getTickEventLoop();
        doAnswer(call -> {
                    tickLoop.execute(call.getArgument(0));
                    return null;
                })
                .when(session)
                .ensureInEventLoop(any());
        set("queuedImmediatelyPackets", new ArrayList<BedrockPacket>());

        var bedrock = mock(BedrockServerSession.class, RETURNS_DEEP_STUBS);
        when(bedrock.getPeer().isConnected()).thenReturn(true);
        doAnswer(call -> written.add(call.getArgument(0))).when(bedrock).sendPacket(any());
        var user = new User(session);
        set("upstream", new Upstream(bedrock, user));

        downstream = mock(ClientSession.class);
        when(downstream.getListeners()).thenReturn(listeners);
        doAnswer(call -> listeners.add(call.getArgument(0))).when(downstream).addListener(any());
        doAnswer(call -> listeners.remove(call.<SessionListener>getArgument(0)))
                .when(downstream)
                .removeListener(any());
        listeners.add(new Adapter(user, List.of(new SessionAdapter() {
            @Override
            public void packetReceived(Session session, Packet packet) {
                translator.accept(packet);
            }
        })));
        set("downstream", new DownstreamSession(downstream));

        adapter = new GeyserFloatingPointsAdapter(session, new GfpReflection(new ClassLoader() {
            @Override
            public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "oxy.geyser.fp.session.GeyserFPUser" -> User.class;
                    case "oxy.geyser.fp.network.wrapper.UpstreamHandlerWrapper" -> Upstream.class;
                    case "oxy.geyser.fp.network.wrapper.GeyserFPAdapterWrapper" -> Adapter.class;
                    default -> super.loadClass(name);
                };
            }
        }));
    }

    @After
    public void stop() {
        tickLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        channelLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS);
    }

    /** ScoreboardUpdater renders a display slot under the slot's lock, and score translators take that lock too. */
    @Test(timeout = 20_000L)
    public void scoreboardThreadSendsWhileATranslatorWaitsForItsDisplay() throws Exception {
        var display = new Object();
        var rendering = new CountDownLatch(1);
        var translating = new CountDownLatch(1);
        var translated = new CompletableFuture<Void>();
        var own = new RemoveEntityPacket();
        var first = new SetEntityDataPacket();
        var second = new SetEntityDataPacket();
        translator = ignored -> {
            session.getUpstream().sendPacket(own);
            translating.countDown();
            await(rendering);
            synchronized (display) {
                translated.complete(null);
            }
        };
        var scoreboard = new Thread(() -> {
            synchronized (display) {
                rendering.countDown();
                await(translating);
                session.getUpstream().sendPacket(first);
                session.getUpstream().sendPacket(second);
            }
        });
        scoreboard.setDaemon(true);
        scoreboard.start();
        await(rendering);
        receive();

        translated.get(10, TimeUnit.SECONDS);
        scoreboard.join();
        settle(tickLoop);

        assertEquals(3, written.size());
        assertTrue(written.get(0) == own && written.get(1) == first && written.get(2) == second);
        assertNotNull(adapter.takeEmission(own).operation());
        for (var packet : List.of(first, second)) {
            var emission = adapter.takeEmission(packet);
            assertEquals(BedrockCoordinateFrame.IDENTITY, emission.frame());
            assertNull(emission.operation());
        }
    }

    /** NetworkSession#disconnect announces itself, then waits for the channel's event loop. */
    @Test(timeout = 20_000L)
    public void translatorDisconnectsWhileThePlayerSends() throws Exception {
        var disconnected = new CompletableFuture<Void>();
        var sending = new PacketSendingEvent(downstream, packet);
        translator = ignored -> {
            channelLoop.execute(() -> listeners.forEach(listener -> listener.packetSending(sending)));
            var event = new DisconnectingEvent(downstream, Component.empty(), null);
            listeners.forEach(listener -> listener.disconnecting(event));
            settle(channelLoop);
            disconnected.complete(null);
        };
        receive();

        disconnected.get(10, TimeUnit.SECONDS);
        assertTrue(sending.isCancelled());
    }

    private void receive() {
        listeners.forEach(listener -> listener.packetReceived(downstream, packet));
    }

    private void set(String field, Object value) throws ReflectiveOperationException {
        var target = GeyserSession.class.getDeclaredField(field);
        target.setAccessible(true);
        target.set(session, value);
    }

    private static void settle(EventLoop loop) {
        loop.submit(() -> {}).syncUninterruptibly();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    static final class User {
        private final GeyserSession session;

        User(GeyserSession session) {
            this.session = session;
        }

        public GeyserSession session() {
            return session;
        }

        public Vector3i offset() {
            return Vector3i.ZERO;
        }
    }

    static final class Upstream extends UpstreamSession {
        final User user;

        Upstream(BedrockServerSession session, User user) {
            super(session);
            this.user = user;
        }
    }

    static final class Adapter extends SessionAdapter {
        final User user;
        final List<SessionListener> listeners;

        public Adapter(User user, List<SessionListener> listeners) {
            this.user = user;
            this.listeners = listeners;
        }

        @Override
        public void packetReceived(Session session, Packet packet) {
            listeners.forEach(listener -> listener.packetReceived(session, packet));
        }

        @Override
        public void packetSending(PacketSendingEvent event) {
            listeners.forEach(listener -> listener.packetSending(event));
        }
    }
}
