package ac.cult.cultac.cloud.transport;

import static ac.cult.cultac.cloud.transport.ConnectionFixture.CHUNK;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.DATA;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.LOGIN;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.SPAWN;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.TICK_END;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.await;
import static ac.cult.cultac.cloud.transport.ConnectionFixture.settings;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.capture.CaptureStream;
import ac.cult.cultac.cloud.intake.v3.Capture;
import ac.cult.cultac.cloud.intake.v3.Event;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Replies;
import ac.cult.cultac.cloud.intake.v3.Reply;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Globals;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Receiver;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.codec.entity.AddEntityCodec;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import com.google.protobuf.ByteString;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CloudConnectionLoginTest {
    private static final UUID PLAYER = new UUID(3, 4);
    private static final CaptureStream.Session SESSION = new CaptureStream.Session(7, 0, "minecraft:overworld", true);

    @Test
    void findingsAreCountedAndNeverReachAStream() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver()) {
            receiver.connections.configure(settings(receiver.url(), "test-key", CloudSettings.PROTOCOLS));
            CloudConnection connection = receiver.connections.forServer("proxy.a");
            assertNotNull(connection);
            Recorder player = new Recorder();
            connection.register(PLAYER, player);
            byte[] event = Replies.newBuilder()
                    .addReplies(Reply.newBuilder()
                            .setEvent(Event.newBuilder()
                                    .setPlayer(ByteString.copyFrom(IntakeWire.uuid(PLAYER)))
                                    .setCheckId("speed")))
                    .build()
                    .toByteArray();
            receiver.allowConnect();
            Channel socket = receiver.handshakes.poll(5, TimeUnit.SECONDS);
            assertNotNull(socket);
            player.next(player.connected);
            socket.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(event)));
            socket.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(event)));
            await(() -> connection.summary().contains(", 2 findings received"), "both findings counted");
            assertTrue(player.replies.isEmpty());
        }
    }

    @Test
    void aReplySentAsTheSocketOpensIsRead() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver()) {
            receiver.greeting = Replies.newBuilder()
                    .addReplies(Reply.newBuilder()
                            .setEvent(Event.newBuilder()
                                    .setPlayer(ByteString.copyFrom(IntakeWire.uuid(PLAYER)))
                                    .setCheckId("speed")))
                    .build()
                    .toByteArray();
            receiver.connections.configure(settings(receiver.url(), "test-key", CloudSettings.PROTOCOLS));
            CloudConnection connection = receiver.connections.forServer("proxy.a");
            assertNotNull(connection);
            receiver.allowConnect();
            await(() -> connection.summary().contains(", 1 findings received"), "the first reply read");
        }
    }

    @Test
    void firstPlayerCarriesLoginChunkAndZombie() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver()) {
            receiver.connections.configure(settings(receiver.url(), "test-key", CloudSettings.PROTOCOLS));
            CloudConnection connection = receiver.connections.forServer("proxy.a");
            PlayerStream player = new PlayerStream(connection);
            synchronized (player) {
                player.stream.prepare(player.sink(-1));
                connection.register(PLAYER, player);
                player.stream.observe(SESSION, -64, 384, 1_000);
                player.stream.tap(IntakeWire.CLIENTBOUND, LOGIN, new byte[] {(byte) LOGIN}, 1_000, -64, 384, SESSION);
                player.stream.tap(IntakeWire.CLIENTBOUND, CHUNK, new byte[] {(byte) CHUNK}, 2_000, -64, 384, SESSION);
                player.stream.tap(IntakeWire.CLIENTBOUND, SPAWN, zombie(), 3_000, -64, 384, SESSION);
                player.stream.tap(IntakeWire.SERVERBOUND, TICK_END, new byte[] {(byte) TICK_END}, 4_000, 0, 0, null);
                player.stream.cut(50_001_000);
                player.stream.verdict(1, 1, 1L << IntakeWire.FLYING, List.of(), null, List.of(), null);
            }
            receiver.allowConnect();
            IntakeMessage join = receiver.take(IntakeMessage.KindCase.JOIN);
            IntakeMessage frame = receiver.take(IntakeMessage.KindCase.FRAME);
            assertFalse(join.getJoin().getResumed());
            assertEquals(0, frame.getFrame().getSeq());
            assertEquals(
                    List.of(3, 6, 2, 2, 1, 5),
                    frame.getFrame().getRecordsList().stream()
                            .map(record -> record.getBodyCase().getNumber())
                            .toList());
            byte[] spawn = frame.getFrame().getRecords(3).getClientbound().toByteArray();
            assertArrayEquals(zombie(), spawn);
            ByteBuf body = Unpooled.wrappedBuffer(spawn);
            try {
                assertEquals(SPAWN, Wire.readVarInt(body));
                var entity = new AddEntityCodec()
                        .read(
                                body,
                                new ProtocolContext(
                                        ClientboundPackets.ADD_ENTITY,
                                        DATA,
                                        ConnectionPhase.PLAY,
                                        "minecraft:add_entity",
                                        256,
                                        0));
                assertEquals("minecraft:zombie", entity.entityType());
                assertEquals(42, entity.entityId());
                assertEquals(new Vec3d(2, 64, 3), entity.position());
            } finally {
                body.release();
            }
            assertEquals(
                    1L << IntakeWire.FLYING,
                    frame.getFrame().getRecords(5).getVerdict().getConditions());
            assertEquals(49_997, frame.getFrame().getRecords(5).getAdvanceNanos());
            synchronized (player) {
                player.stream.leave(100_001_000);
            }
            receiver.take(IntakeMessage.KindCase.LEAVE);
            assertEquals(0, player.held.get());
        }
    }

    @Test
    void socketReconnectStartsAFreshSessionForAnOnlinePlayer() throws Exception {
        try (Globals globals = new Globals();
                Receiver receiver = new Receiver()) {
            receiver.connections.configure(settings(receiver.url(), "test-key", CloudSettings.PROTOCOLS));
            CloudConnection connection = receiver.connections.forServer("proxy.a");
            PlayerStream player = new PlayerStream(connection);
            synchronized (player) {
                player.stream.prepare(player.sink(-1));
                player.stream.tap(IntakeWire.CLIENTBOUND, SPAWN, zombie(), 1_000, -64, 384, SESSION);
                player.stream.cut(2_000);
                connection.register(PLAYER, player);
            }
            receiver.allowConnect();
            receiver.take(IntakeMessage.KindCase.JOIN);
            assertNotNull(player.captures.poll(5, TimeUnit.SECONDS));
            Channel old = receiver.handshakes.poll(5, TimeUnit.SECONDS);
            assertNotNull(old);
            old.close().sync();
            assertNotNull(player.disconnects.poll(5, TimeUnit.SECONDS));
            receiver.allowConnect();
            receiver.take(IntakeMessage.KindCase.JOIN);
            assertNotNull(player.captures.poll(5, TimeUnit.SECONDS));
            synchronized (player) {
                player.stream.tap(IntakeWire.CLIENTBOUND, CHUNK, new byte[] {(byte) CHUNK}, 40_000, -64, 384, SESSION);
                player.stream.cut(50_000);
                player.stream.verdict(2, 2, 0, List.of(), null, List.of(), null);
            }
            IntakeMessage frame = receiver.take(IntakeMessage.KindCase.FRAME);
            assertEquals(0, frame.getFrame().getSeq());
            assertEquals(2, frame.getFrame().getRecordsCount());
            assertArrayEquals(
                    new byte[] {(byte) CHUNK},
                    frame.getFrame().getRecords(0).getClientbound().toByteArray());
            assertEquals(0, player.held.get());
        }
    }

    static byte[] zombie() {
        ByteBuf packet = Unpooled.buffer();
        try {
            Wire.writeVarInt(packet, SPAWN);
            Wire.writeVarInt(packet, 42);
            Wire.writeUuid(packet, new UUID(5, 6));
            Wire.writeVarInt(packet, DATA.registry("minecraft:entity_type").id("minecraft:zombie"));
            packet.writeDouble(2).writeDouble(64).writeDouble(3);
            Wire.writeLpVec3(packet, new Vec3d(0, 0, 0));
            packet.writeByte(0).writeByte(0).writeByte(0);
            Wire.writeVarInt(packet, 0);
            return ByteBufUtil.getBytes(packet);
        } finally {
            packet.release();
        }
    }

    private static final class PlayerStream implements CloudConnection.Stream {
        final CaptureStream stream = new CaptureStream(PLAYER);
        final CloudConnection connection;
        final BlockingQueue<Long> disconnects = new LinkedBlockingQueue<>();
        final BlockingQueue<Boolean> captures = new LinkedBlockingQueue<>();
        final AtomicLong held = new AtomicLong();
        long generation = -1;

        PlayerStream(CloudConnection connection) {
            this.connection = connection;
        }

        CaptureStream.Sink sink(long generation) {
            return new CaptureStream.Sink() {
                public boolean send(byte[] record) {
                    return connection.send(generation, record, 0);
                }

                public boolean hold(long bytes) {
                    held.addAndGet(bytes);
                    return true;
                }

                public void release(long bytes) {
                    held.addAndGet(-bytes);
                }

                public int maxFrameBytes() {
                    return connection.maxFrameBytes();
                }
            };
        }

        public synchronized void connected(long generation) {
            if (this.generation == generation) return;
            this.generation = generation;
            stream.join(
                    sink(generation),
                    IntakeWire.join(PLAYER, 777, "vanilla", -64, 384, null, null, 0),
                    30_000,
                    SESSION);
        }

        public synchronized void disconnected(long generation) {
            stream.reset();
            disconnects.add(generation);
        }

        public synchronized void reply(long generation, IntakeWire.Reply reply) {
            if (generation != this.generation) return;
            if (reply instanceof IntakeWire.Capture capture) {
                stream.capture(capture.serverbound(), capture.clientbound(), capture.dimension());
                captures.add(true);
            }
        }
    }

    /** A player's stream that records each generation it is told of. */
    static final class Recorder implements CloudConnection.Stream {
        final BlockingQueue<Long> connected = new LinkedBlockingQueue<>();
        final BlockingQueue<Long> disconnected = new LinkedBlockingQueue<>();
        final BlockingQueue<Long> replies = new LinkedBlockingQueue<>();

        public void connected(long generation) {
            connected.add(generation);
        }

        public void disconnected(long generation) {
            disconnected.add(generation);
        }

        public void reply(long generation, IntakeWire.Reply reply) {
            replies.add(generation);
        }

        long next(BlockingQueue<Long> queue) throws InterruptedException {
            Long generation = queue.poll(10, TimeUnit.SECONDS);
            assertNotNull(generation);
            return generation;
        }
    }
}
