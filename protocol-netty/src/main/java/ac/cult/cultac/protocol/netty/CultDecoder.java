package ac.cult.cultac.protocol.netty;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.UpstreamInspection;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.DroppedPacketException;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.flow.FlowControlHandler;
import java.util.function.Predicate;

/** Processes and forwards a frame synchronously on its connection's event loop. */
public final class CultDecoder extends ChannelInboundHandlerAdapter {
    public static final String NAME = "cult-decoder";
    private static final String HOST_FLOW_NAME = NAME + "-host-flow";
    private final CultConnection connection;
    private final Predicate<PacketType<?>> routed;
    /** The route {@link #routed} found during a readOne, read back on the owner loop before anything is dispatched. */
    private PacketDispatcher.Route probed;
    /** The type {@link #routed} was offered during a readOne, read back like {@link #probed}. */
    private PacketType<?> probedType;
    // Per-read scratch objects, held by at most one read at a time; a nested read allocates its own.
    private ModelRead idleRead = new ModelRead();
    private PacketReceiveEvent<?> idleReceiveEvent;

    public CultDecoder(CultConnection connection) {
        this.connection = connection;
        routed = type -> {
            probedType = type;
            return (probed = connection.dispatcher().get(type)) != null;
        };
    }

    public static void install(CultConnection connection) {
        var pipeline = connection.channel().pipeline();
        String before = pipeline.get("decoder") != null ? "decoder" : "inbound_config";
        pipeline.addBefore(
                connection.owner() == connection.channel().eventLoop() ? null : connection.owner(),
                before,
                NAME,
                new CultDecoder(connection));
        if (connection.owner() != connection.channel().eventLoop()) {
            // Frames queued on the packet owner have passed the host's upstream
            // flow handler. Honor terminal-packet read pauses at the native decoder.
            pipeline.addAfter(NAME, HOST_FLOW_NAME, new HostFlow());
        }
    }

    public static void uninstall(Channel channel) {
        var pipeline = channel.pipeline();
        if (pipeline.get(HOST_FLOW_NAME) != null) pipeline.remove(HOST_FLOW_NAME);
        if (pipeline.get(NAME) != null) pipeline.remove(NAME);
    }

    private static final class HostFlow extends FlowControlHandler {
        @Override
        public void read(ChannelHandlerContext ctx) throws Exception {
            // A terminal decoder can request a read as it is removed. Paper's
            // inbound_config rejects every frame until the next codec is installed.
            if (ctx.pipeline().get("inbound_config") == null) super.read(ctx);
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        ForwardHold hold = connection.forwardHold();
        if (!hold.keepsAny()) return;
        if (!ctx.channel().isActive()) {
            hold.discard();
            return;
        }
        ModelRead read = new ModelRead();
        read.ctx = ctx;
        try {
            connection.runInModel(() -> hold.forwardAll(read));
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("held packet release", failure);
            try {
                hold.forwardAll(read);
            } catch (Throwable again) {
                CultNetworkManager.reportFailure("held packet release", again);
            } finally {
                hold.discard();
            }
        }
    }

    /** Passes a frame cultac writes as the client's on to the server, behind every packet still held. */
    public void forwardInjected(ChannelHandlerContext ctx, ByteBuf frame) {
        if (connection.owner().inEventLoop()) forwardUnprocessed(ctx, frame);
        else ctx.fireChannelRead(frame);
    }

    /** Passes a frame cultac could not process on to the server, behind every packet still held. */
    private void forwardUnprocessed(ChannelHandlerContext ctx, ByteBuf frame) {
        ForwardHold hold = connection.forwardHold();
        if (!hold.holds()) {
            ctx.fireChannelRead(frame);
            return;
        }
        ModelRead read = new ModelRead();
        read.ctx = ctx;
        hold.add(frame, null, null);
        hold.drain(read);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) {
        // An empty frame is a packet a handler ahead of cultac cancelled (PacketEvents leaves one); vanilla skips it.
        if (!(message instanceof ByteBuf frame) || !frame.isReadable()) {
            ctx.fireChannelRead(message);
            return;
        }
        try {
            connection.resolveOwner();
            if (ctx.executor() != connection.owner()) {
                PacketExecutors.rebindAndRead(ctx, connection, frame);
                return;
            }
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("inbound packet owner", failure);
            forwardUnprocessed(ctx, frame);
            return;
        }
        if (connection.phase(PacketDirection.SERVERBOUND) == ConnectionPhase.HANDSHAKE) {
            try {
                frame = UpstreamInspection.handshake(connection, frame);
            } catch (Throwable failure) {
                CultNetworkManager.reportFailure("handshake inspection mark", failure);
            }
        }
        ModelRead read = idleRead;
        if (read == null) read = new ModelRead();
        else idleRead = null;
        read.ctx = ctx;
        read.frame = frame;
        read.consumed = false;
        try {
            connection.runInModel(read);
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("inbound model context", failure);
            if (!read.consumed) forwardUnprocessed(ctx, frame);
            return;
        }
        read.ctx = null;
        read.frame = null;
        idleRead = read;
    }

    /** The model-context work of one {@link #channelRead}, held by at most one read at a time. */
    private final class ModelRead implements Runnable, ForwardHold.Sink {
        ChannelHandlerContext ctx;
        ByteBuf frame;
        boolean consumed;
        // Set by process when it reads a routed packet.
        PacketType<?> readType;
        // Set by process when it returns true.
        ByteBuf forwardFrame;
        PacketType<?> forwardType;
        Object forwardPacket;

        @Override
        public void run() {
            consumed = true;
            readType = null;
            boolean forwards = process(frame, this);
            ForwardHold hold = connection.forwardHold();
            boolean tickInput = hold.takeTickInputMark();
            if (!forwards) {
                hold.notForwarded();
                // A use whose rejected tick end no check judged does not reach the server
                if (endsHold(readType)) hold.settle(readType != ServerboundPackets.CLIENT_TICK_END);
                if (releasesTickInput(readType)) hold.releaseTickInput(this);
                hold.drain(this);
                return;
            }
            ByteBuf output = forwardFrame;
            PacketType<?> type = forwardType;
            Object packet = forwardPacket;
            forwardFrame = null;
            forwardType = null;
            forwardPacket = null;
            if (tickInput) {
                hold.keepTickInput(output, type, packet);
                return;
            }
            if (releasesTickInput(readType)) hold.releaseTickInput(this);
            if (!hold.holds()) {
                send(output, type, packet);
                return;
            }
            hold.add(output, type, packet);
            if (endsHold(readType)) hold.settle(true);
            hold.drain(this);
        }

        @Override
        public void send(ByteBuf output, PacketType<?> type, Object packet) {
            // beginLogin can install its codec and resume LocalChannel reads before
            // the handshake listener returns. Its next frame already belongs to LOGIN.
            boolean handshake = type == ServerboundPackets.INTENTION;
            boolean reconfiguration = type == ServerboundPackets.CONFIGURATION_ACKNOWLEDGED;
            if (handshake) forwarded(type, packet);
            if (reconfiguration && !connection.handoffAtReconfiguration()) {
                output.release();
                return;
            }
            if (type == ServerboundPackets.FINISH_CONFIGURATION) {
                // The server this configuration phase belongs to reads the mark before it enters play.
                ByteBuf mark = null;
                try {
                    mark = UpstreamInspection.configurationMark(connection, ctx.alloc());
                } catch (Throwable failure) {
                    CultNetworkManager.reportFailure("configuration inspection mark", failure);
                }
                if (mark != null) ctx.fireChannelRead(mark);
            }
            ctx.fireChannelRead(output);
            if (!handshake && type != null) forwarded(type, packet);
        }

        boolean forward(ByteBuf frame, PacketType<?> type, Object packet) {
            forwardFrame = frame;
            forwardType = type;
            forwardPacket = packet;
            return true;
        }
    }

    /** No packet stays held past the client tick it was sent in, or across a phase change. */
    private boolean endsHold(PacketType<?> type) {
        return type == ServerboundPackets.CLIENT_TICK_END
                || type == ServerboundPackets.CONFIGURATION_ACKNOWLEDGED
                || connection.phase(PacketDirection.SERVERBOUND) != ConnectionPhase.PLAY;
    }

    /**
     * LocalPlayer sends the tick's movement, or else Minecraft#tick its tick end, right after the tick's input.
     * Observe-only forwards in the client's order, so an input kept before it started goes ahead of the next packet.
     */
    private boolean releasesTickInput(PacketType<?> type) {
        var observed = connection.player();
        return endsHold(type)
                || type == ServerboundPackets.MOVE_PLAYER
                || type == ServerboundPackets.MOVE_VEHICLE
                || observed != null && observed.isObserveOnly();
    }

    /** Consumes the input on every path; false means it was cancelled or discarded, else {@code output} holds it. */
    @SuppressWarnings("unchecked")
    private boolean process(ByteBuf frame, ModelRead output) {
        ByteBuf originalFrame = frame;
        boolean releaseOriginal = true;
        PacketType<?> originalType = null;
        ServerboundPacket originalPacket = null;
        var observed = connection.player();
        boolean observeOnly = observed != null
                ? observed.isObserveOnly()
                : CultAPI.INSTANCE.getConfigManager().isObserveOnly();
        try {
            var phase = connection.phase(PacketDirection.SERVERBOUND);
            connection.observePacket(PacketDirection.SERVERBOUND, phase, frame);
            PacketType<?> forwardedType = null;
            ServerboundPacket forwardedPacket = null;
            var packets = connection.packets();
            PacketDispatcher.Route route = null;
            PacketType<?> valueType = null;
            Object value = null;
            PacketType<?> offered = null;
            if (!packets.translated() && packets.observed() == connection.dispatcher().runtime()) {
                int readerIndex = frame.readerIndex();
                boolean fallback = false;
                try {
                    int id = 0;
                    boolean readable = true;
                    try {
                        id = Wire.readVarInt(frame);
                    } catch (MalformedPacketException unreadable) {
                        reportUnknownPacket(phase, "unreadable ID");
                        readable = false;
                    }
                    if (readable) {
                        var bound = packets.observed().binding(phase, PacketDirection.SERVERBOUND, id);
                        if (bound != null) {
                            offered = bound.type();
                            if (packets.closed()) throw new IllegalStateException("Packet values are closed");
                            route = connection.dispatcher().get(bound);
                            if (route != null) {
                                valueType = bound.type();
                                value = packets.decodeBound(bound, frame, connection);
                            }
                        } else if (id < 0
                                || id >= packets.observed().data().packets(phase, PacketDirection.SERVERBOUND).size()) {
                            reportUnknownPacket(phase, "unknown ID " + id);
                        } else {
                            if (packets.closed()) throw new IllegalStateException("Packet values are closed");
                            PacketType<?> unbound = packets.type(phase, PacketDirection.SERVERBOUND, id);
                            offered = unbound;
                            if (unbound != null && connection.dispatcher().get(unbound) != null) fallback = true;
                        }
                    }
                } finally {
                    frame.readerIndex(readerIndex);
                }
                if (fallback) {
                    probedType = null;
                    value = packets.readOne(phase, PacketDirection.SERVERBOUND, frame, connection, routed);
                    route = probed;
                    valueType = probedType;
                    offered = probedType;
                }
            } else if (!unknownPacket(phase, frame)) {
                probedType = null;
                value = packets.readOne(phase, PacketDirection.SERVERBOUND, frame, connection, routed);
                route = probed;
                valueType = probedType;
                offered = probedType;
            }
            if (observed != null) {
                if (phase != ConnectionPhase.PLAY) observed.leftPlay();
                else if (offered != null) observed.receivedPlayPacket(offered);
            }
            if (value != null) {
                var type = (PacketType<ServerboundPacket>) route.type();
                var original = (ServerboundPacket) value;
                originalType = type;
                originalPacket = original;
                output.readType = valueType;
                var pausing = connection.player();
                // A debug interaction pause discards before Cult or the server sees the packet.
                if (pausing != null && pausing.discardsPausedInteraction(original)) return false;
                connection.prepare();
                var idleEvent = route.own() ? idleReceiveEvent : null;
                PacketReceiveEvent<ServerboundPacket> event;
                if (idleEvent == null) event = new PacketReceiveEvent<>(connection.user(), phase, type, original);
                else {
                    idleReceiveEvent = null;
                    event = idleEvent.restart(connection.user(), phase, type, original);
                }
                if (route.receive() != null) connection.dispatcher().receive(event, route.receive());
                ServerboundPacket packet = event.getPacket();
                boolean cancelled = event.isCancelled();
                var player = connection.player();
                // A correction may override cancellation only while the ordinary
                // position slot is unused. Otherwise retain it for the next tick
                // and honor the listener's cancellation of this movement.
                if (original instanceof ServerboundMovePlayer move
                        && move.hasPosition()
                        && !event.isTeleportPositionResponse()
                        && player != null
                        && !player.getSetbackTeleportUtil().sender().hasForwardedPositionThisTick()) {
                    var pending = player.getSetbackTeleportUtil().sender().takePendingServerMove();
                    if (pending != null) {
                        packet = move.withPosition(pending.x(), pending.y(), pending.z(), pending.onGround());
                        cancelled = false;
                    }
                }
                // Observe-only forwards what the client sent; a pong answering CultAC's own ping and a client
                // payload on the companion's bridge channel keep their cancel. Authored teleport replies are
                // consumed as transport housekeeping below.
                if (observeOnly
                        && !(valueType == ServerboundPackets.PONG && event.isAcceptedTransactionResponse())
                        && !(original instanceof ServerboundCustomPayload payload
                                && ClientboundPackets.BRIDGE_CHANNEL.equals(payload.channel()))) {
                    packet = original;
                    cancelled = false;
                }
                // A proxy-authored teleport has no backend request to answer. Its exact receipt still ran
                // compensation and checks above, but forwarding it can occupy a real movement slot or
                // poison an older backend converter's pending teleport. This is transport housekeeping,
                // including when observe-only starts while an authored receipt is in flight.
                if (event.isAuthoredTeleportResponse() || cancelled) {
                    recycle(route, event);
                    return false;
                }
                if (packet != original) {
                    var replacement = connection
                            .packets()
                            .encode(phase, type, packet, connection.channel().alloc(), connection);
                    if (replacement.frames().size() != 1) {
                        replacement.frames().forEach(ByteBuf::release);
                        throw new IllegalStateException("Inbound replacement must encode one physical frame");
                    }
                    if (frame != originalFrame) frame.release();
                    frame = replacement.frames().getFirst();
                }
                if (player != null) {
                    var setbacks = player.getSetbackTeleportUtil();
                    if (valueType == ServerboundPackets.CLIENT_TICK_END)
                        setbacks.sender().resetForwardedPositionThisTick();
                    else if (packet instanceof ServerboundMovePlayer move
                            && move.hasPosition()
                            && !event.isTeleportPositionResponse())
                        setbacks.sender().markForwardedPositionThisTick();
                }
                recycle(route, event);
                if (packet instanceof ServerboundMovePlayer move
                        && move.hasPosition()
                        && player != null
                        && connection.user() != null
                        && connection.user().getBedrockBridgeConnection() != null) {
                    player.getSetbackTeleportUtil()
                            .bedrockTeleports()
                            .setBedrockPaperVisiblePosition(new Vec3(move.x(), move.y(), move.z()));
                }
                forwardedType = type;
                forwardedPacket = packet;
            }
            output.forward(frame, forwardedType, forwardedPacket);
            releaseOriginal = frame != originalFrame;
            frame = null;
            return true;
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("inbound packet decoding", failure);
            if (frame != originalFrame) frame.release();
            frame = null;
            if (failure instanceof DroppedPacketException) return false;
            releaseOriginal = false;
            return output.forward(originalFrame, originalType, originalPacket);
        } finally {
            if (frame != null && frame != originalFrame) frame.release();
            if (releaseOriginal) originalFrame.release();
        }
    }

    /**
     * Whether {@code frame} starts with none of the IDs the host's protocol gives serverbound packets in {@code phase}.
     * The host disconnects a client that sends one, so the frame is the client's fault and is forwarded unread. Anyone
     * can send one before a login completes, so only a later one is reported.
     */
    private boolean unknownPacket(ConnectionPhase phase, ByteBuf frame) {
        String id;
        try {
            int read = Wire.peekVarInt(frame);
            var packets = connection.packets().observed().data().packets(phase, PacketDirection.SERVERBOUND);
            if (read >= 0 && read < packets.size()) return false;
            id = "unknown ID " + read;
        } catch (MalformedPacketException unreadable) {
            id = "unreadable ID";
        }
        reportUnknownPacket(phase, id);
        return true;
    }

    private void reportUnknownPacket(ConnectionPhase phase, String id) {
        if (phase == ConnectionPhase.CONFIGURATION || phase == ConnectionPhase.PLAY) {
            var user = connection.user();
            String sender = user == null
                    ? String.valueOf(connection.channel().remoteAddress())
                    : LogThrottle.clip(user.getName());
            CultNetworkManager.reportUnknownPacket("Not reading a " + phase + " packet from " + sender + ": " + id);
        }
    }

    /** CultAC's own listeners hold no receive event past its dispatch. */
    private void recycle(PacketDispatcher.Route route, PacketReceiveEvent<?> event) {
        if (!route.own()) return;
        event.release();
        idleReceiveEvent = event;
    }

    private void forwarded(PacketType<?> type, Object packet) {
        try {
            connection.forwarded(type, packet);
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("inbound protocol transition", failure);
        }
    }
}
