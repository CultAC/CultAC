package ac.cult.cultac.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsA;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsR;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsZ;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.checks.type.CameraDetachListener;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.DecodedPacketReceiveListener;
import ac.cult.cultac.checks.type.PostFlyingBlockBreakListener;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.checks.type.RotationListener;
import ac.cult.cultac.checks.type.VehicleListener;
import ac.cult.cultac.manager.PunishmentManager;
import ac.cult.cultac.manager.player.CheckManager;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.anticheat.update.PositionUpdate;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.latency.CompensatedCameraEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UnheldCheckTest {
    private static final Vec3 SAFE = new Vec3(4, 64, 2);
    private static final ServerboundPlayerInput INPUT =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final List<String> LOOPS = List.of(
            "decoded",
            "camera",
            "tick end",
            "position",
            "rotation",
            "prediction",
            "pseudo",
            "vehicle",
            "place",
            "break",
            "post-flying place",
            "post-flying break");

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    void anUnheldCheckRecordsNoFlagAndItsHandlersDoNotRun() {
        withJavaPlayer(player -> {
            player.setExperimentalChecks(true);
            List<Check> flagged = observeFlags(player);
            skipUnheld(player);
            BadPacketsZ check = player.checkManager.getCheck(BadPacketsZ.class);
            check.setEnabled(false);

            assertFalse(check.runs());
            input(player);
            input(player);
            assertEquals(0, check.getViolations());
            assertFalse(check.flag("direct"));
            assertEquals(0, check.getViolations());
            assertFalse(flagged.contains(check));

            check.setEnabled(true);
            input(player);
            assertEquals(0, check.getViolations(), "an unheld input reached the handler");
            input(player);
            assertEquals(1, check.getViolations());
            assertTrue(flagged.contains(check));
        });
    }

    @Test
    void aHeldCheckRunsAndRecordsItsFlags() {
        withJavaPlayer(player -> {
            player.setExperimentalChecks(true);
            List<Check> flagged = observeFlags(player);
            skipUnheld(player);
            BadPacketsZ check = player.checkManager.getCheck(BadPacketsZ.class);
            check.setEnabled(true);

            assertTrue(check.isEnabled());
            assertTrue(check.runs());
            input(player);
            assertEquals(0, check.getViolations());
            input(player);
            assertEquals(1, check.getViolations());
            assertEquals(1, flagged.stream().filter(check::equals).count());
        });
    }

    @Test
    void aCheckOtherLogicReadsRunsUnheldAndRecordsNothing() {
        withJavaPlayer(player -> {
            List<Check> flagged = observeFlags(player);
            skipUnheld(player);
            BadPacketsA check = player.checkManager.getCheck(BadPacketsA.class);
            check.setEnabled(false);

            assertTrue(check.runs());
            carry(player, 5);
            assertEquals(5, check.carriedIndex());
            assertFalse(carry(player, 5));
            assertEquals(5, check.carriedIndex());
            assertEquals(1, check.getViolations());
            assertFalse(flagged.contains(check));
            carry(player, 2);
            assertEquals(2, check.carriedIndex());
        });
    }

    @Test
    void theCheckThatPrunesPistonsByTransactionRunsUnheld() {
        withJavaPlayer(player -> {
            skipUnheld(player);
            BadPacketsR check = player.checkManager.getCheck(BadPacketsR.class);
            check.setEnabled(false);
            assertTrue(check.runs());
        });
    }

    @Test
    void anUnheldCheckOtherLogicReadsStillSetsBackOnItsOwnFlags() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Check> flagged = observeFlags(player);
            Check check = new RunsUnheldProbe(player);
            check.hold(false, true);

            assertTrue(check.flagWithSetback("first"));
            assertNull(player.getSetbackTeleportUtil().getRequiredSetBack());
            assertTrue(check.flagWithSetback("second"));
            assertEquals(2, check.getViolations());
            assertNotNull(player.getSetbackTeleportUtil().getRequiredSetBack());
            assertTrue(flagged.isEmpty());
        });
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void aPunishmentsReloadHoldsAndReleasesChecksBothWays() {
        CultPlayer player = mock(CultPlayer.class);
        player.checkManager = mock(CheckManager.class);
        Check first = probe(player, "FirstProbe");
        Check second = probe(player, "SecondProbe");
        doReturn(List.of(first, second)).when(player).getChecks();
        List<Object> groups = new ArrayList<>();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getDoubleElse(anyString(), anyDouble())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringListElse(eq("Punishments"), any())).thenAnswer(invocation -> List.copyOf(groups));
        when(config.getBooleanElse(eq(Check.SKIP_UNHELD_KEY), anyBoolean())).thenReturn(true);
        first.reload(config);
        second.reload(config);
        PunishmentManager punishments = new PunishmentManager(player);

        groups.add(group("firstprobe"));
        punishments.reload(config);
        assertTrue(first.isEnabled() && first.runs());
        assertFalse(second.isEnabled() || second.runs());

        groups.set(0, group("secondprobe"));
        punishments.reload(config);
        assertFalse(first.isEnabled() || first.runs());
        assertTrue(second.isEnabled() && second.runs());

        groups.clear();
        punishments.reload(config);
        assertFalse(first.runs() || second.runs());

        groups.add(group("firstprobe"));
        groups.add(group("secondprobe"));
        punishments.reload(config);
        assertTrue(first.runs() && second.runs());
    }

    @Test
    void withTheSwitchOffAnUnheldCheckRunsAndRecordsItsFlags() {
        withJavaPlayer(player -> {
            player.setExperimentalChecks(true);
            List<Check> flagged = observeFlags(player);
            BadPacketsZ check = player.checkManager.getCheck(BadPacketsZ.class);
            check.setEnabled(false);

            assertTrue(check.runs());
            assertTrue(check.canRecordFlags());
            input(player);
            assertEquals(0, check.getViolations());
            input(player);
            assertEquals(1, check.getViolations());
            assertTrue(flagged.contains(check));
        });
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void aReloadTurnsTheSwitchOnAndOff() {
        CultPlayer player = mock(CultPlayer.class);
        CheckManager checks = mock(CheckManager.class);
        player.checkManager = checks;
        Check held = probe(player, "KeptProbe");
        Check unheld = probe(player, "OtherProbe");
        doReturn(List.of(held, unheld)).when(player).getChecks();
        AtomicBoolean skip = new AtomicBoolean();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse(eq(Check.SKIP_UNHELD_KEY), anyBoolean())).thenAnswer(invocation -> skip.get());
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getDoubleElse(anyString(), anyDouble())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getStringListElse(eq("Punishments"), any())).thenAnswer(invocation -> List.of(group("keptprobe")));
        PunishmentManager punishments = new PunishmentManager(player);
        Runnable reload = () -> {
            held.reload(config);
            unheld.reload(config);
            punishments.reload(config);
        };

        reload.run();
        assertTrue(unheld.runs() && unheld.canRecordFlags());
        verify(checks, never()).skipUnheld(anyBoolean());

        skip.set(true);
        reload.run();
        assertFalse(unheld.runs() || unheld.canRecordFlags());
        assertTrue(held.runs() && held.canRecordFlags());
        verify(checks).skipUnheld(true);

        skip.set(false);
        reload.run();
        assertTrue(unheld.runs() && unheld.canRecordFlags());
        assertTrue(held.runs() && held.canRecordFlags());
        verify(checks).skipUnheld(false);
    }

    @Test
    void eachDispatchLoopSkipsAnUnheldCheckOnlyWhileTheSwitchIsOn() {
        withJavaPlayer(player -> {
            List<String> ran = new ArrayList<>();
            Probes probe = route(player, ran);

            dispatchAll(player);
            assertEquals(LOOPS, ran);

            skipUnheld(player);
            probe.hold(false, true);
            ran.clear();
            dispatchAll(player);
            assertEquals(List.of(), ran);

            probe.hold(true, true);
            ran.clear();
            dispatchAll(player);
            assertEquals(LOOPS, ran);

            player.punishmentManager.reload(withSkipUnheld(false));
            probe.hold(false, false);
            ran.clear();
            dispatchAll(player);
            assertEquals(LOOPS, ran);
        });
    }

    @Test
    void withTheSwitchOffTheDispatchLoopsDoNotAskWhetherACheckRuns() {
        withJavaPlayer(player -> {
            List<String> ran = new ArrayList<>();
            Probes probe = route(player, ran);
            probe.hold(false, true);

            assertFalse(player.checkManager.skipsUnheld());
            dispatchAll(player);
            assertEquals(LOOPS, ran);
        });
    }

    @Test
    void anAlwaysBedrockSupportedCheckHasARouteGateOnlyWhileTheSwitchIsOn() {
        withJavaPlayer(player -> {
            Phase phase = player.checkManager.getCheck(Phase.class);
            assertNull(routeGate(player, phase));

            skipUnheld(player);
            BooleanSupplier gate = routeGate(player, phase);
            assertNotNull(gate);
            phase.hold(false, true);
            assertFalse(gate.getAsBoolean());
            phase.hold(true, true);
            assertTrue(gate.getAsBoolean());

            player.punishmentManager.reload(withSkipUnheld(false));
            assertNull(routeGate(player, phase));
        });
    }

    @Test
    void aHoldFromAnotherThreadStartsAndStopsTheCheckOnItsOwner() throws InterruptedException {
        CultPlayer player = mock(CultPlayer.class);
        List<Runnable> owner = new ArrayList<>();
        doAnswer(invocation -> owner.add(invocation.getArgument(0)))
                .when(player)
                .runSafely(any());
        List<Thread> stopped = new ArrayList<>();
        Check check =
                new Check(
                        player,
                        CheckInfo.builder()
                                .name("OwnerProbe")
                                .stableKey("cult.test.ownerprobe")
                                .build()) {
                    @Override
                    protected void onStop() {
                        stopped.add(Thread.currentThread());
                    }
                };
        check.hold(true, true);

        Thread other = new Thread(() -> check.setEnabled(false));
        other.start();
        other.join();
        assertTrue(stopped.isEmpty());
        assertTrue(check.isEnabled() && check.runs());
        assertEquals(1, owner.size());

        owner.get(0).run();
        assertEquals(List.of(Thread.currentThread()), stopped);
        assertFalse(check.isEnabled() || check.runs());
    }

    @Test
    void withTheSwitchOffAHoldFromAnotherThreadOnlyRecordsIt() throws InterruptedException {
        CultPlayer player = mock(CultPlayer.class);
        Check check = probe(player, "OffProbe");
        check.hold(true, false);

        Thread other = new Thread(() -> check.setEnabled(false));
        other.start();
        other.join();
        verify(player, never()).runSafely(any());
        assertFalse(check.isEnabled());
        assertTrue(check.runs() && check.canRecordFlags());
    }

    @Test
    void flagsCountedUnheldDoNotCarryIntoAHold() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            Check check = new RunsUnheldProbe(player);
            check.hold(false, true);
            check.flagWithSetback("unheld");
            assertEquals(1, check.getViolations());

            check.hold(true, true);
            assertEquals(0, check.getViolations());
            check.flagWithSetback("held");
            check.hold(true, false);
            assertEquals(1, check.getViolations());
        });
    }

    @Test
    void anUnreadablePunishmentGroupStopsNoCheck() {
        CultPlayer player = mock(CultPlayer.class);
        player.checkManager = mock(CheckManager.class);
        Check held = probe(player, "KeptProbe");
        Check unheld = probe(player, "OtherProbe");
        doReturn(List.of(held, unheld)).when(player).getChecks();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
        when(config.getBooleanElse(eq(Check.SKIP_UNHELD_KEY), anyBoolean())).thenReturn(true);
        when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        LinkedHashMap<String, Object> unreadable =
                new LinkedHashMap<>(Map.of("checks", List.of("nothing"), "commands", List.of("unreadable")));
        when(config.getStringListElse(eq("Punishments"), any()))
                .thenAnswer(invocation -> List.of(group("keptprobe"), unreadable));
        PunishmentManager punishments = new PunishmentManager(player);

        punishments.reload(config);
        verify(player.checkManager, never()).skipUnheld(anyBoolean());
        assertTrue(held.runs() && held.canRecordFlags());
        assertTrue(unheld.runs() && unheld.canRecordFlags());
    }

    /** Stands in for the listeners a loop has besides the probe. */
    private static final class Silent implements RotationListener, PostPredictionListener {
        @Override
        public void process(RotationUpdate rotationUpdate) {}
    }

    /** Leaves probes as the only listeners of the loops {@link #dispatchAll} runs; holds them as one check. */
    private static Probes route(CultPlayer player, List<String> ran) {
        LoopProbe probe = new LoopProbe(player, ran, "prediction");
        LoopProbe pseudo = new LoopProbe(player, ran, "pseudo");
        PlaceProbe place = new PlaceProbe(player, ran);
        try {
            CheckManager checks = player.checkManager;
            only(checks, "positionUpdateListeners", probe);
            only(checks, "rotationListeners", probe);
            only(checks, "predictionListeners", probe);
            only(checks, "pseudoListeners", pseudo);
            only(checks, "decodedReceiveListeners", probe);
            only(checks, "cameraDetachListeners", probe);
            only(checks, "vehicleListeners", probe);
            only(checks, "blockPlaceListeners", place);
            only(checks, "blockBreakListeners", probe);
            only(checks, "postFlyingBlockBreakListeners", probe);
            Constructor<?> registration = Class.forName(CheckManager.class.getName() + "$TickEndHandlerRegistration")
                    .getDeclaredConstructor(ClientTickEndListener.class);
            registration.setAccessible(true);
            only(checks, "tickEndHandlers", registration.newInstance(probe));
            Field camera = CultPlayer.class.getDeclaredField("cameraEntity");
            camera.setAccessible(true);
            camera.set(player, new CompensatedCameraEntity(player) {
                @Override
                public boolean isSelf() {
                    return false;
                }
            });
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return (held, skip) -> {
            probe.hold(held, skip);
            pseudo.hold(held, skip);
            place.hold(held, skip);
        };
    }

    /** {@code check}'s route gate as the player's routes are built now; null where none. */
    private static BooleanSupplier routeGate(CultPlayer player, CheckListener check) {
        try {
            Method gate = CheckManager.class.getDeclaredMethod("dispatchGate", CheckListener.class);
            gate.setAccessible(true);
            return (BooleanSupplier) gate.invoke(player.checkManager, check);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private interface Probes {
        void hold(boolean held, boolean skip);
    }

    /** Leaves {@code listener} as the one listener of the array or list in {@code field}. */
    @SuppressWarnings("unchecked")
    private static void only(CheckManager checks, String field, Object listener) throws ReflectiveOperationException {
        Field declared = CheckManager.class.getDeclaredField(field);
        declared.setAccessible(true);
        Object value = declared.get(checks);
        if (value instanceof Object[] array) {
            Class<?> type = array.getClass().getComponentType();
            Silent silent = new Silent();
            if (array.length == 0 || !type.isInstance(silent)) {
                array = (Object[]) Array.newInstance(type, 1);
                declared.set(checks, array);
            } else {
                Arrays.fill(array, silent);
            }
            array[0] = listener;
        } else {
            List<Object> list = (List<Object>) value;
            list.clear();
            list.add(listener);
        }
    }

    @RunsUnheld
    private static final class RunsUnheldProbe extends Check {
        private RunsUnheldProbe(CultPlayer player) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("RunsUnheldProbe")
                            .stableKey("cult.test.runs_unheld_probe")
                            .setback(1)
                            .build());
        }
    }

    /** Notes each loop that hands it an update; {@code prediction} names the prediction loop it is in. */
    private static class LoopProbe extends Check
            implements RotationListener,
                    PostPredictionListener,
                    DecodedPacketReceiveListener,
                    ClientTickEndListener,
                    CameraDetachListener,
                    VehicleListener,
                    BlockBreakListener,
                    PostFlyingBlockBreakListener {
        private final List<String> ran;
        private final String prediction;

        private LoopProbe(CultPlayer player, List<String> ran, String prediction) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("LoopProbe" + prediction)
                            .stableKey("cult.test.loop_probe_" + prediction)
                            .build());
            this.ran = ran;
            this.prediction = prediction;
        }

        @Override
        public void onDecodedPacketReceive(PacketReceiveEvent event) {
            ran.add("decoded");
        }

        @Override
        public void onPlayerTickEnd(PacketReceiveEvent event) {
            ran.add("tick end");
        }

        @Override
        public void onPositionUpdate(PositionUpdate positionUpdate) {
            ran.add("position");
        }

        @Override
        public void process(RotationUpdate rotationUpdate) {
            ran.add("rotation");
        }

        @Override
        public void onPredictionComplete(PredictionComplete predictionComplete) {
            ran.add(prediction);
        }

        @Override
        public void onCameraDetached() {
            ran.add("camera");
        }

        @Override
        public void process(VehiclePositionUpdate vehicleUpdate) {
            ran.add("vehicle");
        }

        @Override
        public void onBlockBreak(BlockBreak blockBreak) {
            ran.add("break");
        }

        @Override
        public void onPostFlyingBlockBreak(BlockBreak blockBreak) {
            ran.add("post-flying break");
        }
    }

    @CheckData(name = "PlaceProbe", stableKey = "cult.test.place_probe")
    private static final class PlaceProbe extends BlockPlaceCheck {
        private final List<String> ran;

        private PlaceProbe(CultPlayer player, List<String> ran) {
            super(player);
            this.ran = ran;
        }

        @Override
        public void onBlockPlace(BlockPlace place) {
            ran.add("place");
        }

        @Override
        public void onPostFlyingBlockPlace(BlockPlace place) {
            ran.add("post-flying place");
        }
    }

    /** A client tick end, then one update for each movement, vehicle, place and break loop. */
    private static void dispatchAll(CultPlayer player) {
        receive(
                player,
                new PacketReceiveEvent<>(
                        player.user,
                        ConnectionPhase.PLAY,
                        ServerboundPackets.CLIENT_TICK_END,
                        ServerboundPackets.CLIENT_TICK_END.opaqueValue()));
        CheckManager checks = player.checkManager;
        checks.onPositionUpdate(null);
        checks.onRotationUpdate(null);
        checks.onPredictionFinish(null);
        checks.onVehiclePositionUpdate(null);
        BlockPlace place = new BlockPlace(
                player,
                Hand.MAIN_HAND,
                BlockPos.ZERO,
                Direction.UP,
                OfflineCultTestBootstrap.item("minecraft:dirt"),
                null);
        BlockBreak dig = new BlockBreak(
                player,
                BlockPos.ZERO,
                Direction.UP,
                Direction.UP.get3DDataValue(),
                PlayerAction.START_DESTROY_BLOCK,
                0,
                BlockIds.STONE.defaultState());
        checks.onBlockPlace(place);
        checks.onBlockBreak(dig);
        checks.queuePostFlyingBlockPlace(place);
        checks.queuePostFlyingBlockBreak(dig);
        checks.doChecksWithKnownLook();
    }

    private static Check probe(CultPlayer player, String name) {
        return new Check(
                player,
                CheckInfo.builder()
                        .name(name)
                        .stableKey("cult.test." + name.toLowerCase())
                        .build()) {};
    }

    private static LinkedHashMap<String, Object> group(String check) {
        return new LinkedHashMap<>(Map.of("checks", List.of(check), "commands", List.of("1:0 [alert]")));
    }

    private static void withJavaPlayer(Consumer<CultPlayer> body) {
        OfflinePlayers.installConfig();
        User user = TestUsers.create(new User.Profile(UUID.randomUUID(), "Unheld_Test"), new EmbeddedChannel());
        CultPlayer player = new CultPlayer(user);
        try {
            body.accept(player);
        } finally {
            OfflinePlayers.close(player);
        }
    }

    private static void skipUnheld(CultPlayer player) {
        player.punishmentManager.reload(withSkipUnheld(true));
    }

    /** The installed config with {@link Check#SKIP_UNHELD_KEY} set to {@code skip}. */
    private static ConfigManager withSkipUnheld(boolean skip) {
        ConfigManager installed = CultAPI.INSTANCE.getConfigManager().getConfig();
        return (ConfigManager) Proxy.newProxyInstance(
                ConfigManager.class.getClassLoader(), new Class<?>[] {ConfigManager.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getBooleanElse") && Check.SKIP_UNHELD_KEY.equals(args[0])) return skip;
                    return method.invoke(installed, args);
                });
    }

    private static List<Check> observeFlags(CultPlayer player) {
        List<Check> flagged = new ArrayList<>();
        player.observer = new PlayerObserver() {
            @Override
            public void flagged(Check check, double violations) {
                flagged.add(check);
            }
        };
        return flagged;
    }

    private static void input(CultPlayer player) {
        receive(
                player,
                new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_INPUT, INPUT));
    }

    private static boolean carry(CultPlayer player, int slot) {
        var packet = new ServerboundSetCarriedItem(slot);
        var event = new PacketReceiveEvent<>(
                player.user, ConnectionPhase.PLAY, ServerboundPackets.SET_CARRIED_ITEM, packet);
        receive(player, event);
        return event.isCancelled();
    }

    private static void receive(CultPlayer player, PacketReceiveEvent<?> event) {
        player.checkManager.dispatchEarlyReceive(event);
        player.checkManager.dispatchPrePredictionReceive(event);
        player.checkManager.dispatchReceiveHandlers(event);
    }
}
