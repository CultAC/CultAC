package ac.cult.cultac.cloud.transport;

import static ac.cult.cultac.cloud.transport.ConnectionFixture.await;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Globals;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Receiver;
import ac.cult.cultac.cloud.wire.IntakeWire;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/**
 * A socket's messages, each open for a while and ended by age, by a record that ends it or by the socket's loss, read
 * on the receiver as one zstd frame per socket.
 */
class CloudConnectionBatchTest {
    private static final UUID PLAYER = new UUID(1, 2);
    private static final long NEVER = Long.MAX_VALUE / 4;

    @Test
    void aJoinOnAQuietSocketGoesOutAtTheNextFlush() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver(timing(NEVER))) {
            AtomicLong generation = new AtomicLong(-1);
            CloudConnection connection = connect(receiver, generation);
            assertTrue(connection.send(generation.get(), frame(1), 0));
            assertNull(receiver.messages.poll(300, TimeUnit.MILLISECONDS), "a frame waits in the open message");

            assertTrue(connection.send(generation.get(), join(), 0));
            IntakeMessage frame = next(receiver);
            IntakeMessage join = next(receiver);
            assertEquals(IntakeMessage.KindCase.FRAME, frame.getKindCase());
            assertEquals(IntakeMessage.KindCase.JOIN, join.getKindCase());
            synchronized (receiver.wire) {
                assertEquals(1, receiver.wire.size(), "the frame before it rides the same message");
            }

            assertTrue(connection.send(generation.get(), frame(2), 0));
            assertNull(receiver.messages.poll(300, TimeUnit.MILLISECONDS), "a frame waits in the open message");
            assertTrue(connection.send(generation.get(), IntakeWire.leave(PLAYER), 0));
            frame = next(receiver);
            IntakeMessage leave = next(receiver);
            assertEquals(IntakeMessage.KindCase.FRAME, frame.getKindCase());
            assertEquals(IntakeMessage.KindCase.LEAVE, leave.getKindCase());
            synchronized (receiver.wire) {
                assertEquals(2, receiver.wire.size(), "the frame before it rides the same message");
            }
        }
    }

    @Test
    void aJoinThatOpensAMessageEndsIt() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver(timing(NEVER))) {
            AtomicLong generation = new AtomicLong(-1);
            CloudConnection connection = connect(receiver, generation);
            assertTrue(connection.send(generation.get(), join(), 0));
            IntakeMessage join = next(receiver);
            assertEquals(IntakeMessage.KindCase.JOIN, join.getKindCase());

            assertTrue(connection.send(generation.get(), frame(1), 0));
            assertNull(receiver.messages.poll(300, TimeUnit.MILLISECONDS), "the next frame opens a new message");
            assertTrue(connection.send(generation.get(), IntakeWire.leave(PLAYER), 0));
            assertEquals(1, next(receiver).getFrame().getSeq());
            assertEquals(IntakeMessage.KindCase.LEAVE, next(receiver).getKindCase());
            synchronized (receiver.wire) {
                assertEquals(2, receiver.wire.size());
            }
        }
    }

    @Test
    void aReloadRightAfterAMessageEndedStillClosesNormally(@TempDir Path folder) throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver(timing(NEVER))) {
            AtomicLong generation = new AtomicLong(-1);
            CloudConnection connection = connect(receiver, generation);
            long first = generation.get();
            assertTrue(connection.send(first, large(new Random(3), 1), 0));
            assertTrue(connection.send(first, IntakeWire.leave(PLAYER), 0));
            assertEquals(1, next(receiver).getFrame().getSeq());
            assertEquals(IntakeMessage.KindCase.LEAVE, next(receiver).getKindCase());

            reload(receiver, folder);
            assertEquals(
                    Integer.valueOf(1000),
                    receiver.closes.poll(5, TimeUnit.SECONDS),
                    "with no message open the socket still closes normally, after the last one is read");
            receiver.allowConnect("\"protocol\":5");
            await(() -> generation.get() > first, "reconnected");
        }
    }

    private static CloudConnection.Timing timing(long batchNanos) {
        return new CloudConnection.Timing(
                CloudConnection.Timing.DEFAULT.quietNanos(),
                CloudConnection.Timing.DEFAULT.idleNanos(),
                System::nanoTime,
                CloudConnection.Timing.DEFAULT.takeoverNanos(),
                batchNanos);
    }

    private static CloudConnection connect(Receiver receiver, AtomicLong generation) throws Exception {
        return connect(receiver, generation, new AtomicLong(-1));
    }

    private static CloudConnection connect(Receiver receiver, AtomicLong generation, AtomicLong disconnected)
            throws Exception {
        receiver.connections.configure(settings(receiver.url(), "test-key", List.of(5)));
        CloudConnection connection = receiver.connections.forServer("proxy.a");
        assertNotNull(connection);
        connection.register(PLAYER, new CloudConnection.Stream() {
            public void connected(long connected) {
                generation.set(connected);
            }

            public void disconnected(long ended) {
                disconnected.set(ended);
            }

            public void reply(long replied, IntakeWire.Reply reply) {}
        });
        receiver.allowConnect("\"protocol\":5");
        await(() -> generation.get() > 0, "connected");
        return connection;
    }

    /** Reloads the plugin config with a setting that changes the agent's config hash. */
    private static void reload(Receiver receiver, Path folder) throws Exception {
        Files.writeString(folder.resolve("config.yml"), "Reach:\n  threshold: 0.0006\n");
        Mockito.when(CultAPI.INSTANCE.getGrimPlugin().getDataFolder()).thenReturn(folder.toFile());
        receiver.connections.configure(settings(receiver.url(), "test-key", List.of(5)));
    }

    private static IntakeMessage next(Receiver receiver) throws InterruptedException {
        IntakeMessage message = receiver.messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(message, "no message within 5 s");
        return message;
    }

    /** A frame of 900 KiB that does not compress: one message, under the record limit, that fills socket buffers. */
    private static byte[] large(Random random, long seq) {
        byte[] payload = new byte[900 * 1024];
        random.nextBytes(payload);
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        builder.add(IntakeWire.SERVERBOUND, 0, payload, payload.length, 0, 0, 0);
        return builder.build(PLAYER, seq);
    }

    private static byte[] frame(long seq) {
        IntakeWire.FrameBuilder builder = new IntakeWire.FrameBuilder();
        builder.add(IntakeWire.SERVERBOUND, 0, new byte[] {1, 2, 3}, 3, 0, 0, 0);
        return builder.build(PLAYER, seq);
    }

    private static byte[] join() {
        return IntakeWire.join(PLAYER, 773, "vanilla", -64, 384, null, null, 0);
    }
}
