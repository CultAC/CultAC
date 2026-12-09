package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import java.util.ArrayList;
import java.util.Arrays;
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
 * A host frame whose ID is no clientbound packet of the connection's phase, such as a play disconnect another plugin
 * writes before the handshake ends, has no type or route: it is forwarded unchanged and is not a CultAC failure.
 */
class ForeignPhaseFrameTest {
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
    void aPlayDisconnectWrittenDuringTheHandshakeIsForwardedUnchanged(boolean translated) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11, false)
                        : new RecordReceiveFixture(ProtocolVersion.V26_3, false);
                var failures = new SevereSink()) {
            services.useNetwork(f.manager);
            f.phase(ConnectionPhase.HANDSHAKE);
            int id = f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                    .id("minecraft:disconnect");
            assertTrue(id >= 0);
            // The reason is a nameless string tag.
            ByteBuf disconnect = Unpooled.buffer();
            Wire.writeVarInt(disconnect, id);
            disconnect.writeBytes(new byte[] {8, 0, 1, 'x'});
            byte[] written = ByteBufUtil.getBytes(disconnect);

            ChannelFuture sent = f.channel.writeAndFlush(disconnect);
            f.channel.runPendingTasks();
            f.channel.checkException();

            assertTrue(sent.isSuccess());
            assertEquals(List.of(), failures.records);
            ByteBuf forwarded = f.channel.readOutbound();
            try {
                assertArrayEquals(written, ByteBufUtil.getBytes(forwarded));
            } finally {
                forwarded.release();
            }
            assertNull(f.channel.readOutbound());
        }
    }

    /** A write made while another packet is prepared takes the model path, which the direct forward above skips. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anIdPastThePhasesPacketsWrittenFromASendListenerIsForwardedUnchanged(boolean translated) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = translated
                        ? RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_11)
                        : new RecordReceiveFixture(ProtocolVersion.V26_3);
                var failures = new SevereSink()) {
            services.useNetwork(f.manager);
            f.user.bind(mock(PlatformPlayer.class));
            f.player.nettyScheduler.removeScheduler();
            ByteBuf foreign = Unpooled.buffer();
            Wire.writeVarInt(
                    foreign,
                    f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                            .size());
            foreign.writeBytes(new byte[] {1, 2, 3});
            byte[] written = ByteBufUtil.getBytes(foreign);
            var nested = new ArrayList<ChannelFuture>();
            f.registrar.register(routes -> routes.send(
                    ClientboundPackets.SET_CAMERA,
                    PacketListenerPriority.NORMAL,
                    (event, player, packet) -> nested.add(f.channel.write(foreign))));
            ByteBuf camera = f.id(ClientboundPackets.SET_CAMERA, "set_camera");
            Wire.writeVarInt(camera, 1);

            ChannelFuture sent = f.channel.writeAndFlush(camera);
            f.channel.runPendingTasks();
            f.channel.checkException();

            assertTrue(sent.isSuccess());
            assertEquals(1, nested.size());
            assertTrue(nested.getFirst().isSuccess());
            assertEquals(List.of(), failures.records);
            int forwarded = 0;
            ByteBuf frame;
            while ((frame = f.channel.readOutbound()) != null) {
                try {
                    if (Arrays.equals(written, ByteBufUtil.getBytes(frame))) forwarded++;
                } finally {
                    frame.release();
                }
            }
            assertEquals(1, forwarded);
        }
    }

    private static final class SevereSink extends Handler implements AutoCloseable {
        private final Logger logger = LogUtil.getLogger();
        final List<String> records = new ArrayList<>();

        SevereSink() {
            logger.addHandler(this);
        }

        @Override
        public void publish(LogRecord record) {
            if (record.getLevel() == Level.SEVERE) records.add(record.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {
            logger.removeHandler(this);
        }
    }
}
