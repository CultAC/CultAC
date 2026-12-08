package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A client frame that starts with none of its phase's packet IDs is the client's fault: the host disconnects that
 * client, so the frame is forwarded unread and is not a CultAC failure. Anyone can send one before a login completes,
 * so only a later one is logged, on a throttle of its own.
 */
class UnknownClientPacketTest {
    @BeforeEach
    void reportEveryFailure() {
        CultNetworkManager.failureThrottle(new LogThrottle());
    }

    @AfterEach
    void restoreThrottle() {
        CultNetworkManager.failureThrottle(new LogThrottle());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnknownOrUnreadableIdDuringTheHandshakeIsForwardedWithoutALog(boolean translated) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11, false)
                        : new RecordReceiveFixture(ProtocolVersion.V26_3, false);
                var logged = new LogSink()) {
            services.useNetwork(f.manager);
            f.phase(ConnectionPhase.HANDSHAKE);
            // The handshake phase has the intention alone, ID 0.
            f.forward(Unpooled.buffer().writeByte(1));
            // A VarInt that ends on a continuation byte.
            f.forward(Unpooled.buffer().writeByte(0x80));
            f.channel.checkException();

            assertEquals(List.of(), logged.records);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnknownIdAfterLoginIsForwardedWithOneWarningApartFromFailures(boolean translated) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11)
                        : new RecordReceiveFixture(ProtocolVersion.V26_3);
                var logged = new LogSink()) {
            services.useNetwork(f.manager);
            int unknown = f.data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                    .size();
            for (int i = 0; i < 3; i++) {
                ByteBuf frame = Unpooled.buffer();
                Wire.writeVarInt(frame, unknown);
                frame.writeBytes(new byte[] {1, 2, 3});
                f.forward(frame);
            }
            f.channel.checkException();

            assertEquals(
                    List.of("WARNING Not reading a PLAY packet from " + f.user.getName() + ": unknown ID " + unknown),
                    logged.records);

            // A failure of CultAC's own in the same minute still logs its trace.
            CultNetworkManager.reportFailure("inbound packet decoding", new IllegalStateException("codec"));
            assertEquals(2, logged.records.size(), logged.records.toString());
            String failure = logged.records.get(1);
            assertTrue(failure.startsWith("SEVERE CultAC failure in inbound packet decoding"), failure);
            assertTrue(failure.contains("\tat "), failure);
        }
    }

    private static final class LogSink extends Handler implements AutoCloseable {
        private final Logger logger = LogUtil.getLogger();
        final List<String> records = new ArrayList<>();

        LogSink() {
            logger.addHandler(this);
        }

        @Override
        public void publish(LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue())
                records.add(record.getLevel() + " " + record.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {
            logger.removeHandler(this);
        }
    }
}
