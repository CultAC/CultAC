package ac.cult.cultac.cloud.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.cloud.wire.IntakeWire;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * Frames sent in arrays from {@link CloudConnection#frame}, longer than their records: each array is reused once the
 * socket wrote or refused it, and the service reads what it reads for the same records sent whole.
 */
class PooledFramesTest {
    private static final UUID PLAYER = new UUID(1, 2);

    @Test
    void entriesInLongerArraysAreCutAsTheirRecordsAre() {
        Random random = new Random(9);
        Queue<CloudConnection.Queued> wholeQueue = new ConcurrentLinkedQueue<>();
        Queue<CloudConnection.Queued> pooledQueue = new ConcurrentLinkedQueue<>();
        QueuedBytes wholeBytes = new QueuedBytes(new AtomicLong());
        QueuedBytes pooledBytes = new QueuedBytes(new AtomicLong());
        CloudConnection.Batch wholeBatch = new CloudConnection.Batch();
        CloudConnection.Batch pooledBatch = new CloudConnection.Batch();
        byte[] join = IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, null, 0);
        int limit = 6000;
        for (int round = 0; round < 2000; round++) {
            byte[] record;
            boolean frame = random.nextInt(8) != 0;
            if (frame) record = builder(random).build(PLAYER, round);
            else record = random.nextBoolean() ? join : IntakeWire.leave(PLAYER);
            long generation = random.nextInt(10) == 0 ? 2 : 1;
            long resolvedExtra = random.nextInt(4) == 0 ? random.nextInt(3000) : 0;
            wholeQueue.add(new CloudConnection.Queued(generation, record, resolvedExtra));
            wholeBytes.addAndGet(record.length);
            if (frame) {
                byte[] array = new byte[record.length + 1 + random.nextInt(2 * limit)];
                for (int at = record.length; at < array.length; at += join.length)
                    System.arraycopy(join, 0, array, at, Math.min(join.length, array.length - at));
                System.arraycopy(record, 0, array, 0, record.length);
                pooledQueue.add(new CloudConnection.Queued(generation, array, record.length, resolvedExtra, true));
            } else pooledQueue.add(new CloudConnection.Queued(generation, record, resolvedExtra));
            pooledBytes.addAndGet(record.length);
            if (random.nextInt(3) != 0) continue;
            while (true) {
                List<CloudConnection.Queued> wholePart = new ArrayList<>();
                List<CloudConnection.Queued> pooledPart = new ArrayList<>();
                int wholeTaken =
                        CloudConnection.nextPart(wholeQueue, wholeBytes, 1, limit, limit, wholeBatch, wholePart);
                int pooledTaken =
                        CloudConnection.nextPart(pooledQueue, pooledBytes, 1, limit, limit, pooledBatch, pooledPart);
                assertEquals(wholeTaken, pooledTaken);
                assertEquals(wholeBatch.full, pooledBatch.full);
                assertEquals(wholeBytes.get(), pooledBytes.get());
                assertEquals(wholePart.size(), pooledPart.size());
                for (int i = 0; i < wholePart.size(); i++) {
                    CloudConnection.Queued pooled = pooledPart.get(i);
                    assertArrayEquals(wholePart.get(i).record(), Arrays.copyOf(pooled.record(), pooled.length()));
                }
                wholeBytes.addAndGet(-wholeTaken);
                pooledBytes.addAndGet(-pooledTaken);
                if (!wholeBatch.full) break;
                wholeBatch.clear();
                pooledBatch.clear();
            }
        }
    }

    /** A frame of one to eight records of up to 1500 bytes. */
    private static IntakeWire.FrameBuilder builder(Random random) {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        for (int i = 0, records = 1 + random.nextInt(8); i < records; i++) {
            byte[] payload = new byte[random.nextInt(1500)];
            random.nextBytes(payload);
            builder.add(IntakeWire.CLIENTBOUND, random.nextInt(50_000), payload, payload.length, 1, 0, 0);
        }
        return builder;
    }
}
