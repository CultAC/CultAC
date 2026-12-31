package ac.cult.cultac.bedrock.bridge;

import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportOperation;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportProvenance;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.floodgate.GeyserUtil;
import java.util.Map;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.extension.Extension;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.cache.TeleportCache;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.PacketSendingEvent;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.packet.configuration.clientbound.ClientboundFinishConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundStartConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundMoveVehiclePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosRotPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundLoginFinishedPacket;

final class GeyserFloatingPointsAdapter {
    private final GeyserSession session;
    private final GfpAdapterLock lock = new GfpAdapterLock();
    private final GfpSessionHooks hooks;
    private final BedrockOriginDispatch dispatch = new BedrockOriginDispatch();
    private volatile boolean closed;
    private volatile boolean disconnecting;
    private long operationSequence;
    private TeleportCache teleportCache;
    private BedrockTeleportOperation cacheOperation;

    static boolean present() {
        return GeyserUtil.isGeyserAvailable()
                && GeyserApi.api().extensionManager().extension("geyserfloatingpoints") != null;
    }

    GeyserFloatingPointsAdapter(GeyserSession session) throws ReflectiveOperationException {
        this(session, enabledReflection());
    }

    GeyserFloatingPointsAdapter(GeyserSession session, Map<?, ?> continuation) throws ReflectiveOperationException {
        this(session, enabledReflection(), continuation);
    }

    private static GfpReflection enabledReflection() throws ReflectiveOperationException {
        Extension extension = GeyserApi.api().extensionManager().extension("geyserfloatingpoints");
        if (extension == null || !extension.isEnabled()) throw new IllegalStateException("GFP is not enabled");
        return new GfpReflection(extension.getClass().getClassLoader());
    }

    GeyserFloatingPointsAdapter(GeyserSession session, GfpReflection reflection) throws ReflectiveOperationException {
        this(session, reflection, null);
    }

    private GeyserFloatingPointsAdapter(GeyserSession session, GfpReflection reflection, Map<?, ?> continuation)
            throws ReflectiveOperationException {
        this.session = session;
        hooks = new GfpSessionHooks(this, session, reflection, continuation != null);
        if (continuation != null) {
            dispatch.restore((Map<?, ?>) continuation.get("dispatch"));
            operationSequence = (Long) continuation.get("operation-sequence");
            var offset = hooks.offset();
            if (offset.getX() != dispatch.frame().originX()
                    || offset.getZ() != dispatch.frame().originZ())
                throw new IllegalStateException("GFP origin changed during hand-off");
        }
        lock.lock();
        try {
            hooks.attach();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            closed = true;
            try {
                hooks.detach();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        } finally {
            lock.unlock();
        }
    }

    void refresh(boolean requireJavaHook) throws ReflectiveOperationException {
        lock.lock();
        try {
            if (closed) throw new IllegalStateException("GFP adapter is closed");
            hooks.refresh(requireJavaHook);
        } finally {
            lock.unlock();
        }
    }

    void receive(GfpSessionHooks.JavaHook hook, Session downstream, Packet packet) {
        session.ensureInEventLoop(() -> {
            Packet stateSwitch = null;
            lock.lock();
            try {
                if (closed) return;
                TeleportCache beforeCache = session.getUnconfirmedTeleport();
                BedrockTeleportOperation operation = newOperation(BedrockTeleportProvenance.GEYSER);
                dispatch.begin();
                try {
                    var rewritten = hook.rewriter.receive(downstream, packet);
                    Vector3i offset = hooks.offset();
                    finishRewrite(offset, operation);
                    Packet delivered = GfpEntityTeleportRebase.apply(packet, rewritten.packet(), offset);
                    if (switchesState(delivered)) {
                        if (!rewritten.cancelled()) stateSwitch = delivered;
                    } else if (!rewritten.cancelled()) {
                        dispatch.withOperation(
                                operation,
                                () -> hook.delegates.forEach(
                                        listener -> listener.packetReceived(downstream, delivered)));
                    }
                    bindTeleportCache(beforeCache, operation);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    fail(failure);
                }
            } finally {
                lock.unlock();
            }
            // ClientListener answers these with Session#switchOutboundState, which waits for the
            // channel's event loop to write the acknowledgement. That write passes through send(),
            // so delivering them under this lock deadlocks. They carry no coordinates to rebase.
            if (stateSwitch != null) {
                Packet switched = stateSwitch;
                hook.delegates.forEach(listener -> listener.packetReceived(downstream, switched));
            }
        });
    }

    private static boolean switchesState(Packet packet) {
        return packet instanceof ClientboundLoginFinishedPacket
                || packet instanceof ClientboundStartConfigurationPacket
                || packet instanceof ClientboundFinishConfigurationPacket;
    }

    void send(GfpSessionHooks.JavaHook hook, PacketSendingEvent event) {
        // This is the channel's event loop, and a translator that disconnects the session waits for it.
        boolean locked = lock.lockUnless(() -> disconnecting || closed);
        try {
            if (!locked || closed) {
                event.setCancelled(true);
                return;
            }
            TeleportCache beforeCache = session.getUnconfirmedTeleport();
            dispatch.begin();
            Packet originalPacket = event.getPacket();
            Vector3i beforeOffset = hooks.offset();
            var rewritten = hook.rewriter.send(event);
            Vector3i afterOffset = hooks.offset();
            boolean rebase = rewritten.cancelled() && !afterOffset.equals(beforeOffset) && hasPosition(originalPacket);
            BedrockTeleportOperation operation = rebase ? newOperation(BedrockTeleportProvenance.GFP_REBASE) : null;
            finishRewrite(afterOffset, operation);
            bindTeleportCache(beforeCache, operation);
            if (!rewritten.cancelled()) hook.delegates.forEach(listener -> listener.packetSending(event));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            event.setCancelled(true);
            fail(failure);
        } finally {
            if (locked) lock.unlock();
        }
    }

    private static boolean hasPosition(Packet packet) {
        return packet instanceof ServerboundMovePlayerPosPacket
                || packet instanceof ServerboundMovePlayerPosRotPacket
                || packet instanceof ServerboundMoveVehiclePacket;
    }

    private void finishRewrite(Vector3i offset, BedrockTeleportOperation operation) {
        dispatch.finish(offset.getX(), offset.getZ(), operation);
    }

    private BedrockTeleportOperation newOperation(BedrockTeleportProvenance source) {
        return new BedrockTeleportOperation(++operationSequence, source, null);
    }

    private void bindTeleportCache(TeleportCache before, BedrockTeleportOperation operation) {
        TeleportCache after = session.getUnconfirmedTeleport();
        if (after != before && after != teleportCache) {
            teleportCache = after;
            cacheOperation = after == null ? null : operation;
        }
    }

    void withTeleportRetry(Runnable action) {
        lock.lock();
        try {
            TeleportCache current = session.getUnconfirmedTeleport();
            if (current != teleportCache) {
                teleportCache = null;
                cacheOperation = null;
            }
            dispatch.withOperation(current == null ? null : cacheOperation, action);
            if (session.getUnconfirmedTeleport() == null) {
                teleportCache = null;
                cacheOperation = null;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runs a Bedrock emission under the lock. Only the tick loop waits for it: Geyser's other threads send while they
     * hold a lock its translators take.
     */
    void emit(Runnable emission) {
        if (!session.getTickEventLoop().inEventLoop()) {
            lock.handOver(emission);
            return;
        }
        lock.lock();
        try {
            emission.run();
        } finally {
            lock.unlock();
        }
    }

    /** Call under the lock. */
    void enqueue(BedrockPacket packet, Runnable write) {
        if (closed) write.run();
        else dispatch.enqueue(packet, write);
    }

    boolean isClosed() {
        return closed;
    }

    void disconnecting() {
        disconnecting = true;
    }

    BedrockOriginDispatch.Emission takeEmission(BedrockPacket packet) {
        lock.lock();
        try {
            return dispatch.take(packet);
        } finally {
            lock.unlock();
        }
    }

    BedrockCoordinateFrame coordinateFrame() {
        lock.lock();
        try {
            return dispatch.frame();
        } finally {
            lock.unlock();
        }
    }

    Map<String, Object> continuation() {
        lock.lock();
        try {
            return Map.of("dispatch", dispatch.continuation(), "operation-sequence", operationSequence);
        } finally {
            lock.unlock();
        }
    }

    void close() {
        lock.lock();
        try {
            closed = true;
            clear();
            hooks.detach();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            fail(failure);
        } finally {
            lock.unlock();
        }
    }

    void fail(Throwable failure) {
        lock.lock();
        try {
            closed = true;
            clear();
            LogUtil.warn("GeyserFloatingPoints compatibility failure: " + failure);
            session.disconnect(
                    "CultAC: incompatible GeyserFloatingPoints hooks. Use oryxel1 2.0 Build 5 and reconnect.");
        } finally {
            lock.unlock();
        }
    }

    private void clear() {
        teleportCache = null;
        cacheOperation = null;
        dispatch.clear();
    }
}
