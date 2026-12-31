package ac.cult.cultac.protocol.netty;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.PacketDispatcher;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.FrameLease;
import ac.cult.cultac.protocol.ConnectionLifecycle;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketBundlePolicy;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProjectedPackets;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;
import ac.cult.cultac.protocol.codec.entity.EntityPositionSyncCodec;
import ac.cult.cultac.protocol.codec.entity.MoveEntityCodec;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.PromiseCombiner;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/** Prepares and emits ordered packet groups synchronously on the connection event loop. */
public final class CultEncoder extends ChannelOutboundHandlerAdapter {
    public static final String NAME = "cult-encoder";
    private static final String HOST_CONTROL_NAME = NAME + "-host-control";
    private static final long UNREADABLE_ID = Long.MIN_VALUE;
    private static final Object UNRESOLVED = new Object();

    private final CultConnection connection;
    private final RouteProbe routeProbe = new RouteProbe();
    private final ReentrantWrites reentrantWrites = new ReentrantWrites();
    private final IntSupplier provingPingSource = this::provingPing;
    private boolean insideBundle;
    // Members of the current physical flush bundle. BundlerInfo accepts at most 4,096.
    private int flushBundleMembers;
    // The latest CultAC ping written into the current physical flush bundle; 0 when there is none.
    private int flushPing;
    private static final int MAX_BUNDLE_PACKETS = 4096;
    // A packet shares the bundle's ping only while the frames prepared around it still fit.
    private static final int SHARE_HEADROOM = 16;
    private Output emission;
    // The latest CultAC ping that every frame written since shares a client bundle with; 0 when there is none.
    private int provingPing;
    // Counts opened flush bundles, so a queued close ends only the bundle its flush saw.
    private int flushBundles;
    // The flush bundle whose close is queued; a newer bundle queues its own.
    private int closeQueuedFor = -1;
    // The flush bundle holds a host bundle whose closing delimiter it has not reached.
    private boolean heldHostBundle;
    // Delimiter frames retain their preparation generation across a protocol-changing terminal.
    private int protocolGeneration;
    // Only the known closing marker of this retired source scope may be consumed; never a new-phase opener.
    private int retiredBundleGeneration = -1;
    // The output of the outermost write being prepared; its frames precede the packet being expanded.
    private Output processing;
    private boolean removed;
    // Per-write scratch objects, held by at most one write at a time; a nested write allocates its own.
    private ModelWrite idleWrite = new ModelWrite();
    private Families idleFamilies = new Families();
    private Output idleOutput = new Output();
    private Batch idleBatch = new Batch(false);
    private CloseFlushBundleTask idleCloseTask = new CloseFlushBundleTask();
    // Released own-route events; a nested expansion takes the second while its parent holds the first.
    private PacketSendEvent<?> idleSendEvent, spareSendEvent;
    // Emitted frames for reuse, linked through Frame#next; none holds bytes or a promise.
    private Frame spareFrames;
    private int spareFrameCount;
    private static final int MAX_SPARE_FRAMES = 32;

    public CultEncoder(CultConnection connection) {
        this.connection = connection;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        connection.encoderProvingPing(provingPingSource);
    }

    public static void install(CultConnection connection) {
        var pipeline = connection.channel().pipeline();
        String before = pipeline.get("encoder") != null ? "encoder" : "outbound_config";
        pipeline.addBefore(
                connection.owner() == connection.channel().eventLoop() ? null : connection.owner(),
                before,
                NAME,
                new CultEncoder(connection));
        if (connection.owner() != connection.channel().eventLoop()) {
            pipeline.addAfter(NAME, HOST_CONTROL_NAME, new HostControl(pipeline.context(NAME)));
        }
    }

    public static void uninstall(Channel channel) {
        var pipeline = channel.pipeline();
        if (pipeline.get(HOST_CONTROL_NAME) != null) pipeline.remove(HOST_CONTROL_NAME);
        if (pipeline.get(NAME) != null) pipeline.remove(NAME);
    }

    private static boolean packetMessage(Object message) {
        return message instanceof ByteBuf
                || message instanceof CultWrite
                || message instanceof CultConnection.WriteGroup
                || message instanceof CultConnection.WriteTask;
    }

    /** Paper waits synchronously for protocol tasks on its I/O loop. Only packets may change executor. */
    private static final class HostControl extends ChannelOutboundHandlerAdapter {
        private final ChannelHandlerContext encoder;

        private HostControl(ChannelHandlerContext encoder) {
            this.encoder = encoder;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
            if (packetMessage(message)) ctx.write(message, promise);
            else encoder.write(message, promise);
        }
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
        // Host configuration objects pass through to their original handlers.
        if (!packetMessage(message)) {
            ctx.write(message, promise);
            return;
        }
        ProtocolRuntime.ResolvedPacket<?> resolvedBound = null;
        ConnectionPhase resolvedPhase = null;
        int resolvedPayloadIndex = -1;
        if (emission == null && !connection.isPreparingWrites() && message instanceof ByteBuf frame) {
            var packets = connection.packets();
            var phase = connection.phase(PacketDirection.CLIENTBOUND);
            if (!packets.translated()) {
                try {
                    long idAndEnd = Wire.peekVarIntWithEnd(frame);
                    int packetId = (int) idAndEnd;
                    int payloadIndex = (int) (idAndEnd >>> 32);
                    var bound = packets.observed().binding(phase, PacketDirection.CLIENTBOUND, packetId);
                    PacketType<?> type = bound != null ? bound.type() : resolveUnbound(phase, packetId);
                    if (!PacketBundlePolicy.requiresStandalone(type)) {
                        var route = bound != null && packets.observed() == connection.dispatcher().runtime()
                                ? connection.route(bound)
                                : connection.route(PacketDirection.CLIENTBOUND, phase, packetId);
                        if (route == null
                                || (route.type().checksForwardsUndecoded()
                                        && route.type().codec().forwardsUndecoded(frame, payloadIndex))) {
                            if (connection.packetLoggingActive()) {
                                connection.runInModel(
                                        () -> connection.observePacket(PacketDirection.CLIENTBOUND, phase, frame));
                            }
                            writeRaw(ctx, frame, promise, type);
                            return;
                        }
                    }
                    if (bound != null) {
                        resolvedBound = bound;
                        resolvedPhase = phase;
                        resolvedPayloadIndex = payloadIndex;
                    }
                } catch (Throwable failure) {
                    CultNetworkManager.reportFailure("outbound packet lookup", failure);
                    writeRaw(ctx, frame, promise);
                    return;
                }
            } else {
                long id = peekId(frame);
                Object resolved = id == UNREADABLE_ID ? UNRESOLVED : resolve(phase, (int) id);
                PacketType<?> type = resolved == UNRESOLVED ? null : (PacketType<?>) resolved;
                if (!PacketBundlePolicy.requiresStandalone(type) && unroutedTranslated(resolved)) {
                    if (removed || !ctx.channel().isActive()) {
                        new Pending(frame, promise).discard(new ClosedChannelException());
                    } else {
                        connection.observePacket(PacketDirection.CLIENTBOUND, phase, frame);
                        writeRaw(ctx, frame, promise, type);
                    }
                    return;
                }
            }
        }
        ModelWrite task = idleWrite;
        if (task == null) task = new ModelWrite();
        else idleWrite = null;
        task.ctx = ctx;
        task.message = message;
        task.promise = promise;
        task.bound = resolvedBound;
        task.boundPhase = resolvedPhase;
        task.payloadIndex = resolvedPayloadIndex;
        task.consumed = false;
        try {
            connection.runInModel(task);
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("outbound model context", failure);
            if (!task.consumed) {
                if (message instanceof ByteBuf frame) writeRaw(ctx, frame, promise);
                else new Pending(message, promise).discard(failure);
            }
        } finally {
            if (task.consumed) {
                task.ctx = null;
                task.message = null;
                task.promise = null;
                task.bound = null;
                task.boundPhase = null;
                task.payloadIndex = -1;
                idleWrite = task;
            }
        }
    }

    private void processInModel(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise,
            ProtocolRuntime.ResolvedPacket<?> preBound,
            ConnectionPhase preBoundPhase,
            int prePayloadIndex) {
        Output output = null;
        try {
            if (removed || !ctx.channel().isActive()) {
                new Pending(message, promise).discard(new ClosedChannelException());
                return;
            }
            output = process(ctx, message, promise, preBound, preBoundPhase, prePayloadIndex);
            if (emission == null) emit(ctx, output);
            else emission.append(output);
            recycle(output);
        } catch (Throwable failure) {
            if (output != null) output.discard(failure);
            promise.tryFailure(failure);
            CultNetworkManager.reportFailure("outbound packet processing", failure);
        }
    }

    /** One write's model-context task; the encoder reuses it once that write returns. */
    private final class ModelWrite implements Runnable {
        ChannelHandlerContext ctx;
        Object message;
        ChannelPromise promise;
        ProtocolRuntime.ResolvedPacket<?> bound;
        ConnectionPhase boundPhase;
        int payloadIndex;
        boolean consumed;

        @Override
        public void run() {
            consumed = true;
            processInModel(ctx, message, promise, bound, boundPhase, payloadIndex);
        }
    }

    /** Keeps an output that holds nothing more for the next write. */
    private void recycle(Output output) {
        if (!output.isEmpty() || output.hasTasks() || output.flush) return;
        if (output.groups != null && !output.groups.isEmpty()) return;
        output.trimTasks();
        idleOutput = output;
    }

    @Override
    public void flush(ChannelHandlerContext ctx) {
        if (emission == null) {
            flushBundle(ctx);
        } else {
            // A recursive flush happens after the frames already in emission.
            emission.addLast(frame(null, null, null));
        }
    }

    /** A host callback runs after all preceding synchronous writes and their proofs. */
    public void executeAfterWrites(ChannelHandlerContext ctx, Runnable task) {
        if (ctx.handler() != this || !ctx.executor().inEventLoop())
            throw new IllegalStateException("Outbound callbacks require this channel's event loop");
        write(ctx, new CultConnection.WriteTask(Objects.requireNonNull(task)), ctx.newPromise());
    }

    private Output process(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise,
            ProtocolRuntime.ResolvedPacket<?> preBound,
            ConnectionPhase preBoundPhase,
            int prePayloadIndex) {
        Output output = idleOutput;
        if (output == null) output = new Output();
        else idleOutput = null;
        Output enclosing = processing;
        processing = output;
        Families activeFamilies = idleFamilies;
        if (activeFamilies == null) activeFamilies = new Families();
        else idleFamilies = null;
        // Recursive callbacks finish first and append their complete groups here.
        // The enclosing group's frames have not been appended yet, so these writes
        // precede even its opening delimiter. No retained expansion tree is needed.
        var enclosingCtx = reentrantWrites.ctx;
        var enclosingFamilies = reentrantWrites.activeFamilies;
        var enclosingOutput = reentrantWrites.output;
        reentrantWrites.ctx = ctx;
        reentrantWrites.activeFamilies = activeFamilies;
        reentrantWrites.output = output;
        connection.reentrantWriter(reentrantWrites);
        connection.flushPingSource(provingPingSource);
        try {
            prepare(ctx, message, promise, activeFamilies, output, preBound, preBoundPhase, prePayloadIndex);
            return output;
        } catch (Throwable failure) {
            output.discard(failure);
            throw failure;
        } finally {
            connection.reentrantWriter(null);
            connection.flushPingSource(null);
            processing = enclosing;
            reentrantWrites.ctx = enclosingCtx;
            reentrantWrites.activeFamilies = enclosingFamilies;
            reentrantWrites.output = enclosingOutput;
            activeFamilies.clear();
            idleFamilies = activeFamilies;
        }
    }

    private void prepare(
            ChannelHandlerContext ctx, Object message, ChannelPromise promise, Families activeFamilies, Output output) {
        prepare(ctx, message, promise, activeFamilies, output, null, null, -1);
    }

    private void prepare(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise,
            Families activeFamilies,
            Output output,
            ProtocolRuntime.ResolvedPacket<?> preBound,
            ConnectionPhase preBoundPhase,
            int prePayloadIndex) {
        // Reentrant writes observe the emitted wire state, not an enclosing
        // group's planned delimiters. I/O cannot emit while this dispatch runs.
        Batch batch = idleBatch;
        if (batch == null) batch = new Batch(insideBundle);
        else {
            idleBatch = null;
            batch.inside = insideBundle;
            batch.lead = false;
        }
        ByteBuf fallback = message instanceof ByteBuf frame ? frame.retain() : null;
        try {
            if (message instanceof CultConnection.WriteTask task) {
                // The active writer captures callback-generated packets at this exact
                // queue position, before packets that arrived after the callback.
                task.action().run();
                if (task.flush()) output.flush |= !output.isEmpty();
                else if (!output.isEmpty()) connection.markBackendFlushDeferred();
                promise.trySuccess();
            } else if (message instanceof CultConnection.WriteGroup group) {
                prepareGroup(ctx, group, promise, activeFamilies, batch);
            } else {
                boolean requested = expandPacket(
                        ctx, message, promise, activeFamilies, batch, 0, preBound, preBoundPhase, prePayloadIndex);
                // A leading ping opens the flush bundle at emission, which then holds this packet.
                if (!insideBundle && !batch.lead && (requested || batch.size() > 1) && connection.clientHasLevel())
                    wrap(ctx, batch);
            }
            output.append(batch);
            batch.trimTasks();
            idleBatch = batch;
        } catch (Throwable failure) {
            batch.discard(failure, fallback == null ? null : promise);
            CultNetworkManager.reportFailure("outbound packet expansion", failure);
            if (fallback != null) {
                PacketType<?> type = fallbackType(fallback);
                output.addLast(frame(fallback, promise, type));
                fallback = null;
                connection.placedClientbound(type);
            } else promise.tryFailure(failure);
        } finally {
            if (fallback != null) fallback.release();
        }
    }

    /**
     * A translated frame whose type has no route, which the expansion would emit alone and unchanged. {@code resolved}
     * is what {@link #resolve} gave for the frame's ID, {@link #UNRESOLVED} when the ID or its type could not be read.
     */
    private boolean unroutedTranslated(Object resolved) {
        try {
            var packets = connection.packets();
            if (!packets.translated() || packets.closed() || resolved == UNRESOLVED) return false;
            var type = (PacketType<?>) resolved;
            return type == null || connection.route(type) == null;
        } catch (Throwable failure) {
            return false;
        }
    }

    private PacketType<?> fallbackType(ByteBuf frame) {
        try {
            // The frame's ID is in the client's numbering, which differs from the dispatcher's when translated.
            var type = type(connection.phase(PacketDirection.CLIENTBOUND), Wire.peekVarInt(frame));
            var route = type == null ? null : connection.route(type);
            return route == null ? null : route.type();
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("outbound fallback identity", failure);
            return null;
        }
    }

    private void prepareGroup(
            ChannelHandlerContext ctx,
            CultConnection.WriteGroup group,
            ChannelPromise promise,
            Families activeFamilies,
            Batch batch) {
        boolean wrapGroup = group.bundle() && !batch.inside && connection.clientHasLevel();
        var parts = new LinkedHashSet<ChannelPromise>();
        if (wrapGroup) batch.add(delimiter(ctx));
        for (CultWrite write : group.writes()) {
            var part = ctx.newPromise();
            parts.add(part);
            if (group.bundle()) {
                expandPacket(ctx, write, part, activeFamilies, batch);
            } else {
                // Unbundled groups give each entry its own automatic bundle scope.
                var entry = new Batch(batch.inside);
                try {
                    boolean requested = expandPacket(ctx, write, part, activeFamilies, entry);
                    if (!batch.inside && !entry.lead && (requested || entry.size() > 1) && connection.clientHasLevel())
                        wrap(ctx, entry);
                    batch.inside = entry.inside;
                    batch.lead |= entry.lead;
                    batch.append(entry);
                } catch (Throwable failure) {
                    entry.discard(failure);
                    throw failure;
                }
            }
        }
        if (wrapGroup) batch.add(delimiter(ctx));
        batch.collectPromises(parts);
        batch.addGroup(new GroupCompletion(List.copyOf(parts), promise));
    }

    private boolean expandPacket(
            ChannelHandlerContext ctx, Object message, ChannelPromise promise, Families activeFamilies, Batch batch) {
        return expandPacket(ctx, message, promise, activeFamilies, batch, 0, null, null, -1);
    }

    private boolean expandPacket(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise,
            Families activeFamilies,
            Batch batch,
            int leadPing) {
        return expandPacket(ctx, message, promise, activeFamilies, batch, leadPing, null, null, -1);
    }

    /**
     * Expands only packets. The caller decides whether this expansion needs a bundle. A nonzero {@code leadPing}
     * is the transaction of the CultAC ping in {@code message}, which opens the flush bundle.
     */
    private boolean expandPacket(
            ChannelHandlerContext ctx,
            Object message,
            ChannelPromise promise,
            Families activeFamilies,
            Batch batch,
            int leadPing,
            ProtocolRuntime.ResolvedPacket<?> preBound,
            ConnectionPhase preBoundPhase,
            int prePayloadIndex) {
        if (!(message instanceof CultWrite write)) {
            return expandFrame(
                    ctx,
                    (ByteBuf) message,
                    promise,
                    false,
                    false,
                    activeFamilies,
                    batch,
                    0,
                    preBound,
                    preBoundPhase,
                    prePayloadIndex);
        }
        var phase = connection.phase(PacketDirection.CLIENTBOUND);
        ProjectedPackets.Encoded encoded;
        try {
            var type = connection.packets().writableType(write.packet());
            if (type.direction() != PacketDirection.CLIENTBOUND) {
                throw new UnsupportedOnVersionException("Not clientbound: " + type);
            }
            // CultAC's own play packets need the client's level; without one they are dropped, never sent.
            if (!type.phases().contains(ConnectionPhase.CONFIGURATION) && !connection.clientHasLevel()) {
                connection.droppedWithoutLevel(type);
                promise.tryFailure(new UnsupportedOnVersionException(type + " needs the client's level"));
                return false;
            }
            encoded = connection.packets().encode(phase, type, write.packet(), ctx.alloc(), connection);
        } catch (Throwable failure) {
            promise.tryFailure(failure);
            CultNetworkManager.reportFailure("authored packet encoding", failure);
            return false;
        }
        if (encoded.frames().isEmpty()) {
            promise.trySuccess();
            return false;
        }
        var parts = encoded.frames().size() > 1
                ? new ArrayList<ChannelPromise>(encoded.frames().size())
                : null;
        boolean requested = false;
        int transferred = 0;
        try {
            for (int i = 0; i < encoded.frames().size(); i++) {
                ByteBuf frame = encoded.frames().get(i);
                var part = encoded.frames().size() == 1 ? promise : ctx.newPromise();
                if (parts != null) parts.add(part);
                transferred++;
                requested |= expandFrame(
                        ctx, frame, part, write.silent(), true, activeFamilies, batch, leadPing, null, null, -1);
            }
            if (encoded.frames().size() > 1) batch.addGroup(new GroupCompletion(List.copyOf(parts), promise));
            return requested;
        } catch (Throwable failure) {
            for (int i = transferred; i < encoded.frames().size(); i++)
                encoded.frames().get(i).release();
            promise.tryFailure(failure);
            throw failure;
        }
    }

    /** Owns one physical frame; model-derived values cannot replace its network bytes. */
    @SuppressWarnings("unchecked")
    private boolean expandFrame(
            ChannelHandlerContext ctx,
            ByteBuf bytes,
            ChannelPromise promise,
            boolean silent,
            boolean authored,
            Families activeFamilies,
            Batch batch,
            int leadPing,
            ProtocolRuntime.ResolvedPacket<?> preBound,
            ConnectionPhase preBoundPhase,
            int prePayloadIndex) {
        var phase = connection.phase(PacketDirection.CLIENTBOUND);
        boolean requested = false;
        PacketType<?> forwardedType = null;
        var lender = connection.frameLender();
        FrameLease lease = null;
        var sunkMove = connection.sunkMove();
        var sunkSync = connection.sunkPositionSync();
        boolean sunk = false, syncSunk = false;
        try {
            lease = lender.open(bytes);
            boolean heldBefore = sunkMove.held(), syncHeldBefore = sunkSync.held();
            var packets = connection.packets();
            PacketDispatcher.Route route = null;
            Object value = null;
            if (preBound != null && preBoundPhase == phase && !packets.translated()) {
                int readerIndex = bytes.readerIndex();
                try {
                    if (packets.closed()) throw new IllegalStateException("Packet values are closed");
                    var type = preBound.type();
                    route = packets.observed() == connection.dispatcher().runtime()
                            ? connection.route(preBound)
                            : connection.route(type);
                    if (route != null) {
                        boolean consumed = phase != ConnectionPhase.PLAY
                                || tracked()
                                || route.send() != null && route.send().hasConnectionHandlers();
                        if (!consumed) forwardedType = route.type();
                        else {
                            connection.sinkMoves((type == ClientboundPackets.MOVE_ENTITY
                                            || type == ClientboundPackets.ENTITY_POSITION_SYNC)
                                    && route.own()
                                    && route.send() != null
                                    && !route.send().hasConnectionHandlers());
                            bytes.readerIndex(prePayloadIndex);
                            value = packets.decodeBound(preBound, bytes, connection);
                        }
                    }
                } finally {
                    bytes.readerIndex(readerIndex);
                    connection.sinkMoves(false);
                    lender.close(lease);
                    if (!heldBefore && value != MoveEntityCodec.SUNK && sunkMove.held()) sunkMove.release();
                    if (!syncHeldBefore && value != EntityPositionSyncCodec.SUNK && sunkSync.held()) sunkSync.release();
                }
            } else {
                routeProbe.phase = phase;
                routeProbe.found = null;
                routeProbe.skipped = null;
                try {
                    // A frame of no packet in this phase holds no value. An unreadable ID is left to the read to report.
                    long id = peekId(bytes);
                    if (id == UNREADABLE_ID || hostHas(phase, (int) id))
                        value = packets.readOne(phase, PacketDirection.CLIENTBOUND, bytes, connection, routeProbe);
                } finally {
                    connection.sinkMoves(false);
                    lender.close(lease);
                    if (!heldBefore && value != MoveEntityCodec.SUNK && sunkMove.held()) sunkMove.release();
                    if (!syncHeldBefore && value != EntityPositionSyncCodec.SUNK && sunkSync.held()) sunkSync.release();
                }
                route = routeProbe.found;
                if (routeProbe.skipped != null) forwardedType = routeProbe.skipped.type();
            }
            sunk = value == MoveEntityCodec.SUNK;
            syncSunk = value == EntityPositionSyncCodec.SUNK;
            if (value != null) {
                forwardedType = route.type();
                connection.prepare();
            }
            if (value != null && !silent && route.send() != null && !activeFamilies.contains(route.type())) {
                activeFamilies.addLast(route.type());
                try {
                    var type = (PacketType<ClientboundPacket>) route.type();
                    PacketSendEvent<?> idleEvent = null;
                    if (route.own()) {
                        idleEvent = idleSendEvent;
                        if (idleEvent != null) idleSendEvent = null;
                        else {
                            idleEvent = spareSendEvent;
                            spareSendEvent = null;
                        }
                    }
                    PacketSendEvent<ClientboundPacket> event;
                    if (idleEvent == null) {
                        event = new PacketSendEvent<>(
                                connection.user(), phase, type, (ClientboundPacket) value, batch.inside);
                    } else {
                        event = idleEvent.restart(
                                connection.user(), phase, type, (ClientboundPacket) value, batch.inside);
                    }
                    if (authored) event.authored();
                    // Emission closes the flush bundle before a structural packet, so its ping cannot prove one.
                    event.sharedPing(PacketBundlePolicy.requiresStandalone(type) ? 0 : sharedPing(batch));
                    connection.dispatcher().send(event, route.send());
                    if (event.isCancelled()) {
                        promise.trySuccess();
                        recycle(route, event);
                        return false;
                    }
                    CultWrite leading = event.leadingPing();
                    if (leading != null) {
                        expandPacket(ctx, leading, ctx.newPromise(), activeFamilies, batch, event.flushPing());
                    }
                    var writesBefore = event.writesBefore();
                    if (!writesBefore.isEmpty()) {
                        for (CultWrite write : writesBefore) {
                            expandPacket(ctx, write, ctx.newPromise(), activeFamilies, batch);
                        }
                    }
                    {
                        if (bytes == null) throw new IllegalStateException("Multiple physical packet identities");
                        if (event.isReplaced()) {
                            var replacement = connection
                                    .packets()
                                    .encode(phase, type, event.getPacket(), ctx.alloc(), connection);
                            lender.end(lease);
                            lease = null;
                            bytes.release();
                            bytes = null;
                            appendReplacement(ctx, replacement, promise, type, batch, leadPing);
                        } else {
                            int ping = leadPing != 0 ? leadPing : event.trackedPing();
                            batch.add(frame(bytes, promise, type, ping, leadPing != 0));
                            bytes = null;
                        }
                        connection.placedClientbound(type);
                    }
                    var writesAfter = event.writesAfter();
                    if (!writesAfter.isEmpty()) {
                        for (CultWrite write : writesAfter) {
                            expandPacket(ctx, write, ctx.newPromise(), activeFamilies, batch);
                        }
                    }
                    batch.addTasks(event.tasksAfter());
                    requested |= event.isBundleRequested();
                    recycle(route, event);
                } finally {
                    activeFamilies.removeLast();
                }
            }
            // Unknown/cancelled model packets still retain their physical representation.
            if (bytes != null) {
                PacketType<?> placed = forwardedType != null
                        ? forwardedType
                        : preBound != null && preBoundPhase == phase
                                ? (route == null ? null : route.type())
                                : fallbackType(bytes);
                batch.add(frame(bytes, promise, forwardedType, leadPing, leadPing != 0));
                bytes = null;
                connection.placedClientbound(placed);
            }
            return requested;
        } finally {
            if (sunk) sunkMove.release();
            if (syncSunk) sunkSync.release();
            if (lease != null) lender.end(lease);
            if (bytes != null) bytes.release();
        }
    }

    /** Reset before each frame's read; the routes are assigned after {@link #tracked()}, which can expand frames. */
    private final class RouteProbe implements Predicate<PacketType<?>> {
        ConnectionPhase phase;
        PacketDispatcher.Route found;
        PacketDispatcher.Route skipped;

        @Override
        public boolean test(PacketType<?> type) {
            var phase = this.phase;
            var route = connection.route(type);
            if (route == null) return false;
            boolean consumed = phase != ConnectionPhase.PLAY
                    || tracked()
                    || route.send() != null && route.send().hasConnectionHandlers();
            found = route;
            skipped = consumed ? null : route;
            connection.sinkMoves(consumed
                    && (type == ClientboundPackets.MOVE_ENTITY || type == ClientboundPackets.ENTITY_POSITION_SYNC)
                    && route.own()
                    && route.send() != null
                    && !route.send().hasConnectionHandlers());
            return consumed;
        }
    }

    /** Prepares writes made while a write group is processed, into that group's output. */
    private final class ReentrantWrites implements BiConsumer<Object, ChannelPromise> {
        ChannelHandlerContext ctx;
        Families activeFamilies;
        Output output;

        @Override
        public void accept(Object message, ChannelPromise promise) {
            prepare(ctx, message, promise, activeFamilies, output);
        }
    }

    /**
     * Send routes without connection handlers dispatch only to an attached player, so an untracked
     * connection's play values for them would be decoded and discarded; those frames still forward
     * unchanged. The player's model
     * supplies older-wire world values, so decoding them without one cannot succeed.
     */
    private boolean tracked() {
        connection.prepare();
        return connection.player() != null;
    }

    private void appendReplacement(
            ChannelHandlerContext ctx,
            ProjectedPackets.Encoded replacement,
            ChannelPromise promise,
            PacketType<?> type,
            Batch batch,
            int leadPing) {
        if (replacement.frames().isEmpty()) {
            promise.trySuccess();
            return;
        }
        var parts = replacement.frames().size() > 1
                ? new ArrayList<ChannelPromise>(replacement.frames().size())
                : null;
        int transferred = 0;
        try {
            for (int i = 0; i < replacement.frames().size(); i++) {
                ByteBuf frame = replacement.frames().get(i);
                var part = replacement.frames().size() == 1 ? promise : ctx.newPromise();
                if (parts != null) parts.add(part);
                boolean first = transferred == 0;
                batch.add(frame(frame, part, first ? type : null, first ? leadPing : 0, first && leadPing != 0));
                transferred++;
            }
            if (replacement.frames().size() > 1) batch.addGroup(new GroupCompletion(List.copyOf(parts), promise));
        } catch (Throwable failure) {
            for (int i = transferred; i < replacement.frames().size(); i++)
                replacement.frames().get(i).release();
            throw failure;
        }
    }

    private void wrap(ChannelHandlerContext ctx, Output output) {
        output.addFirst(delimiter(ctx));
        output.addLast(delimiter(ctx));
    }

    private Frame delimiter(ChannelHandlerContext ctx) {
        var type = ClientboundPackets.BUNDLE_DELIMITER;
        ByteBuf bytes = connection
                .packets()
                .encodeBundleDelimiter(connection.phase(PacketDirection.CLIENTBOUND), ctx.alloc(), connection);
        return frame(bytes, ctx.newPromise(), type);
    }

    private void writeDelimiter(ChannelHandlerContext ctx) {
        Frame delimiter = delimiter(ctx);
        writeFrame(ctx, delimiter);
        recycle(delimiter);
    }

    /**
     * The ping a packet prepared now can share. Frames prepared earlier and not yet emitted could close or split
     * the flush bundle before this packet, so with any of them pending the packet leads with its own ping.
     */
    private int sharedPing(Batch batch) {
        return batch.isEmpty() ? sharedPing() : 0;
    }

    /**
     * The CultAC ping whose pong proves the client handled every packet written so far, at the current queue
     * position: the latest one, when each packet since shares its client bundle; 0 when there is none.
     */
    private int provingPing() {
        boolean pendingFrames =
                (emission != null && !emission.isEmpty()) || (processing != null && !processing.isEmpty());
        return pendingFrames ? 0 : provingPing;
    }

    /** As {@link #sharedPing(Batch)}, at the current queue position. */
    private int sharedPing() {
        if (!connection.flushBundleOpen()
                || flushPing == 0
                || flushBundleMembers >= MAX_BUNDLE_PACKETS - SHARE_HEADROOM) return 0;
        boolean pendingFrames =
                (emission != null && !emission.isEmpty()) || (processing != null && !processing.isEmpty());
        return pendingFrames ? 0 : flushPing;
    }

    private void writeFrame(ChannelHandlerContext ctx, Frame frame) {
        connection.observePacket(
                PacketDirection.CLIENTBOUND, connection.phase(PacketDirection.CLIENTBOUND), frame.bytes);
        // Downstream handlers can synchronously write another packet. Publish this frame's wire state first.
        if (frame.type == ClientboundPackets.BUNDLE_DELIMITER) {
            insideBundle = !insideBundle;
            flushBundleMembers = 0;
        }
        // A later ping in the bundle proves the same task, so it replaces the one packets share.
        if (frame.ping != 0 && connection.flushBundleOpen()) flushPing = frame.ping;
        if (frame.ping != 0) provingPing = frame.ping;
        else if (frame.type != ClientboundPackets.BUNDLE_DELIMITER) outrunProvingPing();
        ctx.write(frame.bytes, frame.promise);
        if (frame.type != null && frame.type != ClientboundPackets.BUNDLE_DELIMITER) {
            try {
                var phase = connection.phase(PacketDirection.CLIENTBOUND);
                if (ConnectionLifecycle.nextPhase(PacketDirection.CLIENTBOUND, phase, frame.type, null) != phase)
                    protocolGeneration++;
                connection.forwarded(frame.type, null);
            } catch (Throwable failure) {
                CultNetworkManager.reportFailure("outbound protocol transition", failure);
            }
        }
    }

    /** A packet written outside the proving ping's client bundle is handled after its pong. */
    private void outrunProvingPing() {
        if (!connection.flushBundleOpen() || !delimitsFlushBundle()) provingPing = 0;
    }

    /** A frame forwarded without expansion; inside an open flush bundle it is an ordinary member. */
    private void writeRaw(ChannelHandlerContext ctx, ByteBuf frame, ChannelPromise promise) {
        writeRaw(ctx, frame, promise, wireType(frame));
    }

    /** As {@link #writeRaw(ChannelHandlerContext, ByteBuf, ChannelPromise)}, for the frame's {@link #wireType}. */
    private void writeRaw(ChannelHandlerContext ctx, ByteBuf frame, ChannelPromise promise, PacketType<?> type) {
        if (PacketBundlePolicy.requiresStandalone(type)) {
            // Even a model-context fallback must serialize the close/write/resume sequence against reentry.
            var output = new Output();
            output.addLast(frame(frame, promise, type));
            if (emission == null) emit(ctx, output);
            else emission.append(output);
            return;
        }
        countFlushBundleMember(ctx);
        ctx.write(frame, promise);
        outrunProvingPing();
    }

    /** The model family of a clientbound frame, whether or not CultAC listens to it; null when unknown. */
    private PacketType<?> wireType(ByteBuf frame) {
        try {
            return type(connection.phase(PacketDirection.CLIENTBOUND), Wire.peekVarInt(frame));
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * Whether the host's protocol has clientbound packet {@code id} in {@code phase}. A frame with any other ID, such
     * as one a plugin encoded for another phase, has no type or route and is forwarded unchanged.
     */
    private boolean hostHas(ConnectionPhase phase, int id) {
        var packets = connection.packets().observed().data().packets(phase, PacketDirection.CLIENTBOUND);
        return id >= 0 && id < packets.size();
    }

    /** The model family of clientbound packet {@code id} in {@code phase}; null when the model or the host has none. */
    private PacketType<?> type(ConnectionPhase phase, int id) {
        return hostHas(phase, id) ? connection.packets().type(phase, PacketDirection.CLIENTBOUND, id) : null;
    }

    /** The frame's packet ID, or {@link #UNREADABLE_ID} where {@link Wire#peekVarInt} throws. */
    private static long peekId(ByteBuf frame) {
        try {
            return Wire.peekVarInt(frame);
        } catch (RuntimeException failure) {
            return UNREADABLE_ID;
        }
    }

    /** {@link #wireType} of a frame with packet ID {@code id}: a type or null, else {@link #UNRESOLVED} when it throws. */
    private Object resolve(ConnectionPhase phase, int id) {
        try {
            return type(phase, id);
        } catch (RuntimeException failure) {
            return UNRESOLVED;
        }
    }

    private PacketType<?> resolveUnbound(ConnectionPhase phase, int id) {
        try {
            return connection.packets().type(phase, PacketDirection.CLIENTBOUND, id);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * A leading ping opens the flush bundle, or a new physical bundle when the current one is nearly full. A ping
     * and its packet must share a client bundle, so the lead leaves them the headroom a sharing packet keeps.
     */
    private void openFlushBundle(ChannelHandlerContext ctx) {
        if (connection.flushBundleOpen()) {
            if (flushBundleMembers < MAX_BUNDLE_PACKETS - SHARE_HEADROOM) return;
            writeDelimiter(ctx);
            writeDelimiter(ctx);
            provingPing = 0;
        } else {
            if (!connection.clientHasLevel()) return;
            if (delimitsFlushBundle()) {
                // The host's open bundle becomes the flush bundle, which then owes it its closing delimiter.
                if (insideBundle) {
                    heldHostBundle = true;
                    // The host's packets so far stay in their own bundle; the rest continue after the ping.
                    if (flushBundleMembers >= MAX_BUNDLE_PACKETS - SHARE_HEADROOM) {
                        writeDelimiter(ctx);
                        writeDelimiter(ctx);
                    }
                } else writeDelimiter(ctx);
            }
            connection.flushBundleOpen(true);
            flushBundles++;
        }
        flushPing = 0;
    }

    /**
     * Geyser translates a Java bundle into separate Bedrock packets, so a Bedrock player's flush group is tracked
     * without delimiters: its packets share one ping as a Java bundle's do, without the client handling them in one
     * task.
     */
    private boolean delimitsFlushBundle() {
        return connection.bedrockBridge() == null;
    }

    /** Counts the next member, splitting the physical bundle at the client's limit. */
    private void countFlushBundleMember(ChannelHandlerContext ctx) {
        // Only a client bundle has a member limit.
        if (!insideBundle || !delimitsFlushBundle()) return;
        if (flushBundleMembers == MAX_BUNDLE_PACKETS && connection.flushBundleOpen()) {
            // Unreachable unless more than the headroom was prepared ahead of a sharing packet.
            writeDelimiter(ctx);
            writeDelimiter(ctx);
            flushPing = 0;
            provingPing = 0;
        }
        ++flushBundleMembers;
    }

    /**
     * Sends what was written and ends the flush bundle once the writes already queued behind this flush have joined
     * it. A host that does not suspend flushing, as during a respawn, flushes each packet; those queued together
     * still share one ping. The client handles nothing in the bundle before its closing delimiter.
     */
    private void flushBundle(ChannelHandlerContext ctx) {
        connection.markBackendFlushSeen();
        if (!connection.flushBundleOpen()) {
            ctx.flush();
            return;
        }
        // At the end of a Velocity backend burst (BackendPlaySessionHandler#readCompleted), all packets of the burst
        // have already been written on this event loop. When no other tasks are queued behind this flush on the loop,
        // closing and flushing synchronously emits the same wire bytes without a deferred task hop or extra latency.
        if (delimitsFlushBundle() && connection.isEndingBackendBurst() && !hasQueuedOwnerTasks()) {
            try {
                closeFlushBundle(ctx);
            } finally {
                ctx.flush();
            }
            return;
        }
        // The client handles none of a delimited bundle before its closing delimiter, so sending its members now
        // would cost a second socket write without the client handling anything sooner. The queued close sends both.
        boolean deferFlush = delimitsFlushBundle();
        if (!deferFlush) ctx.flush();
        if (closeQueuedFor == flushBundles) return;
        int bundle = flushBundles;
        closeQueuedFor = bundle;
        CloseFlushBundleTask task = idleCloseTask;
        if (task != null) idleCloseTask = null;
        else task = new CloseFlushBundleTask();
        task.ctx = ctx;
        task.bundle = bundle;
        try {
            connection.executeLater(task);
        } catch (RuntimeException | Error failure) {
            task.ctx = null;
            if (idleCloseTask == null) idleCloseTask = task;
            closeQueuedFor = -1;
            if (deferFlush) ctx.flush();
            throw failure;
        }
    }

    private boolean hasQueuedOwnerTasks() {
        return !(connection.owner() instanceof SingleThreadEventExecutor loop) || loop.pendingTasks() > 0;
    }

    private final class CloseFlushBundleTask implements Runnable {
        ChannelHandlerContext ctx;
        int bundle;

        @Override
        public void run() {
            ChannelHandlerContext target = ctx;
            int targetBundle = bundle;
            ctx = null;
            if (idleCloseTask == null) idleCloseTask = this;
            if (target == null || !target.channel().isActive()) return;
            try {
                if (!removed && targetBundle == flushBundles) closeFlushBundle(target);
            } finally {
                // Also sends a deferred flush whose bundle was closed by another path before this ran.
                target.flush();
            }
        }
    }

    private void closeFlushBundle(ChannelHandlerContext ctx) {
        if (!connection.flushBundleOpen()) return;
        // Deferred closure runs outside emit(). Queue downstream reentry until the closing delimiters and
        // any held host continuation have been written, just as closure before a standalone packet does.
        if (emission == null) {
            Output output = idleOutput;
            if (output == null) output = new Output();
            else idleOutput = null;
            emission = output;
            try {
                closeFlushBundle(ctx);
            } finally {
                emission = null;
            }
            emit(ctx, output);
            recycle(output);
            return;
        }
        connection.flushBundleOpen(false);
        flushPing = 0;
        boolean resumeHostBundle = heldHostBundle;
        heldHostBundle = false;
        if (delimitsFlushBundle()) {
            writeDelimiter(ctx);
            // The rest of a held host bundle stays in a bundle of its own, closed by its own delimiter.
            if (resumeHostBundle) writeDelimiter(ctx);
        }
    }

    /**
     * Leave the physical stream outside a bundle without moving the standalone packet past earlier frames.
     * A held source/explicit continuation may reopen only after the packet, and only in the same protocol.
     * Its original closing delimiter still owns the resumed bundle. A pure flush bundle needs no continuation:
     * the next packet that needs a proof will lead with a fresh ping.
     */
    private boolean suspendBundle(ChannelHandlerContext ctx) {
        boolean resumeBundle = insideBundle;
        if (connection.flushBundleOpen() && delimitsFlushBundle()) {
            resumeBundle = heldHostBundle;
            heldHostBundle = false;
        }
        closeFlushBundle(ctx);
        // A source/explicit bundle can exist without a flush bundle (including a translated connection).
        if (insideBundle) writeDelimiter(ctx);
        return resumeBundle;
    }

    /**
     * Inside an open flush bundle a host bundle's delimiters are dropped and its packets join the flush bundle,
     * which ClientPacketListener#handleBundlePacket still handles in one task. A client bundle cannot nest.
     */
    private boolean joinsFlushBundle(Frame frame) {
        if (frame.type != ClientboundPackets.BUNDLE_DELIMITER
                || !connection.flushBundleOpen()
                || !delimitsFlushBundle()) return false;
        heldHostBundle = !heldHostBundle;
        frame.bytes.release();
        if (frame.promise != null) frame.promise.trySuccess();
        return true;
    }

    private void emit(ChannelHandlerContext ctx, Output output) {
        if (removed || !ctx.channel().isActive()) {
            output.discard(new ClosedChannelException());
            return;
        }
        emission = output;
        try {
            do {
                settleGroups(ctx, output);
                while (!output.isEmpty()) {
                    settleGroups(ctx, output);
                    Frame frame = output.removeFirst();
                    if (frame.bytes == null) {
                        recycle(frame);
                        flushBundle(ctx);
                        continue;
                    }
                    if (frame.type == ClientboundPackets.BUNDLE_DELIMITER
                            && frame.generation == retiredBundleGeneration) {
                        // This marker was identified while the old protocol still owned the source bundle.
                        // Raw packet IDs received after a switch are never guessed to be old delimiters.
                        retiredBundleGeneration = -1;
                        frame.bytes.release();
                        frame.promise.trySuccess();
                        recycle(frame);
                        continue;
                    }
                    if (joinsFlushBundle(frame)) {
                        recycle(frame);
                        continue;
                    }
                    // Unlistened authored/translated frames can have no dispatch type; their wire identity
                    // still determines whether they may join a bundle and advance the protocol.
                    PacketType<?> type = frame.type != null ? frame.type : wireType(frame.bytes);
                    boolean standalone = PacketBundlePolicy.requiresStandalone(type);
                    if (standalone && frame.type == null) frame.type = type;
                    boolean resumeBundle = false;
                    if (standalone) resumeBundle = suspendBundle(ctx);
                    else if (frame.lead) openFlushBundle(ctx);
                    var phase = connection.phase(PacketDirection.CLIENTBOUND);
                    int generation = protocolGeneration;
                    countFlushBundleMember(ctx);
                    writeFrame(ctx, frame);
                    recycle(frame);
                    if (resumeBundle) {
                        if (connection.phase(PacketDirection.CLIENTBOUND) == phase) writeDelimiter(ctx);
                        else retiredBundleGeneration = generation;
                    }
                }
                if (output.flush) {
                    output.flush = false;
                    flushBundle(ctx);
                }
                if (!output.isEmpty()) continue;
                while (output.hasTasks() && output.isEmpty())
                    CultNetworkManager.runDeferredPacketTask("tasksAfterSend", output.tasks.removeFirst());
            } while (!output.isEmpty() || output.hasTasks() || output.flush);
        } finally {
            emission = null;
        }
    }

    private void settleGroups(ChannelHandlerContext ctx, Output output) {
        if (output.groups == null || output.groups.isEmpty()) return;
        for (GroupCompletion group : output.groups) {
            var combiner = new PromiseCombiner(ctx.executor());
            for (ChannelPromise part : group.parts) combiner.add((Future<?>) part);
            combiner.finish(group.promise);
        }
        output.groups.clear();
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        removed = true;
        connection.encoderProvingPing(null);
        // Uninstall and rebind happen on live connections. A flush bundle left open on the
        // wire would absorb every later packet, so close it first.
        if (ctx.channel().isActive() && connection.flushBundleOpen()) {
            try {
                closeFlushBundle(ctx);
                ctx.flush();
            } catch (Throwable failure) {
                CultNetworkManager.reportFailure("flush bundle close on removal", failure);
            }
        }
        connection.flushBundleOpen(false);
        flushPing = 0;
        heldHostBundle = false;
        retiredBundleGeneration = -1;
    }

    private record Pending(Object message, ChannelPromise promise) {
        void discard(Throwable failure) {
            if (message instanceof ByteBuf bytes) bytes.release();
            promise.tryFailure(failure);
        }
    }

    private Frame frame(ByteBuf bytes, ChannelPromise promise, PacketType<?> type) {
        return frame(bytes, promise, type, 0, false);
    }

    private Frame frame(ByteBuf bytes, ChannelPromise promise, PacketType<?> type, int ping, boolean lead) {
        Frame frame = spareFrames;
        if (frame == null) frame = new Frame();
        else {
            spareFrames = frame.next;
            spareFrameCount--;
            frame.next = null;
        }
        frame.bytes = bytes;
        frame.promise = promise;
        frame.type = type;
        frame.ping = ping;
        frame.lead = lead;
        frame.generation = protocolGeneration;
        return frame;
    }

    /** CultAC's own listeners hold a send event past dispatch only through its tasks after send. */
    private void recycle(PacketDispatcher.Route route, PacketSendEvent<?> event) {
        if (!route.own() || !event.tasksAfter().isEmpty()) return;
        event.release();
        if (idleSendEvent == null) idleSendEvent = event;
        else spareSendEvent = event;
    }

    /** Keeps a frame that no output, batch or caller holds any more for a later {@link #frame}. */
    private void recycle(Frame frame) {
        frame.bytes = null;
        frame.promise = null;
        frame.type = null;
        if (spareFrameCount == MAX_SPARE_FRAMES) return;
        frame.next = spareFrames;
        spareFrames = frame;
        spareFrameCount++;
    }

    /** {@code ping} is a CultAC transaction; {@code generation} identifies prepared old-protocol delimiters. */
    private static final class Frame {
        ByteBuf bytes;
        ChannelPromise promise;
        PacketType<?> type;
        int ping;
        boolean lead;
        int generation;
        Frame next;
    }

    private record GroupCompletion(List<ChannelPromise> parts, ChannelPromise promise) {}

    /** Inline recursion guard for the ordinary one-family dispatch. */
    private static final class Families {
        PacketType<?> first, second;
        ArrayDeque<PacketType<?>> nested;

        boolean contains(PacketType<?> type) {
            return first == type || second == type || nested != null && nested.contains(type);
        }

        void addLast(PacketType<?> type) {
            if (first == null) first = type;
            else if (second == null) second = type;
            else {
                if (nested == null) nested = new ArrayDeque<>(2);
                nested.addLast(type);
            }
        }

        void removeLast() {
            if (nested != null && !nested.isEmpty()) nested.removeLast();
            else if (second != null) second = null;
            else first = null;
        }

        void clear() {
            first = null;
            second = null;
            if (nested != null) nested.clear();
        }
    }

    /** Local bundle cursor during expansion; it never changes the emitted wire state. */
    private static final class Batch extends Output {
        boolean inside;
        // A leading ping that starts this expansion opens the flush bundle ahead of all of it, so it needs no bundle
        // of its own. One that leads a later write, such as a write after the packet, opens the flush bundle only
        // there, behind the frames before it.
        boolean lead;

        Batch(boolean inside) {
            this.inside = inside;
        }

        void add(Frame frame) {
            if (frame.lead && isEmpty()) lead = true;
            addLast(frame);
            if (frame.type == ClientboundPackets.BUNDLE_DELIMITER) inside = !inside;
        }
    }

    /**
     * Owns only un-emitted frames, linked through {@link Frame#next}; a frame is in at most one output. Appending
     * transfers ownership without retaining a tree.
     */
    private static class Output {
        Frame first, last;
        int size;

        boolean isEmpty() {
            return first == null;
        }

        int size() {
            return size;
        }

        void addLast(Frame frame) {
            frame.next = null;
            if (first == null) first = frame;
            else last.next = frame;
            last = frame;
            size++;
        }

        void addFirst(Frame frame) {
            frame.next = first;
            if (first == null) last = frame;
            first = frame;
            size++;
        }

        Frame removeFirst() {
            Frame result = first;
            if (result != null) {
                first = result.next;
                result.next = null;
                if (first == null) last = null;
                size--;
            }
            return result;
        }

        void collectPromises(Set<ChannelPromise> parts) {
            for (Frame frame = first; frame != null; frame = frame.next) parts.add(frame.promise);
        }

        TaskQueue tasks;
        List<GroupCompletion> groups;
        boolean flush;

        boolean hasTasks() {
            return tasks != null && !tasks.isEmpty();
        }

        void addTasks(List<Runnable> actions) {
            if (actions.isEmpty()) return;
            if (tasks == null) tasks = new TaskQueue(actions.size());
            for (int i = 0; i < actions.size(); i++) tasks.addLast(actions.get(i));
        }

        void addGroup(GroupCompletion group) {
            if (groups == null) groups = new ArrayList<>(1);
            groups.add(group);
        }

        /** Drops a task queue an earlier burst grew, so a kept output retains only a small one. */
        void trimTasks() {
            if (tasks != null && !tasks.kept()) tasks = null;
        }

        void append(Output source) {
            if (!source.isEmpty()) {
                if (isEmpty()) first = source.first;
                else last.next = source.first;
                last = source.last;
                size += source.size;
                source.first = null;
                source.last = null;
                source.size = 0;
            }
            if (source.hasTasks()) {
                // An empty queue here trades places with the source's, which keeps it for its next use.
                if (!hasTasks()) {
                    TaskQueue empty = tasks;
                    tasks = source.tasks;
                    source.tasks = empty;
                } else while (!source.tasks.isEmpty()) tasks.addLast(source.tasks.removeFirst());
            }
            if (source.groups != null && !source.groups.isEmpty()) {
                if (groups == null) groups = source.groups;
                else for (int i = 0; i < source.groups.size(); i++) groups.add(source.groups.get(i));
            }
            flush |= source.flush;
            source.groups = null;
            source.flush = false;
        }

        void discard(Throwable failure) {
            discard(failure, null);
        }

        void discard(Throwable failure, ChannelPromise preserved) {
            while (!isEmpty()) {
                Frame frame = removeFirst();
                if (frame.bytes != null) {
                    frame.bytes.release();
                    if (frame.promise != preserved) frame.promise.tryFailure(failure);
                }
            }
            if (groups != null) {
                for (GroupCompletion group : groups) {
                    if (group.promise != preserved) group.promise.tryFailure(failure);
                }
                groups.clear();
            }
            if (tasks != null) tasks.clear();
        }
    }

    /** Tasks after send in run order; rejects a null task. */
    private static final class TaskQueue {
        private static final int KEPT_CAPACITY = 16;
        private Runnable[] tasks;
        private int head, size;

        TaskQueue(int expected) {
            tasks = new Runnable[Math.max(4, Integer.highestOneBit(Math.max(expected, 1) - 1) << 1)];
        }

        boolean isEmpty() {
            return size == 0;
        }

        boolean kept() {
            return tasks.length <= KEPT_CAPACITY;
        }

        void addLast(Runnable task) {
            Objects.requireNonNull(task);
            if (size == tasks.length) {
                Runnable[] grown = new Runnable[tasks.length << 1];
                for (int i = 0; i < size; i++) grown[i] = tasks[(head + i) & (tasks.length - 1)];
                tasks = grown;
                head = 0;
            }
            tasks[(head + size++) & (tasks.length - 1)] = task;
        }

        Runnable removeFirst() {
            if (size == 0) throw new NoSuchElementException();
            Runnable task = tasks[head];
            tasks[head] = null;
            head = (head + 1) & (tasks.length - 1);
            size--;
            return task;
        }

        void clear() {
            while (size > 0) removeFirst();
            head = 0;
        }
    }
}
