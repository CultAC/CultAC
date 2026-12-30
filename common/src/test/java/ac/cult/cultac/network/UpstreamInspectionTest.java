package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UpstreamInspectionTest {
    private static final byte[] KEY = "a network secret of some length".getBytes(StandardCharsets.UTF_8);
    private static final String HOST = "backend.example";

    private final List<CultConnection> inspected = new ArrayList<>();

    @BeforeEach
    void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
        UpstreamInspection.onInspected(inspected::add);
    }

    @AfterEach
    void removeListener() {
        UpstreamInspection.onInspected(null);
    }

    @Test
    void aValidMarkLeavesTheConnectionToTheExtensionAndTellsTheListener() {
        var connection = connection();
        ByteBuf received = unmark(connection, marked(), KEY);
        try {
            assertTrue(connection.inspectedUpstream());
            assertTrue(connection.excluded());
            assertEquals(List.of(connection), inspected);
            assertEquals(HOST, UpstreamInspection.Handshake.read(received).host(), "the server reads its own address");
        } finally {
            received.release();
            close(connection);
        }
    }

    @Test
    void aMarkUnderAnotherSecretIsInspectedAsJava() {
        var connection = connection();
        ByteBuf received =
                unmark(connection, marked(), "some other secret, also long".getBytes(StandardCharsets.UTF_8));
        try {
            assertFalse(connection.inspectedUpstream());
            assertFalse(connection.excluded());
            assertTrue(inspected.isEmpty());
            assertEquals(HOST, UpstreamInspection.Handshake.read(received).host());
        } finally {
            received.release();
            close(connection);
        }
    }

    @Test
    void aReplayedMarkIsInspectedAsJava() {
        ByteBuf mark = marked();
        ByteBuf copy = mark.copy();
        var first = connection();
        var second = connection();
        ByteBuf firstReceived = unmark(first, mark, KEY);
        ByteBuf secondReceived = unmark(second, copy, KEY);
        try {
            assertTrue(first.inspectedUpstream());
            assertFalse(second.inspectedUpstream());
            assertEquals(List.of(first), inspected);
        } finally {
            firstReceived.release();
            secondReceived.release();
            close(first);
            close(second);
        }
    }

    @Test
    void noSecretOnTheServerAcceptsNoMark() {
        var connection = connection();
        ByteBuf received = unmark(connection, marked(), null);
        try {
            assertFalse(connection.inspectedUpstream());
            assertTrue(inspected.isEmpty());
        } finally {
            received.release();
            close(connection);
        }
    }

    @Test
    void aConfigurationMarkIsValidOnceUnderItsSecretWithinTheWindow() {
        long now = System.currentTimeMillis();
        byte[] mark = UpstreamInspection.configurationToken(KEY, now);
        byte[] other = "some other secret, also long".getBytes(StandardCharsets.UTF_8);
        assertFalse(UpstreamInspection.validConfiguration(other, mark, now), "another secret");
        assertFalse(UpstreamInspection.validConfiguration(KEY, mark, now + 31_000), "made too long ago");
        assertFalse(UpstreamInspection.validConfiguration(KEY, mark, now - 31_000), "made too far ahead");
        assertFalse(UpstreamInspection.validConfiguration(KEY, Arrays.copyOf(mark, mark.length - 1), now), "cut short");
        byte[] changed = mark.clone();
        changed[9] ^= 1;
        assertFalse(UpstreamInspection.validConfiguration(KEY, changed, now), "another nonce under the same MAC");
        assertTrue(UpstreamInspection.validConfiguration(KEY, mark, now + 29_000));
        assertFalse(UpstreamInspection.validConfiguration(KEY, mark, now + 29_000), "a mark counts once");
    }

    @Test
    void aHandshakeMarkIsNoConfigurationMark() {
        ByteBuf marked = marked();
        try {
            String host = UpstreamInspection.Handshake.read(marked).host();
            String token = host.substring(host.indexOf(UpstreamInspection.MARKER) + UpstreamInspection.MARKER.length());
            byte[] bytes = Base64.getUrlDecoder().decode(token);
            assertFalse(UpstreamInspection.validConfiguration(KEY, bytes, System.currentTimeMillis()));
        } finally {
            marked.release();
        }
    }

    @Test
    void theConfigurationMarkIsACustomPayloadOnItsChannel() {
        byte[] token = UpstreamInspection.configurationToken(KEY, System.currentTimeMillis());
        ByteBuf frame = UpstreamInspection.configurationMark(UnpooledByteBufAllocator.DEFAULT, 2, token);
        try {
            assertEquals(2, Wire.readVarInt(frame));
            assertEquals(UpstreamInspection.CHANNEL, Wire.readIdentifier(frame));
            byte[] data = new byte[frame.readableBytes()];
            frame.readBytes(data);
            assertArrayEquals(token, data);
        } finally {
            frame.release();
        }
    }

    @Test
    void onlyAnInspectedSessionWithASecretIsMarkedInConfiguration() {
        var connection = connection();
        try {
            assertNull(
                    UpstreamInspection.configurationMark(connection, UnpooledByteBufAllocator.DEFAULT, KEY),
                    "a connection the extension does not inspect as Bedrock");
            assertNull(UpstreamInspection.configurationMark(connection, UnpooledByteBufAllocator.DEFAULT, null));
        } finally {
            close(connection);
        }
    }

    private static ByteBuf marked() {
        ByteBuf frame = handshakeFrame();
        ByteBuf marked = UpstreamInspection.mark(frame, UpstreamInspection.Handshake.read(frame), KEY);
        assertNotEquals(HOST, UpstreamInspection.Handshake.read(marked).host());
        return marked;
    }

    private static ByteBuf unmark(CultConnection connection, ByteBuf frame, byte[] key) {
        return UpstreamInspection.unmark(connection, frame, UpstreamInspection.Handshake.read(frame), key);
    }

    /** A login handshake: packet 0, protocol, server address, port, intent 2. */
    private static ByteBuf handshakeFrame() {
        ByteBuf frame = Unpooled.buffer();
        frame.writeByte(0);
        writeVarInt(frame, 775);
        byte[] host = HOST.getBytes(StandardCharsets.UTF_8);
        writeVarInt(frame, host.length);
        frame.writeBytes(host);
        frame.writeShort(25565);
        writeVarInt(frame, 2);
        return frame;
    }

    private static void writeVarInt(ByteBuf output, int value) {
        while ((value & ~0x7F) != 0) {
            output.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        output.writeByte(value);
    }

    private static CultConnection connection() {
        var channel = new EmbeddedChannel();
        return new CultConnection(
                OfflineCultTestBootstrap.platformConnection(),
                channel,
                CultAPI.INSTANCE.getNetworkManager().dispatcher(),
                ignored -> null);
    }

    private static void close(CultConnection connection) {
        var channel = (EmbeddedChannel) connection.channel();
        channel.close();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }
}
