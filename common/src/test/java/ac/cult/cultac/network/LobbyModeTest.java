package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsC;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsG;
import ac.cult.cultac.checks.impl.chat.ChatA;
import ac.cult.cultac.checks.impl.chat.ChatB;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.crash.CrashA;
import ac.cult.cultac.checks.impl.crash.CrashC;
import ac.cult.cultac.checks.impl.crash.CrashE;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.crash.CrashG;
import ac.cult.cultac.checks.impl.crash.CrashH;
import ac.cult.cultac.checks.impl.crash.CrashI;
import ac.cult.cultac.checks.impl.exploit.ExploitA;
import ac.cult.cultac.checks.impl.exploit.ExploitB;
import ac.cult.cultac.checks.impl.misc.SkinBlinker;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.LobbyListener;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.ClientTickEndTimeout;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommandSigned;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundClientInformation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCommandSuggestion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundEditBook;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundRenameItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSelectBundleItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.ChatVisibility;
import ac.cult.cultac.protocol.value.ClientInformation;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MainHand;
import ac.cult.cultac.protocol.value.ParticleStatus;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.management.JMException;
import javax.management.ObjectName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/** A client moved between lobby and normal servers through the production listeners, as Velocity switches it. */
class LobbyModeTest {
    private static final Vec3 GROUND = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

    /** The client and the proxy's current backend; every frame passes the production pipeline. */
    private static final class Network implements AutoCloseable {
        final JavaTickFixture f = new JavaTickFixture();
        final CultPlayer player = f.player;
        final CultConnection connection = f.fixture.connection;
        final LobbyMode lobby = connection.lobby();
        /** Whether the client answers the pings it reads at once; else {@link #answer} does. */
        boolean answers = true;

        /** What the backend sent right behind its login. */
        ByteBuf behindLogin;

        private final List<Integer> unanswered = new ArrayList<>();

        int pings;
        private int beforeTeleport;
        private int entity = 100;

        private final Set<String> lobbies;

        Network(String... lobbies) throws Exception {
            this.lobbies = Set.of(lobbies);
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.fixture.registrar.registerOwn(PacketManager::registerListeners);
        }

        /**
         * What the client and backend exchange when the proxy connects the player to {@code server}, whose companion
         * says whether it is one of the lobbies.
         */
        void switchTo(String server) {
            startSwitch();
            finishSwitch(server);
            if (!lobbies.contains(server)) return;
            lobby.announced();
            tickEnd();
        }

        void startSwitch() {
            server(ClientboundPackets.START_CONFIGURATION, "start_configuration");
            client(ServerboundPackets.CONFIGURATION_ACKNOWLEDGED, "configuration_acknowledged");
        }

        void finishSwitch(String server) {
            server(ClientboundPackets.FINISH_CONFIGURATION, "finish_configuration");
            client(ServerboundPackets.FINISH_CONFIGURATION, "finish_configuration");
            Mockito.when(connection.platform().backendName()).thenReturn(server);
            if (behindLogin == null) write(login());
            else write(login(), behindLogin);
            behindLogin = null;
        }

        private ByteBuf login() {
            ByteBuf frame = f.fixture.id(ClientboundPackets.LOGIN, "login");
            frame.writeInt(++entity).writeBoolean(false);
            Wire.writeVarInt(frame, 1);
            Wire.writeString(frame, "minecraft:overworld", 32767);
            Wire.writeVarInt(frame, 20);
            Wire.writeVarInt(frame, 10);
            Wire.writeVarInt(frame, 8);
            frame.writeBoolean(false).writeBoolean(true).writeBoolean(false);
            Wire.writeVarInt(frame, 0);
            Wire.writeString(frame, "minecraft:overworld", 32767);
            frame.writeLong(1234);
            Wire.writeVarInt(frame, 0);
            Wire.writeVarInt(frame, 0);
            frame.writeBoolean(false).writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, 0);
            Wire.writeVarInt(frame, 63);
            frame.writeBoolean(false);
            return frame;
        }

        private void server(PacketType<?> type, String name) {
            write(f.fixture.id(type, name));
        }

        /** The backend sends {@code frames} at once; the client reads everything CultAC and the backend wrote. */
        void write(Object... frames) {
            f.fixture.channel.writeOutbound(frames);
            f.fixture.channel.runPendingTasks();
            read();
        }

        void read() {
            Object written;
            while ((written = f.fixture.channel.readOutbound()) != null) {
                ByteBuf frame = (ByteBuf) written;
                var phase = connection.phase(PacketDirection.CLIENTBOUND);
                int id = Wire.readVarInt(frame);
                boolean ping = phase == ConnectionPhase.PLAY
                        && id
                                == f.fixture
                                        .data
                                        .packets(phase, PacketDirection.CLIENTBOUND)
                                        .id("minecraft:ping");
                if (phase == ConnectionPhase.PLAY
                        && id
                                == f.fixture
                                        .data
                                        .packets(phase, PacketDirection.CLIENTBOUND)
                                        .id("minecraft:player_position")) beforeTeleport = unanswered.size();
                int transaction = ping ? frame.readInt() : 0;
                ReferenceCountUtil.release(frame);
                if (!ping) continue;
                pings++;
                unanswered.add(transaction);
                if (answers) answer();
            }
        }

        /** Answers the pings the client read before its last teleport. */
        void answerToTeleport() {
            for (; beforeTeleport > 0; beforeTeleport--) send(f.fixture.pong(unanswered.removeFirst()));
        }

        void answer() {
            answers = true;
            var pings = List.copyOf(unanswered);
            unanswered.clear();
            for (int ping : pings) {
                if (player.awaitsTransactionResponse(ping)) send(f.fixture.pong(ping));
            }
        }

        private void client(PacketType<?> type, String name) {
            send(f.fixture.id(type, name));
        }

        <R> boolean send(PacketType<R> type, R packet) {
            return send(f.fixture.encode(type, packet));
        }

        /** Whether the backend received {@code frame}. */
        boolean send(ByteBuf frame) {
            f.fixture.channel.writeInbound(frame);
            f.fixture.channel.runPendingTasks();
            boolean reached = false;
            Object read;
            while ((read = f.fixture.channel.readInbound()) != null) {
                ReferenceCountUtil.release(read);
                reached = true;
            }
            return reached;
        }

        boolean move(Vec3 to, boolean onGround) {
            return send(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, onGround, false, true, true));
        }

        void tickEnd() {
            client(ServerboundPackets.CLIENT_TICK_END, "client_tick_end");
        }

        void tick(Vec3 to, boolean onGround) {
            move(to, onGround);
            tickEnd();
        }

        /** A client tick that moves without turning. */
        void fly(Vec3 to) {
            send(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, false, false, true, false));
            tickEnd();
        }

        void poll() {
            player.lastTransSent = 1;
            player.pollData();
            f.fixture.channel.runPendingTasks();
            read();
        }

        /** The server sends the level's chunks and its spawn teleport, and the client loads in. */
        void settle() throws Exception {
            JavaTickFixture.floor(player);
            f.playerPosition(GROUND, Vec3.ZERO, Set.of());
            read();
            client(ServerboundPackets.PLAYER_LOADED, "player_loaded");
            f.resetTimerBalances();
            tick(GROUND, true);
            read();
            f.place(GROUND, Vec3.ZERO);
            f.resetTimerBalances();
            for (String clock : List.of("knownPlayerClockTime", "lastMovementPlayerClock")) {
                JavaTickFixture.setField(
                        AbstractTimerCheck.class,
                        player.checkManager.getCheck(TimerCheck.class),
                        clock,
                        System.nanoTime() - TimeUnit.SECONDS.toNanos(10));
            }
        }

        Map<String, Double> violations() {
            Map<String, Double> found = new TreeMap<>();
            for (Check check : player.checkManager.allChecks.values()) {
                if (check.violations > 0) found.put(check.getCheckName(), check.violations);
            }
            return found;
        }

        void assertFlagged(Class<? extends Check> check, double violations) {
            assertEquals(violations, player.checkManager.getCheck(check).violations, check.getSimpleName());
        }

        /** {@code handler}, on the route {@code type} takes in a lobby, cancels {@code packet} for {@code check}. */
        <T extends ServerboundPacket> void stops(
                Class<? extends Check> check, PacketType<T> type, T packet, PacketReceiveHandler<T> handler) {
            assertNotNull(connection.route(type), type.toString());
            player.checkManager.getCheck(check).setEnabled(true);
            double before = player.checkManager.getCheck(check).violations;
            var event = f.event(type, packet);
            handler.handle(event, player, packet);
            assertTrue(event.isCancelled(), check.getSimpleName() + " let " + packet + " pass");
            assertFlagged(check, before + 1);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    @Test
    void aLobbyStartsWithItsCompanionAndEndsBeforeTheClientLeavesIt() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            assertTrue(n.lobby.active());
            Mockito.verify(n.connection.platform()).lobbyEntered();
            n.startSwitch();
            assertFalse(n.lobby.active());
            n.finishSwitch("game");
            assertFalse(n.lobby.active());
            assertFalse(n.lobby.waiting());
        }
    }

    @Test
    void aSpawnTeleportBehindTheLoginIsAnsweredFirst() throws Exception {
        try (var n = new Network("lobby")) {
            ByteBuf teleport = n.f.fixture.id(ClientboundPackets.PLAYER_POSITION, "player_position");
            Wire.writeVarInt(teleport, 7);
            teleport.writeDouble(GROUND.x).writeDouble(GROUND.y).writeDouble(GROUND.z);
            teleport.writeDouble(0).writeDouble(0).writeDouble(0);
            teleport.writeFloat(0).writeFloat(0).writeInt(0);
            n.answers = false;
            n.behindLogin = teleport;
            n.switchTo("lobby");
            n.tickEnd();
            assertTrue(n.lobby.waiting(), "the client has not answered its spawn teleport");
            assertTrue(n.player.getSetbackTeleportUtil().awaitsClient());

            n.answerToTeleport();
            assertTrue(n.send(
                    ServerboundPackets.ACCEPT_TELEPORTATION,
                    new ServerboundAcceptTeleportation(7, new Vec3d(GROUND.x, GROUND.y, GROUND.z), 0, 0)));
            n.answer();
            n.poll();
            n.tickEnd();
            assertTrue(n.lobby.active());
            assertFalse(n.player.getSetbackTeleportUtil().javaTeleports().hasWithheldJavaTeleport());
        }
    }

    @Test
    void withoutALobbyEveryRouteIsAsItWas() throws Exception {
        try (var n = new Network()) {
            n.switchTo("game");
            for (var type : List.of(ServerboundPackets.MOVE_PLAYER, ServerboundPackets.CLIENT_TICK_END))
                assertSame(n.connection.dispatcher().get(type), n.connection.route(type));
        }
    }

    @Test
    void inALobbyNothingIsSimulatedFlaggedPingedOrTracked() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            var before = n.player.checkManager.getSimulationProcessor().getLastPrediction();
            int ticks = n.player.packetStateData.acceptedClientTick;
            n.pings = 0;
            for (int i = 0; i < 40; i++) {
                Vec3 far = new Vec3(i * 9, 100 + i % 3 * 20, 0);
                assertTrue(n.move(far, true), "every move reaches the lobby");
                n.tickEnd();
                n.poll();
            }
            assertSame(before, n.player.checkManager.getSimulationProcessor().getLastPrediction());
            assertEquals(ticks, n.player.packetStateData.acceptedClientTick);
            assertEquals(Map.of(), n.violations());
            assertEquals(0, n.pings);
            assertNull(n.connection.route(ClientboundPackets.FORGET_LEVEL_CHUNK));
            assertNull(n.connection.route(ClientboundPackets.ADD_ENTITY));
            assertNull(n.connection.route(ServerboundPackets.INTERACT));
        }
    }

    @Test
    void anUndecodedFramePassesAsItIs() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            ByteBuf frame = n.f.fixture.id(ClientboundPackets.ADD_ENTITY, "add_entity");
            frame.writeZero(3);
            n.f.fixture.channel.writeOutbound(frame);
            assertSame(frame, n.f.fixture.channel.readOutbound());
            frame.release();
        }
    }

    @Test
    void crashPacketsAreStoppedAndFlaggedOnALobbyConnection() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            assertFalse(n.move(new Vec3(Double.NaN, 64, 0), true));
            n.assertFlagged(CrashC.class, 1);
            assertFalse(n.move(new Vec3(1e9, 64, 0), true));
            n.assertFlagged(CrashA.class, 1);
            ByteBuf use = n.f.fixture.id(ServerboundPackets.USE_ITEM, "use_item");
            Wire.writeVarInt(use, 0);
            Wire.writeVarInt(use, -1);
            assertFalse(n.send(use.writeFloat(0).writeFloat(0)));
            n.assertFlagged(CrashG.class, 1);
            assertNull(n.f.fixture.channel.readOutbound(), "no setback is sent in a lobby");
            assertTrue(n.lobby.active());
        }
    }

    /** Every packet a check that runs in a lobby judges, by the check and one packet it stops. */
    @Test
    void everyCrashAndExploitCheckStillStopsItsPacket() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            var listener = new LobbyListener();
            var dig = new ServerboundPlayerAction(
                    PlayerAction.START_DESTROY_BLOCK, new BlockPos(0, 0, 0), Direction.UP, -1);
            var on = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, new BlockPos(0, 0, 0), Direction.UP, new Vec3d(0, 0, 0), false, false, -1);
            var ride = new ServerboundMoveVehicle(new Vec3d(0, Double.NaN, 0), 0, 0, true, true);
            var click = new InventoryClick(
                    0, 0, 5, -1, WindowClickType.SWAP, Map.of(), SimItemStack.EMPTY, (slot, stack) -> true);
            n.stops(CrashG.class, ServerboundPackets.PLAYER_ACTION, dig, listener::onPlayerAction);
            n.stops(CrashG.class, ServerboundPackets.USE_ITEM_ON, on, listener::onUseItemOn);
            n.stops(CrashC.class, ServerboundPackets.MOVE_VEHICLE, ride, listener::onMoveVehicle);
            n.stops(CrashF.class, containerClick(n), click, listener::onContainerClick);
            n.stops(
                    CrashI.class,
                    ServerboundPackets.SELECT_BUNDLE_ITEM,
                    new ServerboundSelectBundleItem(1, -2),
                    listener::onSelectBundleItem);
            n.stops(
                    CrashH.class,
                    ServerboundPackets.COMMAND_SUGGESTION,
                    new ServerboundCommandSuggestion("/" + "a".repeat(80)),
                    listener::onCommandSuggestion);
            n.stops(
                    ExploitA.class,
                    ServerboundPackets.RENAME_ITEM,
                    new ServerboundRenameItem("a".repeat(51)),
                    listener::onRenameItem);
            n.stops(
                    ExploitB.class,
                    ServerboundPackets.EDIT_BOOK,
                    new ServerboundEditBook(0, Collections.nCopies(101, "a"), Optional.empty()),
                    listener::onEditBook);
            n.stops(
                    ChatA.class,
                    ServerboundPackets.COMMAND_SUGGESTION,
                    new ServerboundCommandSuggestion("/"),
                    listener::onCommandSuggestion);
            n.stops(ChatB.class, ServerboundPackets.CHAT, new ServerboundChat(" a "), listener::onChat);
            n.stops(
                    ChatB.class,
                    ServerboundPackets.CHAT_COMMAND,
                    new ServerboundChatCommand("a "),
                    listener::onCommand);
            n.stops(
                    ChatB.class,
                    ServerboundPackets.CHAT_COMMAND_SIGNED,
                    new ServerboundChatCommandSigned("a "),
                    listener::onSignedCommand);
        }
    }

    /** The operator level is not tracked in a lobby: a suggestion only an operator may ask for is dropped, not flagged. */
    @Test
    void aCommandSuggestionLongerThanAPlayersIsDroppedWithoutAFlag() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            n.player.checkManager.getCheck(CrashH.class).setEnabled(true);
            for (int length : new int[] {256, 257, 32500}) {
                var packet = new ServerboundCommandSuggestion("/w " + "a".repeat(length - 3));
                var event = n.f.event(ServerboundPackets.COMMAND_SUGGESTION, packet);
                new LobbyListener().onCommandSuggestion(event, n.player, packet);
                assertEquals(length > 256, event.isCancelled(), "length " + length);
            }
            n.assertFlagged(CrashH.class, 0);
        }
    }

    @SuppressWarnings("unchecked")
    private static PacketType<InventoryClick> containerClick(Network n) {
        int id = n.f.fixture
                .data
                .packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                .id("minecraft:container_click");
        var route = n.connection.route(PacketDirection.SERVERBOUND, ConnectionPhase.PLAY, id);
        return (PacketType<InventoryClick>) route.type();
    }

    @Test
    void onlyChecksWithTheirEvidenceFlagInALobby() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            assertFalse(n.player.checkManager.getCheck(BadPacketsC.class).flag());
            assertTrue(n.player.checkManager.getCheck(CrashE.class).flag());
            n.switchTo("game");
            assertTrue(n.player.checkManager.getCheck(BadPacketsC.class).flag());
        }
    }

    @Test
    void theNextServerIsJudgedAsWithoutTheLobby() throws Exception {
        List<String> direct;
        try (var n = new Network()) {
            n.switchTo("game");
            direct = play(n);
        }
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            for (int i = 0; i < 30; i++) n.tick(new Vec3(i * 5, 90, i), false);
            n.switchTo("game");
            assertEquals(direct, play(n));
        }
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            play(n);
            for (int i = 0; i < 3; i++) {
                n.switchTo("lobby");
                n.switchTo("game");
            }
            n.player.checkManager.allChecks.values().forEach(check -> check.violations = 0);
            assertEquals(direct, play(n));
        }
    }

    /** A fall from two blocks up, then a rise no client makes: each tick's prediction and the final violations. */
    private static List<String> play(Network n) throws Exception {
        n.settle();
        Vec3 at = GROUND.add(new Vec3(0, 2, 0));
        double fall = -0.0784000015258789;
        n.f.place(at, new Vec3(0, fall, 0));
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            at = at.add(new Vec3(0, fall, 0));
            fall = (fall - 0.08) * (double) 0.98F;
            n.fly(at);
            seen.add(JavaTickFixture.describe(last(n)));
        }
        assertEquals(Map.of(), n.violations(), "a vanilla client's first ticks flag nothing: " + seen);
        n.fly(at.add(new Vec3(0, 3, 0)));
        seen.add(JavaTickFixture.describe(last(n)));
        assertFalse(
                n.violations().isEmpty(),
                "a cheat right after the switch is flagged: " + seen
                        + n.player.getSetbackTeleportUtil().getDebugStrings());
        seen.add(n.violations().toString());
        return seen;
    }

    private static PredictionResult last(Network n) {
        PredictionResult last = n.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertNotNull(last);
        return last;
    }

    @Test
    void knockbackAndASetbackInFlightEndAsAtAnySwitch() throws Exception {
        var game = new ArrayList<String>();
        var lobby = new ArrayList<String>();
        inFlight("other", game);
        inFlight("lobby", lobby);
        assertEquals(game, lobby);
    }

    /** A switch to {@code between} with a knockback and a setback unanswered, then play on the next server. */
    private static void inFlight(String between, List<String> seen) throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            n.settle();
            for (int i = 0; i < 3; i++) n.fly(GROUND);
            n.answers = false;
            n.f.velocity(new Vec3(0.8, 0.4, 0));
            n.fly(GROUND.add(new Vec3(0, 4, 0)));
            assertTrue(n.player.getSetbackTeleportUtil().awaitsClient(), "the move was set back");
            n.read();
            n.answer();
            n.switchTo(between);
            assertEquals(between.equals("lobby"), n.lobby.active());
            seen.add(n.violations().toString());
            n.switchTo("game");
            seen.add(n.violations().toString());
            n.player.checkManager.allChecks.values().forEach(check -> check.violations = 0);
            seen.addAll(play(n));
        }
    }

    @Test
    void violationsSurviveALobbyVisit() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            n.player.checkManager.getCheck(BadPacketsC.class).violations = 7;
            n.switchTo("lobby");
            n.switchTo("game");
            n.assertFlagged(BadPacketsC.class, 7);
        }
    }

    @Test
    void aLobbyVisitBuysNoTicks() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            var timer = n.player.checkManager.getCheck(TimerCheck.class);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class,
                    timer,
                    "timerBalanceRealTime",
                    System.nanoTime() - TimeUnit.MINUTES.toNanos(10));
            n.switchTo("game");
            JavaTickFixture.floor(n.player);
            SetbackFixtures.setLoaded(n.player.getSetbackTeleportUtil(), true);
            n.f.place(GROUND, Vec3.ZERO);
            for (int i = 0; i < 80; i++) n.tick(GROUND, true);
            assertTrue(timer.violations > 0, "eighty ticks at once are too fast");
        }
    }

    @Test
    void aLongLobbyVisitTimesNobodyOut() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            n.answers = false;
            unansweredFor(n.player, TimeUnit.HOURS.toNanos(1));
            n.poll();
            n.switchTo("game");
            n.player.pollData();
            assertFalse(CultAPI.INSTANCE.getPlayerDataManager().isExemptUser(n.player.user));
            assertTrue(n.f.fixture.channel.isOpen());
        }
    }

    @Test
    void aSkinChangedInALobbyIsNoSkinBlinker() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            var check = n.player.checkManager.getListener(SkinBlinker.class);
            skin(n, check, 127);
            n.switchTo("lobby");
            n.switchTo("game");
            n.player.packetStateData.knownInput = new KnownInput(true, false, false, false, false, false, false);
            skin(n, check, 126);
            n.assertFlagged(SkinBlinker.class, 0);
            skin(n, check, 127);
            n.assertFlagged(SkinBlinker.class, 1);
        }
    }

    private static void skin(Network n, SkinBlinker check, int parts) {
        var packet = new ServerboundClientInformation(new ClientInformation(
                "en_us", 8, ChatVisibility.FULL, true, parts, MainHand.RIGHT, false, true, ParticleStatus.ALL));
        check.onClientInformation(n.f.event(ServerboundPackets.CLIENT_INFORMATION, packet), n.player, packet);
    }

    @Test
    void aSneakReleasedInALobbyIsNoDuplicate() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            Method sneak = BadPacketsG.class.getDeclaredMethod("handleLegacySneak", boolean.class);
            sneak.setAccessible(true);
            var check = n.player.checkManager.getListener(BadPacketsG.class);
            sneak.invoke(check, true);
            n.switchTo("lobby");
            n.switchTo("game");
            assertEquals(false, sneak.invoke(check, true));
            n.assertFlagged(BadPacketsG.class, 0);
            sneak.invoke(check, true);
            n.assertFlagged(BadPacketsG.class, 1);
        }
    }

    @Test
    void aLongLobbyVisitClosesNoTick() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("lobby");
            var timeout = n.player.clientTickEndTimeout;
            JavaTickFixture.setField(ClientTickEndTimeout.class, timeout, "active", true);
            JavaTickFixture.setField(
                    ClientTickEndTimeout.class,
                    timeout,
                    "lastTickEndNanos",
                    System.nanoTime() - TimeUnit.MINUTES.toNanos(10));
            n.switchTo("game");
            var ticks = new AtomicInteger();
            n.move(GROUND, true);
            n.connection.afterClientTick(ticks::incrementAndGet);
            assertEquals(0, ticks.get());
            timeout.poll(System.nanoTime());
            timeout.poll(System.nanoTime());
            assertEquals(0, ticks.get());
        }
    }

    @Test
    void noReachDeadlineRunsInALobby() throws Exception {
        try (var n = new Network("lobby")) {
            n.switchTo("game");
            n.settle();
            n.tick(GROUND, true);
            assertTrue(awaitsReachTick(n), "a checked player's reach ticks have a deadline");
            n.switchTo("lobby");
            for (int i = 0; i < 3; i++) n.tick(GROUND, true);
            assertFalse(awaitsReachTick(n));
            n.switchTo("game");
            n.settle();
            assertTrue(awaitsReachTick(n));
        }
    }

    private static boolean awaitsReachTick(Network n) throws Exception {
        Field deadline = FairReach.class.getDeclaredField("tickEndTask");
        deadline.setAccessible(true);
        var task = (Future<?>) deadline.get(n.player.checkManager.getFairReach());
        return task != null && !task.isDone();
    }

    private static void unansweredFor(CultPlayer player, long nanos) throws Exception {
        for (String name : List.of("playerClockAtLeast", "pingsHeldAt")) {
            Field field = CultPlayer.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(player, System.nanoTime() - nanos);
        }
    }

    @Test
    void aLateCompanionStartsALobbyAtATickEndAndASilentOneAtTheNextLoginNone() throws Exception {
        try (var n = new Network()) {
            n.switchTo("hub");
            n.settle();
            n.tick(GROUND, true);
            n.move(GROUND, true);
            n.lobby.announced();
            assertTrue(n.lobby.waiting());
            assertFalse(n.lobby.active(), "a tick in progress is checked to its end");
            n.tickEnd();
            assertTrue(n.lobby.active());
            n.lobby.announced();
            assertTrue(n.lobby.active());
            n.switchTo("hub");
            assertFalse(n.lobby.active());
            assertFalse(n.lobby.waiting());
        }
    }

    @Test
    void anAwaitedSetbackHoldsTheLobbyBack() throws Exception {
        try (var n = new Network()) {
            n.switchTo("hub");
            n.settle();
            for (int i = 0; i < 3; i++) n.tick(GROUND, true);
            n.answers = false;
            n.tick(GROUND.add(new Vec3(0, 5, 0)), false);
            assertTrue(n.player.getSetbackTeleportUtil().awaitsClient(), "the move was set back");
            n.lobby.announced();
            n.poll();
            n.tickEnd();
            assertFalse(n.lobby.active());
        }
    }

    @Test
    void aCompanionStartsALobbyAndOnlyForTheServerTheClientIsOn() throws Exception {
        try (var n = new Network()) {
            n.switchTo("hub");
            n.lobby.announced();
            assertFalse(n.lobby.active());
            n.tickEnd();
            assertTrue(n.lobby.active());
            n.switchTo("game");
            assertFalse(n.lobby.active());
            n.tickEnd();
            assertFalse(n.lobby.active());
        }
    }

    @Test
    void anAnnouncementBetweenServersCountsForNone() throws Exception {
        try (var n = new Network()) {
            n.switchTo("hub");
            n.startSwitch();
            n.lobby.announced();
            n.finishSwitch("game");
            n.tickEnd();
            assertFalse(n.lobby.active());
            assertFalse(n.lobby.waiting());
        }
    }

    @Test
    void anEntryQueuedForATickEndIsForgottenAtASwitch() throws Exception {
        try (var n = new Network()) {
            n.switchTo("hub");
            n.lobby.announced();
            assertTrue(n.lobby.waiting());
            n.switchTo("game");
            n.settle();
            n.tick(GROUND, true);
            assertFalse(n.lobby.active());
        }
    }

    @Test
    void aBedrockPlayerKeepsTheirChecks() throws Exception {
        try (var n = new Network("lobby")) {
            n.player.movementPlatform = MovementPlatform.BEDROCK;
            n.switchTo("lobby");
            n.tickEnd();
            assertFalse(n.lobby.active());
        }
    }

    /** Nothing a client can send starts the mode: only the bridge session of the backend writes the wanted state. */
    @Test
    void aClientCannotAskForIt() throws Exception {
        try (var n = new Network()) {
            n.switchTo("game");
            ByteBuf frame = n.f.fixture.id(ServerboundPackets.CUSTOM_PAYLOAD, "custom_payload");
            Wire.writeString(frame, "cultac:bridge", 32767);
            frame.writeBytes(Unpooled.wrappedBuffer(new byte[] {2, 1, 0, 0, 0, 0, 0, 0, 0, 31}));
            n.send(frame);
            n.tickEnd();
            assertFalse(n.lobby.waiting());
            assertFalse(n.lobby.active());
        }
    }

    /** {@code times} stays on a game server, with its level, each followed by one in a lobby. */
    private static void visits(Network n, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            n.switchTo("game");
            n.settle();
            n.poll();
            n.switchTo("lobby");
            n.tick(new Vec3(i, 100, i), false);
            n.poll();
        }
        Mockito.clearInvocations(n.connection.platform(), n.f.fixture.user.getPlayer());
    }

    /** How many objects of each CultAC class the heap holds, after a full collection. */
    private static Map<String, Long> held() throws JMException {
        String histogram = (String) ManagementFactory.getPlatformMBeanServer()
                .invoke(
                        new ObjectName("com.sun.management:type=DiagnosticCommand"),
                        "gcClassHistogram",
                        new Object[] {new String[0]},
                        new String[] {String[].class.getName()});
        Map<String, Long> held = new TreeMap<>();
        for (String line : histogram.split("\n")) {
            String[] row = line.trim().split("\\s+");
            if (row.length > 3 && row[3].contains("ac.cult.")) held.put(row[3], Long.parseLong(row[1]));
        }
        return held;
    }

    @Test
    void manyLobbyVisitsHoldNoMoreThanAFew() throws Exception {
        try (var n = new Network("lobby")) {
            visits(n, 20);
            Map<String, Long> few = held();
            visits(n, 400);
            Map<String, Long> grown = held();
            grown.replaceAll((type, count) -> count - few.getOrDefault(type, 0L));
            grown.values().removeIf(count -> count < 50);
            assertEquals(Map.of(), grown);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"lobby", "game"})
    void aPlayerWhoQuitsAfterLobbyVisitsIsReleased(String last) throws Exception {
        WeakReference<CultPlayer> player = visitAndQuit(last);
        for (int i = 0; i < 100 && player.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(player.get());
    }

    private static WeakReference<CultPlayer> visitAndQuit(String last) throws Exception {
        try (var n = new Network("lobby")) {
            visits(n, 5);
            n.switchTo(last);
            n.poll();
            return new WeakReference<>(n.player);
        }
    }
}
