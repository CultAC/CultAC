package ac.cult.cultac.bedrock.bridge;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.logging.BedrockPacketLogOutboundHandler;
import ac.cult.cultac.bedrock.logging.BedrockPacketLogger;
import ac.cult.cultac.bedrock.player.BedrockClientBlockStates;
import ac.cult.cultac.bedrock.player.BedrockClientChunks;
import ac.cult.cultac.bedrock.player.BedrockLoadingScreenState;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionDebug;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionTrigger;
import ac.cult.cultac.bedrock.prediction.geometry.BedrockPositionTranslator;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.integration.BedrockFrameProcessor;
import ac.cult.cultac.bedrock.prediction.integration.BedrockMovementCorrections;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.integration.BedrockReplayAttributeEvent;
import ac.cult.cultac.bedrock.prediction.integration.BedrockReplayContextEvent;
import ac.cult.cultac.bedrock.prediction.integration.BedrockReplayEvent;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVectorAdapter;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.world.BedrockClimberFlags;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockClientAction;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMoveFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMoveVector;
import ac.cult.cultac.bedrock.protocol.BedrockMovementCorrection;
import ac.cult.cultac.bedrock.protocol.BedrockProtocolVersion;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportOperation;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportProvenance;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.PacketOwner;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.protocol.util.viaversion.ViaVersionUtil;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.collisions.BedrockClientBlockShapeMappings;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.floodgate.GeyserPresence;
import ac.cult.cultac.utils.floodgate.GeyserUtil;
import ac.cult.cultac.utils.latency.KeepAliveProcessor;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.reload.integrations.GeyserQueue;
import com.viaversion.viaversion.api.Via;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.data.AuthoritativeMovementMode;
import org.cloudburstmc.protocol.bedrock.data.MovementEffectType;
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.bedrock.data.PredictionType;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityLinkData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.cloudburstmc.protocol.bedrock.packet.AvailableEntityIdentifiersPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler;
import org.cloudburstmc.protocol.bedrock.packet.BiomeDefinitionListPacket;
import org.cloudburstmc.protocol.bedrock.packet.BlockEntityDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket;
import org.cloudburstmc.protocol.bedrock.packet.CorrectPlayerMovePredictionPacket;
import org.cloudburstmc.protocol.bedrock.packet.CraftingDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.CreativeContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.InteractPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket;
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket;
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.MovementEffectPacket;
import org.cloudburstmc.protocol.bedrock.packet.MovementPredictionSyncPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkChunkPublisherUpdatePacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkStackLatencyPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerboundLoadingScreenPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityLinkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.geysermc.geyser.api.event.EventRegistrar;
import org.geysermc.geyser.api.event.bedrock.SessionDisconnectEvent;
import org.geysermc.geyser.api.event.bedrock.SessionInitializeEvent;
import org.geysermc.geyser.api.event.bedrock.SessionJoinEvent;
import org.geysermc.geyser.api.event.bedrock.SessionLoginEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserPostInitializeEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserPostReloadEvent;
import org.geysermc.geyser.entity.attribute.GeyserAttributeType;
import org.geysermc.geyser.entity.type.BoatEntity;
import org.geysermc.geyser.entity.type.Entity;
import org.geysermc.geyser.entity.type.living.animal.horse.ChestedHorseEntity;
import org.geysermc.geyser.entity.type.living.animal.horse.HorseEntity;
import org.geysermc.geyser.entity.type.living.animal.horse.LlamaEntity;
import org.geysermc.geyser.entity.type.living.animal.horse.SkeletonHorseEntity;
import org.geysermc.geyser.entity.type.living.animal.horse.ZombieHorseEntity;
import org.geysermc.geyser.entity.vehicle.ClientVehicle;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.cache.BlockBreakHandler;
import org.geysermc.geyser.util.BlockUtils;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.protocol.data.game.entity.object.Direction;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;

public final class GeyserBedrockBridgeRuntime {
    private static final Map<GeyserConnection, GeyserFloatingPointsAdapter> GFP_ADAPTERS = new ConcurrentHashMap<>();
    private static final Map<GeyserConnection, PacketTapHandler> PACKET_TAPS = new ConcurrentHashMap<>();

    private static volatile GeyserEventSubscriptions eventSubscriptions;
    private static volatile boolean started;
    private static GeyserSprintAttributeTranslator sprintTranslator;
    private static GeyserClientPoseTranslator poseTranslator;
    private static GeyserPingTranslator pingTranslator;
    private static GeyserKeepAliveTranslator keepAliveTranslator;
    private static GeyserBlockAckTranslator blockAckTranslator;
    private static volatile BedrockPacketLogger packetLogger;
    private static final Map<Object, CompletableFuture<Void>> DISCONNECTS = new ConcurrentHashMap<>();
    private static final Map<GeyserConnection, CompletableFuture<Void>> ENDINGS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<GeyserConnection, ChannelFutureListener> CLOSE_HOOKS = new ConcurrentHashMap<>();

    private GeyserBedrockBridgeRuntime() {}

    public static synchronized void start() {
        if (started) {
            return;
        }

        if (!GeyserUtil.isGeyserAvailable()) {
            return;
        }
        started = true;
        try {
            initializeBridge();
        } catch (RuntimeException | LinkageError failure) {
            try {
                stop();
            } catch (RuntimeException | LinkageError cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    public static synchronized boolean isRunning() {
        return started;
    }

    private static String geyserVersion() {
        return GeyserPresence.version();
    }

    private static void initializeBridge() {
        packetLogger = new BedrockPacketLogger(
                CultAPI.INSTANCE.getGrimPlugin().getDataFolder().toPath().resolve("geyserpacketlogs"),
                "cultac_version=" + CultAPI.INSTANCE.getExternalAPI().getGrimVersion() + "\ngeyser_version="
                        + geyserVersion(),
                LogUtil::info);

        GeyserUtil.forceForwardPlayerPing();
        refreshCollisionMappings();
        BedrockClientBlockStates.install(GeyserClientBlockStates::of);
        if (ViaVersionUtil.isAvailable() && !Via.getManager().isInitialized()) {
            Via.getManager().addPostEnableListener(RuntimeEnvironment.guard(() -> {
                if (started) {
                    refreshCollisionMappings();
                }
            }));
        }

        EventRegistrar owner = EventRegistrar.of(CultAPI.INSTANCE.getLoader());
        GeyserEventSubscriptions subscriptions =
                new GeyserEventSubscriptions(GeyserApi.api().eventBus(), owner);
        eventSubscriptions = subscriptions;

        subscriptions.subscribe(GeyserPostInitializeEvent.class, event -> installSprintTranslator());
        subscriptions.subscribe(GeyserPostReloadEvent.class, event -> {
            installSprintTranslator();
            BedrockPacketLogger logger = packetLogger;
            if (logger != null) logger.stopAll("Geyser reload");
            GeyserUtil.forceForwardPlayerPing();
            refreshCollisionMappings();
            for (GeyserConnection connection : PACKET_TAPS.keySet()) {
                if (connection instanceof GeyserSession session)
                    session.executeInEventLoop(() -> installFloatingPoints(session, true));
            }
        });
        subscriptions.subscribe(SessionInitializeEvent.class, event -> {
            // The listener can accept a session before the post-initialize event is fired.
            // Packet registries are already populated before Geyser binds its listener.
            installSprintTranslator();
            tapSession(event.connection());
            BedrockPacketLogger logger = packetLogger;
            if (logger != null && event.connection() instanceof GeyserSession session) {
                logger.onInitialize(session, session.bedrockUsername(), session.protocolVersion());
            }
        });
        subscriptions.subscribeLast(SessionLoginEvent.class, event -> {
            if (event.connection() instanceof GeyserSession session) {
                // GFP installs its upstream wrapper at NORMAL priority. Geyser creates and
                // connects the downstream only after this event returns. Attach here, rather
                // than racing that listener with a task on another event loop.
                tapSession(session);
                installFloatingPoints(session, false);
            }
        });
        subscriptions.subscribe(SessionJoinEvent.class, event -> {
            tapSession(event.connection());
            if (event.connection() instanceof GeyserSession session) installFloatingPoints(session, true);
            BedrockPacketLogger logger = packetLogger;
            if (logger != null)
                logger.identity(event.connection(), event.connection().javaUuid());
        });
        subscriptions.subscribe(SessionDisconnectEvent.class, GeyserBedrockBridgeRuntime::onSessionDisconnect);

        // Spigot enables Geyser before its ServerLoadEvent populates packet translators.
        // Subscribe first so startup cannot be missed; install now only for an already-ready Geyser.
        if (GeyserSprintAttributeTranslator.available()) installSprintTranslator();
        LogUtil.info("Geyser Bedrock movement bridge enabled.");
    }

    private static synchronized void installSprintTranslator() {
        if (!started) return;
        if (pingTranslator == null || !pingTranslator.isInstalled()) pingTranslator = new GeyserPingTranslator();
        if (keepAliveTranslator == null || !keepAliveTranslator.isInstalled())
            keepAliveTranslator = new GeyserKeepAliveTranslator();
        if (blockAckTranslator == null || !blockAckTranslator.isInstalled()) {
            blockAckTranslator = new GeyserBlockAckTranslator(PACKET_TAPS::containsKey);
        }
        if (poseTranslator == null || !poseTranslator.isInstalled()) {
            poseTranslator = new GeyserClientPoseTranslator(PACKET_TAPS::containsKey);
        }
        if (sprintTranslator != null && sprintTranslator.isInstalled()) return;
        sprintTranslator = new GeyserSprintAttributeTranslator(
                (session, attribute) -> {
                    var tap = PACKET_TAPS.get(session);
                    if (tap == null) throw new IllegalStateException("Missing Cult movement tap");
                    inModel(tap.currentPlayer(), () -> {
                        tap.initializeActor(tap.currentPlayer());
                        tap.sprintAttributes.source(
                                attribute,
                                tap.sprintBoundary(),
                                session.getPlayerEntity().geyserId(),
                                tap::sendSprintAttribute);
                    });
                },
                (session, entity, attribute) -> {
                    var tap = PACKET_TAPS.get(session);
                    if (tap == null) throw new IllegalStateException("Missing Cult movement tap");
                    var packet = tap.vehicleAttributes.source(entity.geyserId(), attribute);
                    ((ClientVehicle) entity)
                            .getVehicleComponent()
                            .setMoveSpeed(packet.getAttributes().getFirst().getValue());
                    session.sendUpstreamPacket(packet);
                });
    }

    public static synchronized void stop() {
        started = false;
        BedrockClientBlockStates.uninstall();
        if (sprintTranslator != null) {
            sprintTranslator.close();
            sprintTranslator = null;
        }
        if (poseTranslator != null) {
            poseTranslator.close();
            poseTranslator = null;
        }
        if (pingTranslator != null) {
            pingTranslator.close();
            pingTranslator = null;
        }
        if (keepAliveTranslator != null) {
            keepAliveTranslator.close();
            keepAliveTranslator = null;
        }
        if (blockAckTranslator != null) {
            blockAckTranslator.close();
            blockAckTranslator = null;
        }
        BedrockPacketLogger logger = packetLogger;
        packetLogger = null;
        if (logger != null) logger.close();
        GeyserEventSubscriptions subscriptions = eventSubscriptions;
        eventSubscriptions = null;
        if (subscriptions != null) subscriptions.close();

        for (PacketTapHandler tap : Set.copyOf(PACKET_TAPS.values())) {
            tap.connection.disconnect("CultAC movement bridge stopped. Please reconnect.");
            var cleanup = tap.detach();
            RuntimeEnvironment.release(tap.connection, cleanup);
            cleanup.whenComplete((ignored, failure) -> settleDisconnect(tap.connection, failure));
        }
        for (GeyserConnection connection : Set.copyOf(CLOSE_HOOKS.keySet())) unwatchUpstream(connection);
        // Resolve optional Geyser classes only when there is an attached session.
        for (GeyserFloatingPointsAdapter adapter : GFP_ADAPTERS.values()) {
            adapter.close();
        }
        GFP_ADAPTERS.clear();
        PACKET_TAPS.clear();
        BedrockClientBlockShapeMappings.clear();
    }

    private static synchronized void refreshCollisionMappings() {
        try {
            BedrockClientBlockShapeMappings.initialize();
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.warn("Bedrock collision initialization failed; "
                    + (BedrockClientBlockShapeMappings.isInitialized()
                            ? "keeping the last valid collision cache: "
                            : "using native collision fallback: ")
                    + failure);
        }
    }

    public static CompletionStage<Void> disconnectSession(Object nativeSession) {
        if (!(nativeSession instanceof GeyserSession session))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown session"));
        var complete = DISCONNECTS.computeIfAbsent(session, ignored -> new CompletableFuture<>());
        var ending = ENDINGS.get(session);
        // A closed session fires no disconnect event, so its cleanup runs here.
        if (ending == null && (session.isClosed() || session.getUpstream().isClosed())) ending = end(session);
        if (ending != null) ending.whenComplete((ignored, failure) -> settleDisconnect(session, failure));
        else session.ensureInEventLoop(() -> session.disconnect("CultAC is shutting down."));
        return complete;
    }

    private static void settleDisconnect(Object connection, Throwable failure) {
        var pending = DISCONNECTS.remove(connection);
        if (pending == null) return;
        if (failure == null) pending.complete(null);
        else pending.completeExceptionally(failure);
    }

    private static void onSessionDisconnect(SessionDisconnectEvent event) {
        end(event.connection());
    }

    /** The session's disconnect event or its upstream close, whichever comes first, runs this once. */
    private static CompletableFuture<Void> end(GeyserConnection connection) {
        var ending = new CompletableFuture<Void>();
        var previous = ENDINGS.putIfAbsent(connection, ending);
        if (previous != null) return previous;
        unwatchUpstream(connection);
        CompletionStage<Void> cleanup;
        try {
            BedrockPacketLogger logger = packetLogger;
            if (logger != null) logger.stop(connection, "disconnect");
            GeyserFloatingPointsAdapter adapter = GFP_ADAPTERS.remove(connection);
            if (adapter != null) adapter.close();
            PacketTapHandler tap = PACKET_TAPS.remove(connection);
            cleanup = tap == null ? CompletableFuture.completedFuture(null) : tap.detach();
        } catch (Throwable failure) {
            cleanup = CompletableFuture.failedFuture(failure);
        }
        cleanup.whenComplete((ignored, failure) -> {
            settleDisconnect(connection, failure);
            if (failure == null) ending.complete(null);
            else ending.completeExceptionally(failure);
        });
        RuntimeEnvironment.release(connection, cleanup);
        return ending;
    }

    private static void watchUpstream(GeyserSession session) {
        if (CLOSE_HOOKS.containsKey(session)) return;
        Runnable ended = RuntimeEnvironment.guard(() -> end(session));
        ChannelFutureListener hook = closed -> ended.run();
        if (CLOSE_HOOKS.putIfAbsent(session, hook) != null) return;
        session.getUpstream().getSession().getPeer().getChannel().closeFuture().addListener(hook);
        if (ENDINGS.containsKey(session)) unwatchUpstream(session);
    }

    private static void unwatchUpstream(GeyserConnection connection) {
        var hook = CLOSE_HOOKS.remove(connection);
        if (hook != null && connection instanceof GeyserSession session)
            session.getUpstream()
                    .getSession()
                    .getPeer()
                    .getChannel()
                    .closeFuture()
                    .removeListener(hook);
    }

    public static void configurePacketLog(String username, UUID uuid, boolean onJoin, Consumer<String> feedback) {
        BedrockPacketLogger logger = packetLogger;
        if (logger == null || !started) {
            feedback.accept("Geyser packet logger is unavailable.");
            return;
        }
        if (onJoin) {
            for (GeyserConnection connection : PACKET_TAPS.keySet()) {
                if (username.equalsIgnoreCase(connection.bedrockUsername())) {
                    feedback.accept(
                            "Player is already connected. Toggle their capture without --onjoin using their server player name.");
                    return;
                }
            }
            feedback.accept(logger.arm(username));
            return;
        }
        GeyserConnection connection = GeyserApi.api().connectionByUuid(uuid);
        if (!(connection instanceof GeyserSession session) || !PACKET_TAPS.containsKey(connection)) {
            feedback.accept("Player has no active local Geyser packet tap.");
            return;
        }
        logger.toggle(session, session.bedrockUsername(), session.protocolVersion(), uuid, feedback);
    }

    private static void tapSession(GeyserConnection connection) {
        if (!(connection instanceof GeyserSession session) || ENDINGS.containsKey(session)) return;
        installPacketTap(session);
        watchUpstream(session);
    }

    private static void installPacketTap(GeyserConnection connection) {
        if (!(connection instanceof GeyserSession session)) {
            return;
        }

        BedrockSession bedrockSession = session.getUpstream().getSession();

        BedrockPacketHandler currentHandler = bedrockSession.getPacketHandler();
        if (currentHandler == null) {
            return;
        }

        PacketTapHandler installedTap = PACKET_TAPS.get(connection);
        if (currentHandler == installedTap) {
            installedTap.attachOutboundTap();
            return;
        }
        if (installedTap != null) {
            if (session.getDownstream() != null) {
                session.disconnect("CultAC movement handler changed. Please reconnect.");
                installedTap.detach();
                return;
            }
            // Geyser can replace the handler during login: LoginPacketHandler#finishLogin installs
            // UpstreamPacketHandler after SessionInitializeEvent. The successor reuses this tap's
            // latency queue, so detach as a transfer. Otherwise the cleanup, deferred to the tick
            // loop, retires the queue the successor is already writing through.
            installedTap.detach(true);
        }

        if (currentHandler instanceof PacketTapHandler tap) {
            PACKET_TAPS.put(connection, tap);
            tap.attachOutboundTap();
            return;
        }

        GeyserQueue latencyQueue;
        try {
            latencyQueue = installLatencyQueue(session);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LogUtil.warn("Unable to install Geyser latency queue: " + failure);
            session.disconnect("CultAC could not initialize latency tracking. Please reconnect.");
            return;
        }
        PacketTapHandler tap = new PacketTapHandler(session, bedrockSession, currentHandler, latencyQueue);
        bedrockSession.setPacketHandler(tap);
        PACKET_TAPS.put(connection, tap);
        tap.attachOutboundTap();
    }

    private static boolean installFloatingPoints(GeyserSession session, boolean requireJavaHook) {
        if (!GeyserFloatingPointsAdapter.present()) {
            return true;
        }
        GeyserEventSubscriptions generation = eventSubscriptions;
        try {
            GeyserFloatingPointsAdapter adapter =
                    GFP_ADAPTERS.computeIfAbsent(session, ignored -> createFloatingPointsAdapter(session, generation));
            if (adapter == null) return false;
            // Teardown can run between construction and publication in the map.
            if (!started || eventSubscriptions != generation || session.isClosed()) {
                GFP_ADAPTERS.remove(session, adapter);
                adapter.close();
                return false;
            }
            adapter.refresh(requireJavaHook);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            LogUtil.warn("Unable to bind GeyserFloatingPoints: " + failure);
            session.disconnect(
                    "CultAC: GeyserFloatingPoints compatibility error. Use oryxel1 2.0 Build 5 and reconnect.");
            return false;
        }
    }

    private static GeyserFloatingPointsAdapter createFloatingPointsAdapter(
            GeyserSession session, GeyserEventSubscriptions generation) {
        if (!started || eventSubscriptions != generation || session.isClosed()) return null;
        try {
            return new GeyserFloatingPointsAdapter(session);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unable to install GFP session hooks", failure);
        }
    }

    static GeyserQueue installLatencyQueue(GeyserSession session) throws ReflectiveOperationException {
        var current = session.getLatencyPingCache();
        if (current instanceof GeyserQueue queue && queue.isTrackingWrites()) return queue;
        // Install during session initialization, before any callback can be in flight.
        if (current == null || !current.isEmpty()) throw new IllegalStateException("Latency queue is already in use");
        var field = GeyserSession.class.getDeclaredField("latencyPingCache");
        field.setAccessible(true);
        GeyserQueue queue = new GeyserQueue();
        queue.originalQueue(current);
        field.set(session, queue);
        if (session.getLatencyPingCache() != queue) throw new IllegalStateException("Latency queue replacement failed");
        return queue;
    }

    /** Geyser does not resend StartGame on a backend switch (JavaLoginTranslator). */
    public static Map<String, Object> releaseSession(Object nativeSession) {
        if (!(nativeSession instanceof GeyserSession session)) throw new IllegalArgumentException("Unknown session");
        if (!session.getTickEventLoop().inEventLoop())
            throw new IllegalStateException("Release requires Geyser's loop");
        // JavaLoginTranslator forces the temporary/full dimension reset only for a spawned
        // session. During an unfinished spawn, retain this engine until an eligible switch.
        if (!session.isSpawned()) return null;
        var tap = PACKET_TAPS.get(session);
        if (tap == null) throw new IllegalStateException("Missing Bedrock tap");
        var state = new HashMap<String, Object>();
        state.put("runtime-id", session.getPlayerEntity().geyserId());
        state.put("movement-mode", AuthoritativeMovementMode.SERVER_WITH_REWIND.name());
        state.put("rewind-size", BedrockMovementCorrections.CLIENT_HISTORY_SIZE);
        state.put("loading-screen", tap.loadingScreen.continuation());
        var player = tap.currentPlayer();
        state.put("movement-tick", player == null ? -1L : player.bedrockState.lastMovementTick());
        if (tap.collisionDefinition != null) {
            state.put("collision-width", tap.collisionDefinition.width());
            state.put("collision-height", tap.collisionDefinition.height());
        }
        var logger = packetLogger;
        if (logger != null) logger.stop(session, "runtime hand-off");
        var adapter = GFP_ADAPTERS.remove(session);
        if (adapter != null) {
            state.put("gfp", adapter.continuation());
            adapter.close();
        }
        var host = RuntimeEnvironment.host();
        var lease = host == null ? null : host.resources().acquire();
        try {
            tap.detach(true).whenComplete((ignored, failure) -> {
                try {
                    if (failure != null) session.disconnect("CultAC: Bedrock hand-off cleanup failed.");
                } finally {
                    if (lease != null) lease.close();
                }
            });
        } catch (Throwable failure) {
            if (lease != null) lease.close();
            throw failure;
        }
        unwatchUpstream(session);
        return Map.copyOf(state);
    }

    /** Installs a fresh engine before configuration is forwarded, awaiting the normal switch respawn. */
    public static void adoptSession(Object nativeSession, Map<?, ?> state) {
        if (!(nativeSession instanceof GeyserSession session)) throw new IllegalArgumentException("Unknown session");
        if (!started || !session.getTickEventLoop().inEventLoop())
            throw new IllegalStateException("Adoption requires a running bridge on Geyser's loop");
        if (!AuthoritativeMovementMode.SERVER_WITH_REWIND.name().equals(state.get("movement-mode"))
                || !Integer.valueOf(BedrockMovementCorrections.CLIENT_HISTORY_SIZE)
                        .equals(state.get("rewind-size")))
            throw new IllegalStateException("Incompatible continued Bedrock movement settings");
        tapSession(session);
        var tap = PACKET_TAPS.get(session);
        if (tap == null) throw new IllegalStateException("Bedrock tap adoption failed");
        tap.actorCreationRuntimeId = (Long) state.get("runtime-id");
        tap.continuedMovementTick = (Long) state.get("movement-tick");
        tap.loadingScreen.restore((Map<?, ?>) state.get("loading-screen"));
        if (state.get("collision-width") instanceof Double width
                && state.get("collision-height") instanceof Double height)
            tap.collisionDefinition = new PlayerDimensionsState(width, height);
        if (state.get("gfp") instanceof Map<?, ?> gfp) {
            try {
                GFP_ADAPTERS.put(session, new GeyserFloatingPointsAdapter(session, gfp));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("GFP continuation failed", failure);
            }
        }
        if (!installFloatingPoints(session, true)) throw new IllegalStateException("GFP adoption failed");
    }

    static Runnable nativeLatencyCallback(GeyserSession session, int id) {
        return () -> session.ensureInEventLoop(() -> acceptTransaction(session, id));
    }

    static Runnable writtenJavaLatencyCallback(GeyserSession session, CultPlayer player, long timestamp) {
        if (player == null) return null;
        var boundary = player.getLastClientboundBedrockTransaction();
        if (boundary == null
                || boundary.id() != timestamp
                || boundary.transaction() <= player.lastTransactionReceived.get()) return null;
        return nativeLatencyCallback(session, boundary.id());
    }

    /** Engine work on Geyser's threads runs in the player's model context; see PlatformConnection#runInModel. */
    private static void inModel(CultPlayer player, Runnable task) {
        if (player == null) task.run();
        else player.user.getCultConnection().platform().runInModel(task);
    }

    static CultPlayer playerForSession(GeyserSession session) {
        var tap = PACKET_TAPS.get(session);
        return tap == null ? null : tap.currentPlayer();
    }

    /** The Java connection behind {@code session}, with or without an attached player. */
    static CultConnection connectionForSession(GeyserSession session) {
        var tap = PACKET_TAPS.get(session);
        if (tap == null) return bridgedConnection(session);
        CultPlayer player = tap.currentPlayer();
        if (player != null) return tap.javaConnection = player.user.getCultConnection();
        CultConnection known = tap.javaConnection;
        if (known != null && known.bedrockBridge() == session && !known.disconnected()) return known;
        known = bridgedConnection(session);
        if (known != null) tap.javaConnection = known;
        return known;
    }

    private static CultConnection bridgedConnection(GeyserSession session) {
        for (CultConnection connection : CultAPI.INSTANCE.getNetworkManager().connections())
            if (connection.bedrockBridge() == session) return connection;
        return null;
    }

    /** Whether {@code id} answers a ping of the attached player or a retired ping of its connection. */
    static boolean acceptTransaction(GeyserSession session, int id) {
        if (acceptPlayerTransaction(session, id)) return true;
        CultConnection connection = connectionForSession(session);
        return connection != null && connection.takeRetiredPing(id);
    }

    static boolean acceptPlayerTransaction(GeyserSession session, int id) {
        CultPlayer player = playerForSession(session);
        if (player == null) return false;
        boolean[] accepted = new boolean[1];
        inModel(player, () -> accepted[0] = PacketPingListener.acceptBedrockResponse(player, id));
        return accepted[0];
    }

    static void acceptKeepAlive(GeyserSession session, long id) {
        CultPlayer player = playerForSession(session);
        if (player != null)
            inModel(
                    player,
                    () -> player.checkManager
                            .getListener(KeepAliveProcessor.class)
                            .acceptResponse(id));
    }

    static void correctCollisions(PlayerAuthInputPacket packet, BedrockCollisionFlags collision) {
        // Bedrock delta is next-tick velocity; collision flags describe the simulated move just completed.
        PacketTapHandler.setInputFlag(
                packet, PlayerAuthInputData.HORIZONTAL_COLLISION, collision.horizontalCollision());
        PacketTapHandler.setInputFlag(packet, PlayerAuthInputData.VERTICAL_COLLISION, collision.verticalCollision());
    }

    static boolean hasFiniteMovement(PlayerAuthInputPacket packet) {
        return finite(packet.getPosition())
                && finite(packet.getDelta())
                && finite(packet.getRotation())
                && packet.getMotion() != null
                && Float.isFinite(packet.getMotion().getX())
                && Float.isFinite(packet.getMotion().getY());
    }

    private static boolean finite(Vector3f vector) {
        return vector != null
                && Float.isFinite(vector.getX())
                && Float.isFinite(vector.getY())
                && Float.isFinite(vector.getZ());
    }

    static BlockPos worldBlock(GeyserSession session, Vector3i position) {
        var adapter = GFP_ADAPTERS.get(session);
        var frame = adapter == null ? BedrockCoordinateFrame.IDENTITY : adapter.coordinateFrame();
        var world = frame.toWorld(new Vec3(position.getX(), position.getY(), position.getZ()));
        return BlockPos.containing(world.x, world.y, world.z);
    }

    private static final class PacketTapHandler implements BedrockPacketHandler {
        private final GeyserSession connection;
        private final BedrockSession bedrockSession;
        private final BedrockPacketHandler delegate;
        private final GeyserQueue latencyQueue;
        private final GeyserQueue.Scope latencyScope;
        private final AtomicBoolean detached = new AtomicBoolean();
        private volatile boolean handedOff;
        // The Java connection last seen behind this session; it is used only while it still names this session.
        private volatile CultConnection javaConnection;
        private final String outboundHandlerName;
        private final String packetLogHandlerName;
        private final Map<BedrockPacket, BedrockTeleportOperation> playerSetbackSources = new IdentityHashMap<>();
        private long playerTeleportSequence;
        private final GeyserSprintAttributes sprintAttributes = new GeyserSprintAttributes();
        private final GeyserPoseConfirmations poses = new GeyserPoseConfirmations();
        private final GeyserVehicleAttributes vehicleAttributes = new GeyserVehicleAttributes();
        private final GeyserEntityPositions entityPositions = new GeyserEntityPositions();
        private final GeyserClientActors clientActors = new GeyserClientActors();
        // The chunk columns written to the client; a column new to its view is followed by its own marker.
        private final BedrockClientChunks writtenChunks = new BedrockClientChunks();
        // A new level was written; the next chunk marker empties the client's columns first.
        private boolean chunkLevelReset;
        // The level's default spawn in the client's frame, block x and z, which the client's spawn view is around.
        private int[] chunkSpawn;
        // Chunk columns were written while Cult had no player for the session.
        private boolean chunksWithoutPlayer;
        // Markers written per client tick only to narrow when entity updates are handled; the markers that prove
        // updates are not counted.
        private static final int MARKERS_PER_TICK = 2;
        // A packet carrying entity updates no latency marker has followed yet; the next flush writes one.
        private BedrockPacketWrapper entityUpdateSource;
        // Narrowing markers written since the client tick markerTick was processed.
        private long markerTick = -1;
        private int markersInTick;
        private final GeyserEntityAttributes entityAttributes = new GeyserEntityAttributes();
        private final GeyserMovementEffectAcks glideBoostAcks = new GeyserMovementEffectAcks();
        private final BedrockLoadingScreenState loadingScreen = new BedrockLoadingScreenState();
        private long movementCorrectionSequence;

        private record CorrectionSource(BedrockMovementCorrection correction, Vec3 claimedPosition, int debugId) {}

        private final Map<CorrectPlayerMovePredictionPacket, CorrectionSource> movementCorrectionSources =
                new IdentityHashMap<>();
        private Long actorCreationRuntimeId;
        private Long continuedMovementTick;
        private long actorCreationSequence;
        private PlayerDimensionsState collisionDefinition;
        private final GeyserTeleportRecovery teleportRecovery = new GeyserTeleportRecovery();
        private final GeyserClientRiding clientRiding = new GeyserClientRiding();

        private PacketTapHandler(
                GeyserSession connection,
                BedrockSession bedrockSession,
                BedrockPacketHandler delegate,
                GeyserQueue latencyQueue) {
            this.connection = connection;
            this.bedrockSession = bedrockSession;
            this.delegate = delegate;
            this.latencyQueue = latencyQueue;
            this.latencyScope = latencyQueue.scope();
            this.outboundHandlerName = "cultac-outbound-packet-" + Integer.toHexString(System.identityHashCode(this));
            this.packetLogHandlerName = outboundHandlerName + "-log";
        }

        @Override
        public PacketSignal handlePacket(BedrockPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(PlayerAuthInputPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(MovePlayerPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(MovementPredictionSyncPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(NetworkStackLatencyPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(InventoryTransactionPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public PacketSignal handle(PlayerActionPacket packet) {
            return handleTapped(packet);
        }

        @Override
        public void onDisconnect(CharSequence reason) {
            delegate.onDisconnect(reason);
        }

        private PacketSignal handleTapped(BedrockPacket packet) {
            if (packet instanceof PlayerAuthInputPacket input) {
                glideBoostAcks.auth(input.getTick());
            } else if (packet instanceof NetworkStackLatencyPacket latency && latency.isFromServer()) {
                glideBoostAcks.latency(latency.getTimestamp());
            }
            logPacket("C->S", packet);
            ReferenceCountUtil.retain(packet);
            connection.ensureInEventLoop(() -> inModel(currentPlayer(), () -> {
                try {
                    GeyserInventoryActions.rejectCreativeRequests(connection, currentPlayer(), packet);
                    if (detached.get()) {
                        // Cloudburst may have accepted this packet on I/O just before the swap.
                        // Process it on the new tap in this same tick-loop slot, especially latency
                        // and loading-screen replies whose FIFO position must survive the transfer.
                        var replacement = bedrockSession.getPacketHandler();
                        if (handedOff && replacement != null && replacement != this) replacement.handlePacket(packet);
                        return;
                    }
                    if (packet instanceof ServerboundLoadingScreenPacket loading) {
                        // Unexpected transitions leave the tracked loading state unchanged (should we disconnect?)
                        if (loadingScreen.accept(loading.getType(), loading.getLoadingScreenId())
                                && loadingScreen.placement() != null
                                && currentPlayer() != null) {
                            currentPlayer()
                                    .checkManager
                                    .getSimulationProcessor()
                                    .applyBedrockDimensionChange(loadingScreen.placement());
                        }
                    }
                    if (currentPlayer() == null) {
                        // Login traffic must establish the Java connection before ownership can bind.
                        delegate.handlePacket(packet);
                    } else translateInput(packet);
                } finally {
                    ReferenceCountUtil.release(packet);
                }
            }));
            return PacketSignal.HANDLED;
        }

        private void translateInput(BedrockPacket packet) {
            CultPlayer player = currentPlayer();
            if (player == null) return;
            // GeyserSession.sendDownstreamGamePacket drops gameplay while Java is configuring.
            // There is no backend movement to predict until the new login's dimension reset: the client falls
            // through the chunks Geyser blanked until the placement that follows the login reaches it.
            if (player.user.getCultConnection().phase(PacketDirection.SERVERBOUND) != ConnectionPhase.PLAY
                    || player.getSetbackTeleportUtil().bedrockTeleports().awaitsLevel()) {
                delegate.handlePacket(packet);
                return;
            }
            GeyserInventoryActions.translate(connection, player, packet, () -> {
                if (packet instanceof InteractPacket interaction
                        && !GeyserVehicleInput.acceptsInteraction(connection, player, interaction)) return;
                int sequence = packet instanceof InventoryTransactionPacket ? GeyserItemUse.sequence(connection) : 0;
                if (packet instanceof PlayerAuthInputPacket authInput) {
                    long consumedInputs = player.bedrockState.authoritativeInputTick();
                    if (!processAuthInput(player, authInput)) {
                        // ServerPlayerGameMode measures a dig the server holds open by its own ticks, these included.
                        if (ticksWithheldDig(player, authInput))
                            connection.getBlockBreakHandler().handlePlayerAuthInputPacket(authInput);
                        // The engine simulated this frame's actor actions; only its movement was rejected.
                        if (player.bedrockState.authoritativeInputTick() != consumedInputs) {
                            poses.observeRejected(connection, authInput);
                        }
                        // Inventory requests share the auth-input envelope but do not authorize movement.
                        if (authInput.getInputData().contains(PlayerAuthInputData.PERFORM_ITEM_STACK_REQUEST)
                                && authInput.getItemStackRequest() != null) {
                            connection
                                    .getPlayerInventoryHolder()
                                    .translateRequests(List.of(authInput.getItemStackRequest()));
                        }
                        player.checkManager.endBedrockClientTick();
                        return;
                    }
                    poses.begin(connection, authInput);
                } else if (packet instanceof MovePlayerPacket move) {
                    submitMove(player, move);
                } else if (packet instanceof InventoryTransactionPacket transaction) {
                    if (!GeyserItemUse.allow(connection, player, transaction)) return;
                    if (GeyserEntityInteractions.dropsAttack(connection, player, transaction)) return;
                    submitInventoryTransaction(player, transaction);
                } else if (packet instanceof PlayerActionPacket action) {
                    submitPlayerAction(player, action);
                }
                if (GeyserBlockAckTranslator.mayRestoreBlocks(packet)) {
                    GeyserBlockAckTranslator.bracket(connection, () -> handleInGeyser(packet));
                } else handleInGeyser(packet);
                if (packet instanceof InventoryTransactionPacket transaction) {
                    GeyserItemUse.observe(connection, player, transaction, sequence);
                } else if (packet instanceof PlayerAuthInputPacket input) {
                    poses.confirm(connection, input, sprintBoundary());
                    GeyserVehicleInput.observe(connection, player, input);
                    player.actionManager.endClientTick();
                    player.endCountedClientTick();
                    player.checkManager.endBedrockClientTick();
                }
            });
        }

        private void handleInGeyser(BedrockPacket packet) {
            var adapter = GFP_ADAPTERS.get(connection);
            if (adapter != null && packet instanceof PlayerAuthInputPacket) {
                adapter.withTeleportRetry(() -> delegate.handlePacket(packet));
            } else delegate.handlePacket(packet);
        }

        private void logPacket(String direction, BedrockPacket packet) {
            BedrockPacketLogger logger = packetLogger;
            if (logger != null) logger.record(connection, direction, packet);
        }

        private final CompletableFuture<Void> detachCompletion = new CompletableFuture<>();

        private CompletionStage<Void> detach() {
            return detach(false);
        }

        private CompletionStage<Void> detach(boolean transferred) {
            if (transferred) handedOff = true;
            if (!detached.compareAndSet(false, true)) {
                return detachCompletion;
            }
            glideBoostAcks.clear();
            latencyScope.close();
            PACKET_TAPS.remove(connection, this);
            var nativeCleanup = new CompletableFuture<Void>();
            try {
                connection.ensureInEventLoop(() -> {
                    try {
                        entityPositions.clear();
                        entityAttributes.clear();
                        sprintAttributes.close();
                        poses.clear();
                        vehicleAttributes.clear();
                        if (connection.isClosed()) {
                            latencyQueue.clear();
                            var field = GeyserSession.class.getDeclaredField("latencyPingCache");
                            field.setAccessible(true);
                            if (field.get(connection) == latencyQueue)
                                field.set(connection, latencyQueue.originalQueue());
                        } else if (!transferred) latencyQueue.stopTrackingWrites();
                        nativeCleanup.complete(null);
                    } catch (Throwable failure) {
                        nativeCleanup.completeExceptionally(failure);
                    }
                });
            } catch (Throwable failure) {
                nativeCleanup.completeExceptionally(failure);
            }
            if (bedrockSession.getPacketHandler() == this) {
                bedrockSession.setPacketHandler(delegate);
            }
            var channel = bedrockSession.getPeer().getChannel();
            var ioCleanup = new CompletableFuture<Void>();
            try {
                Runnable remove = () -> {
                    try {
                        removeHandlerIfPresent(channel.pipeline(), outboundHandlerName);
                        removeHandlerIfPresent(channel.pipeline(), packetLogHandlerName);
                        ioCleanup.complete(null);
                    } catch (Throwable failure) {
                        ioCleanup.completeExceptionally(failure);
                    }
                };
                if (transferred) remove.run();
                else channel.eventLoop().execute(remove);
            } catch (Throwable failure) {
                ioCleanup.completeExceptionally(failure);
            }
            var drained = ioCleanup.thenCompose(ignored -> {
                var barrier = new CompletableFuture<Void>();
                try {
                    connection.getTickEventLoop().execute(() -> barrier.complete(null));
                } catch (Throwable failure) {
                    barrier.completeExceptionally(failure);
                }
                return barrier;
            });
            CompletableFuture.allOf(nativeCleanup, drained).whenComplete((ignored, failure) -> {
                if (failure == null) detachCompletion.complete(null);
                else detachCompletion.completeExceptionally(failure);
            });
            return detachCompletion;
        }

        private void attachOutboundTap() {
            var channel = bedrockSession.getPeer().getChannel();
            Runnable attach = () -> {
                var pipeline = channel.pipeline();
                if (detached.get()) return;
                if (pipeline.get(outboundHandlerName) != null) {
                    return;
                }

                pipeline.addLast(
                        connection.getTickEventLoop(),
                        packetLogHandlerName,
                        new BedrockPacketLogOutboundHandler(packet -> logPacket("S->C", packet)));
                pipeline.addLast(connection.getTickEventLoop(), outboundHandlerName, new OutboundPacketTap(this));
            };
            if (connection.getTickEventLoop().inEventLoop()) attach.run();
            else channel.eventLoop().execute(attach);
        }

        private void recordOutboundMetadata(
                ChannelHandlerContext context,
                BedrockPacketWrapper source,
                Float width,
                Float height,
                Float scale,
                Boolean gliding,
                Boolean crawling,
                Boolean swimming,
                Boolean sneaking,
                Boolean spinning,
                Boolean sleeping,
                Boolean usingItem,
                Boolean sprinting,
                BedrockClimberFlags climberFlags,
                long tick,
                long generation,
                int flagWords) {
            if (!isCurrentConnection()) {
                return;
            }
            if ((width == null
                            && height == null
                            && scale == null
                            && gliding == null
                            && crawling == null
                            && swimming == null
                            && sneaking == null
                            && spinning == null
                            && sleeping == null
                            && usingItem == null
                            && sprinting == null
                            && climberFlags == null)
                    || (width != null && (!Float.isFinite(width) || width <= 0.0F))
                    || (height != null && (!Float.isFinite(height) || height <= 0.0F))
                    || (scale != null && (!Float.isFinite(scale) || scale <= 0.0F))) {
                return;
            }

            writeLatencyBoundary(context, source, player -> {
                if (isCurrentConnection()) {
                    // The scale belongs to the actor: it outlives the correction generation it was sent in.
                    if (scale != null) player.compensatedEntities.getSelf().onBedrockScale(scale);
                    PlayerDimensionsState scaledDefinition =
                            scale == null ? null : player.bedrockState.scaledCollisionDefinition(player.getScale());
                    var metadata = player.bedrockState.movementCorrections.metadata(
                            generation,
                            tick,
                            new BedrockReplayEvent.Metadata(
                                    width,
                                    height,
                                    gliding,
                                    crawling,
                                    swimming,
                                    spinning,
                                    sprinting,
                                    scaledDefinition,
                                    climberFlags),
                            flagWords);
                    if (metadata == null) {
                        if (sleeping != null)
                            player.checkManager.getSimulationProcessor().handleBedrockSleepingStateChange(sleeping);
                        return;
                    }
                    if (usingItem != null)
                        player.bedrockState.movementCorrections.queueUpdate(
                                generation,
                                -1,
                                connection.getPlayerEntity().geyserId(),
                                0,
                                false,
                                new BedrockReplayContextEvent(Map.of(), null, null, -1, null, usingItem));
                    // Apply at the acknowledged wire boundary before the next input.
                    player.checkManager
                            .getSimulationProcessor()
                            .applyAcknowledgedBedrockMetadata(
                                    metadata.width(),
                                    metadata.height(),
                                    metadata.gliding(),
                                    metadata.crawling(),
                                    metadata.swimming(),
                                    sneaking,
                                    metadata.spinning(),
                                    sleeping,
                                    usingItem,
                                    metadata.sprinting());
                    if (metadata.climberFlags() != null)
                        player.checkManager
                                .getSimulationProcessor()
                                .applyAcknowledgedBedrockClimberFlags(metadata.climberFlags());
                }
            });
        }

        private Long registerOutboundGeyserTeleport(MovePlayerPacket packet, BedrockOriginDispatch.Emission emission) {
            Vec3 physicalFeetTarget = toJavaPosition(packet.getPosition());
            if (physicalFeetTarget != null && isGeyserPositionTeleport(packet.getMode())) {
                return commitOutboundBedrockTeleport(
                        physicalFeetTarget, packet.isOnGround(), rawPosition(packet.getPosition()), emission);
            }
            return null;
        }

        private Long registerOutboundGeyserTeleport(
                MoveEntityAbsolutePacket packet, BedrockOriginDispatch.Emission emission) {
            if (!packet.isTeleported()) {
                return null;
            }
            Vec3 physicalFeetTarget = toJavaPosition(packet.getPosition());
            if (physicalFeetTarget == null) {
                return null;
            }
            // Treat every client-visible position teleport through the same
            // packet-driven queue path. No Geyser teleport cache is consulted.
            return commitOutboundBedrockTeleport(
                    physicalFeetTarget, packet.isOnGround(), rawPosition(packet.getPosition()), emission);
        }

        private Long commitOutboundBedrockTeleport(
                Vec3 physicalFeetPosition,
                boolean onGround,
                Vec3 localTarget,
                BedrockOriginDispatch.Emission emission) {
            CultPlayer player = currentPlayer();
            if (player == null) {
                return null;
            }
            if (emission == null) {
                connection.disconnect("CultAC: teleport packet bypassed the required origin enqueue hook.");
                return null;
            }
            CultPlayer.BedrockTransaction before = player.getLastClientboundBedrockTransaction();
            int proof = before == null ? player.lastTransactionReceived.get() : before.transaction();
            long revision = player.getSetbackTeleportUtil()
                    .bedrockTeleports()
                    .addImmediateBedrockTransportTeleport(
                            emission.frame().toWorld(physicalFeetPosition),
                            onGround,
                            emission.frame(),
                            localTarget,
                            emission.operation(),
                            proof);
            BedrockPacketLogger logger = packetLogger;
            if (logger != null)
                logger.origin(
                        connection,
                        revision,
                        emission.frame(),
                        localTarget,
                        emission.provenance(),
                        emission.operation() == null
                                ? null
                                : emission.operation().setbackTransaction(),
                        proof);
            return revision;
        }

        private void confirmOrigin(
                CultPlayer player, long revision, BedrockOriginDispatch.Emission emission, Vec3 localTarget) {
            if (emission == null) return;
            var teleports = player.getSetbackTeleportUtil().bedrockTeleports();
            teleports.confirmBedrockOrigin(revision, emission.operation(), emission.frame(), localTarget);
            if (teleports.unansweredBedrockTransport(revision) != null) teleportRecovery.transportReceipt(revision);
            BedrockPacketLogger logger = packetLogger;
            if (logger != null) logger.originReceipt(connection, revision);
        }

        /**
         * Whether a marker that only narrows when entity updates are handled may be written: fewer than
         * {@link #MARKERS_PER_TICK} such markers went out since the last client tick was processed. The marker that
         * proves updates is written regardless.
         */
        private boolean mayNarrowWithMarker() {
            CultPlayer player = currentPlayer();
            if (player == null) return false;
            long tick = player.compensatedEntities.clientTicks();
            if (tick != markerTick) {
                markerTick = tick;
                markersInTick = 0;
            }
            return markersInTick < MARKERS_PER_TICK;
        }

        private void countMarker() {
            CultPlayer player = currentPlayer();
            long tick = player == null ? markerTick : player.compensatedEntities.clientTicks();
            if (tick != markerTick) {
                markerTick = tick;
                markersInTick = 0;
            }
            markersInTick++;
        }

        private void writeLatencyBoundary(
                ChannelHandlerContext context, BedrockPacketWrapper source, Consumer<CultPlayer> acknowledgement) {
            CultPlayer player = currentPlayer();
            if (player == null) return;
            CultPlayer.BedrockTransaction transaction = player.createBedrockTransactionAfterClientbound();
            // This newly allocated transaction cannot be acknowledged before its write.
            // Prepare its callback synchronously, before exposing the latency marker.
            player.addBedrockTransactionTask(transaction, () -> acknowledgement.accept(player));
            writeTransactionBoundary(context, source, player, transaction);
        }

        private void writeLatencyBoundary(
                ChannelHandlerContext context,
                BedrockPacketWrapper source,
                BiConsumer<CultPlayer, Long> acknowledgement) {
            CultPlayer player = currentPlayer();
            if (player == null) return;
            CultPlayer.BedrockTransaction transaction = player.createBedrockTransactionAfterClientbound();
            glideBoostAcks.watch(transaction.id());
            player.addBedrockTransactionTask(transaction, () -> {
                long acknowledgedAfterTick = glideBoostAcks.release(transaction.id(), player.bedrockState);
                acknowledgement.accept(player, acknowledgedAfterTick);
            });
            writeTransactionBoundary(context, source, player, transaction);
        }

        private void writeTransactionBoundary(
                ChannelHandlerContext context,
                BedrockPacketWrapper source,
                CultPlayer player,
                CultPlayer.BedrockTransaction transaction) {
            NetworkStackLatencyPacket marker = new NetworkStackLatencyPacket();
            marker.setFromServer(true);
            marker.setTimestamp(transaction.id());
            latencyScope.insert(nativeLatencyCallback(connection, transaction.id()), () -> {
                player.markBedrockTransactionClientbound(transaction.id());
                entityPositions.boundary(player, transaction);
                clientActors.boundary(player, transaction);
                entityAttributes.boundary(player, transaction);
                context.write(
                        BedrockPacketWrapper.create(
                                0, BedrockSubClients.sender(source), BedrockSubClients.target(source), marker, null),
                        context.voidPromise());
            });
        }

        private void initializeActor(CultPlayer player) {
            if (player == null) return;
            player.bedrockState.loadingScreen = loadingScreen;
            if (actorCreationRuntimeId != null) {
                player.checkManager.getSimulationProcessor().handleBedrockActorCreation(actorCreationRuntimeId);
                actorCreationRuntimeId = null;
                // There was no StartGame: the client tick counter survives the world reset.
                if (continuedMovementTick != null) {
                    player.bedrockState.acceptMovementTick(continuedMovementTick);
                    continuedMovementTick = null;
                }
            }
            if (collisionDefinition != null) player.bedrockState.confirmCollisionDefinition(collisionDefinition);
        }

        private void recordCollisionDefinition(
                ChannelHandlerContext context, BedrockPacketWrapper source, Vector3f size) {
            // StartGame can precede the Java player. Geyser's ordered acknowledgement
            // queue lets us retain the receipt until Cult attaches that player.
            long creation = actorCreationSequence;
            var definition = new PlayerDimensionsState(size.getX(), size.getY());
            var marker = new NetworkStackLatencyPacket();
            marker.setFromServer(true);
            marker.setTimestamp(System.nanoTime() & Long.MAX_VALUE);
            latencyScope.insert(
                    () -> connection.ensureInEventLoop(() -> inModel(currentPlayer(), () -> {
                        if (detached.get() || creation != actorCreationSequence) return;
                        collisionDefinition = definition;
                        initializeActor(currentPlayer());
                    })),
                    () -> context.write(
                            BedrockPacketWrapper.create(
                                    0,
                                    BedrockSubClients.sender(source),
                                    BedrockSubClients.target(source),
                                    marker,
                                    null),
                            context.voidPromise()));
        }

        private GeyserSprintAttributes.Boundary sprintBoundary() {
            CultPlayer player = currentPlayer();
            if (player == null) return new GeyserSprintAttributes.Boundary(-1, 0, false);
            var commit = player.checkManager.getSimulationProcessor().getCurrentPredictionCommit();
            var state = commit == null ? null : BedrockProfileState.previousState(commit.carry());
            // The simulation frame's clientTick is a processed-input sequence. Only the
            // paired PlayerAuthInput timestamp addresses the client's rewind history.
            return new GeyserSprintAttributes.Boundary(
                    player.bedrockState.movementCorrections.generation(),
                    state == null ? 0 : player.bedrockState.processedClientTick(),
                    state != null && !state.isVehicle() && state.sprinting());
        }

        private void sendSprintAttribute(UpdateAttributesPacket packet) {
            // Geyser resends this cache for effects, respawns, and dimension changes.
            connection
                    .getPlayerEntity()
                    .getAttributes()
                    .put(
                            GeyserAttributeType.MOVEMENT_SPEED,
                            packet.getAttributes().getFirst());
            connection.sendUpstreamPacket(packet);
        }

        // BlockBreakHandler#handleAbortBreaking: the server ends the dig Geyser started for the client at this block.
        private void abortTranslatedDig(Vector3i block) {
            BlockBreakHandler breaking = connection.getBlockBreakHandler();
            if (!block.equals(breaking.getCurrentBlockPos())) return;
            connection.sendDownstreamGamePacket(
                    new ServerboundPlayerActionPacket(GeyserPlayerActions.ABORT_DIG, block, Direction.DOWN, 0));
            breaking.reset();
        }

        /** Whether the client's block actions in this input end or replace its dig; a drop alone does neither. */
        private boolean actsOnBlocks(PlayerAuthInputPacket packet) {
            if (!packet.getInputData().contains(PlayerAuthInputData.PERFORM_BLOCK_ACTIONS)) return false;
            for (var action : packet.getPlayerActions()) {
                if (action.getAction() != PlayerActionType.DROP_ITEM) return true;
            }
            return false;
        }

        /** BlockBreakHandler#handlePlayerAuthInputPacket ticks the open dig on an input without block actions. */
        private boolean ticksWithheldDig(CultPlayer player, PlayerAuthInputPacket packet) {
            BlockBreakHandler breaking = connection.getBlockBreakHandler();
            return breaking.getCurrentBlockPos() != null
                    && !player.isObserveOnly()
                    && player.getSetbackTeleportUtil().withholdsClientActions()
                    && !packet.getInputData().contains(PlayerAuthInputData.PERFORM_BLOCK_ACTIONS)
                    && GeyserBlockBreaking.tickSendsNothing(connection, breaking);
        }

        private boolean processAuthInput(CultPlayer player, PlayerAuthInputPacket packet) {
            if (!hasFiniteMovement(packet)) return false;
            boolean actsOnBlocks = actsOnBlocks(packet);
            if (!installFloatingPoints(connection, true)) return false;
            initializeActor(player);
            var beforeSprint = sprintBoundary();
            BedrockAuthInputFrame frame = captureAuthInput(player, packet);
            var state = BedrockFrameProcessor.process(
                    player,
                    frame,
                    BedrockPredictionTrigger.BEDROCK_THREAD,
                    () -> GeyserVehicleInput.translateRejectedMovement(connection, player, packet),
                    resolved -> {
                        if (packet.getInputData().contains(PlayerAuthInputData.PERFORM_BLOCK_ACTIONS)) {
                            // A dropped action broke or cracked the block only on the client.
                            player.bedrockState.blockBreakActions.apply(
                                    player,
                                    resolved.getCoordinateFrame(),
                                    resolved.getPosition(),
                                    packet.getPlayerActions(),
                                    local -> {
                                        abortTranslatedDig(local);
                                        BlockUtils.sendBedrockStopBlockBreak(connection, local.toFloat());
                                        BlockUtils.restoreCorrectBlock(
                                                connection,
                                                local,
                                                connection.getPlayerInventory().getHeldItemSlot());
                                    });
                        }
                    });
            // BlockBreakHandler#tick continues the dig Geyser holds open on each input it handles.
            Vector3i open = connection.getBlockBreakHandler().getCurrentBlockPos();
            if (open != null
                    && !player.isObserveOnly()
                    && player.getSetbackTeleportUtil().withholdsClientActions()
                    && (actsOnBlocks
                            || !GeyserBlockBreaking.tickSendsNothing(connection, connection.getBlockBreakHandler()))) {
                abortTranslatedDig(open);
                BlockUtils.sendBedrockStopBlockBreak(connection, open.toFloat());
            }
            // Recovery must run even when the pending teleport rejects movement before Geyser's translator.
            var recoveryAdapter = GFP_ADAPTERS.get(connection);
            teleportRecovery.input(
                    player.bedrockState.lastMovementTick(),
                    player.getSetbackTeleportUtil()
                            .bedrockTeleports()
                            .isPendingBedrockSetback(teleportRecovery.operation()),
                    recoveryAdapter == null ? BedrockCoordinateFrame.IDENTITY : recoveryAdapter.coordinateFrame());
            long unanswered = teleportRecovery.transportInput(revision ->
                    player.getSetbackTeleportUtil().bedrockTeleports().unansweredBedrockTransport(revision) != null);
            if (unanswered >= 0L) resendTransportTeleport(player, unanswered);
            if (state == null) {
                var retryAdapter = GFP_ADAPTERS.get(connection);
                if (retryAdapter == null) GeyserTeleportRecovery.confirmRejectedInput(connection, packet);
                else
                    retryAdapter.withTeleportRetry(
                            () -> GeyserTeleportRecovery.confirmRejectedInput(connection, packet));
                return false;
            }
            if (player.getSetbackTeleportUtil().blocksBedrockTranslatedMovement()) return false;
            if (state.isVehicle() && !GeyserVehicleInput.acceptsMovement(connection, player)) return false;
            if (player.compensatedEntities.getSelf().isDead) return false;
            var boundary = sprintBoundary();
            if (!state.isVehicle()
                    && (boundary.generation() != beforeSprint.generation()
                            || boundary.sprinting() != beforeSprint.sprinting())) {
                sprintAttributes.confirm(boundary, connection.getPlayerEntity().geyserId(), this::sendSprintAttribute);
            }
            var adapter = GFP_ADAPTERS.get(connection);
            var coordinates = adapter == null ? BedrockCoordinateFrame.IDENTITY : adapter.coordinateFrame();
            var vehicle = state.isVehicle() ? connection.getPlayerEntity().getVehicle() : null;
            if (state.isVehicle()
                    && (vehicle == null
                            || frame.getPredictedVehicleJavaId() == null
                            || vehicle.getEntityId() != frame.getPredictedVehicleJavaId())) return false;
            Vec3 position = BedrockVectorAdapter.toJava(state.physicalFeetPosition());
            packet.setPosition(toVector3f(coordinates.toLocal(position))
                    .up(vehicle == null ? ownerPlayerOffset() : vehicle.getOffset()));
            packet.setDelta(toVector3f(BedrockVectorAdapter.toJava(state.velocity())));
            correctCollisions(packet, state.collisionFlags());
            if (state.isBoat())
                packet.setVehicleRotation(Vector2f.from(
                        state.inputFrame().pitch(), state.inputFrame().yaw()));
            if (state.isVehicle()) {
                player.packetStateData.bedrockTranslatedMovement.allowVehicle(vehicle.getEntityId());
            } else {
                player.packetStateData.bedrockTranslatedMovement.allowPlayer(state.movementGrounded());
            }
            return true;
        }

        /**
         * Emits a handled Geyser or GFP teleport again while the client still owes its answer. Movement waits on that
         * answer, and only Geyser's own cache would otherwise retry it.
         */
        private void resendTransportTeleport(CultPlayer player, long revision) {
            TeleportData pending =
                    player.getSetbackTeleportUtil().bedrockTeleports().unansweredBedrockTransport(revision);
            // Geyser retries a teleport it still caches.
            if (pending == null || connection.getUnconfirmedTeleport() != null) return;
            var adapter = GFP_ADAPTERS.get(connection);
            var coordinates = adapter == null ? BedrockCoordinateFrame.IDENTITY : adapter.coordinateFrame();
            var entity = connection.getPlayerEntity();
            MovePlayerPacket packet = new MovePlayerPacket();
            packet.setRuntimeEntityId(entity.geyserId());
            packet.setPosition(
                    toVector3f(coordinates.toLocal(pending.getLocation())).up(ownerPlayerOffset()));
            packet.setRotation(entity.bedrockRotation());
            packet.setMode(MovePlayerPacket.Mode.TELEPORT);
            packet.setTeleportationCause(MovePlayerPacket.TeleportationCause.UNKNOWN);
            packet.setOnGround(Boolean.TRUE.equals(pending.getBedrockOnGround()));
            // Registered as a new transport teleport; its answer supersedes this earlier revision.
            connection.sendUpstreamPacket(packet);
        }

        private static void setInputFlag(PlayerAuthInputPacket packet, PlayerAuthInputData flag, boolean enabled) {
            if (enabled) packet.getInputData().add(flag);
            else packet.getInputData().remove(flag);
        }

        private boolean matchesJavaUser(User user) {
            var downstream = connection.getDownstream();
            return downstream != null
                    && sameJavaConnection(openedChannel(GeyserDownstreams.session(downstream)), user.getChannel());
        }

        private BedrockAuthInputFrame captureAuthInput(CultPlayer player, PlayerAuthInputPacket packet) {
            // The session's palette decides once which shapes its client derives from the blocks around them.
            if (!player.bedrockState.derivedShapesKnown()) {
                var tables = GeyserBlockStateMappings.tables(connection.getBlockMappings());
                player.bedrockState.derivedShapes(
                        !tables.stairCorners(),
                        !tables.chorusConnections(),
                        !tables.fenceConnections(),
                        tables.connections());
            }
            long vehicleId = predictedVehicleId(packet);
            var vehicle = vehicleId == -1L ? null : connection.getEntityCache().getEntityByGeyserId(vehicleId);
            if (isPredictedHorse(vehicle) || vehicle instanceof BoatEntity) {
                player.bedrockState.movementCorrections.beginFrame(
                        player, packet.getTick(), vehicle.getEntityId(), vehicleId);
            }
            Vec3 position = vehicleId == -1L
                    ? toJavaPosition(packet.getPosition())
                    : rawPosition(
                            vehicle instanceof BoatEntity
                                    ? packet.getPosition().down(vehicle.getOffset())
                                    : packet.getPosition());
            // HANDLE_TELEPORT is a correction-only tick. This diagnostic displacement must not
            // include the change of local origin; authorization still requires the transport echo.
            var previous = player.bedrockState.getLastOfferedFrame();
            Vec3 delta = previous == null
                            || !Objects.equals(previous.getPredictedVehicleId(), vehicleId)
                            || packet.getInputData().contains(PlayerAuthInputData.HANDLE_TELEPORT)
                    ? Vec3.ZERO
                    : position.subtract(previous.getCoordinateFrame().toLocal(previous.getPosition()));
            return createAuthInputFrame(
                    player.playerUUID,
                    connection.protocolVersion(),
                    packet,
                    position,
                    delta,
                    vehicle == null ? null : vehicle.getEntityId());
        }

        private void submitMove(CultPlayer player, MovePlayerPacket packet) {
            if (!installFloatingPoints(connection, true)) return;
            player.bedrockState.setLastMoveFrame(player.getSetbackTeleportUtil()
                    .bedrockTeleports()
                    .resolveBedrockCoordinates(
                            createMoveFrame(player.playerUUID, connection.protocolVersion(), packet)));
        }

        private void submitInventoryTransaction(CultPlayer player, InventoryTransactionPacket packet) {
            if (packet.getTransactionType() != InventoryTransactionType.ITEM_RELEASE || packet.getActionType() != 0) {
                return;
            }
            player.bedrockState.recordClientAction(BedrockClientAction.ITEM_RELEASE);
        }

        private void submitPlayerAction(CultPlayer player, PlayerActionPacket packet) {
            PlayerActionType action = packet.getAction();
            if (action == PlayerActionType.START_SPIN_ATTACK) {
                player.bedrockState.recordClientAction(BedrockClientAction.START_SPIN_ATTACK);
            } else if (action == PlayerActionType.STOP_SPIN_ATTACK) {
                player.bedrockState.recordClientAction(BedrockClientAction.STOP_SPIN_ATTACK);
            } else if (action == PlayerActionType.START_GLIDE) {
                player.bedrockState.recordClientAction(BedrockClientAction.START_GLIDING);
            } else if (action == PlayerActionType.STOP_GLIDE) {
                player.bedrockState.recordClientAction(BedrockClientAction.STOP_GLIDING);
            } else if (action == PlayerActionType.START_SNEAK) {
                player.bedrockState.recordClientAction(BedrockClientAction.START_SNEAKING);
            } else if (action == PlayerActionType.STOP_SNEAK) {
                player.bedrockState.recordClientAction(BedrockClientAction.STOP_SNEAKING);
            } else if (action == PlayerActionType.START_SWIMMING) {
                player.bedrockState.recordClientAction(BedrockClientAction.START_SWIMMING);
            } else if (action == PlayerActionType.STOP_SWIMMING) {
                player.bedrockState.recordClientAction(BedrockClientAction.STOP_SWIMMING);
            } else if (action == PlayerActionType.START_CRAWLING) {
                player.bedrockState.recordClientAction(BedrockClientAction.START_CRAWLING);
            } else if (action == PlayerActionType.STOP_CRAWLING) {
                player.bedrockState.recordClientAction(BedrockClientAction.STOP_CRAWLING);
            }
        }

        private boolean isCurrentConnection() {
            return currentPlayer() != null;
        }

        private CultPlayer currentPlayer() {
            UUID uuid = connection.javaUuid();
            if (uuid == null || detached.get() || PACKET_TAPS.get(connection) != this) return null;
            CultPlayer player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(uuid);
            // A reconnect can reuse the UUID while an old session still has queued writes.
            return player != null && player.isBedrockMovement() && matchesJavaUser(player.user) ? player : null;
        }
    }

    /** The Geyser session that owns this Java connection, for the platform's packet owner resolver. */
    public static PacketOwner packetOwner(Channel channel) {
        for (PacketTapHandler tap : PACKET_TAPS.values()) {
            var downstream = tap.connection.getDownstream();
            if (downstream != null
                    && sameJavaConnection(openedChannel(GeyserDownstreams.session(downstream)), channel)) {
                return new PacketOwner(tap.connection.getTickEventLoop(), tap.connection);
            }
        }
        return null;
    }

    private static float ownerPlayerOffset() {
        return (float) BedrockPositionTranslator.PLAYER_PACKET_Y_OFFSET;
    }

    /** Whether the Bedrock client gets an entity for this Java type: Geyser spawns only the types it defines. */
    public static boolean translatesEntity(String javaEntityKey) {
        return !started || GeyserEntityTypes.translates(javaEntityKey);
    }

    public static boolean sendPlayerTeleport(
            User user, Vec3 position, float yaw, float pitch, boolean onGround, int setbackTransaction) {
        PacketTapHandler tap = packetTapForUser(user);
        if (tap == null) return false;
        tap.connection.ensureInEventLoop(() -> inModel(tap.currentPlayer(), () -> {
            if (!tap.matchesJavaUser(user)) return;
            sendPlayerTeleport(
                    tap,
                    position,
                    yaw,
                    pitch,
                    onGround,
                    new BedrockTeleportOperation(
                            ++tap.playerTeleportSequence, BedrockTeleportProvenance.CULT_SETBACK, setbackTransaction),
                    null);
        }));
        return true;
    }

    private static void sendPlayerTeleport(
            PacketTapHandler tap,
            Vec3 position,
            float yaw,
            float pitch,
            boolean onGround,
            BedrockTeleportOperation operation,
            SetEntityMotionPacket motion) {
        CultPlayer player = tap.currentPlayer();
        if (player == null
                || operation.setbackTransaction() == null
                || !player.getSetbackTeleportUtil()
                        .bedrockTeleports()
                        .isCurrentBedrockSetback(operation.setbackTransaction())) return;
        var adapter = GFP_ADAPTERS.get(tap.connection);
        var coordinates = adapter == null ? BedrockCoordinateFrame.IDENTITY : adapter.coordinateFrame();
        tap.connection.setUnconfirmedTeleport(null);
        tap.connection.getPlayerEntity().setPosition(toVector3f(coordinates.toLocal(position)));
        MovePlayerPacket packet = new MovePlayerPacket();
        packet.setRuntimeEntityId(tap.connection.getPlayerEntity().geyserId());
        packet.setPosition(toVector3f(coordinates.toLocal(position)).up(ownerPlayerOffset()));
        packet.setRotation(Vector3f.from(pitch, yaw, yaw));
        packet.setMode(MovePlayerPacket.Mode.TELEPORT);
        packet.setTeleportationCause(MovePlayerPacket.TeleportationCause.UNKNOWN);
        packet.setOnGround(onGround);
        tap.playerSetbackSources.put(packet, operation);
        tap.connection.sendUpstreamPacket(packet);
        if (motion != null) tap.connection.sendUpstreamPacket(motion);
    }

    public static boolean sendMovementCorrection(
            User user, BedrockMovementCorrection correction, Vec3 claimedPosition, int debugId) {
        PacketTapHandler tap = packetTapForUser(user);
        if (tap == null) return false;
        if (!tap.connection.getTickEventLoop().inEventLoop())
            throw new IllegalStateException("Correction outside movement loop");
        {
            CultPlayer player = tap.currentPlayer();
            var vehicle = tap.connection.getPlayerEntity().getVehicle();
            if (player == null
                    || !tap.matchesJavaUser(user)
                    || player.getSetbackTeleportUtil().bedrockTeleports().hasPendingBedrockTransportTeleport()
                    || player.bedrockState.movementCorrections.generation() != correction.controlGeneration()
                    || correction.vehicle()
                            && (!(isPredictedHorse(vehicle) || vehicle instanceof BoatEntity)
                                    || vehicle.getEntityId() != correction.vehicleId()
                                    || vehicle.geyserId() != correction.runtimeId())
                    || !correction.vehicle() && vehicle != null) return false;
            var adapter = GFP_ADAPTERS.get(tap.connection);
            var coordinates = adapter == null ? BedrockCoordinateFrame.IDENTITY : adapter.coordinateFrame();
            var packet = new CorrectPlayerMovePredictionPacket();
            packet.setPredictionType(correction.vehicle() ? PredictionType.VEHICLE : PredictionType.PLAYER);
            packet.setTick(correction.tick());
            packet.setPosition(toVector3f(coordinates.toLocal(correction.position()))
                    .up(correction.vehicle() ? vehicle.getOffset() : ownerPlayerOffset()));
            packet.setDelta(toVector3f(correction.velocity()));
            packet.setOnGround(correction.onGround());
            // Modern codecs serialize this field for both prediction types.
            packet.setVehicleRotation(Vector2f.ZERO);
            if (correction.vehicle()) {
                packet.setVehicleRotation(Vector2f.from(correction.pitch(), correction.yaw()));
                packet.setVehicleAngularVelocity(correction.angularVelocity());
            }
            tap.movementCorrectionSources.put(
                    packet,
                    new PacketTapHandler.CorrectionSource(
                            new BedrockMovementCorrection(
                                    correction.sequence(),
                                    correction.controlGeneration(),
                                    correction.vehicleId(),
                                    correction.runtimeId(),
                                    correction.tick(),
                                    correction.position(),
                                    correction.velocity(),
                                    correction.yaw(),
                                    correction.pitch(),
                                    correction.onGround(),
                                    coordinates,
                                    correction.teleportTransaction(),
                                    correction.angularVelocity(),
                                    correction.vehicle()),
                            claimedPosition,
                            debugId));
            tap.connection.sendUpstreamPacket(packet);
        }
        return true;
    }

    private static PacketTapHandler packetTapForUser(User user) {
        // Owner resolution linked this connection to its Geyser session once.
        if (!(user.getBedrockBridgeConnection() instanceof GeyserConnection geyserConnection)) return null;
        PacketTapHandler tap = PACKET_TAPS.get(geyserConnection);
        return tap != null && tap.matchesJavaUser(user) ? tap : null;
    }

    static void removeHandlerIfPresent(ChannelPipeline pipeline, String handlerName) {
        try {
            if (pipeline.get(handlerName) != null) {
                pipeline.remove(handlerName);
            }
        } catch (NoSuchElementException ignored) {
            // Channel teardown can remove handlers on their assigned executor
            // after the lookup but before the named removal reaches it.
        }
    }

    static boolean isGeyserPositionTeleport(MovePlayerPacket.Mode mode) {
        return mode == MovePlayerPacket.Mode.TELEPORT || mode == MovePlayerPacket.Mode.RESPAWN;
    }

    static void convertSelfCorrectionToTeleport(MovePlayerPacket packet) {
        if (packet.getMode() != MovePlayerPacket.Mode.NORMAL) {
            return;
        }

        packet.setMode(MovePlayerPacket.Mode.TELEPORT);
        packet.setTeleportationCause(MovePlayerPacket.TeleportationCause.BEHAVIOR);
    }

    /**
     * Whether Geyser answers a move it held back from the server only because a piston moved the player. The answer
     * names the position before the push; a client taken there loses the push, a slime block's launch included.
     */
    static boolean answersPistonMove(MovePlayerPacket packet, boolean pistonMovedPlayer) {
        return pistonMovedPlayer && packet.getMode() == MovePlayerPacket.Mode.NORMAL && packet.getTick() == 0;
    }

    private static final class OutboundPacketTap extends ChannelDuplexHandler {
        private final PacketTapHandler owner;
        private final GeyserBlockUpdates blockUpdates = new GeyserBlockUpdates();
        /** The last block update of a run no boundary proves yet. */
        private BedrockPacketWrapper blockUpdateSource;

        private OutboundPacketTap(PacketTapHandler owner) {
            this.owner = owner;
        }

        @Override
        public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
            if (owner.detached.get() || !(message instanceof BedrockPacketWrapper wrapper)) {
                if (owner.handedOff
                        && message instanceof BedrockPacketWrapper stale
                        && stale.getPacket() instanceof NetworkStackLatencyPacket latency
                        && latency.isFromServer()) {
                    synchronized (owner.latencyQueue) {
                        if (!owner.connection.isClosed() && owner.latencyQueue.isTrackingWrites()) {
                            owner.latencyQueue.write(() -> context.write(message, promise));
                            return;
                        }
                    }
                }
                context.write(message, promise);
                return;
            }
            Exception[] failure = new Exception[1];
            inModel(owner.currentPlayer(), () -> {
                try {
                    writeTapped(context, message, wrapper, promise);
                } catch (Exception caught) {
                    failure[0] = caught;
                }
            });
            if (failure[0] != null) throw failure[0];
        }

        /** A flush that carries entity updates ends with the latency marker that proves them, in the same batch. */
        @Override
        public void flush(ChannelHandlerContext context) throws Exception {
            BedrockPacketWrapper blocks = blockUpdateSource;
            if (blocks != null && !owner.detached.get() && !blockUpdates.active()) {
                blockUpdateSource = null;
                inModel(
                        owner.currentPlayer(),
                        () -> blockUpdates.finish(
                                owner.currentPlayer(),
                                acknowledgement -> owner.writeLatencyBoundary(context, blocks, acknowledgement)));
            }
            BedrockPacketWrapper source = owner.entityUpdateSource;
            if (source != null && !owner.detached.get()) {
                owner.entityUpdateSource = null;
                if (owner.entityPositions.hasPending()
                        || owner.entityAttributes.hasPending()
                        || owner.clientActors.hasPending()) {
                    inModel(owner.currentPlayer(), () -> owner.writeLatencyBoundary(context, source, player -> {}));
                }
            }
            super.flush(context);
        }

        /**
         * Packets the client can take long enough to handle that its 1 ms packet budget may run out on them: chunk
         * data and the large registry and inventory snapshots.
         */
        private static boolean isHeavy(BedrockPacket packet) {
            return packet instanceof LevelChunkPacket
                    || packet instanceof SubChunkPacket
                    || packet instanceof CraftingDataPacket
                    || packet instanceof CreativeContentPacket
                    || packet instanceof InventoryContentPacket
                    || packet instanceof AvailableEntityIdentifiersPacket
                    || packet instanceof BiomeDefinitionListPacket
                    || packet instanceof AvailableCommandsPacket
                    || packet instanceof StartGamePacket;
        }

        private void writeTapped(
                ChannelHandlerContext context, Object message, BedrockPacketWrapper wrapper, ChannelPromise promise)
                throws Exception {
            BedrockPacket packet = wrapper.getPacket();
            owner.initializeActor(owner.currentPlayer());
            if (isHeavy(packet)) {
                // A wave ends before data that can use up the client's packet budget.
                if ((owner.entityPositions.hasPending() || owner.entityAttributes.hasPending())
                        && owner.mayNarrowWithMarker()) {
                    owner.writeLatencyBoundary(context, wrapper, player -> {});
                    owner.countMarker();
                }
            }
            boolean normalizedVehicleEffect = false;
            if (packet instanceof UpdateAttributesPacket attributes) {
                owner.vehicleAttributes.written(attributes);
            } else if (packet instanceof RemoveEntityPacket removed) {
                owner.vehicleAttributes.remove(removed.getUniqueEntityId());
            } else if (packet instanceof ChangeDimensionPacket) {
                owner.vehicleAttributes.clear();
            } else if (packet instanceof MobEffectPacket effect && effect.getTick() == 0) {
                var attributes = owner.vehicleAttributes.beforeEffect(effect);
                if (attributes != null) {
                    var entity = owner.connection.getEntityCache().getEntityByGeyserId(effect.getRuntimeEntityId());
                    if (entity instanceof ClientVehicle vehicle) {
                        vehicle.getVehicleComponent()
                                .setMoveSpeed(
                                        attributes.getAttributes().getFirst().getValue());
                    }
                    write(
                            context,
                            BedrockPacketWrapper.create(
                                    0,
                                    BedrockSubClients.sender(wrapper),
                                    BedrockSubClients.target(wrapper),
                                    attributes,
                                    null),
                            context.newPromise());
                    normalizedVehicleEffect = true;
                }
            }
            if (packet instanceof UpdateAttributesPacket attributes
                    && attributes.getRuntimeEntityId()
                            == owner.connection.getPlayerEntity().geyserId()) {
                // Keep unrelated attributes at their original boundary when movement receives a tick.
                var others = attributes.getAttributes().stream()
                        .filter(a -> !a.getName().equals("minecraft:movement"))
                        .toList();
                if (!others.isEmpty()
                        && others.size() != attributes.getAttributes().size()) {
                    var separate = new UpdateAttributesPacket();
                    separate.setRuntimeEntityId(attributes.getRuntimeEntityId());
                    separate.setTick(attributes.getTick());
                    separate.setAttributes(others);
                    write(
                            context,
                            BedrockPacketWrapper.create(
                                    0,
                                    BedrockSubClients.sender(wrapper),
                                    BedrockSubClients.target(wrapper),
                                    separate,
                                    null),
                            context.newPromise());
                    attributes.setAttributes(attributes.getAttributes().stream()
                            .filter(a -> a.getName().equals("minecraft:movement"))
                            .toList());
                }
                if (!owner.sprintAttributes.rewrite(attributes, owner.sprintBoundary())) {
                    ReferenceCountUtil.release(message);
                    promise.trySuccess();
                    return;
                }
                for (var attribute : attributes.getAttributes()) {
                    if (attribute.getName().equals("minecraft:movement"))
                        owner.connection
                                .getPlayerEntity()
                                .getAttributes()
                                .put(GeyserAttributeType.MOVEMENT_SPEED, attribute);
                }
            }
            Boolean poseConfirmation = null;
            if (packet instanceof SetEntityDataPacket metadata
                    && metadata.getRuntimeEntityId()
                            == owner.connection.getPlayerEntity().geyserId()) {
                poseConfirmation = owner.poses.confirmation(
                        metadata, owner.sprintBoundary().generation());
                if (Boolean.FALSE.equals(poseConfirmation)) {
                    ReferenceCountUtil.release(message);
                    promise.trySuccess();
                    return;
                }
                if (poseConfirmation == null) owner.poses.rewriteOrdinary(metadata.getMetadata());
                if (metadata.getMetadata().isEmpty()
                        && metadata.getProperties().getIntProperties().isEmpty()
                        && metadata.getProperties().getFloatProperties().isEmpty()) {
                    ReferenceCountUtil.release(message);
                    promise.trySuccess();
                    return;
                }
            }
            if (packet instanceof SetEntityDataPacket metadata
                    && metadata.getRuntimeEntityId()
                            == owner.connection.getPlayerEntity().geyserId()
                    && poseConfirmation == null
                    && metadata.getMetadata().get(EntityDataTypes.FLAGS) != null) {
                var other = new SetEntityDataPacket();
                other.setRuntimeEntityId(metadata.getRuntimeEntityId());
                other.setTick(metadata.getTick());
                other.getMetadata().putAll(metadata.getMetadata());
                other.getMetadata().remove(EntityDataTypes.FLAGS);
                other.getMetadata().remove(EntityDataTypes.FLAGS_2);
                if (!other.getMetadata().isEmpty()) {
                    write(
                            context,
                            BedrockPacketWrapper.create(
                                    0,
                                    BedrockSubClients.sender(wrapper),
                                    BedrockSubClients.target(wrapper),
                                    other,
                                    null),
                            context.newPromise());
                    for (var key : other.getMetadata().keySet())
                        metadata.getMetadata().remove(key);
                }
                var boundary = owner.sprintBoundary();
                metadata.getMetadata()
                        .putFlags(metadata.getMetadata().getFlags().clone());
                metadata.getMetadata().setFlag(EntityFlag.SPRINTING, boundary.sprinting());
                metadata.setTick(boundary.tick());
            }
            if (packet instanceof StartGamePacket startGame) {
                owner.loadingScreen.startGame();
                blockUpdates.clear();
                owner.poses.clear();
                owner.actorCreationSequence++;
                owner.collisionDefinition = null;
                // Newer protocols omit the movement mode but still transmit the history size.
                startGame.setAuthoritativeMovementMode(AuthoritativeMovementMode.SERVER_WITH_REWIND);
                startGame.setRewindHistorySize(BedrockMovementCorrections.CLIENT_HISTORY_SIZE);
                owner.actorCreationRuntimeId = startGame.getRuntimeEntityId();
                owner.initializeActor(owner.currentPlayer());
            }
            GeyserFloatingPointsAdapter adapter = GFP_ADAPTERS.get(owner.connection);
            BedrockOriginDispatch.Emission capturedOrigin = adapter == null
                    ? new BedrockOriginDispatch.Emission(BedrockCoordinateFrame.IDENTITY, null)
                    : adapter.takeEmission(packet);
            BedrockTeleportOperation ownTeleport = owner.playerSetbackSources.remove(packet);
            BedrockOriginDispatch.Emission emission = ownTeleport == null
                    ? capturedOrigin
                    : new BedrockOriginDispatch.Emission(
                            capturedOrigin == null ? BedrockCoordinateFrame.IDENTITY : capturedOrigin.frame(),
                            ownTeleport);
            CultPlayer observedPlayer = owner.currentPlayer();
            if (packet instanceof GeyserBlockAckTranslator.Boundary boundary) {
                if (boundary.start) blockUpdates.begin();
                else
                    blockUpdates.end(
                            observedPlayer,
                            acknowledgement -> owner.writeLatencyBoundary(context, wrapper, acknowledgement));
                ReferenceCountUtil.release(message);
                promise.trySuccess();
                return;
            }
            if (GeyserBlockUpdates.supports(packet)) {
                if (emission != null) {
                    blockUpdates.capture(
                            packet,
                            emission.frame(),
                            GeyserBlockStateMappings.tables(owner.connection.getBlockMappings()));
                    blockUpdateSource = wrapper;
                } else if (blockUpdates.active()) {
                    throw new IllegalStateException("Missing correction coordinate origin");
                }
            } else if (packet instanceof BlockEntityDataPacket blockEntity) {
                // Block entity data accompanies the blocks. A piston's is part of the run its boundary proves.
                if (emission != null
                        && blockUpdates.capture(
                                blockEntity,
                                emission.frame(),
                                GeyserBlockStateMappings.tables(owner.connection.getBlockMappings()),
                                tag -> owner.connection.getBlockMappings().getDefinition(tag))) {
                    blockUpdateSource = wrapper;
                }
            } else if (blockUpdates.pending() && !blockUpdates.active()) {
                // The boundary directly follows the run it proves.
                blockUpdateSource = null;
                blockUpdates.finish(
                        observedPlayer,
                        acknowledgement -> owner.writeLatencyBoundary(context, wrapper, acknowledgement));
            }
            if (packet instanceof LevelChunkPacket chunk && emission != null) {
                blockUpdates.forgetChunk(
                        chunk.getChunkX() + (emission.frame().originX() >> 4),
                        chunk.getChunkZ() + (emission.frame().originZ() >> 4));
            }
            if (ownTeleport != null
                    && (observedPlayer == null
                            || ownTeleport.setbackTransaction() == null
                            || !observedPlayer
                                    .getSetbackTeleportUtil()
                                    .bedrockTeleports()
                                    .isCurrentBedrockSetback(ownTeleport.setbackTransaction()))) {
                ReferenceCountUtil.release(message);
                promise.trySuccess();
                return;
            }
            if (adapter != null && emission == null && GeyserEntityPositions.hasPosition(packet)) {
                ReferenceCountUtil.release(message);
                promise.tryFailure(new IllegalStateException("Missing entity coordinate origin"));
                owner.connection.disconnect("CultAC: entity update bypassed the coordinate hook. Please reconnect.");
                return;
            }
            if (writeClientChunks(context, message, promise, wrapper, packet, emission)) return;
            boolean seatsRider = packet instanceof SetEntityLinkPacket link
                    && link.getEntityLink().getTo()
                            == owner.connection.getPlayerEntity().geyserId()
                    && owner.clientRiding.link(link.getEntityLink());
            if (packet instanceof SetEntityLinkPacket link
                    && observedPlayer != null
                    && link.getEntityLink().getTo()
                            == owner.connection.getPlayerEntity().geyserId()
                    && link.getEntityLink().getType() != EntityLinkData.Type.REMOVE) {
                Runnable received = observedPlayer
                        .getSetbackTeleportUtil()
                        .bedrockTeleports()
                        .captureBedrockVehicleMount(link.getEntityLink().getFrom());
                context.write(message, promise);
                owner.writeLatencyBoundary(context, wrapper, player -> {
                    received.run();
                    if (seatsRider)
                        player.bedrockState.seatRider(link.getEntityLink().getVehicleAngularVelocity());
                });
                return;
            }
            if (packet instanceof ChangeDimensionPacket dimension) {
                blockUpdates.clear();
                owner.entityPositions.clear();
                owner.clientActors.clear();
                var position = dimension.getPosition();
                owner.loadingScreen.changeDimension(
                        dimension.getLoadingScreenId(), new Vec3(position.getX(), position.getY(), position.getZ()));
            }
            if (packet instanceof StartGamePacket || packet instanceof ChangeDimensionPacket) {
                owner.teleportRecovery.clear();
                owner.teleportRecovery.clearTransport();
                owner.clientRiding.clear();
                owner.writtenChunks.clear();
                owner.chunkLevelReset = true;
                if (packet instanceof StartGamePacket startGame) {
                    // The client's spawn view keeps the columns around the level's default spawn for the session.
                    var spawn = startGame.getDefaultSpawn();
                    owner.chunkSpawn = new int[] {spawn.getX(), spawn.getZ()};
                    owner.writtenChunks.spawn(spawn.getX(), spawn.getZ());
                }
            }
            if (observedPlayer != null) {
                BedrockCoordinateFrame frame = emission == null ? BedrockCoordinateFrame.IDENTITY : emission.frame();
                owner.entityPositions.capture(owner.connection, observedPlayer, packet, frame);
                owner.clientActors.capture(owner.connection, packet, frame);
            }
            // The preceding attribute packet already includes this effect's speed change.
            var replayUpdate = normalizedVehicleEffect ? null : GeyserReplayUpdate.capture(packet);
            if (observedPlayer != null && replayUpdate != null) {
                owner.entityAttributes.capture(owner.connection, observedPlayer, replayUpdate);
            }
            if (owner.entityPositions.hasPending()
                    || owner.entityAttributes.hasPending()
                    || owner.clientActors.hasPending()) {
                owner.entityUpdateSource = wrapper;
            }
            if (packet instanceof CorrectPlayerMovePredictionPacket correction) {
                writeMovementCorrection(context, message, promise, wrapper, correction, emission);
                return;
            }
            if (packet instanceof MovementEffectPacket effect
                    && effect.getEntityRuntimeId()
                            == owner.connection.getPlayerEntity().geyserId()
                    && effect.getEffectType() == MovementEffectType.GLIDE_BOOST) {
                int duration = effect.getDuration();
                long tick = owner.connection.getClientTicks();
                effect.setTick(tick);
                var replay = captureReplayUpdate(
                        effect.getEntityRuntimeId(), tick, true, new BedrockReplayEvent.Boost(duration));
                context.write(message, promise);
                owner.writeLatencyBoundary(context, wrapper, (player, acknowledgedAfterTick) -> {
                    if (replay != null) replay.accept(player);
                    player.bedrockState.movementEffects.setGlideBoost(duration, acknowledgedAfterTick);
                });
                return;
            }
            if (packet instanceof MovementEffectPacket effect
                    && effect.getEffectType() == MovementEffectType.GEYSER_BOOST) {
                var replay = captureReplayUpdate(
                        effect.getEntityRuntimeId(),
                        effect.getTick(),
                        effect.getTick() != 0,
                        new BedrockReplayEvent.GeyserBoost(effect.getDuration()));
                if (replay != null) {
                    context.write(message, promise);
                    owner.writeLatencyBoundary(context, wrapper, replay);
                    return;
                }
            }
            if (packet instanceof NetworkStackLatencyPacket latencyPacket && latencyPacket.isFromServer()) {
                CultPlayer player = owner.currentPlayer();
                owner.latencyScope.writeWithReceipt(() -> {
                    Runnable receipt = null;
                    if (player != null) {
                        player.markBedrockTransactionClientbound(latencyPacket.getTimestamp());
                        var boundary = player.getLastClientboundBedrockTransaction();
                        if (boundary != null && boundary.id() == latencyPacket.getTimestamp()) {
                            owner.entityPositions.boundary(player, boundary);
                            owner.entityAttributes.boundary(player, boundary);
                            // Geyser's Java-ping callback only forwards Pong. Confirm the actual
                            // Bedrock receipt locally before the next auth input, without waiting
                            // for that Pong to return through the Java connection.
                            receipt =
                                    writtenJavaLatencyCallback(owner.connection, player, latencyPacket.getTimestamp());
                        }
                    }
                    context.write(message, promise);
                    return receipt;
                });
                return;
            }

            long metadataId = packet instanceof AddEntityPacket spawn
                    ? spawn.getRuntimeEntityId()
                    : packet instanceof SetEntityDataPacket update ? update.getRuntimeEntityId() : -1;
            var entity = metadataId < 0 || owner.connection.getEntityCache() == null
                    ? null
                    : owner.connection.getEntityCache().getEntityByGeyserId(metadataId);
            if (entity instanceof BoatEntity) {
                var data = packet instanceof AddEntityPacket spawn
                        ? spawn.getMetadata()
                        : ((SetEntityDataPacket) packet).getMetadata();
                var captured = GeyserBoatMetadata.capture(data);
                if (captured.isEmpty() && !(packet instanceof AddEntityPacket)) {
                    context.write(message, promise);
                    return;
                }
                long metadataTick = packet instanceof SetEntityDataPacket update ? update.getTick() : 0;
                var historicalMetadata =
                        captureReplayUpdate(metadataId, metadataTick, metadataTick != 0, captured.replayable());
                var immediateMetadata = captureReplayUpdate(metadataId, 0, false, captured.immediate());
                int javaId = entity.getEntityId();
                float spawnOffset = entity.getOffset();
                var spawnPosition = packet instanceof AddEntityPacket spawn ? spawn.getPosition() : null;
                var spawnMotion = packet instanceof AddEntityPacket spawn ? spawn.getMotion() : null;
                float spawnYaw = packet instanceof AddEntityPacket spawn
                        ? spawn.getRotation().getY()
                        : 0;
                var coordinates = emission == null ? BedrockCoordinateFrame.IDENTITY : emission.frame();
                var tracked =
                        observedPlayer == null ? null : observedPlayer.compensatedEntities.getTrackedEntity(javaId);
                int spawnTransaction = tracked == null ? 0 : tracked.getLastTransactionHung();
                context.write(message, promise);
                owner.writeLatencyBoundary(
                        context,
                        wrapper,
                        player -> player.latencyUtils.addRealTimeTask(spawnTransaction, () -> {
                            var boat = player.compensatedEntities.getEntity(javaId);
                            if (boat != null && boat.isBoat()) {
                                if (spawnPosition == null
                                        && boat.bedrockBoat != null
                                        && boat.bedrockBoat.runtimeId() != metadataId) return;
                                boat.bedrockBoat =
                                        captured.apply(spawnPosition == null ? boat.bedrockBoat : null, metadataId);
                                if (spawnPosition == null) {
                                    if (historicalMetadata != null) historicalMetadata.accept(player);
                                    if (immediateMetadata != null) immediateMetadata.accept(player);
                                }
                                if (spawnPosition != null) {
                                    var feet = coordinates.toWorld(rawPosition(spawnPosition.down(spawnOffset)));
                                    BedrockVehiclePredictionState.initializeBoat(
                                            boat,
                                            new Vec3d(feet.x, feet.y, feet.z),
                                            spawnMotion == null
                                                    ? Vec3d.ZERO
                                                    : new Vec3d(
                                                            spawnMotion.getX(), spawnMotion.getY(), spawnMotion.getZ()),
                                            spawnYaw,
                                            coordinates);
                                }
                            }
                        }));
                return;
            }

            if (packet instanceof SetEntityDataPacket metadata && isPredictedHorse(entity)) {
                var data = metadata.getMetadata();
                Boolean standing = data.get(EntityDataTypes.FLAGS) == null ? null : data.getFlag(EntityFlag.STANDING);
                var replay = captureReplayUpdate(
                        metadataId,
                        metadata.getTick(),
                        metadata.getTick() != 0,
                        new BedrockReplayEvent.HorseMetadata(
                                standing, data.get(EntityDataTypes.WIDTH), data.get(EntityDataTypes.HEIGHT)));
                context.write(message, promise);
                if (replay != null) owner.writeLatencyBoundary(context, wrapper, replay);
                return;
            }
            long selfRuntimeId = owner.connection.getPlayerEntity().geyserId();
            if (replayUpdate != null) {
                var replay = replayUpdate.event() instanceof BedrockReplayAttributeEvent
                        ? null
                        : captureReplayUpdate(
                                replayUpdate.actorId(),
                                replayUpdate.tick(),
                                replayUpdate.tick() != 0,
                                replayUpdate.event());
                context.write(message, promise);
                // Attribute callbacks are batched after entity creation at this same boundary.
                owner.writeLatencyBoundary(context, wrapper, player -> {
                    if (replay != null) replay.accept(player);
                });
                return;
            }
            if (packet instanceof SetEntityMotionPacket motion && motion.getMotion() != null && motion.getTick() != 0) {
                var velocity = motion.getMotion();
                var replay = captureReplayUpdate(
                        motion.getRuntimeEntityId(),
                        motion.getTick(),
                        true,
                        new BedrockReplayEvent.Motion(new Vec3d(velocity.getX(), velocity.getY(), velocity.getZ())));
                context.write(message, promise);
                if (replay != null) owner.writeLatencyBoundary(context, wrapper, replay);
                return;
            }
            if (packet instanceof SetEntityDataPacket metadata && metadata.getRuntimeEntityId() == selfRuntimeId) {
                writeSelfMetadata(context, message, promise, metadata);
                return;
            }
            if (packet instanceof SetEntityMotionPacket motion
                    && motion.getRuntimeEntityId() == selfRuntimeId
                    && motion.getMotion() != null) {
                owner.teleportRecovery.motion(motion);
                writeSelfMotion(context, message, promise, motion.getMotion());
                return;
            }
            if (packet instanceof MovePlayerPacket move && move.getRuntimeEntityId() == selfRuntimeId) {
                if (move.getTick() != 0) {
                    var coordinates = emission == null ? BedrockCoordinateFrame.IDENTITY : emission.frame();
                    Vec3 feet =
                            coordinates.toWorld(rawPosition(move.getPosition().down(ownerPlayerOffset())));
                    var replay = captureReplayUpdate(
                            selfRuntimeId,
                            move.getTick(),
                            true,
                            new BedrockReplayEvent.Reposition(
                                    new Vec3d(feet.x, feet.y, feet.z),
                                    move.getRotation().getY(),
                                    move.getRotation().getX(),
                                    move.isOnGround(),
                                    coordinates));
                    context.write(message, promise);
                    if (replay != null) owner.writeLatencyBoundary(context, wrapper, replay);
                    return;
                }
                if (answersPistonMove(move, owner.connection.getPistonCache().isPlayerCollided())) {
                    ReferenceCountUtil.release(message);
                    promise.trySuccess();
                    return;
                }
                convertSelfCorrectionToTeleport(move);
                Vec3 localTarget = rawPosition(move.getPosition());
                Long revision = owner.registerOutboundGeyserTeleport(move, emission);
                if (revision != null) beginTeleportRecovery(context, wrapper, revision, emission);
                context.write(message, promise);
                boolean dismounts = owner.clientRiding.stopsRiding(move);
                boolean confirmsOrigin = revision != null && emission != null;
                if (dismounts || confirmsOrigin) {
                    owner.writeLatencyBoundary(context, wrapper, player -> {
                        if (dismounts) player.compensatedEntities.vehicles.applyClientTeleportDismount();
                        if (confirmsOrigin) owner.confirmOrigin(player, revision, emission, localTarget);
                    });
                }
                return;
            }
            if (packet instanceof MoveEntityAbsolutePacket move
                    && move.getRuntimeEntityId() == selfRuntimeId
                    && move.isTeleported()) {
                Vec3 localTarget = rawPosition(move.getPosition());
                Long revision = owner.registerOutboundGeyserTeleport(move, emission);
                if (revision != null) beginTeleportRecovery(context, wrapper, revision, emission);
                context.write(message, promise);
                if (revision != null && emission != null) {
                    owner.writeLatencyBoundary(
                            context, wrapper, player -> owner.confirmOrigin(player, revision, emission, localTarget));
                }
                return;
            }

            context.write(message, promise);
            if (packet instanceof ChangeDimensionPacket) {
                // The answer to a marker written behind the dimension change proves the client handled it.
                Runnable handled = owner.loadingScreen.announcementsHandled();
                owner.writeLatencyBoundary(context, wrapper, player -> handled.run());
            }
            if (packet instanceof StartGamePacket startGame) {
                var definition = owner.poses.collisionDefinition(
                        startGame.getRuntimeEntityId(), owner.sprintBoundary().generation());
                write(
                        context,
                        BedrockPacketWrapper.create(
                                0,
                                BedrockSubClients.sender(wrapper),
                                BedrockSubClients.target(wrapper),
                                definition,
                                null),
                        context.newPromise());
            }
        }

        private void writeMovementCorrection(
                ChannelHandlerContext context,
                Object message,
                ChannelPromise promise,
                BedrockPacketWrapper wrapper,
                CorrectPlayerMovePredictionPacket packet,
                BedrockOriginDispatch.Emission emission) {
            CultPlayer player = owner.currentPlayer();
            var captured = owner.movementCorrectionSources.remove(packet);
            var source = captured == null ? null : captured.correction();
            var vehicle = owner.connection.getPlayerEntity().getVehicle();
            boolean isVehicle = packet.getPredictionType() == PredictionType.VEHICLE;
            if (source != null
                    && (player == null
                            || player.getSetbackTeleportUtil()
                                    .bedrockTeleports()
                                    .hasPendingBedrockTransportTeleport()
                            || source.controlGeneration() != player.bedrockState.movementCorrections.generation()
                            || isVehicle && (vehicle == null || vehicle.geyserId() != source.runtimeId())
                            || !isVehicle && vehicle != null)) {
                ReferenceCountUtil.release(message);
                promise.trySuccess();
                return;
            }
            if (player == null || source == null) {
                Consumer<CultPlayer> replay = null;
                if (player != null && (!isVehicle || vehicle != null)) {
                    var coordinates = emission == null ? BedrockCoordinateFrame.IDENTITY : emission.frame();
                    long actorId = isVehicle
                            ? vehicle.geyserId()
                            : owner.connection.getPlayerEntity().geyserId();
                    Vec3 feet = coordinates.toWorld(rawPosition(
                            packet.getPosition().down(isVehicle ? vehicle.getOffset() : ownerPlayerOffset())));
                    var update = new BedrockMovementCorrection(
                            0,
                            player.bedrockState.movementCorrections.generation(),
                            isVehicle ? vehicle.getEntityId() : -1,
                            actorId,
                            packet.getTick(),
                            feet,
                            rawPosition(packet.getDelta()),
                            0,
                            0,
                            packet.isOnGround(),
                            coordinates,
                            -1,
                            packet.getVehicleAngularVelocity(),
                            isVehicle);
                    replay = captureReplayUpdate(
                            actorId, packet.getTick(), true, new BedrockReplayEvent.Transform(update));
                }
                context.write(message, promise);
                if (replay != null) owner.writeLatencyBoundary(context, wrapper, replay);
                return;
            }
            BedrockCoordinateFrame coordinates = emission == null ? source.coordinates() : emission.frame();
            var correction = new BedrockMovementCorrection(
                    ++owner.movementCorrectionSequence,
                    source.controlGeneration(),
                    source.vehicleId(),
                    isVehicle
                            ? vehicle.geyserId()
                            : owner.connection.getPlayerEntity().geyserId(),
                    packet.getTick(),
                    coordinates.toWorld(rawPosition(
                            packet.getPosition().down(isVehicle ? vehicle.getOffset() : ownerPlayerOffset()))),
                    rawPosition(packet.getDelta()),
                    source.yaw(),
                    source.pitch(),
                    packet.isOnGround(),
                    coordinates,
                    source.teleportTransaction(),
                    packet.getVehicleAngularVelocity(),
                    isVehicle);
            player.bedrockState.movementCorrections.observe(player, correction);
            ChannelPromise writePromise = promise.unvoid();
            writePromise.addListener(future -> {
                if (future.isSuccess())
                    BedrockPredictionDebug.reportCorrectionSent(
                            player, correction, captured.claimedPosition(), captured.debugId());
            });
            context.write(message, writePromise);
            owner.writeLatencyBoundary(
                    context,
                    wrapper,
                    acknowledged -> acknowledged.bedrockState.movementCorrections.acknowledge(correction.sequence()));
        }

        private void writeSelfMetadata(
                ChannelHandlerContext context, Object message, ChannelPromise promise, SetEntityDataPacket metadata) {
            Float width = metadata.getMetadata().get(EntityDataTypes.WIDTH);
            Float height = metadata.getMetadata().get(EntityDataTypes.HEIGHT);
            // Geyser sends a scale change to the player as this value alone: the entity scale times the attribute.
            Float scale = metadata.getMetadata().get(EntityDataTypes.SCALE);
            Boolean gliding = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.GLIDING);
            Boolean crawling = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.CRAWLING);
            Boolean swimming = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.SWIMMING);
            Boolean sprinting = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.SPRINTING);
            Boolean sneaking = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.SNEAKING);
            Boolean spinning = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.DAMAGE_NEARBY_MOBS);
            Boolean sleeping = GeyserPlayerSleepMetadata.sleeping(metadata.getMetadata());
            Boolean usingItem = metadata.getMetadata().get(EntityDataTypes.FLAGS) == null
                    ? null
                    : metadata.getMetadata().getFlag(EntityFlag.USING_ITEM);
            // The second flag word overwrites the climb contact flags the client computed after its last move.
            BedrockClimberFlags climberFlags = metadata.getMetadata().containsKey(EntityDataTypes.FLAGS_2)
                    ? new BedrockClimberFlags(
                            metadata.getMetadata().getFlag(EntityFlag.IN_SCAFFOLDING),
                            metadata.getMetadata().getFlag(EntityFlag.OVER_SCAFFOLDING),
                            metadata.getMetadata().getFlag(EntityFlag.OVER_DESCENDABLE_BLOCK),
                            metadata.getMetadata().getFlag(EntityFlag.IN_ASCENDABLE_BLOCK))
                    : null;

            long metadataTick = metadata.getTick();
            int flagWords = (metadata.getMetadata().containsKey(EntityDataTypes.FLAGS) ? 1 : 0)
                    | (metadata.getMetadata().containsKey(EntityDataTypes.FLAGS_2) ? 2 : 0);
            var observed = owner.currentPlayer();
            long generation = observed == null ? -1 : observed.bedrockState.movementCorrections.generation();
            var seat = metadata.getMetadata().get(EntityDataTypes.SEAT_OFFSET);
            var vehicle = owner.connection.getPlayerEntity().getVehicle();
            context.write(message, promise);
            var definition = metadata.getMetadata().get(EntityDataTypes.COLLISION_BOX);
            if (definition != null)
                owner.recordCollisionDefinition(context, (BedrockPacketWrapper) message, definition);
            if (seat != null && vehicle instanceof BoatEntity) {
                int javaId = vehicle.getEntityId();
                long runtimeId = vehicle.geyserId();
                var value = new GeyserBoatMetadata(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new Vec3d(seat.getX(), seat.getY(), seat.getZ()));
                var replay = captureReplayUpdate(runtimeId, metadataTick, metadataTick != 0, value.replayable());
                owner.writeLatencyBoundary(context, (BedrockPacketWrapper) message, player -> {
                    if (replay != null) replay.accept(player);
                    var boat = player.compensatedEntities.getEntity(javaId);
                    if (boat != null && boat.bedrockBoat != null && boat.bedrockBoat.runtimeId() == runtimeId) {
                        boat.bedrockBoat = value.apply(boat.bedrockBoat, runtimeId);
                    }
                });
            }
            if (width != null
                    || height != null
                    || scale != null
                    || gliding != null
                    || crawling != null
                    || swimming != null
                    || sneaking != null
                    || spinning != null
                    || sleeping != null
                    || usingItem != null
                    || sprinting != null
                    || climberFlags != null) {
                owner.recordOutboundMetadata(
                        context,
                        (BedrockPacketWrapper) message,
                        width,
                        height,
                        scale,
                        gliding,
                        crawling,
                        swimming,
                        sneaking,
                        spinning,
                        sleeping,
                        usingItem,
                        sprinting,
                        climberFlags,
                        metadataTick,
                        generation,
                        flagWords);
            }
        }

        private Consumer<CultPlayer> captureReplayUpdate(
                long actorId, long tick, boolean historical, BedrockReplayEvent event) {
            CultPlayer player = owner.currentPlayer();
            if (player == null) return null;
            var vehicle = owner.connection.getPlayerEntity().getVehicle();
            boolean self = actorId == owner.connection.getPlayerEntity().geyserId();
            if (!self && (vehicle == null || actorId != vehicle.geyserId())) return null;
            int vehicleId = self ? -1 : vehicle.getEntityId();
            long generation = player.bedrockState.movementCorrections.generation();
            return acknowledged -> acknowledged.bedrockState.movementCorrections.queueUpdate(
                    generation, vehicleId, actorId, tick, historical, event);
        }

        /**
         * A publisher update moves the client's chunk view and a column new to that view is held from the tick after
         * the one that processed it: each is followed by its own marker. Returns whether the packet was written.
         */
        private boolean writeClientChunks(
                ChannelHandlerContext context,
                Object message,
                ChannelPromise promise,
                BedrockPacketWrapper wrapper,
                BedrockPacket packet,
                BedrockOriginDispatch.Emission emission) {
            BedrockCoordinateFrame frame = emission == null ? BedrockCoordinateFrame.IDENTITY : emission.frame();
            var written = owner.writtenChunks;
            // Columns written before Cult had the player are held when its first chunk marker returns.
            var earlier = owner.chunksWithoutPlayer ? written.copy() : null;
            BiConsumer<BedrockClientChunks, Long> change;
            if (packet instanceof LevelChunkPacket chunk) {
                int x = chunk.getChunkX() + (frame.originX() >> 4), z = chunk.getChunkZ() + (frame.originZ() >> 4);
                if (!written.written(frame, x, z)) return false;
                change = (chunks, acknowledgedAfterTick) -> chunks.receive(frame, x, z, acknowledgedAfterTick);
            } else if (packet instanceof NetworkChunkPublisherUpdatePacket update) {
                int x = update.getPosition().getX() + frame.originX();
                int z = update.getPosition().getZ() + frame.originZ();
                int radius = update.getRadius();
                written.publish(frame, x, z, radius);
                change = (chunks, acknowledgedAfterTick) -> chunks.publish(frame, x, z, radius);
            } else {
                return false;
            }
            context.write(message, promise);
            if (owner.currentPlayer() == null) {
                owner.chunksWithoutPlayer = true;
                return true;
            }
            owner.chunksWithoutPlayer = false;
            boolean reset = owner.chunkLevelReset;
            owner.chunkLevelReset = false;
            int[] spawn = owner.chunkSpawn;
            owner.writeLatencyBoundary(context, wrapper, (player, acknowledgedAfterTick) -> {
                var chunks = player.bedrockState.clientChunks;
                if (earlier != null) chunks.replace(earlier);
                else if (reset) chunks.clear();
                if (spawn != null) chunks.spawn(spawn[0], spawn[1]);
                change.accept(chunks, acknowledgedAfterTick);
            });
            return true;
        }

        private void writeSelfMotion(
                ChannelHandlerContext context, Object message, ChannelPromise promise, Vector3f motion) {
            Vec3 observedMotion = new Vec3(motion.getX(), motion.getY(), motion.getZ());
            CultPlayer player = owner.currentPlayer();
            if (player == null) {
                context.write(message, promise);
                return;
            }
            CultPlayer.BedrockTransaction before = player.getLastClientboundBedrockTransaction();
            CultPlayer.BedrockTransaction receipt = player.createBedrockTransactionAfterClientbound();
            player.checkManager
                    .getKnockbackHandler()
                    .handleObservedEntityVelocity(
                            observedMotion,
                            player.entityID,
                            player.getSetbackTeleportUtil().bedrockTeleports().getBedrockTeleportRevision(),
                            before,
                            receipt);
            context.write(message, promise);
            owner.writeTransactionBoundary(context, (BedrockPacketWrapper) message, player, receipt);
        }

        private void beginTeleportRecovery(
                ChannelHandlerContext context,
                BedrockPacketWrapper source,
                long revision,
                BedrockOriginDispatch.Emission emission) {
            CultPlayer player = owner.currentPlayer();
            if (player == null) return;
            int sender = BedrockSubClients.sender(source);
            int target = BedrockSubClients.target(source);
            Consumer<BedrockPacket> writer = packet -> {
                var wrapper = BedrockPacketWrapper.create(0, sender, target, packet, null);
                var promise = context.newPromise();
                promise.addListener(future -> {
                    if (!future.isSuccess()) owner.connection.disconnect("CultAC: teleport recovery write failed");
                });
                context.write(wrapper, promise);
            };
            if (!player.getSetbackTeleportUtil().bedrockTeleports().isBedrockSetbackTransport(revision)) {
                if (!player.getSetbackTeleportUtil().isPendingSetback()) owner.teleportRecovery.clear();
                if (player.bedrockState.lastMovementTick() > 0) {
                    writer.accept(
                            GeyserTeleportRecovery.reset(source.getPacket(), player.bedrockState.lastMovementTick()));
                }
                return;
            }
            var required = player.getSetbackTeleportUtil().getRequiredSetBack();
            owner.teleportRecovery.begin(
                    source.getPacket(),
                    emission.operation(),
                    emission.frame(),
                    player.bedrockState.lastMovementTick(),
                    writer,
                    motion -> sendPlayerTeleport(
                            owner,
                            required.getTeleportData().getLocation(),
                            required.getXRot(),
                            required.getYRot(),
                            required.isExpectedOnGround(),
                            emission.operation(),
                            motion));
        }
    }

    private static BedrockAuthInputFrame createAuthInputFrame(
            UUID uuid,
            int protocolVersion,
            PlayerAuthInputPacket packet,
            Vec3 position,
            Vec3 delta,
            Integer predictedVehicleJavaId) {
        Set<PlayerAuthInputData> inputData = packet.getInputData();
        BedrockMoveVector moveVector = resolveMoveVector(packet);

        return BedrockAuthInputFrame.builder(uuid)
                .protocolVersion(protocolVersion)
                .clientTick(packet.getTick())
                .inputMode(
                        packet.getInputMode() == null
                                ? -1
                                : packet.getInputMode().ordinal())
                .playMode(
                        packet.getPlayMode() == null ? -1 : packet.getPlayMode().ordinal())
                .interactionModel(
                        packet.getInputInteractionModel() == null
                                ? -1
                                : packet.getInputInteractionModel().ordinal())
                .position(position)
                .packetPosition(rawPosition(packet.getPosition()))
                .delta(delta)
                .reportedEndOfTickVelocity(toVec3(packet.getDelta()))
                .predictedVehicleId(predictedVehicleId(packet))
                .predictedVehicleJavaId(predictedVehicleJavaId)
                .vehicleRotation(
                        packet.getVehicleRotation() == null
                                ? null
                                : new BedrockAuthInputFrame.VehicleRotation(
                                        packet.getVehicleRotation().getY(),
                                        packet.getVehicleRotation().getX()))
                .rotation(
                        packet.getRotation().getY(),
                        packet.getRotation().getX(),
                        packet.getRotation().getY())
                .moveVector(moveVector.x(), moveVector.z())
                .rawInputFlags(rawInputFlags(inputData))
                .rawInputFlagsHigh(rawInputFlagsHigh(inputData))
                .jumping(BedrockAuthInputFrame.requestsJump(inputData::contains))
                .jumpStarted(inputData.contains(PlayerAuthInputData.START_JUMPING))
                .jumpPressedRaw(inputData.contains(PlayerAuthInputData.JUMP_PRESSED_RAW))
                .jumpCurrentRaw(inputData.contains(PlayerAuthInputData.JUMP_CURRENT_RAW))
                .wantUp(inputData.contains(PlayerAuthInputData.WANT_UP))
                .sneaking(BedrockAuthInputFrame.holdsSneak(inputData::contains))
                .startSneaking(inputData.contains(PlayerAuthInputData.START_SNEAKING))
                .stopSneaking(inputData.contains(PlayerAuthInputData.STOP_SNEAKING))
                .sprinting(inputData.contains(PlayerAuthInputData.SPRINTING))
                .startSwimming(inputData.contains(PlayerAuthInputData.START_SWIMMING))
                .stopSwimming(inputData.contains(PlayerAuthInputData.STOP_SWIMMING))
                .startCrawling(inputData.contains(PlayerAuthInputData.START_CRAWLING))
                .stopCrawling(inputData.contains(PlayerAuthInputData.STOP_CRAWLING))
                .startGliding(inputData.contains(PlayerAuthInputData.START_GLIDING))
                .stopGliding(inputData.contains(PlayerAuthInputData.STOP_GLIDING))
                .usingItem(hasAnyInput(
                        inputData,
                        PlayerAuthInputData.PERFORM_ITEM_INTERACTION,
                        PlayerAuthInputData.PERFORM_ITEM_STACK_REQUEST,
                        PlayerAuthInputData.START_USING_ITEM))
                .blockAction(inputData.contains(PlayerAuthInputData.PERFORM_BLOCK_ACTIONS))
                .authorityMode("client-auth-input")
                .build();
    }

    static boolean isPredictedHorse(Entity entity) {
        // donkey and mule use ChestedHorseEntity, as do excluded llamas.
        return entity instanceof HorseEntity
                || entity instanceof SkeletonHorseEntity
                || entity instanceof ZombieHorseEntity
                || entity instanceof ChestedHorseEntity && !(entity instanceof LlamaEntity);
    }

    static long predictedVehicleId(PlayerAuthInputPacket packet) {
        // The codec leaves this field at zero when the optional vehicle section is absent.
        return packet.getInputData().contains(PlayerAuthInputData.IN_CLIENT_PREDICTED_IN_VEHICLE)
                ? packet.getPredictedVehicle()
                : -1L;
    }

    static BedrockMoveVector resolveMoveVector(PlayerAuthInputPacket packet) {
        Vector2f vector = packet.getMotion();
        if (vector != null && (Math.abs(vector.getX()) > 1.0E-6F || Math.abs(vector.getY()) > 1.0E-6F)) {
            return new BedrockMoveVector(vector.getX(), vector.getY());
        }
        return BedrockMoveVector.ZERO;
    }

    private static BedrockMoveFrame createMoveFrame(UUID uuid, int protocolVersion, MovePlayerPacket packet) {
        return new BedrockMoveFrame(
                uuid,
                new BedrockProtocolVersion(protocolVersion),
                packet.getTick(),
                toJavaPosition(packet.getPosition()),
                packet.getRotation().getY(),
                packet.getRotation().getX(),
                packet.getRotation().getY(),
                rawPosition(packet.getPosition()),
                BedrockCoordinateFrame.IDENTITY,
                true);
    }

    static Vec3 toJavaPosition(Vector3f vector) {
        if (vector == null) {
            return null;
        }

        Vec3d physicalFeet = BedrockPositionTranslator.packetPositionToPhysicalFeet(new Vec3d(
                Double.parseDouble(Float.toString(vector.getX())),
                Double.parseDouble(Float.toString(vector.getY())),
                Double.parseDouble(Float.toString(vector.getZ()))));
        return new Vec3(physicalFeet.x(), physicalFeet.y(), physicalFeet.z());
    }

    private static Vec3 rawPosition(Vector3f vector) {
        return vector == null ? null : new Vec3(vector.getX(), vector.getY(), vector.getZ());
    }

    private static Vec3 toVec3(Vector3f vector) {
        if (vector == null) {
            return null;
        }

        return new Vec3(
                Double.parseDouble(Float.toString(vector.getX())),
                Double.parseDouble(Float.toString(vector.getY())),
                Double.parseDouble(Float.toString(vector.getZ())));
    }

    private static Vector3f toVector3f(Vec3 vector) {
        if (vector == null) {
            return null;
        }
        return Vector3f.from((float) vector.x, (float) vector.y, (float) vector.z);
    }

    /** The session's channel, or null while it is still connecting, when Geyser's getter throws. */
    static Channel openedChannel(Session session) {
        try {
            return session.getChannel();
        } catch (NullPointerException connecting) {
            return null;
        }
    }

    static boolean sameJavaConnection(Channel geyserDownstreamChannel, Object userChannel) {
        // A Geyser extension sees the connection through a server-side view whose parent is the downstream channel.
        if (geyserDownstreamChannel != null
                && userChannel instanceof Channel view
                && view.parent() == geyserDownstreamChannel) return true;
        return geyserDownstreamChannel != null
                && userChannel instanceof Channel javaServerChannel
                && geyserDownstreamChannel.localAddress() != null
                && javaServerChannel.unsafe() != null
                && Objects.equals(
                        geyserDownstreamChannel.localAddress(),
                        // Geyser's ChannelWrapper.remoteAddress() is the spoofed Bedrock IP.
                        // Unsafe delegates to its underlying LocalChannel and identifies the peer.
                        javaServerChannel.unsafe().remoteAddress());
    }

    private static boolean hasAnyInput(Set<PlayerAuthInputData> inputData, PlayerAuthInputData... inputs) {
        for (PlayerAuthInputData input : inputs) {
            if (inputData.contains(input)) {
                return true;
            }
        }
        return false;
    }

    private static long rawInputFlags(Set<PlayerAuthInputData> inputData) {
        long flags = 0L;
        for (PlayerAuthInputData input : inputData) {
            if (input.ordinal() < Long.SIZE) {
                flags |= 1L << input.ordinal();
            }
        }
        return flags;
    }

    private static long rawInputFlagsHigh(Set<PlayerAuthInputData> inputData) {
        long flags = 0L;
        for (PlayerAuthInputData input : inputData) {
            int ordinal = input.ordinal();
            if (ordinal >= Long.SIZE && ordinal < Long.SIZE * 2) {
                flags |= 1L << (ordinal - Long.SIZE);
            }
        }
        return flags;
    }
}
