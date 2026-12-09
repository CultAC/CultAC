package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeCodec;
import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeProtocol;
import ac.cult.cultac.bridge.protocol.BridgeProtocolException;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.logging.Level;
import net.minecraft.network.Connection;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/**
 * Bridge frames on a vanilla server's connection, where the game's own codec discards the data of unknown custom
 * payloads: inbound {@code cultac:bridge} frames are taken off the stream before the packet decoder, and outbound ones
 * are written behind the packet encoder, so compression and encryption still apply. Only in play.
 */
final class VanillaBridgeHandler extends ChannelInboundHandlerAdapter {
    static final String NAME = "cultac-bridge";
    static final String OUTBOUND = "cultac-bridge-out";
    private static final byte[] CHANNEL = BridgeProtocol.CHANNEL.getBytes(StandardCharsets.UTF_8);
    private static final int SERVERBOUND_ID = playId(true);
    private static final int CLIENTBOUND_ID = playId(false);

    private final BridgeService service;
    private final Connection connection;
    private final Channel channel;
    private final ConnectionEndpoint endpoint;
    private volatile @Nullable ChannelHandlerContext outbound;
    /** Whether a HELLO held before the player joined has been handed over. */
    volatile boolean attachedOnce;

    VanillaBridgeHandler(BridgeService service, MinecraftServer server, Connection connection, Channel channel) {
        this.service = service;
        this.connection = connection;
        this.channel = channel;
        this.endpoint = new ConnectionEndpoint(server);
    }

    /**
     * Places both handlers; on the channel's event loop, once the connection has passed login. Between two protocols
     * the game holds the codecs' places with {@code inbound_config} and {@code outbound_config}, which it replaces in
     * place with the next codecs, so the handlers go in front of those then.
     */
    void install() {
        ChannelPipeline pipeline = channel.pipeline();
        String decoder =
                pipeline.get(HandlerNames.DECODER) != null ? HandlerNames.DECODER : HandlerNames.INBOUND_CONFIG;
        String encoder =
                pipeline.get(HandlerNames.ENCODER) != null ? HandlerNames.ENCODER : HandlerNames.OUTBOUND_CONFIG;
        if (pipeline.get(NAME) != null || pipeline.get(decoder) == null || pipeline.get(encoder) == null) return;
        pipeline.addBefore(decoder, NAME, this);
        pipeline.addBefore(encoder, OUTBOUND, new ChannelOutboundHandlerAdapter());
        outbound = pipeline.context(OUTBOUND);
    }

    Connection connection() {
        return connection;
    }

    @Nullable
    UUID playerId() {
        return endpoint.playerId();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ByteBuf frame)
                || !(connection.getPacketListener() instanceof ServerGamePacketListenerImpl)
                || !isBridgeFrame(frame)) {
            ctx.fireChannelRead(msg);
            return;
        }
        BridgeMessage message;
        try {
            message = BridgeCodec.decode(frame);
        } catch (BridgeProtocolException failure) {
            service.protocolError(failure);
            return;
        } catch (RuntimeException failure) {
            service.debug("Dropping undecodable bridge frame: " + failure);
            return;
        } finally {
            frame.release();
        }
        try {
            service.receive(endpoint, message);
        } catch (Throwable failure) {
            service.logger()
                    .log(
                            Level.WARNING,
                            "Bridge failed handling " + message.getClass().getSimpleName(),
                            failure);
        }
    }

    /** Consumes the packet ID and channel when the frame is a bridge frame, else leaves it unread. */
    private static boolean isBridgeFrame(ByteBuf frame) {
        int start = frame.readerIndex();
        if (readVarInt(frame) != SERVERBOUND_ID
                || readVarInt(frame) != CHANNEL.length
                || frame.readableBytes() < CHANNEL.length) {
            frame.readerIndex(start);
            return false;
        }
        for (int i = 0; i < CHANNEL.length; i++) {
            if (frame.getByte(frame.readerIndex() + i) != CHANNEL[i]) {
                frame.readerIndex(start);
                return false;
            }
        }
        frame.skipBytes(CHANNEL.length);
        return true;
    }

    /** Call on the channel's event loop once the player has joined. */
    void attached() {
        try {
            service.attached(endpoint);
        } catch (Throwable failure) {
            service.logger().log(Level.WARNING, "Bridge failed handling a held HELLO", failure);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        service.endpointClosed(endpoint);
        super.channelInactive(ctx);
    }

    /** Writes bridge frames as clientbound custom payloads behind the connection's packet encoder. */
    private final class ConnectionEndpoint extends BridgeEndpoint {
        private final MinecraftServer server;

        ConnectionEndpoint(MinecraftServer server) {
            this.server = server;
        }

        @Override
        @Nullable
        UUID playerId() {
            return connection.getPacketListener() instanceof ServerGamePacketListenerImpl game && game.player != null
                    ? game.player.getUUID()
                    : null;
        }

        @Override
        void send(BridgeMessage message) {
            byte[] body = BridgeCodec.toBytes(message);
            channel.eventLoop().execute(() -> {
                var context = outbound;
                if (context == null
                        || !channel.isActive()
                        || !(connection.getPacketListener() instanceof ServerGamePacketListenerImpl)) return;
                ByteBuf packet = channel.alloc().buffer(10 + CHANNEL.length + body.length);
                writeVarInt(packet, CLIENTBOUND_ID);
                writeVarInt(packet, CHANNEL.length);
                packet.writeBytes(CHANNEL);
                packet.writeBytes(body);
                context.writeAndFlush(packet);
            });
        }

        @Override
        void execute(Runnable task) {
            channel.eventLoop().execute(task);
        }

        @Override
        boolean runInPacketOrder(Runnable task) {
            return VanillaOrderedTask.schedule(server.overworld(), connection.getPacketListener(), task);
        }
    }

    /** The custom payload's packet ID in the play protocol of one direction. */
    private static int playId(boolean serverbound) {
        int[] found = {-1};
        var details = serverbound
                ? GameProtocols.SERVERBOUND_TEMPLATE.details()
                : GameProtocols.CLIENTBOUND_TEMPLATE.details();
        var wanted = serverbound
                ? CommonPacketTypes.SERVERBOUND_CUSTOM_PAYLOAD
                : CommonPacketTypes.CLIENTBOUND_CUSTOM_PAYLOAD;
        details.listPackets((type, id) -> {
            if (type.equals(wanted)) found[0] = id;
        });
        if (found[0] < 0) throw new IllegalStateException("No custom payload in the play protocol");
        return found[0];
    }

    private static int readVarInt(ByteBuf input) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            if (!input.isReadable()) return -1;
            byte next = input.readByte();
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) return value;
        }
        return -1;
    }

    private static void writeVarInt(ByteBuf output, int value) {
        while ((value & ~0x7F) != 0) {
            output.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        output.writeByte(value);
    }
}
