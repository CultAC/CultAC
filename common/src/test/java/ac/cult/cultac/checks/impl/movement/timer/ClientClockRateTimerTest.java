package ac.cult.cultac.checks.impl.movement.timer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A vanilla client paces ticks with DeltaTracker.Timer on its own Util.getMillis clock and runs at most ten a frame
 * (Minecraft#runTick), answering pings at the start of each frame before its ticks. Its clock runs at its quartz
 * oscillator's rate, so against the server's clock a vanilla client is a timer of that rate.
 */
class ClientClockRateTimerTest {
    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final long START = 1_000_000_000_000L;
    private static final long ONE_WAY = 20 * MS;
    private static final long JITTER = 2 * MS;
    private static final double FRAME_MS = 1000.0 / 60;

    @Test
    void aTickChargesFiftyMillisecondsLessTwoHundredPpm() {
        EmbeddedChannel channel = new EmbeddedChannel();
        CultPlayer player = player(channel);
        try {
            assertEquals(49_990_000L, player.checkManager.getListener(TimerCheck.class).tickCharge);
            assertEquals(49_990_000L, player.checkManager.getListener(VehicleTimer.class).tickCharge);
        } finally {
            close(player, channel);
        }
    }

    @Test
    void aToleranceOutsideItsRangeIsClamped() {
        assertEquals(50_000_000L, AbstractTimerCheck.tickCharge(-1));
        assertEquals(50L, AbstractTimerCheck.tickCharge(1_000_000));
    }

    @Test
    void theConfiguredToleranceReachesBothTimers() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        CultPlayer player = player(channel);
        Field installed = CultAPI.class.getDeclaredField("configManager");
        installed.setAccessible(true);
        Object original = installed.get(CultAPI.INSTANCE);
        ConfigManager config = mock(ConfigManager.class, call -> {
            if (call.getArguments().length != 2) return RETURNS_DEFAULTS.answer(call);
            boolean tolerance = AbstractTimerCheck.CLIENT_CLOCK_TOLERANCE_KEY.equals(call.getArgument(0));
            return tolerance ? 0 : call.getArgument(1);
        });
        BaseConfigManager manager = mock(BaseConfigManager.class);
        when(manager.getConfig()).thenReturn(config);
        try {
            installed.set(CultAPI.INSTANCE, manager);
            for (AbstractTimerCheck timer : List.of(
                    player.checkManager.getListener(TimerCheck.class),
                    player.checkManager.getListener(VehicleTimer.class))) {
                timer.reload();
                assertEquals(50_000_000L, timer.tickCharge, timer.getClass().getSimpleName());
            }
        } finally {
            installed.set(CultAPI.INSTANCE, original);
            close(player, channel);
        }
    }

    @Test
    void aVanillaClient90PpmFastNeverRunsAheadInEightHours() throws Exception {
        long ticks = 8 * 3600 * 20;
        assertEquals(List.of(), overBudgetTicks(1 + 90e-6, ticks, 200));
        assertTrue(!overBudgetTicks(1 + 90e-6, ticks, 0).isEmpty(), "a full 50 ms charge never caught the clock");
    }

    @Test
    void aTwoPercentTimerRunsAheadAsSoonAsWithFullTicks() throws Exception {
        long full = overBudgetTicks(1.02, 72_000, 0).get(0);
        long tolerated = overBudgetTicks(1.02, 72_000, 200).get(0);
        assertTrue(tolerated <= full * 1.02, "1.02x first ran ahead at tick " + tolerated + ", against " + full);
        assertTrue(tolerated >= full, "1.02x first ran ahead at tick " + tolerated + ", against " + full);
    }

    @Test
    void aTenthOfAPercentTimerRunsAhead() throws Exception {
        List<Long> overBudget = overBudgetTicks(1.001, 72_000, 200);
        assertTrue(overBudget.size() > 10, "1.001x ran ahead " + overBudget.size() + " times in an hour");
    }

    /** The client ticks on which TimerA found the balance ahead of the server's clock. */
    private static List<Long> overBudgetTicks(double clientRate, long clientTicks, int tolerancePpm) throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        CultPlayer player = player(channel);
        try {
            TimerCheck timer = player.checkManager.getListener(TimerCheck.class);
            long[] now = {START};
            timer.nanoTime = () -> now[0];
            timer.tickCharge = TICK - TICK / 1_000_000L * tolerancePpm;
            timer.timerBalanceRealTime = 0;
            timer.knownPlayerClockTime = START - 60_000 * MS;
            timer.lastMovementPlayerClock = START - 60_000 * MS;
            Field playerClock = CultPlayer.class.getDeclaredField("playerClockAtLeast");
            playerClock.setAccessible(true);

            List<Long> overBudget = new ArrayList<>();
            long tick = 0;
            for (Arrival arrival : vanillaClient(clientRate, clientTicks)) {
                now[0] = arrival.at;
                if (arrival.pingSentAt != 0) {
                    playerClock.setLong(player, arrival.pingSentAt);
                    timer.onTransactionResponse();
                    continue;
                }
                long before = timer.timerBalanceRealTime;
                timer.recordTimerEventForPacketDecision(false, true);
                // Only the over-budget branch takes back the charge it just added.
                if (timer.timerBalanceRealTime == before) overBudget.add(tick);
                tick++;
            }
            return overBudget;
        } finally {
            close(player, channel);
        }
    }

    private static CultPlayer player(EmbeddedChannel channel) {
        OfflineCultTestBootstrap.installConfig();
        User user = TestUsers.create(new User.Profile(UUID.randomUUID(), ".Clock_Rate_Test"), channel);
        CultPlayer player = new CultPlayer(user);
        player.setDisabled(true);
        return player;
    }

    private static void close(CultPlayer player, EmbeddedChannel channel) {
        player.onRemove();
        channel.runPendingTasks();
        channel.runScheduledPendingTasks();
        channel.finishAndReleaseAll();
    }

    private record Arrival(long at, long order, long pingSentAt) implements Comparable<Arrival> {
        @Override
        public int compareTo(Arrival other) {
            return at != other.at ? Long.compare(at, other.at) : Long.compare(order, other.order);
        }
    }

    /** Server pings every 50 ms; the client answers them and runs its due ticks once a frame, 60 frames a second. */
    private static Iterable<Arrival> vanillaClient(double clientRate, long clientTicks) {
        Random random = new Random(7);
        PriorityQueue<Arrival> arrivals = new PriorityQueue<>();
        long order = 0;
        long nextPing = START;
        List<long[]> pingsInFlight = new ArrayList<>();
        double frameAt = START;
        long lastMs = 0;
        float residual = 0;
        long ticked = 0;
        while (ticked < clientTicks) {
            long frame = (long) frameAt;
            while (nextPing <= frame) {
                pingsInFlight.add(new long[] {nextPing, nextPing + ONE_WAY + (long) (random.nextDouble() * JITTER)});
                nextPing += TICK;
            }
            long sendAt = frame + ONE_WAY + (long) (random.nextDouble() * JITTER);
            for (var it = pingsInFlight.iterator(); it.hasNext(); ) {
                long[] ping = it.next();
                if (ping[1] > frame) continue;
                arrivals.add(new Arrival(sendAt, order++, ping[0]));
                it.remove();
            }
            long clientMs = (long) ((frame - START) * clientRate / MS);
            residual += (float) (clientMs - lastMs) / 50.0F;
            lastMs = clientMs;
            int due = (int) residual;
            residual -= due;
            for (int i = 0; i < Math.min(10, due) && ticked < clientTicks; i++, ticked++) {
                arrivals.add(new Arrival(sendAt + i * 1_000L, order++, 0));
            }
            frameAt += FRAME_MS * MS / clientRate * (0.8 + 0.4 * random.nextDouble());
        }
        List<Arrival> ordered = new ArrayList<>(arrivals.size());
        while (!arrivals.isEmpty()) ordered.add(arrivals.poll());
        return ordered;
    }
}
