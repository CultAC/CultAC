package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.routing.NetSettings;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.network.routing.NetworkService;
import ac.cult.cultac.network.routing.TestNetworks;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.netty.CultDecoder;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.api.HostContext;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A player whose {@code toggle} turns off keeps an open connection with no CultAC player, decoder or encoder, only a
 * {@link DormantWatch} that swallows the pongs of the pings CultAC wrote before; the setting for the backend server
 * they switch to decides at each reconfiguration acknowledgement whether they stay dormant or are checked again.
 */
class DormantDetachTest {
    private static final int BACKEND_PONG = 42;
    private static final byte[] MARK_KEY = "a network secret of some length".getBytes(StandardCharsets.UTF_8);

    private final AtomicLong at = new AtomicLong(10);
    private final List<Client> clients = new ArrayList<>();
    private final List<CultConnection> joins = new ArrayList<>();
    private RecordConsumerServices services;
    private NetworkService network;
    private TestPlatform platform;
    private @Nullable CultNetworkManager manager;

    @BeforeEach
    void start() throws Exception {
        services = new RecordConsumerServices();
        network = new TestNetworks()
                .service("p3")
                .platform(new TestNetworks.Players().proxy(null).backends("BRG_1", "lobby"))
                .start();
        TestNetworks.install(network);
        platform = new TestPlatform();
        DormancyController.platform(platform);
    }

    @AfterEach
    void stop() throws Exception {
        try {
            for (CultConnection joined : joins) {
                if (joined.user() != null)
                    CultAPI.INSTANCE.getPlayerDataManager().onDisconnect(joined.user());
                ((EmbeddedChannel) joined.channel()).finishAndReleaseAll();
            }
            for (Client client : clients) client.close();
        } finally {
            DormancyController.platform(null);
            NetworkModule.stop();
            services.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void detachingLeavesOnlyAWatchThatSwallowsExactlyThePongsOfPingsWrittenBefore(boolean pongCancellingDisabled)
            throws Exception {
        try (var ignored = disablePongCancelling(pongCancellingDisabled)) {
            Client c = new Client("lobby");
            int[] inFlight = {c.ownPing(), c.ownPing(), c.ownPing()};

            toggle("all", NetSettings.OFF);
            settle();

            assertNull(c.f.user.getCultPlayer());
            assertNull(CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel), "the connection is released");
            List<String> names = c.f.channel.pipeline().names();
            assertEquals(
                    List.of(DormantWatch.NAME),
                    names.stream().filter(name -> name.startsWith("cult-")).toList(),
                    "CultAC handlers left: " + names);
            assertEquals(names.indexOf(DormantWatch.NAME) + 1, names.indexOf("decoder"));
            DormantWatch watch = c.watch();
            assertTrue(watch.play());
            assertArrayEquals(sorted(inFlight), sorted(watch.retired()));

            for (int id : inFlight)
                assertEquals(pongCancellingDisabled, c.answer(id), "pong " + id + " for a ping CultAC wrote");
            assertTrue(c.answer(inFlight[0]), "a second pong for one id is the backend's");
            assertTrue(c.answer(BACKEND_PONG), "a backend pong is forwarded");
        }
    }

    @Test
    void anAcknowledgementWhereThePlayerIsCheckedAttachesThemBeforeItIsForwarded() throws Exception {
        Client c = new Client("lobby");
        c.f.connection.loginNotified = true;
        c.f.player.checkManager.getCheck(ClientBrand.class).restore("fabric");
        toggle("all", NetSettings.OFF);
        settle();
        toggle("all", NetSettings.ON);
        settle();
        assertTrue(platform.resumed.isEmpty(), "a dormant player is checked again only at a reconfiguration");
        List<Integer> resumedWhenForwarded = new ArrayList<>();
        c.f.channel.pipeline().addAfter("decoder", "native", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object message) {
                resumedWhenForwarded.add(platform.resumed.size());
                ctx.fireChannelRead(message);
            }
        });

        assertTrue(c.acknowledge());

        assertEquals(List.of(1), resumedWhenForwarded, "the player is attached before the acknowledgement passes");
        CultConnection next = platform.resumed.getFirst();
        assertSame(next, CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel));
        assertNull(c.f.channel.pipeline().get(DormantWatch.NAME));
        assertNotSame(c.f.player, next.player());
        assertEquals("fabric", next.player().getBrand());
        assertEquals(c.f.user.getConnectionId(), next.user().getConnectionId());
        assertEquals(List.of(), platform.probe.seen, "the new decoder never saw the acknowledgement");

        assertTrue(c.finish());
        assertEquals(1, platform.probe.seen.size());
        assertEquals(ConnectionPhase.PLAY, next.phase(PacketDirection.SERVERBOUND));
    }

    @Test
    void anAcknowledgementWhileDormantKeepsTheWatchUntilConfigurationFinishes() throws Exception {
        Client c = new Client("lobby");
        toggle("all", NetSettings.OFF);
        settle();
        DormantWatch watch = c.watch();

        assertTrue(c.acknowledge());

        assertSame(watch, c.f.channel.pipeline().get(DormantWatch.NAME));
        assertFalse(watch.play());
        assertTrue(platform.resumed.isEmpty());
        assertTrue(c.answer(ConnectionPhase.CONFIGURATION, BACKEND_PONG));
        assertTrue(c.finish());
        assertTrue(watch.play());
        assertTrue(c.answer(BACKEND_PONG));
    }

    @Test
    void aDormantConnectionIsHandedToANewerGenerationAtItsAcknowledgement() throws Exception {
        Client c = new Client("lobby");
        c.f.connection.loginNotified = true;
        toggle("all", NetSettings.OFF);
        settle();
        DormantWatch older = c.watch();
        Probe probe = new Probe();
        DormantWatch[] newer = new DormantWatch[1];
        DormantWatch.Hooks adopting = new DormantWatch.Hooks() {
            @Override
            public boolean acknowledged(DormantWatch watch) {
                return fail("the newer generation's watch saw the acknowledgement");
            }

            @Override
            public void closed(DormantWatch watch) {}
        };
        HostContext host = mock(HostContext.class);
        when(host.platform()).thenReturn("velocity");
        when(host.handoff(eq(c.f.channel), any())).thenAnswer(invocation -> {
            // The host copies the released state between engine class loaders.
            Map<String, Object> state = new HashMap<>(Map.copyOf(older.release()));
            assertEquals(true, state.remove(DormantWatch.DORMANT));
            int[] retired = assertInstanceOf(int[].class, state.remove(DormantWatch.RETIRED));
            newer[0] = new DormantWatch(
                    c.f.channel, ProtocolVersion.MODEL, c.id, null, null, state, retired, false, adopting);
            c.f.channel.pipeline().addBefore("decoder", DormantWatch.NAME, newer[0]);
            c.f.channel.pipeline().addBefore("decoder", "probe", probe);
            return true;
        });
        Field context = RuntimeEnvironment.class.getDeclaredField("context");
        context.setAccessible(true);
        Object previous = context.get(null);
        context.set(null, host);
        try {
            assertTrue(c.acknowledge());
        } finally {
            context.set(null, previous);
        }

        assertSame(newer[0], c.f.channel.pipeline().get(DormantWatch.NAME));
        assertNull(c.f.channel.pipeline().context(older));
        assertTrue(platform.resumed.isEmpty());
        assertEquals(List.of(), probe.seen, "the newer generation never saw the acknowledgement");
        assertTrue(newer[0].loginNotified());
        assertEquals(c.f.user.getConnectionId().toString(), newer[0].state().get("connection-id"));
        assertTrue(c.finish());
        assertTrue(newer[0].play());
    }

    @Test
    void aBackendScopedToggleDetachesThePlayersOnThatBackendAndTheSwitchDecides() throws Exception {
        Client onBrg = new Client("BRG_1");
        Client inLobby = new Client("lobby");
        toggle("BRG_1", NetSettings.OFF);
        settle();

        onBrg.watch();
        assertSame(inLobby.f.player, inLobby.f.user.getCultPlayer(), "a player on another backend stays checked");
        assertEquals(List.of(onBrg.id), platform.detached);
        assertEquals(1, DormancyController.dormantPlayers(List.of("brg_1")));
        assertEquals(0, DormancyController.dormantPlayers(List.of("lobby")));

        platform.targets.put(inLobby.id, "BRG_1");
        assertTrue(inLobby.acknowledge());
        assertNull(inLobby.f.user.getCultPlayer(), "switching into the dormant backend detaches at the switch");
        assertNull(inLobby.f.channel.pipeline().get(CultDecoder.NAME));
        assertFalse(inLobby.watch().play());

        platform.targets.put(onBrg.id, "lobby");
        assertTrue(onBrg.acknowledge());
        assertEquals(1, platform.resumed.size(), "switching out of the dormant backend checks the player again");
        assertSame(
                platform.resumed.getFirst(),
                CultAPI.INSTANCE.getNetworkManager().connection(onBrg.f.channel));
    }

    @Test
    void aPlayerIsCheckedUntilTheirServerIsKnownAndThenFollowsItsRecord() throws Exception {
        toggle("all", NetSettings.OFF);
        toggle("lobby", NetSettings.ON);
        assertTrue(DormancyController.dormant("BRG_1"));
        assertFalse(DormancyController.dormant("lobby"), "the backend's record decides over the instance's");
        assertFalse(DormancyController.dormant(null), "a player whose server is not known yet is checked");

        Client joining = new Client(null);
        settle();
        assertSame(joining.f.player, joining.f.user.getCultPlayer());

        platform.backends.put(joining.id, "BRG_1");
        settle();
        assertNull(joining.f.user.getCultPlayer(), "a player goes dormant once their server is known to be off");
        assertTrue(joining.watch().play());

        toggle("proxies", NetSettings.OFF);
        assertTrue(DormancyController.dormant(null), "a newer record for the whole instance decides for every server");
    }

    @Test
    void aJoinWhileTheWholeInstanceIsOffGetsNoCultPlayer() throws Exception {
        Client online = new Client(null);
        toggle("all", NetSettings.OFF);

        assertTrue(DormancyController.dormant(null), "a Java join with no server in flight gets only a watch");
        CultConnection bedrock = join(true);
        assertNotNull(bedrock.user());
        assertNull(bedrock.user().getCultPlayer(), "a Bedrock join keeps CultAC's handlers and gets no CultAC player");
        assertNotNull(bedrock.channel().pipeline().get(CultDecoder.NAME));
        settle();
        assertNull(online.f.user.getCultPlayer(), "a player whose server is not known follows the instance");
        assertEquals(2, DormancyController.dormantPlayers(null));
    }

    @Test
    void aJoinMarkedDormantIsCheckedWhenTheToggleTurnsOnBeforeItsLoginCompletes() throws Exception {
        new Client("lobby");
        toggle("all", NetSettings.OFF);
        CultConnection opening = opening(true);
        CultConnection configuring = join(true);
        CultConnection loggedIn = join(true);
        loggedIn.loginNotified = true;
        assertNull(configuring.user().getCultPlayer());

        toggle("all", NetSettings.ON);
        opening.prepare();
        assertNotNull(opening.user().getCultPlayer(), "a join's player is decided again when it is created");
        settle();
        assertNotNull(configuring.user().getCultPlayer(), "the toggle turning on checks a join before its login");
        assertNull(configuring.dormant());
        assertNull(loggedIn.user().getCultPlayer(), "a join that completed its login is checked when it joins again");
        assertEquals(1, DormancyController.dormantPlayers(null));
    }

    @Test
    void aSessionItsGeyserExtensionMarksIsDetachedAndNeverAttachedAgain() throws Exception {
        Client c = new Client("lobby");
        c.f.connection.loginNotified = true;
        List<CultConnection> told = new ArrayList<>();
        UpstreamInspection.onInspected(told::add);
        try {
            assertFalse(mark(c, MARK_KEY, false).isCancelled(), "a proxy leaves the mark to the server behind it");

            assertTrue(c.f.connection.inspectedUpstream());
            assertNull(c.f.user.getCultPlayer(), "the player is gone as the mark is read");
            assertEquals(List.of(c.id), platform.detached);
            assertEquals(List.of(c.f.connection), told);
            assertNotNull(c.f.channel.pipeline().get(CultDecoder.NAME), "the swap is a task of its own");
            c.f.channel.runPendingTasks();
            DormantWatch watch = c.watch();
            assertNull(c.f.channel.pipeline().get(CultDecoder.NAME));
            assertTrue(DormancyController.inspectedUpstream(watch.state()));

            assertFalse(DormancyController.dormant("lobby"), "the toggle alone would check this player");
            assertTrue(c.acknowledge());
            assertTrue(c.finish());
            assertTrue(platform.resumed.isEmpty(), "a marked connection is not attached at an acknowledgement");
            assertSame(watch, c.watch());
        } finally {
            UpstreamInspection.onInspected(null);
        }
    }

    @Test
    void aMarkedSessionThatKeepsItsHandlersStaysWithoutAPlayer() throws Exception {
        platform.swaps = false;
        Client c = new Client("lobby");
        c.f.connection.loginNotified = true;

        assertTrue(mark(c, MARK_KEY, true).isCancelled(), "a server consumes the mark");
        c.f.channel.runPendingTasks();

        assertNull(c.f.user.getCultPlayer());
        assertNotNull(c.f.channel.pipeline().get(CultDecoder.NAME));
        assertTrue(DormancyController.inspectedUpstream(c.f.connection.dormant()));
        mark(c, MARK_KEY, true);
        assertEquals(List.of(c.id), platform.detached, "a second mark changes nothing");
        assertTrue(c.acknowledge());
        assertTrue(platform.resumed.isEmpty());
        assertNull(c.f.user.getCultPlayer());
    }

    @Test
    void aMarkedSessionWhoseSwapWaitedForAnAcknowledgementIsNotAttachedThere() throws Exception {
        Client c = new Client("lobby");
        c.f.connection.loginNotified = true;
        platform.refusedWatches = Integer.MAX_VALUE;
        try (var ignored = RecordReceiveFixture.failOpen(false)) {
            mark(c, MARK_KEY, false);
            c.f.channel.runPendingTasks();
            assertNotNull(c.f.channel.pipeline().get(CultDecoder.NAME), "the swap has not succeeded yet");

            platform.refusedWatches = 0;
            assertTrue(c.acknowledge());
        }
        assertTrue(platform.resumed.isEmpty(), "the acknowledgement swaps a marked connection and attaches nothing");
        assertTrue(c.f.channel.isActive());
        assertTrue(DormancyController.inspectedUpstream(c.watch().state()));
    }

    @Test
    void aMarkUnderAnotherSecretOrNoneKeepsThePlayerInspected() throws Exception {
        Client c = new Client("lobby");
        byte[] other = "some other secret, also long".getBytes(StandardCharsets.UTF_8);
        byte[] token = UpstreamInspection.configurationToken(other, System.currentTimeMillis());

        assertTrue(received(c, token, MARK_KEY, true).isCancelled(), "a server consumes an invalid mark too");
        assertFalse(received(c, token, null, false).isCancelled());

        c.f.channel.runPendingTasks();
        assertFalse(c.f.connection.inspectedUpstream());
        assertNotNull(c.f.user.getCultPlayer());
        assertNull(c.f.connection.dormant());
        assertTrue(platform.detached.isEmpty());
    }

    @Test
    void aJoinMarkedDormantThatItsExtensionMarksNeverWakes() throws Exception {
        new Client("lobby");
        toggle("all", NetSettings.OFF);
        CultConnection configuring = join(true);
        var event = new PacketReceiveEvent<>(
                configuring.user(),
                ConnectionPhase.CONFIGURATION,
                ServerboundPackets.CUSTOM_PAYLOAD,
                new ServerboundCustomPayload(
                        UpstreamInspection.CHANNEL,
                        UpstreamInspection.configurationToken(MARK_KEY, System.currentTimeMillis())));
        UpstreamInspection.received(event, event.getPacket(), MARK_KEY, true, System.currentTimeMillis());
        assertTrue(configuring.inspectedUpstream());

        toggle("all", NetSettings.ON);
        assertFalse(DormancyController.wake(configuring), "a marked join is not checked when its player is created");
        settle();
        assertNull(configuring.user().getCultPlayer(), "the toggle turning on does not check a marked join");
        assertTrue(DormancyController.inspectedUpstream(configuring.dormant()));
    }

    @Test
    void aPayloadOnTheMarkChannelNeverReachesTheServer() throws Exception {
        Client c = new Client("lobby");
        ByteBuf frame = Unpooled.buffer();
        Wire.writeVarInt(
                frame,
                c.f.data
                        .packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                        .id("minecraft:custom_payload"));
        Wire.writeString(frame, UpstreamInspection.CHANNEL, 32767);
        frame.writeBytes(UpstreamInspection.configurationToken(MARK_KEY, System.currentTimeMillis()));

        c.f.channel.writeInbound(frame);

        assertNull(c.f.channel.readInbound(), "consumed");
        assertNotNull(c.f.user.getCultPlayer(), "no network.secret is set here, so the mark is not valid");
    }

    @Test
    void aSwapThatFailsKeepsTheHandlersAndIsRetriedUntilItSucceeds() throws Exception {
        Client c = new Client("lobby");
        toggle("BRG_1", NetSettings.OFF);
        platform.targets.put(c.id, "BRG_1");
        platform.refusedWatches = Integer.MAX_VALUE;
        try (var ignored = RecordReceiveFixture.failOpen(false)) {
            assertTrue(c.acknowledge());
            c.f.channel.runPendingTasks();

            assertNull(c.f.user.getCultPlayer());
            assertTrue(c.f.channel.isActive(), "a failed swap keeps the connection where CultAC fails closed");
            assertSame(c.f.connection, CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel));
            assertNotNull(c.f.channel.pipeline().get(CultDecoder.NAME));
            assertNull(c.f.channel.pipeline().get(DormantWatch.NAME));

            platform.refusedWatches = 0;
            c.f.channel.advanceTimeBy(DormancyController.SLOW_SWAP_MILLIS, TimeUnit.MILLISECONDS);
            c.f.channel.runPendingTasks();
        }
        assertNull(c.f.channel.pipeline().get(CultDecoder.NAME));
        assertNull(CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel));
        assertFalse(c.watch().play());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aConnectionNeverKeepsAWatchNextToCultHandlers(int failedRemovals) throws Exception {
        Client c = new Client("lobby");
        platform.failedRemovals = failedRemovals;
        try (var ignored = RecordReceiveFixture.failOpen(true)) {
            toggle("all", NetSettings.OFF);
            settle();
        }

        List<String> cult = c.f.channel.pipeline().names().stream()
                .filter(name -> name.startsWith("cult-"))
                .toList();
        if (failedRemovals == 1) {
            assertEquals(List.of(DormantWatch.NAME), cult, "a second removal that succeeds keeps the watch");
            assertTrue(c.f.channel.isActive());
            assertNull(CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel));
        } else {
            assertFalse(c.f.channel.isActive(), "a connection left with CultAC handlers is closed: " + cult);
            assertNull(c.f.channel.pipeline().get(DormantWatch.NAME));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDrainingWatchTakesExactlyTheRetiredPongsThenLeavesAndReleasesTheLease(boolean pongCancellingDisabled)
            throws Exception {
        platform.drains = true;
        HostContext host = mock(HostContext.class);
        try (var ignored = disablePongCancelling(pongCancellingDisabled)) {
            Client c = new Client("lobby");
            int[] inFlight = {c.ownPing(), c.ownPing()};
            toggle("all", NetSettings.OFF);
            settle();
            DormantWatch watch = c.watch();
            assertTrue(watch.drains());

            assertEquals(pongCancellingDisabled, c.answer(inFlight[0]), "a pong for a ping CultAC wrote");
            assertTrue(c.answer(BACKEND_PONG), "a backend pong is forwarded");
            assertSame(watch, c.f.channel.pipeline().get(DormantWatch.NAME), "one retired ping is left");
            assertEquals(List.of(), platform.drained);

            try (var hosted = hosted(host)) {
                assertEquals(pongCancellingDisabled, c.answer(inFlight[1]), "the last pong for a ping CultAC wrote");
            }

            assertNull(c.f.channel.pipeline().get(DormantWatch.NAME), "the drained watch left");
            assertFalse(DormantWatch.all().contains(watch));
            assertEquals(List.of(c.id), platform.drained);
            verify(host).release(eq(c.f.channel), any());
            assertTrue(c.answer(inFlight[0]), "once drained every pong is the backend's");
            assertTrue(c.f.channel.pipeline().names().stream().noneMatch(name -> name.startsWith("cult-")));
            assertEquals(List.of(), platform.closed);
        }
    }

    @Test
    void aDrainingWatchWhoseConnectionClosesReportsTheCloseAndNoDrain() throws Exception {
        platform.drains = true;
        Client c = new Client("lobby");
        c.ownPing();
        toggle("all", NetSettings.OFF);
        settle();
        DormantWatch watch = c.watch();

        c.f.channel.close();

        assertEquals(List.of(c.id), platform.closed);
        assertEquals(List.of(), platform.drained);
        assertFalse(DormantWatch.all().contains(watch));
    }

    @Test
    void aConnectionThatDoesNotSwapLosesOnlyItsPlayerUntilItJoinsAgain() throws Exception {
        platform.swaps = false;
        Client c = new Client("lobby");
        toggle("all", NetSettings.OFF);
        settle();

        assertNull(c.f.user.getCultPlayer());
        assertSame(c.f.connection, CultAPI.INSTANCE.getNetworkManager().connection(c.f.channel));
        assertNotNull(c.f.channel.pipeline().get(CultDecoder.NAME));
        assertNull(c.f.channel.pipeline().get(DormantWatch.NAME));
        assertEquals(List.of(c.id), platform.detached);
        assertEquals(1, DormancyController.dormantPlayers(null));

        toggle("all", NetSettings.ON);
        settle();
        assertTrue(c.acknowledge());
        assertTrue(platform.resumed.isEmpty(), "checked again only when they join again");
        assertNull(c.f.user.getCultPlayer());
    }

    /** A valid mark under {@code key} arriving on {@code c}'s connection during its configuration phase. */
    private PacketReceiveEvent<ServerboundCustomPayload> mark(Client c, byte[] key, boolean server) {
        return received(c, UpstreamInspection.configurationToken(key, System.currentTimeMillis()), key, server);
    }

    /** {@code token} arriving on {@code c}'s connection at a receiver whose secret is {@code key}. */
    private PacketReceiveEvent<ServerboundCustomPayload> received(
            Client c, byte[] token, byte @Nullable [] key, boolean server) {
        var event = new PacketReceiveEvent<>(
                c.f.user,
                ConnectionPhase.CONFIGURATION,
                ServerboundPackets.CUSTOM_PAYLOAD,
                new ServerboundCustomPayload(UpstreamInspection.CHANNEL, token));
        UpstreamInspection.received(event, event.getPacket(), key, !server, System.currentTimeMillis());
        return event;
    }

    /**
     * A connection opening on a channel of its own and logging in as the platform attaches one, marked as joining
     * dormant when {@code dormant}; it does not complete its login.
     */
    private CultConnection join(boolean dormant) {
        CultConnection connection = opening(dormant);
        connection.prepare();
        return connection;
    }

    /** A connection opening as {@link #join} attaches one, before its player logs in. */
    private CultConnection opening(boolean dormant) {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("decoder", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        var platformConnection = OfflineCultTestBootstrap.platformConnection();
        when(platformConnection.authenticatedProfile())
                .thenReturn(new User.Profile(UUID.randomUUID(), ".Dormant_Join"));
        CultConnection connection = CultAPI.INSTANCE.getNetworkManager().createConnection(platformConnection, channel);
        joins.add(connection);
        if (dormant) DormancyController.joinedDormant(connection);
        connection.phase(PacketDirection.SERVERBOUND, ConnectionPhase.CONFIGURATION);
        connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.CONFIGURATION);
        CultDecoder.install(connection);
        CultEncoder.install(connection);
        return connection;
    }

    /** Runs as an engine under {@code host} until closed. */
    private static AutoCloseable hosted(HostContext host) throws ReflectiveOperationException {
        Field context = RuntimeEnvironment.class.getDeclaredField("context");
        context.setAccessible(true);
        Object previous = context.get(null);
        context.set(null, host);
        return () -> context.set(null, previous);
    }

    private void toggle(String target, String value) {
        TestNetworks.merge(
                network,
                List.of(new NetSettings.Record(
                        NetSettings.TOGGLE,
                        value,
                        target,
                        at.getAndAdd(10),
                        "Mod",
                        UUID.randomUUID().toString())));
    }

    /** Detaches every connection the setting makes dormant and runs their packet owners' tasks. */
    private void settle() {
        CompletableFuture<Void> settled = DormancyController.settle();
        for (Client client : clients) client.f.channel.runPendingTasks();
        for (CultConnection joined : joins) ((EmbeddedChannel) joined.channel()).runPendingTasks();
        assertTrue(settled.isDone());
    }

    private static int[] sorted(int[] ids) {
        int[] copy = ids.clone();
        Arrays.sort(copy);
        return copy;
    }

    private static AutoCloseable disablePongCancelling(boolean disabled) throws ReflectiveOperationException {
        Field field = BaseConfigManager.class.getDeclaredField("disablePongCancelling");
        field.setAccessible(true);
        Object config = CultAPI.INSTANCE.getConfigManager();
        boolean original = field.getBoolean(config);
        field.setBoolean(config, disabled);
        return () -> field.setBoolean(config, original);
    }

    private static PacketConnections connections(CultNetworkManager manager) throws ReflectiveOperationException {
        Field field = CultNetworkManager.class.getDeclaredField("connections");
        field.setAccessible(true);
        return (PacketConnections) field.get(manager);
    }

    /** Adds the hex of each frame it passes on to {@code seen}. */
    private static final class Probe extends ChannelInboundHandlerAdapter {
        final List<String> seen = new ArrayList<>();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            if (message instanceof ByteBuf frame) seen.add(ByteBufUtil.hexDump(frame));
            ctx.fireChannelRead(message);
        }
    }

    /** One client on the proxy, inspected and registered with the network manager; null for an unknown backend. */
    private final class Client implements AutoCloseable {
        final RecordReceiveFixture f = new RecordReceiveFixture(ProtocolVersion.MODEL);
        final PlatformPlayer platformPlayer = mock(PlatformPlayer.class);
        final UUID id = f.user.getUUID();
        final int pingType = f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                .id("minecraft:ping");

        Client(@Nullable String backend) throws ReflectiveOperationException {
            clients.add(this);
            f.registrar.registerOwn(PacketManager::registerListeners);
            f.user.bind(platformPlayer);
            f.player.platformPlayer = platformPlayer;
            if (manager == null) {
                manager = f.manager;
                services.useNetwork(manager);
            }
            connections(manager).attach(f.connection);
            if (backend != null) platform.backends.put(id, backend);
        }

        DormantWatch watch() {
            return assertInstanceOf(DormantWatch.class, f.channel.pipeline().get(DormantWatch.NAME));
        }

        /** Writes one CultAC ping and returns its id once it reached the client. */
        int ownPing() {
            f.player.sendTransaction();
            f.channel.flush();
            f.channel.runPendingTasks();
            List<Integer> pings = new ArrayList<>();
            ByteBuf frame;
            while ((frame = f.channel.readOutbound()) != null) {
                try {
                    if (Wire.readVarInt(frame) == pingType) {
                        int ping = frame.readInt();
                        if (ping < 0) pings.add(ping);
                    }
                } finally {
                    frame.release();
                }
            }
            assertEquals(1, pings.size(), "one CultAC ping: " + pings);
            return pings.getFirst();
        }

        boolean answer(int ping) {
            return answer(ConnectionPhase.PLAY, ping);
        }

        boolean answer(ConnectionPhase phase, int ping) {
            return forwarded(serverbound(phase, "pong").writeInt(ping));
        }

        /** The client acknowledges a reconfiguration the backend started. */
        boolean acknowledge() {
            CultConnection inspected = CultAPI.INSTANCE.getNetworkManager().connection(f.channel);
            if (inspected != null) inspected.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.CONFIGURATION);
            return forwarded(serverbound(ConnectionPhase.PLAY, "configuration_acknowledged"));
        }

        boolean finish() {
            return forwarded(serverbound(ConnectionPhase.CONFIGURATION, "finish_configuration"));
        }

        private ByteBuf serverbound(ConnectionPhase phase, String name) {
            int type = f.data.packets(phase, PacketDirection.SERVERBOUND).id("minecraft:" + name);
            assertTrue(type >= 0, name);
            ByteBuf frame = Unpooled.buffer();
            Wire.writeVarInt(frame, type);
            return frame;
        }

        /** Whether the backend received {@code frame} with the bytes the client sent. */
        private boolean forwarded(ByteBuf frame) {
            String sent = ByteBufUtil.hexDump(frame);
            f.channel.writeInbound(frame);
            ByteBuf received = f.channel.readInbound();
            if (received == null) return false;
            try {
                assertEquals(sent, ByteBufUtil.hexDump(received));
            } finally {
                received.release();
            }
            assertNull(f.channel.readInbound());
            return true;
        }

        @Override
        public void close() {
            CultConnection current = CultAPI.INSTANCE.getNetworkManager().connection(f.channel);
            if (current != null && current != f.connection && current.user() != null)
                CultAPI.INSTANCE.getPlayerDataManager().onDisconnect(current.user());
            f.close();
        }
    }

    /**
     * The platform side for these clients: each player's backend server and the one they switch to, a watch and a
     * fresh connection built as the proxy builds them.
     */
    private final class TestPlatform implements DormancyController.Platform {
        final Map<UUID, String> backends = new ConcurrentHashMap<>();
        final Map<UUID, String> targets = new ConcurrentHashMap<>();
        final List<UUID> detached = new ArrayList<>();
        final List<CultConnection> resumed = new ArrayList<>();
        final List<UUID> drained = new ArrayList<>();
        final List<UUID> closed = new ArrayList<>();
        final Probe probe = new Probe();
        /** How many of the next watches to refuse. */
        int refusedWatches;
        /** How many of the next handler removals fail before removing anything. */
        int failedRemovals;
        /** Whether detached connections swap their handlers for a watch. */
        boolean swaps = true;
        /** Whether the watches only drain. */
        boolean drains;

        @Override
        public boolean swaps(CultConnection connection) {
            return swaps;
        }

        @Override
        public @Nullable UUID player(CultConnection connection) {
            User user = connection.user();
            return user == null ? null : user.getUUID();
        }

        @Override
        public @Nullable String backend(UUID player) {
            return backends.get(player);
        }

        @Override
        public @Nullable String target(UUID player) {
            return targets.getOrDefault(player, backends.get(player));
        }

        @Override
        public String decoder() {
            return CultDecoder.NAME;
        }

        @Override
        public DormantWatch watch(CultConnection connection, boolean play) {
            if (refusedWatches > 0) {
                refusedWatches--;
                throw new IllegalStateException("watch refused");
            }
            User user = connection.user();
            return new DormantWatch(
                    connection.channel(),
                    ProtocolVersion.MODEL,
                    user.getUUID(),
                    user.getPlayer(),
                    user.getPlayer(),
                    connection.dormant(),
                    new int[0],
                    play,
                    DormancyController.hooks(),
                    drains);
        }

        @Override
        public void removeHandlers(CultConnection connection) {
            if (failedRemovals > 0) {
                failedRemovals--;
                throw new IllegalStateException("removal refused");
            }
            CultDecoder.uninstall(connection.channel());
            CultEncoder.uninstall(connection.channel());
        }

        @Override
        public void detached(UUID player) {
            detached.add(player);
        }

        @Override
        public boolean accepting() {
            return true;
        }

        @Override
        public void resume(DormantWatch watch) {
            var connection = OfflineCultTestBootstrap.platformConnection();
            when(connection.authenticatedProfile()).thenReturn(new User.Profile(watch.player(), ".Dormant_Test"));
            var next = CultAPI.INSTANCE.getNetworkManager().createConnection(connection, watch.channel());
            if (watch.loginNotified()) next.continuation(ConnectionContinuation.from(watch.state()));
            next.phase(PacketDirection.SERVERBOUND, ConnectionPhase.CONFIGURATION);
            next.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.CONFIGURATION);
            CultDecoder.install(next);
            CultEncoder.install(next);
            watch.channel().pipeline().addBefore("decoder", "probe", probe);
            next.prepare();
            resumed.add(next);
        }

        @Override
        public void closed(DormantWatch watch) {
            closed.add(watch.player());
        }

        @Override
        public void drained(DormantWatch watch) {
            drained.add(watch.player());
        }
    }
}
