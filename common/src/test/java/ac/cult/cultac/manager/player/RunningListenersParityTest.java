package ac.cult.cultac.manager.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.checks.type.RotationListener;
import ac.cult.cultac.checks.type.VehicleListener;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.PositionUpdate;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The movement loops call the same listeners in the same order as loops that ask each listener whether it runs, through
 * holds, {@code skip-unheld-checks} switches and platform changes between packets.
 */
class RunningListenersParityTest {
    private static final List<String> LOOPS = List.of("position", "rotation", "vehicle", "prediction");
    private static final List<String> ARRAYS = List.of(
            "positionUpdateListeners",
            "rotationListeners",
            "vehicleListeners",
            "predictionListeners",
            "pseudoListeners");

    @Test
    void probeDispatchMatchesThePerListenerLoops() {
        for (long seed = 1; seed <= 4; seed++) {
            long run = seed;
            withPlayer(player -> dispatchParity(player, new Random(run)));
        }
    }

    @Test
    void runningArraysOfTheRealListenersMatchThePerListenerFilter() {
        withPlayer(player -> {
            CheckManager manager = player.checkManager;
            List<Check> checks = new ArrayList<>(manager.getAllChecks());
            checks.sort(Comparator.comparing(check -> check.getClass().getName()));
            Random random = new Random(7);
            Set<Integer> sizes = new HashSet<>();
            for (int step = 0; step < 400; step++) {
                int action = random.nextInt(10);
                if (action < 7) {
                    for (int i = random.nextInt(8); i >= 0; i--) {
                        checks.get(random.nextInt(checks.size())).hold(random.nextBoolean(), manager.skipsUnheld());
                    }
                } else if (action < 9) {
                    switchSkip(manager, checks, random);
                } else {
                    togglePlatform(player);
                }
                refresh(manager);
                for (String array : ARRAYS) {
                    List<Object> expected = legacyFilter(player, array);
                    assertEquals(expected, field(manager, "running" + capitalized(array)), array + " at step " + step);
                    if (array.equals("rotationListeners")) sizes.add(expected.size());
                }
            }
            assertTrue(sizes.size() > 2, "the holds never changed which listeners run: " + sizes);
        });
    }

    private static void dispatchParity(CultPlayer player, Random random) {
        CheckManager manager = player.checkManager;
        List<String> log = new ArrayList<>();
        List<Probe> probes = new ArrayList<>();
        List<CheckListener> listeners = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String name = "p" + i;
            CheckListener listener = switch (i % 4) {
                case 0 -> new Probe(player, name, log);
                case 1 -> new BedrockProbe(player, name, log);
                case 2 -> new UnheldProbe(player, name, log);
                default -> new Plain(name, log);
            };
            if (listener instanceof Probe probe) probes.add(probe);
            listeners.add(listener);
        }
        install(manager, "positionUpdateListeners", shuffled(listeners, random), CheckListener.class);
        install(manager, "rotationListeners", shuffled(listeners, random), RotationListener.class);
        install(manager, "vehicleListeners", shuffled(listeners, random), VehicleListener.class);
        install(manager, "predictionListeners", shuffled(listeners, random), PostPredictionListener.class);
        install(manager, "pseudoListeners", shuffled(listeners, random), PostPredictionListener.class);

        Set<Integer> sizes = new HashSet<>();
        for (int step = 0; step < 3000; step++) {
            int action = random.nextInt(20);
            if (action < 5) {
                Probe probe = probes.get(random.nextInt(probes.size()));
                probe.hold(random.nextBoolean(), action == 0 ? random.nextBoolean() : manager.skipsUnheld());
            } else if (action < 7) {
                switchSkip(manager, probes, random);
            } else if (action == 7) {
                togglePlatform(player);
            } else {
                String loop = LOOPS.get(random.nextInt(LOOPS.size()));
                log.clear();
                legacyDispatch(player, loop);
                List<String> expected = new ArrayList<>(log);
                log.clear();
                dispatch(manager, loop);
                assertEquals(expected, log, loop + " at step " + step);
                if (loop.equals("position")) sizes.add(expected.size());
            }
        }
        assertTrue(sizes.size() > 2, "the holds never changed which listeners run: " + sizes);
    }

    /** Turns {@code skip-unheld-checks} over as a punishments reload does, raising it before the holds apply. */
    private static void switchSkip(CheckManager manager, List<? extends Check> checks, Random random) {
        boolean skip = !manager.skipsUnheld();
        if (skip) manager.skipUnheld(true);
        for (Check check : checks) check.hold(random.nextBoolean(), skip);
        if (!skip) manager.skipUnheld(false);
    }

    private static void togglePlatform(CultPlayer player) {
        player.movementPlatform =
                player.isBedrockMovement() ? MovementPlatform.JAVA : MovementPlatform.BEDROCK;
    }

    private static void dispatch(CheckManager manager, String loop) {
        switch (loop) {
            case "position" -> manager.onPositionUpdate(null);
            case "rotation" -> manager.onRotationUpdate(null);
            case "vehicle" -> manager.onVehiclePositionUpdate(null);
            default -> manager.onPredictionFinish(null);
        }
    }

    /** The movement loops as they asked each listener, when reached, whether it runs for the player. */
    private static void legacyDispatch(CultPlayer player, String loop) {
        CheckManager manager = player.checkManager;
        boolean bedrock = player.isBedrockMovement();
        boolean skips = manager.skipsUnheld();
        switch (loop) {
            case "position" -> {
                for (Object check : field(manager, "positionUpdateListeners")) {
                    if (skips && !runs(check) || bedrock && !dispatchesOnBedrock(check)) continue;
                    ((CheckListener) check).onPositionUpdate(null);
                }
            }
            case "rotation" -> {
                for (Object check : field(manager, "rotationListeners")) {
                    if (skips && !runs(check) || bedrock && !dispatchesOnBedrock(check)) continue;
                    ((RotationListener) check).process((RotationUpdate) null);
                }
            }
            case "vehicle" -> {
                for (Object check : field(manager, "vehicleListeners")) {
                    if (skips && !runs(check) || !shouldDispatch(player, check)) continue;
                    ((VehicleListener) check).process((VehiclePositionUpdate) null);
                }
            }
            default -> {
                for (Object check : field(manager, "predictionListeners")) {
                    if (skips && !runs(check) || bedrock && !dispatchesOnBedrock(check)) continue;
                    ((PostPredictionListener) check).onPredictionComplete(null);
                }
                for (Object check : field(manager, "pseudoListeners")) {
                    if (skips && !runs(check) || bedrock && !dispatchesOnBedrock(check)) continue;
                    if (!MovementProfiles.forPlayer(player).shouldRunPseudoCheck(check.getClass())) continue;
                    ((PostPredictionListener) check).onPredictionComplete(null);
                }
            }
        }
    }

    /** The listeners of {@code array} the per-listener loop calls, in order. */
    private static List<Object> legacyFilter(CultPlayer player, String array) {
        CheckManager manager = player.checkManager;
        boolean bedrock = player.isBedrockMovement();
        boolean skips = manager.skipsUnheld();
        List<Object> called = new ArrayList<>();
        for (Object check : field(manager, array)) {
            if (skips && !runs(check)) continue;
            if (array.equals("vehicleListeners") ? !shouldDispatch(player, check) : bedrock && !dispatchesOnBedrock(check))
                continue;
            if (array.equals("pseudoListeners")
                    && !MovementProfiles.forPlayer(player).shouldRunPseudoCheck(check.getClass())) continue;
            called.add(check);
        }
        return called;
    }

    private static boolean runs(Object listener) {
        return !(listener instanceof Check check) || check.runs();
    }

    private static boolean dispatchesOnBedrock(Object listener) {
        return !(listener instanceof Check check) || check.isBedrockSupported();
    }

    private static boolean shouldDispatch(CultPlayer player, Object listener) {
        return !(listener instanceof Check check) || !player.isBedrockMovement() || check.isBedrockSupported();
    }

    private static List<CheckListener> shuffled(List<CheckListener> listeners, Random random) {
        List<CheckListener> order = new ArrayList<>(listeners.subList(0, 10 + random.nextInt(listeners.size() - 9)));
        Collections.shuffle(order, random);
        return order;
    }

    private static void install(CheckManager manager, String name, List<CheckListener> listeners, Class<?> type) {
        Object[] array = (Object[]) Array.newInstance(type, listeners.size());
        for (int i = 0; i < array.length; i++) array[i] = listeners.get(i);
        try {
            Field field = CheckManager.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(manager, array);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static List<Object> field(CheckManager manager, String name) {
        try {
            Field field = CheckManager.class.getDeclaredField(name);
            field.setAccessible(true);
            return Arrays.asList((Object[]) field.get(manager));
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void refresh(CheckManager manager) {
        try {
            Method refresh = CheckManager.class.getDeclaredMethod("refreshRunningListeners");
            refresh.setAccessible(true);
            refresh.invoke(manager);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String capitalized(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static void withPlayer(Consumer<CultPlayer> body) {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = new CultPlayer(
                TestUsers.create(new User.Profile(UUID.randomUUID(), "Running_Test"), new EmbeddedChannel()));
        try {
            body.accept(player);
        } finally {
            OfflinePlayers.close(player);
        }
    }

    /** Notes each loop that hands it an update. */
    private static class Probe extends Check implements RotationListener, VehicleListener, PostPredictionListener {
        private final String name;
        private final List<String> log;

        private Probe(CultPlayer player, String name, List<String> log) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("RunningProbe" + name)
                            .stableKey("cult.test.running_probe_" + name)
                            .build());
            this.name = name;
            this.log = log;
        }

        @Override
        public void onPositionUpdate(PositionUpdate positionUpdate) {
            log.add(name + " position");
        }

        @Override
        public void process(RotationUpdate rotationUpdate) {
            log.add(name + " rotation");
        }

        @Override
        public void process(VehiclePositionUpdate vehicleUpdate) {
            log.add(name + " vehicle");
        }

        @Override
        public void onPredictionComplete(PredictionComplete predictionComplete) {
            log.add(name + " prediction");
        }
    }

    @BedrockSupported
    private static final class BedrockProbe extends Probe {
        private BedrockProbe(CultPlayer player, String name, List<String> log) {
            super(player, name, log);
        }
    }

    @RunsUnheld
    private static final class UnheldProbe extends Probe {
        private UnheldProbe(CultPlayer player, String name, List<String> log) {
            super(player, name, log);
        }
    }

    /** A listener that is not a check. */
    private record Plain(String name, List<String> log)
            implements RotationListener, VehicleListener, PostPredictionListener {
        @Override
        public void onPositionUpdate(PositionUpdate positionUpdate) {
            log.add(name + " position");
        }

        @Override
        public void process(RotationUpdate rotationUpdate) {
            log.add(name + " rotation");
        }

        @Override
        public void process(VehiclePositionUpdate vehicleUpdate) {
            log.add(name + " vehicle");
        }

        @Override
        public void onPredictionComplete(PredictionComplete predictionComplete) {
            log.add(name + " prediction");
        }
    }
}
