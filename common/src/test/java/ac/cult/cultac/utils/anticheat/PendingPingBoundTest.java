package ac.cult.cultac.utils.anticheat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * A vanilla client on a lagging link as the pending-ping bound sees it. The server writes a ping every tick and the
 * watchdog runs every 60 ms; the client answers each ping when it arrives and sends a move every tick. Each direction
 * delivers in order. A setback is a teleport and its ping, pending until that ping is answered.
 */
class PendingPingBoundTest {
    private static final int BOUND_MS = 1000;
    private static final int RUN_MS = 60_000;
    private static final int SPIKE_AT = 20_000;
    private static final long BASE_NANOS = 1_000_000_000_000L;

    @Test
    void steadyLatencyUpToNineHundredMsIsNeverSetBack() {
        for (int rtt : new int[] {50, 300, 500, 800, 900}) {
            int oneWay = rtt / 2;
            assertEquals(0, setbacks(t -> oneWay, t -> oneWay, false), rtt + " ms");
        }
    }

    @Test
    void aDownstreamSpikeWhileMovingIsSetBackOnce() {
        for (int base : new int[] {150, 400}) {
            for (int spike : new int[] {2_000, 3_000, 5_000}) {
                String at = "base " + base + " spike " + spike;
                assertEquals(1, setbacks(spiked(base, spike), t -> base, false), at);
                assertEquals(1, setbacks(spiked(base, spike), t -> base, true), at + " split reads");
            }
        }
    }

    @Test
    void anUpstreamSpikeIsNotSetBack() {
        for (int base : new int[] {150, 400}) {
            for (int spike : new int[] {2_000, 3_000, 5_000}) {
                String at = "base " + base + " spike " + spike;
                assertEquals(0, setbacks(t -> base, spiked(base, spike), false), at);
                assertTrue(setbacks(t -> base, spiked(base, spike), true) <= 1, at + " split reads");
            }
        }
    }

    @Test
    void oneLostServerToClientSegmentAtFiveHundredMsIsSetBackOnce() {
        // The lost segment is resent one round trip plus 100 ms later; everything written after it waits for it.
        assertEquals(1, setbacks(spiked(250, 600), t -> 250, false));
        assertEquals(1, setbacks(spiked(250, 600), t -> 250, true), "split reads");
    }

    /** {@code base} ms, except that nothing sent during the spike arrives before it ends. */
    private static IntUnaryOperator spiked(int base, int spike) {
        return t -> t >= SPIKE_AT && t < SPIKE_AT + spike ? SPIKE_AT + spike - t + base : base;
    }

    private static int setbacks(IntUnaryOperator down, IntUnaryOperator up, boolean splitReads) {
        Network network = new Network(down, up, splitReads);
        network.run(RUN_MS);
        return network.setbacks;
    }

    private static final class Network {
        private final IntUnaryOperator down;
        private final IntUnaryOperator up;
        private final boolean splitReads;
        private final PendingPingBound bound = new PendingPingBound();
        /** Packets in flight as {arrival ms, ping id or -1 for a move}; each direction keeps its order. */
        private final ArrayDeque<int[]> toClient = new ArrayDeque<>();
        private final ArrayDeque<int[]> toServer = new ArrayDeque<>();
        private final ArrayDeque<long[]> pending = new ArrayDeque<>();
        private final ArrayDeque<Long> moves = new ArrayDeque<>();
        private final ArrayDeque<Integer> heldPongs = new ArrayDeque<>();
        private int lastToClient;
        private int lastToServer;
        private int nextPing = 1;
        private int answered;
        private int setbackProof = -1;
        private int holdPongsFrom = Integer.MAX_VALUE;
        int setbacks;
        int firstSetbackAt = -1;
        int lastSetbackAt = -1;
        int minSetbackGap = Integer.MAX_VALUE;
        int movesAfterAcceptance;

        Network(IntUnaryOperator down, IntUnaryOperator up, boolean splitReads) {
            this.down = down;
            this.up = up;
            this.splitReads = splitReads;
        }

        void holdPongsFrom(int t) {
            holdPongsFrom = t;
        }

        void run(int durationMs) {
            for (int t = 0; t <= durationMs; t++) {
                clientReceives(t);
                if (t % 50 == 25) sendToServer(t, -1);
                serverReceives(t);
                if (t % 50 == 0) ping(t);
            }
        }

        private void clientReceives(int t) {
            while (!toClient.isEmpty() && toClient.peek()[0] <= t) {
                int id = toClient.poll()[1];
                if (t >= holdPongsFrom) heldPongs.add(id);
                else sendToServer(t, id);
            }
        }

        private void serverReceives(int t) {
            int arrived = 0;
            for (int[] packet : toServer) {
                if (packet[0] > t) break;
                arrived++;
            }
            int firstRead = splitReads && arrived > 1 ? arrived / 2 : arrived;
            for (int i = 0; i < firstRead; i++) read(t, toServer.poll());
            if (t % 60 == 0 || firstRead < arrived) watchdog(t);
            for (int i = firstRead; i < arrived; i++) read(t, toServer.poll());
        }

        private void read(int t, int[] packet) {
            if (packet[1] < 0) {
                moves.add(nanos(t));
                if (moves.size() > 20) moves.poll();
                if (setbackProof >= 0 && answered >= setbackProof) movesAfterAcceptance++;
                return;
            }
            while (!pending.isEmpty() && pending.peek()[0] <= packet[1]) pending.poll();
            answered = packet[1];
        }

        private void watchdog(int t) {
            long owedSince = pending.isEmpty() ? 0 : pending.peek()[1];
            bound.advance(nanos(t), owedSince, answered, BOUND_MS);
            if (setbackProof > answered) return;
            long lastTick = moves.isEmpty() ? 0 : moves.peekLast();
            if (bound.overdueMs(nanos(t), owedSince, lastTick, BOUND_MS) < 0) return;
            setbacks++;
            if (firstSetbackAt < 0) firstSetbackAt = t;
            if (lastSetbackAt >= 0) minSetbackGap = Math.min(minSetbackGap, t - lastSetbackAt);
            lastSetbackAt = t;
            setbackProof = ping(t);
            bound.fired(nanos(t), setbackProof);
        }

        private int ping(int t) {
            int id = nextPing++;
            pending.add(new long[] {id, nanos(t)});
            lastToClient = Math.max(lastToClient, t + down.applyAsInt(t));
            toClient.add(new int[] {lastToClient, id});
            return id;
        }

        private void sendToServer(int t, int id) {
            lastToServer = Math.max(lastToServer, t + up.applyAsInt(t));
            toServer.add(new int[] {lastToServer, id});
        }

        private static long nanos(int t) {
            return BASE_NANOS + t * 1_000_000L;
        }
    }
}
