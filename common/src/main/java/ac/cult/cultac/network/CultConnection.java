package ac.cult.cultac.network;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.logging.PacketLogObserver;
import ac.cult.cultac.network.packet.FrameLease;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.codec.entity.EntityPositionSyncCodec;
import ac.cult.cultac.protocol.codec.entity.MoveEntityCodec;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.util.concurrent.EventExecutor;
import it.unimi.dsi.fastutil.ints.IntCollection;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.lang.reflect.Method;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/** Authoritative identity, player attachment and transport state for one channel. */
public final class CultConnection
        implements CodecState, FrameLease.Source, MoveEntityCodec.Sink, EntityPositionSyncCodec.Sink {
    private final Channel channel;
    private final PlatformConnection platform;
    /** The platform keeps {@link PlatformConnection#runInModel}'s default, which runs the task on the caller. */
    private final boolean modelRunsInline;

    boolean loginNotified;
    private volatile boolean disconnected;
    /** Preparation reached a final outcome without an inspected user: excluded, refused or failed open. */
    private volatile boolean excluded;
    /** Left to the CultAC Geyser extension that marked it, which inspects its Bedrock session. */
    private volatile boolean inspectedUpstream;

    private boolean invalidMarkWarned;

    private final PacketDispatcher dispatcher;
    private final ProjectedPackets packets;
    private final Function<Channel, PacketOwner> ownerResolver;
    private volatile EventExecutor owner;
    // Kept untyped so Java connections do not require the optional Geyser classes.
    private volatile Object bedrockBridge;
    /** How long a client may be in play without a level before a dropped packet is worth a warning. */
    private static final long LEVEL_GRACE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private volatile ConnectionPhase serverbound = ConnectionPhase.HANDSHAKE, clientbound = ConnectionPhase.HANDSHAKE;
    // System.nanoTime of the last forwarded configuration terminal of each kind; 0 before the first.
    private volatile long startConfigurationSent, startConfigurationAcknowledged;
    private volatile long finishConfigurationSent, finishConfigurationAcknowledged;
    /** The client has no level (login or configuration) and has not been sent the play login that gives it one. */
    private volatile boolean levelPending;
    /** When {@link #levelPending} last became true. */
    private volatile long levelLostNanos = System.nanoTime();

    private volatile boolean levelWarned;

    /** A movement was forwarded since the last forwarded tick end, for a client that ends its ticks. Owner only. */
    private boolean midClientTick;

    private final ForwardHold forwardHold = new ForwardHold();
    private final LobbyMode lobby = new LobbyMode(this);

    private final List<Runnable> afterClientTick = new ArrayList<>();

    private volatile User user;
    private volatile CultPlayer player;
    // Owned by the outbound connection executor. The encoder opens a flush bundle with a
    // leading ping and closes it at the next actual Netty flush.
    private boolean flushBundleOpen;
    // Bound for the lifetime of CultEncoder on this channel; readable on the channel loop outside prepare().
    private java.util.function.IntSupplier encoderProvingPing;
    // Channel-loop-only state while Velocity's backend read/readComplete runs ahead of readCompleted()'s flush.
    private boolean coalescingBackendFlush;
    private boolean endingBackendBurst;
    private boolean backendFlushDeferred;
    private boolean backendFlushSeen;

    /** The encoder has written the opening delimiter of a flush bundle and not yet closed it. */
    public boolean flushBundleOpen() {
        return flushBundleOpen;
    }

    public void flushBundleOpen(boolean open) {
        flushBundleOpen = open;
    }

    /**
     * The CultAC ping whose pong proves the client handled every packet written before this queue position, from
     * inside an outbound write such as an {@link #executeAfterWrites} task; 0 when there is none or no write is being
     * prepared.
     */
    public int provingPing() {
        var source = flushPingSource;
        return source != null && isPreparingWrites() ? source.getAsInt() : 0;
    }

    /**
     * The latest proving ping on the outbound encoder when read on the channel loop (with the channel loop owning
     * packets), including outside {@link #isPreparingWrites()}; 0 otherwise.
     */
    public int currentProvingPing() {
        if (owner() != channel.eventLoop() || !sendsOnChannelLoopNow()) return 0;
        var source = isPreparingWrites() ? flushPingSource : encoderProvingPing;
        return source != null ? source.getAsInt() : 0;
    }

    public void flushPingSource(@org.jetbrains.annotations.Nullable java.util.function.IntSupplier source) {
        flushPingSource = source;
    }

    public void encoderProvingPing(@org.jetbrains.annotations.Nullable java.util.function.IntSupplier source) {
        encoderProvingPing = source;
    }

    /** True while a backend burst on this channel loop is about to end in the host's own flush. */
    public boolean isCoalescingBackendFlush() {
        return coalescingBackendFlush && sendsOnChannelLoopNow();
    }

    /** True while the host's backend readComplete flush is running on this channel loop. */
    public boolean isEndingBackendBurst() {
        return endingBackendBurst && sendsOnChannelLoopNow();
    }

    public void beginBackendBurstRead() {
        if (sendsOnChannelLoopNow()) coalescingBackendFlush = true;
    }

    public void endBackendBurstRead() {
        coalescingBackendFlush = false;
    }

    public void beginBackendBurstComplete() {
        if (sendsOnChannelLoopNow()) {
            endingBackendBurst = true;
            backendFlushSeen = false;
        }
    }

    public void endBackendBurstComplete() {
        endingBackendBurst = false;
        if (backendFlushSeen) {
            backendFlushDeferred = false;
            backendFlushSeen = false;
        } else if (backendFlushDeferred) {
            backendFlushDeferred = false;
            if (removed == null && channel.isActive()) channel.flush();
        }
    }

    public void flushDeferredBackendBurst() {
        coalescingBackendFlush = false;
        endingBackendBurst = false;
        if (backendFlushDeferred) {
            backendFlushDeferred = false;
            if (removed == null && channel.isActive()) channel.flush();
        }
    }

    public void markBackendFlushDeferred() {
        backendFlushDeferred = true;
    }

    public void markBackendFlushSeen() {
        if (endingBackendBurst) backendFlushSeen = true;
    }

    /** Takes over the ids of CultAC pings written for a player removed from this connection. */
    public void retirePings(IntCollection ids) {
        synchronized (retiredPings) {
            retiredPings.addAll(ids);
        }
    }

    /** Takes over the id of a CultAC ping its removed player writes after the removal. */
    public void retirePing(int id) {
        synchronized (retiredPings) {
            retiredPings.add(id);
        }
    }

    /** Whether {@code id} answers a retired CultAC ping; each id is taken once. */
    public boolean takeRetiredPing(int id) {
        synchronized (retiredPings) {
            return retiredPings.remove(id);
        }
    }

    /** Whether {@code id} answers a retired CultAC ping not yet taken; it takes nothing. */
    public boolean holdsRetiredPing(int id) {
        synchronized (retiredPings) {
            return retiredPings.contains(id);
        }
    }

    /** Takes every retired CultAC ping id not yet answered. */
    public int[] drainRetiredPings() {
        synchronized (retiredPings) {
            int[] ids = retiredPings.toIntArray();
            retiredPings.clear();
            return ids;
        }
    }

    /** Whether the connection completed a CultAC login. */
    public boolean loginNotified() {
        return loginNotified;
    }

    /**
     * The state captured when the connection's player was taken out of inspection while the connection stayed open,
     * the connection's continuation and {@link DormantWatch#LOGIN_NOTIFIED}; null while it is inspected.
     */
    public @Nullable Map<String, Object> dormant() {
        return dormant;
    }

    /** Marks the connection dormant with the state its player left; on the packet owner, or before its login. */
    public void dormant(Map<String, Object> state) {
        dormant = Map.copyOf(state);
    }

    /** Takes the dormant mark off a connection whose player is inspected again; on the packet owner. */
    void awake() {
        dormant = null;
    }

    private boolean ownerResolved, prepared;
    private Consumer<CultConnection> initializer = ignored -> {};
    private BiConsumer<Object, ChannelPromise> reentrantWriter;
    private java.util.function.IntSupplier flushPingSource;
    /** Ids of CultAC pings whose player was removed while the connection stays open; guarded by itself. */
    private final IntOpenHashSet retiredPings = new IntOpenHashSet(0);

    private volatile CompletableFuture<Void> removed;
    private volatile PacketLogObserver packetObserver = PacketLogObserver.NONE;
    private io.netty.util.concurrent.GenericFutureListener<io.netty.util.concurrent.Future<? super Void>> closeListener;
    private volatile ConnectionContinuation continuation;
    private volatile @Nullable Map<String, Object> dormant;
    /** Codec contexts bound to this connection, indexed by {@link ProtocolContext#bindingIndex()}. */
    private final ProtocolContext[] contexts;

    private final FrameLease.Lender frameLender = new FrameLease.Lender();
    private final SunkMove sunkMove = new SunkMove();
    private final SunkPositionSync sunkPositionSync = new SunkPositionSync();
    /** The encoder's current read may sink a move or a linear position sync. Owner only. */
    private boolean sinksMoves;

    private ClientPacketCodecs.MetadataReader metadataReader;

    public void packetObserver(PacketLogObserver observer) {
        packetObserver = Objects.requireNonNull(observer);
    }

    public boolean packetLoggingActive() {
        try {
            return packetObserver.active();
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("packet log status", failure);
            stopPacketLog("INCOMPLETE: observer failure");
            return false;
        }
    }

    public void observePacket(PacketDirection direction, ConnectionPhase phase, io.netty.buffer.ByteBuf frame) {
        try {
            packetObserver.packet(direction, phase, frame);
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("packet logging", failure);
            stopPacketLog("INCOMPLETE: observer failure");
        }
    }

    public void notifyPacketLogIdentity() {
        try {
            if (user != null) packetObserver.identity(user.getProfile());
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("packet log identity", failure);
            stopPacketLog("INCOMPLETE: identity failure");
        }
    }

    public void stopPacketLog(String reason) {
        try {
            packetObserver.stop(reason);
        } catch (Throwable failure) {
            CultNetworkManager.reportFailure("packet log stop", failure);
        }
    }

    public CultConnection(Channel channel, PacketDispatcher dispatcher, Function<Channel, PacketOwner> resolver) {
        this(null, channel, dispatcher, resolver);
    }

    public CultConnection(
            PlatformConnection platform,
            Channel channel,
            PacketDispatcher dispatcher,
            Function<Channel, PacketOwner> resolver) {
        this.platform = platform;
        modelRunsInline = runsModelInline(platform);
        this.channel = Objects.requireNonNull(channel);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        var version = platform == null ? null : platform.getObservedProtocol();
        var model = dispatcher.runtime();
        // A wire with the model's tables is the model's wire: it is decoded directly, not projected.
        var observed =
                version == null || version.tables() == model.data().version().tables()
                        ? model
                        : model.forVersion(version);
        packets = new ProjectedPackets(observed, model, () -> platform.packetValues(this));
        contexts = new ProtocolContext[observed.bindingCount()];
        ownerResolver = Objects.requireNonNull(resolver);
        owner = channel.eventLoop();
    }

    public Channel channel() {
        return channel;
    }

    public PlatformConnection platform() {
        return platform;
    }

    @Override
    public <T> T require(Class<T> type) {
        if (type == ac.cult.cultac.utils.latency.ClientWorldRegistries.class) {
            var attached = player;
            return attached == null ? null : type.cast(attached.getWorldRegistries());
        }
        if (type == ac.cult.cultac.protocol.data.RegistryNames.class && platform != null)
            return type.cast(platform.registryNames());
        return CodecState.EMPTY.require(type);
    }

    /** Lends the clientbound frames the encoder owns to the values decoded from them. Model context only. */
    public FrameLease.Lender frameLender() {
        return frameLender;
    }

    @Override
    public FrameLease lease(ByteBuf frame) {
        return frameLender.lease(frame);
    }

    /** Lets the read the encoder begins next sink a move or a linear position sync, or stops it. Model context only. */
    @ApiStatus.Internal
    public void sinkMoves(boolean sink) {
        sinksMoves = sink;
    }

    @Override
    public boolean sinksMove() {
        return sinksMoves && !sunkMove.held;
    }

    @Override
    @ApiStatus.Internal
    public void move(
            int entityId,
            short x,
            short y,
            short z,
            float yaw,
            float pitch,
            boolean onGround,
            boolean hasPosition,
            boolean hasRotation) {
        sunkMove.hold(entityId, x, y, z, yaw, pitch, onGround, hasPosition, hasRotation);
    }

    @Override
    public boolean sinksSteps(int steps) {
        return sinksMove() && steps <= SunkMove.MAX_STEPS;
    }

    @Override
    @ApiStatus.Internal
    public void step(int index, short x, short y, short z, int ticks) {
        sunkMove.step(index, x, y, z, ticks);
    }

    @Override
    @ApiStatus.Internal
    public void steppedMove(
            int entityId,
            int steps,
            boolean startImmediately,
            float yaw,
            float pitch,
            boolean onGround,
            boolean hasRotation) {
        sunkMove.holdStepped(entityId, steps, startImmediately, yaw, pitch, onGround, hasRotation);
    }

    /**
     * The values of the move the encoder's read returned as {@link MoveEntityCodec#SUNK}, until it
     * {@link SunkMove#release releases} them once its dispatch returns. Model context only.
     */
    @ApiStatus.Internal
    public SunkMove sunkMove() {
        return sunkMove;
    }

    @Override
    public boolean sinksPositionSync() {
        return sinksMoves && !sunkPositionSync.held;
    }

    @Override
    @ApiStatus.Internal
    public void positionSync(
            int entityId,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            float headYaw,
            boolean hasHeadYaw,
            boolean onGround) {
        sunkPositionSync.hold(entityId, x, y, z, yaw, pitch, headYaw, hasHeadYaw, onGround);
    }

    /**
     * The values of the position sync the encoder's read returned as {@link EntityPositionSyncCodec#SUNK}, until it
     * {@link SunkPositionSync#release releases} them once its dispatch returns. Model context only.
     */
    @ApiStatus.Internal
    public SunkPositionSync sunkPositionSync() {
        return sunkPositionSync;
    }

    /** The entity metadata reader last built for this connection's registry names, or null. */
    @ApiStatus.Internal
    public ClientPacketCodecs.MetadataReader metadataReader() {
        return metadataReader;
    }

    @ApiStatus.Internal
    public void metadataReader(ClientPacketCodecs.MetadataReader reader) {
        metadataReader = reader;
    }

    @Override
    public ProtocolContext bind(ProtocolContext base) {
        int index = base.bindingIndex();
        if (index >= 0 && index < contexts.length) {
            ProtocolContext bound = contexts[index];
            if (bound != null && bound.base() == base) return bound;
            return contexts[index] = base.withState(this);
        }
        return base.withState(this);
    }

    /**
     * Only an attached player consumes model values; without one, values that need it are skipped, as are
     * chunks of a level whose dimension type is unknown.
     */
    @Override
    public boolean requiresValues() {
        var attached = player;
        return attached != null && !attached.compensatedWorld.isClientboundUnresolved();
    }

    public boolean disconnected() {
        return disconnected;
    }

    boolean excluded() {
        return excluded;
    }

    void exclude() {
        excluded = true;
    }

    /** Whether a CultAC Geyser extension in front of this server inspects this connection's Bedrock session. */
    public boolean inspectedUpstream() {
        return inspectedUpstream;
    }

    void excludeInspectedUpstream() {
        inspectedUpstream = true;
        excluded = true;
    }

    /** True the first time this connection presents an invalid upstream inspection mark. */
    boolean warnInvalidMark() {
        if (invalidMarkWarned) return false;
        invalidMarkWarned = true;
        return true;
    }

    synchronized boolean markDisconnected() {
        if (disconnected) return false;
        disconnected = true;
        return true;
    }

    public PacketDispatcher dispatcher() {
        return dispatcher;
    }

    /** Whether the player is on a lobby server, where only the lobby routes run. */
    public LobbyMode lobby() {
        return lobby;
    }

    /** The route of {@code type} for this connection, null when no handler wants it. */
    public PacketDispatcher.Route route(PacketType<?> type) {
        return takesLobbyRoutes(type.direction()) ? dispatcher.lobbyRoutes().get(type) : dispatcher.get(type);
    }

    /** {@link #route(PacketType)} for a canonical binding from the dispatcher's runtime. */
    public PacketDispatcher.Route route(ProtocolRuntime.ResolvedPacket<?> binding) {
        return takesLobbyRoutes(binding.type().direction())
                ? dispatcher.lobbyRoutes().get(binding.slot())
                : dispatcher.get(binding);
    }

    /** {@link #route(PacketType)} for the dispatcher runtime's packet {@code id}. */
    public PacketDispatcher.Route route(PacketDirection direction, ConnectionPhase phase, int id) {
        return takesLobbyRoutes(direction)
                ? dispatcher.lobbyRoutes().get(direction, phase, id)
                : dispatcher.get(direction, phase, id);
    }

    private boolean takesLobbyRoutes(PacketDirection direction) {
        return lobby.active() && phase(direction) == ConnectionPhase.PLAY;
    }

    public ProtocolRuntime runtime() {
        return packets.observed();
    }

    /** Packet IDs and schemas at this connection's actual observation point. */
    public ac.cult.cultac.protocol.ProtocolVersion getObservedProtocol() {
        return packets.observed().data().version();
    }

    /** Original client identity; unknown before authentication must not become a model-version guess. */
    @org.jetbrains.annotations.Nullable
    public ac.cult.cultac.protocol.ProtocolVersion getClientProtocol() {
        return platform == null ? null : platform.getClientProtocol();
    }

    public ProjectedPackets packets() {
        return packets;
    }

    public EventExecutor owner() {
        return owner;
    }
    /** The Geyser session whose Java projection this connection carries, decided once with the owner. */
    public Object bedrockBridge() {
        return bedrockBridge;
    }

    void bedrockBridge(Object bridge) {
        bedrockBridge = bridge;
    }

    public User user() {
        return user;
    }

    public CultPlayer player() {
        return player;
    }

    /**
     * The System.nanoTime at which the last START_CONFIGURATION, CONFIGURATION_ACKNOWLEDGED or FINISH_CONFIGURATION
     * {@code type} passed this connection; 0 when none has, or {@code type} is not one of them.
     */
    public long configurationTerminalNanos(PacketType<?> type) {
        if (type == ClientboundPackets.START_CONFIGURATION) return startConfigurationSent;
        if (type == ServerboundPackets.CONFIGURATION_ACKNOWLEDGED) return startConfigurationAcknowledged;
        if (type == ClientboundPackets.FINISH_CONFIGURATION) return finishConfigurationSent;
        if (type == ServerboundPackets.FINISH_CONFIGURATION) return finishConfigurationAcknowledged;
        return 0;
    }

    public ConnectionPhase phase(PacketDirection direction) {
        return direction == PacketDirection.SERVERBOUND ? serverbound : clientbound;
    }

    public void phase(PacketDirection direction, ConnectionPhase phase) {
        if (direction == PacketDirection.SERVERBOUND) serverbound = Objects.requireNonNull(phase);
        else {
            clientbound = Objects.requireNonNull(phase);
            if (phase == ConnectionPhase.PLAY) levelPending = false;
            else levelLost();
        }
    }

    /**
     * Whether the client is in play with a level: play-only packets are valid to it. Between a configuration and the
     * play login that follows it, the client is in play but has no player or level to apply them to.
     */
    public boolean clientHasLevel() {
        return clientbound == ConnectionPhase.PLAY && !levelPending;
    }
    /** Geyser's downstream channel becomes identifiable before its first handshake is read. */
    public void resolveOwner() {
        if (!ownerResolved
                && (serverbound == ConnectionPhase.HANDSHAKE
                        || serverbound == ConnectionPhase.CONFIGURATION
                        || serverbound == ConnectionPhase.PLAY)) {
            PacketOwner resolved = ownerResolver.apply(channel);
            ownerResolved = resolved != null || serverbound != ConnectionPhase.HANDSHAKE;
            if (resolved != null) {
                owner = resolved.executor();
                bedrockBridge = resolved.bedrockBridge();
            }
        }
    }

    public void initializer(Consumer<CultConnection> initializer) {
        this.initializer = Objects.requireNonNull(initializer);
    }

    public void prepare() {
        if (!prepared && (serverbound == ConnectionPhase.CONFIGURATION || serverbound == ConnectionPhase.PLAY)) {
            prepared = true;
            initializer.accept(this);
        }
    }

    public synchronized void bind(User user) {
        if (user.getCultConnection() != this) throw new IllegalArgumentException("User belongs to another session");
        if (this.user != null && this.user != user) throw new IllegalStateException("Session already has an identity");
        if (disconnected) throw new IllegalStateException("Session has disconnected");
        this.user = user;
        notifyPacketLogIdentity();
    }
    /** PlayerDataManager owns attachment mutations under this session's monitor. */
    public void player(CultPlayer player) {
        if (!Thread.holdsLock(this)) throw new IllegalStateException("Player attachment requires the session lock");
        if (player != null && (disconnected || player.user != user))
            throw new IllegalStateException("Invalid player attachment");
        this.player = player;
    }

    public void runInModel(Runnable task) {
        if (platform == null) task.run();
        else platform.runInModel(task);
    }

    /** {@code task} itself where {@link #runInModel} would only run it. */
    private Runnable inModel(Runnable task) {
        return modelRunsInline && task != null ? task : () -> runInModel(task);
    }

    private static boolean runsModelInline(PlatformConnection platform) {
        if (platform == null) return true;
        try {
            Method runInModel = platform.getClass().getMethod("runInModel", Runnable.class);
            return runInModel.getDeclaringClass() == PlatformConnection.class;
        } catch (NoSuchMethodException unreachable) {
            return false;
        }
    }

    public void execute(Runnable task) {
        var host = ac.cult.cultac.runtime.RuntimeEnvironment.host();
        if (host == null) {
            if (owner.inEventLoop()) runInModel(task);
            else owner.execute(() -> runInModel(task));
            return;
        }
        var accepted = host.resources().once(inModel(task));
        try {
            if (owner.inEventLoop()) accepted.run();
            else owner.execute(accepted);
        } catch (RuntimeException | Error failure) {
            try {
                ((AutoCloseable) accepted).close();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    public void executeLater(Runnable task) {
        var host = RuntimeEnvironment.host();
        Runnable accepted =
                host == null ? () -> runInModel(task) : host.resources().once(inModel(task));
        try {
            owner.execute(accepted);
        } catch (RuntimeException | Error failure) {
            if (accepted instanceof AutoCloseable cancellable) {
                try {
                    cancellable.close();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }
    /** Allocate packet proofs only once earlier outbound work has reached its queue position. */
    public ChannelFuture executeAfterWrites(Runnable task) {
        return writeMessage(new WriteTask(Objects.requireNonNull(task)));
    }

    /** Like {@link #executeAfterWrites}, letting the host's upcoming end-of-burst flush send any written frames. */
    public void executeAfterWritesDeferredFlush(WriteTask task) {
        Objects.requireNonNull(task);
        if (owner.inEventLoop() && reentrantWriter != null) {
            reentrantWriter.accept(task, channel.newPromise());
        } else if (sendsOnChannelLoopNow()) {
            if (removed == null) {
                channel.write(task, channel.newPromise());
                backendFlushDeferred = true;
            }
        } else {
            executeAfterWrites(task.action());
        }
    }

    public boolean isPreparingWrites() {
        return owner.inEventLoop() && reentrantWriter != null;
    }

    public record WriteTask(Runnable action, boolean flush) {
        public WriteTask(Runnable action) {
            this(action, true);
        }
    }

    public void reentrantWriter(BiConsumer<Object, ChannelPromise> writer) {
        reentrantWriter = writer;
    }

    public ChannelFuture write(CultWrite message) {
        return writeMessage(message);
    }

    public ChannelFuture write(List<CultWrite> writes, boolean bundle) {
        return writeMessage(new WriteGroup(List.copyOf(writes), bundle));
    }

    private ChannelFuture writeMessage(Object message) {
        var promise = channel.newPromise();
        if (owner.inEventLoop() && reentrantWriter != null) reentrantWriter.accept(message, promise);
        else if (sendsOnChannelLoopNow()) sendMessage(message, promise);
        else channel.eventLoop().execute(() -> sendMessage(message, promise));
        return promise;
    }

    private void sendMessage(Object message, ChannelPromise promise) {
        if (removed != null) promise.tryFailure(new ClosedChannelException());
        else channel.writeAndFlush(message, promise);
    }

    /** The flush {@link #executeAfterWrites} issues for a task that writes nothing, without writing the task. */
    public void flushAfterWrites() {
        if (owner.inEventLoop() && reentrantWriter != null) executeAfterWrites(() -> {});
        else
            onChannelLoop(() -> {
                if (removed == null) channel.flush();
            });
    }

    private void onChannelLoop(Runnable send) {
        if (sendsOnChannelLoopNow()) send.run();
        else channel.eventLoop().execute(send);
    }

    private boolean sendsOnChannelLoopNow() {
        return channel.eventLoop().inEventLoop() && (owner == channel.eventLoop() || !owner.inEventLoop());
    }

    public void forwarded(PacketType<?> type, Object packet) {
        serverbound = ConnectionLifecycle.nextPhase(PacketDirection.SERVERBOUND, serverbound, type, packet);
        clientbound = ConnectionLifecycle.nextPhase(PacketDirection.CLIENTBOUND, clientbound, type, packet);
        if (type == ClientboundPackets.START_CONFIGURATION) startConfigurationSent = System.nanoTime();
        else if (type == ServerboundPackets.CONFIGURATION_ACKNOWLEDGED)
            startConfigurationAcknowledged = System.nanoTime();
        else if (type == ClientboundPackets.FINISH_CONFIGURATION) finishConfigurationSent = System.nanoTime();
        else if (type == ServerboundPackets.FINISH_CONFIGURATION) finishConfigurationAcknowledged = System.nanoTime();
        if (clientbound != ConnectionPhase.PLAY) levelLost();
        // Registry data is decoded whether or not a player is attached, so each configuration restarts its
        // received registries here for every connection, not only for inspected ones.
        if (type == ClientboundPackets.START_CONFIGURATION && platform != null) {
            var values = platform.modelValues();
            if (values != null) values.beginConfiguration();
        }
        if (packet instanceof ServerboundPlayerInput input && player != null) player.forwardedShift = input.shift();
        // ServerPlayerGameMode handles the digs in the order they leave here; a dropped one never reaches it.
        if (packet instanceof ServerboundPlayerAction dig && player != null) {
            player.blockActionReconciler.digReachedServer(dig);
        }
        // ServerGamePacketListenerImpl#checkLimit counts the uses in the order and at the times they leave here.
        if ((packet instanceof ServerboundUseItem || packet instanceof ServerboundUseItemOn) && player != null) {
            player.blockActionReconciler.useReachedServer();
        }
        if (type == ServerboundPackets.CLIENT_TICK_END || serverbound != ConnectionPhase.PLAY) clientTickEnded();
        else if (type == ServerboundPackets.MOVE_PLAYER
                && packets.observed().supports(ServerboundPackets.CLIENT_TICK_END)) midClientTick = true;
    }

    /**
     * Whether the server has been forwarded this client's movement and not yet the tick end that follows it, or packets
     * of the client's tick are held: a packet written to the server now lands inside the client's tick or ahead of
     * packets the client sent before it. Never for a client without tick ends. On the channel loop.
     */
    public boolean midClientTick() {
        return owner == channel.eventLoop() && (midClientTick || forwardHold.holds());
    }

    /** The serverbound packets processed and not yet forwarded. On the owner. */
    public ForwardHold forwardHold() {
        return forwardHold;
    }

    /**
     * Names {@code packet} to go to the server in place of the held packet being received if that one is dropped.
     * False when the packet being received is not held. On the owner.
     */
    public <R> boolean forwardIfHeldPacketDropped(PacketType<R> type, R packet) {
        var encoded = packets.encode(ConnectionPhase.PLAY, type, packet, channel.alloc(), this);
        if (encoded.frames().size() != 1) {
            encoded.frames().forEach(ByteBuf::release);
            throw new IllegalStateException("Inbound replacement must encode one physical frame");
        }
        return forwardHold.forwardIfDropped(encoded.frames().getFirst(), type, packet);
    }

    /** Runs {@code task} once, right after the next tick end is forwarded or the client leaves play. On the owner. */
    public void afterClientTick(Runnable task) {
        afterClientTick.add(Objects.requireNonNull(task));
    }

    /** Whether a task waits for the next forwarded tick end. On the owner. */
    public boolean hasClientTickTasks() {
        return !afterClientTick.isEmpty();
    }

    /** Releases tick-bound tasks after a forwarded tick end, leaving play, or the synthetic tick-end timeout. */
    public void clientTickEnded() {
        midClientTick = false;
        if (afterClientTick.isEmpty()) return;
        var tasks = List.copyOf(afterClientTick);
        afterClientTick.clear();
        for (Runnable task : tasks) {
            try {
                task.run();
            } catch (Throwable failure) {
                CultNetworkManager.reportFailure("client tick end task", failure);
            }
        }
    }

    private void levelLost() {
        if (levelPending) return;
        levelLostNanos = System.nanoTime();
        levelPending = true;
    }

    /**
     * A play-only packet of CultAC's was dropped for want of a level. Warns once per connection when the client has
     * been in play for a while with no play login seen, as CultAC then sends it nothing until the next one.
     */
    public void droppedWithoutLevel(PacketType<?> type) {
        if (levelWarned || clientbound != ConnectionPhase.PLAY) return;
        if (System.nanoTime() - levelLostNanos < LEVEL_GRACE_NANOS) return;
        levelWarned = true;
        var attached = player;
        LogUtil.warn("CultAC saw no play login for "
                + (attached == null ? "a connection" : attached.getName())
                + " since it left its last level; its corrections, starting with " + type + ", are not sent");
    }

    /**
     * {@code type} took its place in the client's stream: packets placed after a play login or respawn reach a level, packets
     * placed after the client leaves play do not. On the writing event loop, before the packet is emitted.
     */
    public void placedClientbound(PacketType<?> type) {
        if (type == ClientboundPackets.LOGIN || type == ClientboundPackets.RESPAWN) levelPending = false;
        else if (type == ClientboundPackets.LOGIN_FINISHED || type == ClientboundPackets.START_CONFIGURATION)
            levelLost();
    }

    /**
     * Run before forwarding the ack to the host, which may immediately connect the next backend. A connection no newer
     * generation adopts goes to {@link DormancyController#reconfiguring}.
     */
    public boolean handoffAtReconfiguration() {
        if (!owner.inEventLoop()) throw new IllegalStateException("Hand-off requires the packet owner");
        lobby.leave();
        var host = ac.cult.cultac.runtime.RuntimeEnvironment.host();
        if (host != null && !host.platform().equals("velocity")) return true;
        var player = this.player;
        var user = this.user;
        // A dormant connection's player is gone; its user still names the native player.
        var platformPlayer =
                player != null ? player.platformPlayer : dormant != null && user != null ? user.getPlayer() : null;
        try {
            if (host != null && host.handoff(channel, platformPlayer == null ? null : platformPlayer.getNative()))
                return true;
            return DormancyController.reconfiguring(this);
        } catch (Throwable failure) {
            // The releasing generation's config decides: the adopting one failed and may not have loaded.
            if (CultAPI.INSTANCE.getConfigManager().failsOpen()) {
                LogUtil.warn(
                        "Not inspecting " + (user == null ? channel.remoteAddress() : user.getName())
                                + " any more; the runtime hand-off failed",
                        failure);
                return true;
            }
            CultNetworkManager.reportFailure("runtime hand-off", failure);
            channel.close();
            return false;
        }
    }

    public java.util.concurrent.CompletionStage<Void> removeHandlers(Runnable remove) {
        if (!channel.eventLoop().inEventLoop() && !owner.inEventLoop())
            throw new IllegalStateException("Handler removal requires I/O or the packet owner");
        if (removed != null) return removed;
        removed = new CompletableFuture<>();
        try {
            remove.run();
            removed.complete(null);
        } catch (Throwable failure) {
            removed.completeExceptionally(failure);
        } finally {
            stopPacketLog("transport removal");
        }
        return removed;
    }

    void closeListener(
            io.netty.util.concurrent.GenericFutureListener<io.netty.util.concurrent.Future<? super Void>> listener) {
        closeListener = listener;
        channel.closeFuture().addListener(listener);
    }

    /** The session no longer owns the channel; its closure must not reach this engine. */
    void detachCloseListener() {
        var listener = closeListener;
        closeListener = null;
        if (listener != null) channel.closeFuture().removeListener(listener);
    }

    /** State another engine received on this connection; set before the session prepares. */
    public void continuation(ConnectionContinuation continuation) {
        this.continuation = continuation;
    }

    public ConnectionContinuation continuation() {
        return continuation;
    }

    public record WriteGroup(List<CultWrite> writes, boolean bundle) {}
}
