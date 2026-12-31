package ac.cult.cultac.checks.impl.prediction;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionDebug;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.PistonData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.debug.DebugText;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class SuperDebug extends CultProcessor implements PostPredictionListener {

    public static final int FLAG_SIZE = 128;
    private static final Vec3 TELEPORT_MARKER = new Vec3(123456, 123456, 123456);

    /**
     * The Cult Logs by identifier, kept as the values they print: most are never read, so none is printed until
     * {@link #getFlag} reads it.
     */
    private static final DebugText[] flags = new DebugText[FLAG_SIZE + 2];

    private static final VarHandle DIAG;

    static {
        try {
            DIAG = MethodHandles.lookup().findVarHandle(SuperDebug.class, "diag", PredictionObserver.class);
        } catch (ReflectiveOperationException impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private final MovementHistory movementHistory = new MovementHistory();

    /** The history's count of ticks added when a capture's frame count started; those ticks are in none of its frames. */
    private long beforeFrames;

    /** Set while something watches this player's predictions: each one also goes to it. */
    private volatile PredictionObserver diag;

    /** The appends and number appends of the last log or capture, to size the next one; on the packet thread. */
    private int lastParts = 1024;

    private int lastNumbers = 512;

    /** Scratch for {@link #appendNearbyEntityBoxes}; a text records a box's bounds as it is appended. */
    private final SimpleCollisionBox queryScratch = new SimpleCollisionBox();

    private final SimpleCollisionBox entityBox = new SimpleCollisionBox();
    private final SimpleCollisionBox entityScratch = new SimpleCollisionBox();

    /** Scratch for {@link #trace(Vec3, Vec3, boolean, boolean)}; on the packet thread. */
    private final StringBuilder traceScratch = new StringBuilder(256);

    public SuperDebug(CultPlayer player) {
        super(player);
    }

    /** The Cult Log stored under {@code flagId}, printed now; null when there is none. */
    public static String getFlag(int flagId) {
        if (flagId >= flags.length || flagId < 0) return null;
        DebugText log = flags[flagId];
        return log == null ? null : log.toString();
    }

    public static int ensureBedrockCorrectionLog(CultPlayer player, PredictionResult result) {
        if (result.getIdentifier() == 0) {
            result.setIdentifier(SimulationProcessor.nextDebugIdentifier());
            flags[result.getIdentifier()] = formatBedrockLog(player, result).toText();
        }
        return result.getIdentifier();
    }

    private static DebugText.Builder formatBedrockLog(CultPlayer player, PredictionResult result) {
        DebugText.Builder sb = new DebugText.Builder(256, 128);
        sb.append("Cult Version: ")
                .append(CultAPI.INSTANCE.getExternalAPI().getGrimVersion())
                .append("\nTime: ")
                .append(System.currentTimeMillis())
                .append("\nPlayer Name: ")
                .append(player.user.getName());
        BedrockPredictionDebug.appendDetails(player, sb, result);
        sb.append("\n\n");
        appendFlagDetails(sb, result);
        return sb;
    }

    @Override
    public void onPredictionComplete(PredictionComplete predictionComplete) {
        PredictionResult result = predictionComplete.getPredictionResult();
        if (player.isBedrockMovement()) {
            if (predictionComplete.isTeleport() || result == null) return;
            if (result.getIdentifier() != 0) {
                storeDebugLog(formatBedrockLog(player, result), result);
            } else if (result.isLogOffered()) {
                buildWhenShown(result, () -> formatBedrockLog(player, result));
            }
            return;
        }

        boolean teleport = predictionComplete.isTeleport();
        int state = MovementFrame.state(tickIndex(), player.onGround, predictionComplete.isExempt(), teleport);
        double x = player.x;
        double y = player.y;
        double z = player.z;
        float xRot = player.xRot;
        float yRot = player.yRot;
        String world = null;
        String marks = "";
        if (player.platformPlayer != null) {
            world = player.platformPlayer.getWorld().getName();
            marks = Location.marks(predictionComplete.isExempt(), teleport);
        }

        if (teleport) {
            movementHistory.add(TELEPORT_MARKER, TELEPORT_MARKER, x, y, z, xRot, yRot, world, marks, state);
            PredictionObserver watch = diag;
            if (watch != null) captureTeleport(watch);
            return;
        }

        PredictionResult lastResult =
                player.checkManager.getSimulationProcessor().getLastPrediction();
        Vec3 target = result.getTarget();
        Vec3 closest = MovementProfiles.forPlayer(player).debugPredictionVector(result);

        movementHistory.add(closest, target, x, y, z, xRot, yRot, world, marks, state);

        PredictionObserver watch = diag;
        if (watch != null) {
            capture(watch, result, lastResult, closest, target, predictionComplete.isExempt());
        }

        if (result.getIdentifier() != 0) {
            storeDebugLog(javaLog(result, lastResult), result);
        } else if (result.isLogOffered()) {
            buildWhenShown(result, () -> javaLog(result, lastResult));
        }
    }

    /**
     * Builds {@code result}'s Cult Log the first time text showing its identifier is rendered, on this thread while
     * the prediction's listeners run. Until then nothing is built, so a flag nobody sees costs no log.
     */
    private void buildWhenShown(PredictionResult result, Supplier<DebugText.Builder> log) {
        Thread packetThread = Thread.currentThread();
        result.buildLogWhenShown(() -> {
            // Another thread may not read the player's state.
            if (Thread.currentThread() != packetThread) return 0;
            result.setIdentifier(SimulationProcessor.nextDebugIdentifier());
            storeDebugLog(log.get(), result);
            return result.getIdentifier();
        });
    }

    private DebugText.Builder javaLog(PredictionResult result, PredictionResult lastResult) {
        DebugText.Builder sb = newText();
        sb.append("Cult Version: ").append(CultAPI.INSTANCE.getExternalAPI().getGrimVersion());
        sb.append("\n");
        sb.append("Time: ");
        sb.append(System.currentTimeMillis());
        sb.append("\n");
        sb.append("Player Name: ");
        sb.append(player.user.getName());
        sb.append("\nClient Version: ");
        sb.append(player.getClientVersion().getReleaseName());
        sb.append("\nClient Brand: ");
        sb.append(player.getBrand());
        sb.append("\nServer Version: ");
        sb.append(ProtocolVersion.MODEL.minecraftVersion());
        sb.append("\nPing: ");
        sb.append(player.getTransactionPing());
        sb.append(" ms\n\n");
        appendState(sb, result, lastResult);
        appendMovementHistory(sb);
        appendTail(sb, result, lastResult);
        sb.append(BlockGrid.around(player));
        return sb;
    }

    /** A builder sized for this player's last log or capture. */
    private DebugText.Builder newText() {
        return new DebugText.Builder(lastParts + 64, lastNumbers + 32);
    }

    private void sized(DebugText.Builder sb) {
        lastParts = sb.parts();
        lastNumbers = sb.numbers();
    }

    /**
     * The tick's prediction state, recorded here on the packet thread, and its block grid, which the diagnostics thread
     * prints. Nothing of the prediction or of this listener changes.
     */
    private void capture(
            PredictionObserver watch,
            PredictionResult result,
            PredictionResult lastResult,
            Vec3 closest,
            Vec3 target,
            boolean exempt) {
        long start = System.nanoTime();
        try {
            long seq = watch.pendingSeq();
            DebugText state = null;
            BlockGrid grid = null;
            if (result.getSimulationContext() != null) {
                DebugText.Builder sb = newText();
                appendState(sb, result, lastResult);
                appendTail(sb, result, lastResult);
                sized(sb);
                state = sb.toText();
                grid = BlockGrid.around(player);
            }
            double offset = result.getValidMovements() != null ? result.getOffset() : Double.NaN;
            watch.captureText(seq, offset, trace(closest, target, exempt, false), state, grid, start);
        } catch (RuntimeException failure) {
            watch.failed(failure);
        }
    }

    private void captureTeleport(PredictionObserver watch) {
        long start = System.nanoTime();
        try {
            long seq = watch.pendingSeq();
            watch.capture(seq, Double.NaN, trace(null, null, false, true), null, null, start);
        } catch (RuntimeException failure) {
            watch.failed(failure);
        }
    }

    /** The movement history as a watch starts: what came before its first tick. On the packet thread. */
    public String history() {
        StringBuilder sb = new StringBuilder(4096);
        for (int i = 0; i < movementHistory.size(); i++)
            movementHistory.frame(i).appendTo(sb);
        return sb.toString();
    }

    /**
     * One tick of the movement history as a diagnostics trace, at the seq of the frame it went out in. It carries no
     * prediction offset.
     */
    public record HistoryTick(long seq, String trace) {}

    /** A capture counts its frames from here: the history so far belongs to none of them. On the packet thread. */
    public void framesStart() {
        beforeFrames = movementHistory.added();
    }

    /**
     * The movement history as a watch starts, as traces, oldest first: {@code frameSeq} is the seq of the frame now
     * open, and ticks before the capture's first frame are left out. On the packet thread.
     */
    public List<HistoryTick> historyTicks(long frameSeq) {
        if (frameSeq < 0 || movementHistory.size() == 0) return List.of();
        long now = tickIndex();
        List<HistoryTick> ticks = new ArrayList<>(movementHistory.size());
        long last = -1;
        int size = movementHistory.size();
        int from = (int) Math.max(0, beforeFrames - (movementHistory.added() - size));
        for (int i = from; i < size; i++) {
            MovementFrame frame = movementHistory.frame(i);
            int age = frame.age(now);
            if (age < 0) continue;
            long seq = frameSeq - age;
            if (seq < 0 || seq < last) continue;
            ticks.add(new HistoryTick(seq, frame.trace()));
            last = seq;
        }
        return ticks;
    }

    /** The count a frame's seq is taken from: the client's tick ends, less the one whose handlers run now. */
    private long tickIndex() {
        long ends = player.clientTickEnds.get();
        return player.checkManager.isDispatchingTickEnd() ? ends - 1 : ends;
    }

    /** The observer of this player's predictions; null when none. */
    public PredictionObserver watch() {
        return diag;
    }

    /** Sends each prediction to {@code watch} too; from any thread. */
    public void watch(PredictionObserver watch) {
        diag = watch;
    }

    /** Clears {@link #diag} if it still holds {@code watch}; from any thread. */
    public void unwatch(PredictionObserver watch) {
        DIAG.compareAndSet(this, watch, null);
    }

    /** One line: predicted and actual movement, position, rotation, ground, exempt or teleport. */
    private String trace(Vec3 predicted, Vec3 actual, boolean exempt, boolean teleport) {
        traceScratch.setLength(0);
        return trace(
                traceScratch,
                predicted,
                actual,
                player.x,
                player.y,
                player.z,
                player.xRot,
                player.yRot,
                player.onGround,
                exempt,
                teleport);
    }

    /** The trace appended to the empty {@code sb}. */
    static String trace(
            StringBuilder sb,
            Vec3 predicted,
            Vec3 actual,
            double x,
            double y,
            double z,
            float xRot,
            float yRot,
            boolean ground,
            boolean exempt,
            boolean teleport) {
        if (predicted != null) {
            sb.append("pred ")
                    .append(predicted.x)
                    .append(' ')
                    .append(predicted.y)
                    .append(' ')
                    .append(predicted.z);
            sb.append(" act ")
                    .append(actual.x)
                    .append(' ')
                    .append(actual.y)
                    .append(' ')
                    .append(actual.z)
                    .append(' ');
        }
        sb.append("pos ").append(x).append(' ').append(y).append(' ').append(z);
        sb.append(" rot ").append(xRot).append(' ').append(yRot);
        sb.append(" ground ").append(ground);
        if (exempt) sb.append(" exempt");
        if (teleport) sb.append(" teleport");
        return sb.toString();
    }

    /** Knockback and explosion state, starting velocities, packet, vehicle and boat state, and the candidates. */
    private void appendState(DebugText.Builder sb, PredictionResult result, PredictionResult lastResult) {
        sb.append("\nKnockback first bread: ");
        sb.append(player.checkManager.getKnockbackHandler().firstBread);
        sb.append("\nKnockback second bread: ");
        sb.append(player.checkManager.getKnockbackHandler().secondBread);
        sb.append("\nExplosion first bread: ");
        sb.append(player.checkManager.getExplosionHandler().firstBread);
        sb.append("\nExplosion second bread: ");
        sb.append(player.checkManager.getExplosionHandler().secondBread);
        sb.append("\nStarting vel: ");
        sb.append(result.getInitialStartingVel());
        sb.append("\nStarting velocity candidates used: ");
        sb.appendAll(player.checkManager.getSimulationProcessor().getLastStartingVelocitiesUsed());
        if (result.getValidMovements() != null) {
            sb.append("\nClosest movement: ");
            sb.append(result.getAcceptedClosestToTarget());
            sb.append("\nTarget movement: ");
            sb.append(result.getTarget());
            sb.append("\nPrediction offset: ");
            sb.append(result.getOffset());
        }
        sb.append("\nDerived next-tick velocity candidates: ");
        sb.appendAll(player.checkManager.getSimulationProcessor().getLastDerivedNextTickVelocities());
        sb.append("\nPacket state: vehicleMovementFromClientTick=")
                .append(player.packetStateData.isVehicleMovementFromClientTick())
                .append(" passengerRotationThisClientTick=")
                .append(player.packetStateData.hasPassengerRotationThisClientTick());
        appendRideableControlDetails(sb, result);
        PacketEntity debugVehicle = result.getSimulationContext() == null
                ? null
                : result.getSimulationContext().getVehicle();
        if (result.getSimulationContext() != null) {
            sb.append("\nRoot packet state: rawVelocityAtPrediction=")
                    .append(result.getSimulationContext().getRootClientVelocityAtPrediction())
                    .append(" normalizedVelocityAtPrediction=")
                    .append(result.getSimulationContext().getNormalizedRootClientVelocityAtPrediction())
                    .append(" pendingAtPrediction=")
                    .append(result.getSimulationContext().isRootClientVelocityPendingAtPrediction())
                    .append(" requiredCurrentMoveStuckSpeed=")
                    .append(result.getSimulationContext().getRequiredCurrentMoveStuckSpeed());
        }
        if (debugVehicle != null) {
            sb.append("\nRoot vehicle packet state: queuedVehicleTeleports=")
                    .append(player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
        }
        sb.append("\nBoat data: oldStatus=")
                .append(player.boatData.oldStatus)
                .append(" status=")
                .append(player.boatData.status)
                .append(" waterLevel=")
                .append(player.boatData.waterLevel)
                .append(" landFriction=")
                .append(player.boatData.landFriction)
                .append(" lastYd=")
                .append(player.boatData.lastYd)
                .append(" deltaRotation=")
                .append(player.boatData.deltaRotation)
                .append(" nullifyNextY=")
                .append(player.boatData.nullifyNextY)
                .append(" oldStatusMayBeInAir=")
                .append(player.boatData.oldStatusMayBeInAir)
                .append(" stagedInput=(")
                .append(player.boatData.vehicleHoriz)
                .append(", 0.0, ")
                .append(player.boatData.vehicleForward)
                .append(") nextInput=(")
                .append(player.boatData.nextVehicleHoriz)
                .append(", 0.0, ")
                .append(player.boatData.nextVehicleForward)
                .append(')');
        final long lastAttack = player.actionManager.lastAttack;
        if (lastAttack > 0) {
            sb.append("\nLast attack (ms ago): ").append(System.currentTimeMillis() - lastAttack);
        }

        String boatTickDebug =
                BoatTransform.debugBoatTick(player, result.getSimulationContext(), result.getInitialStartingVel());
        if (boatTickDebug != null) {
            sb.append("\n").append(boatTickDebug);
        }
        appendStuckSpeedDebug(sb, "Current stuck-speed sources", result.getSimulationContext());
        if (lastResult != null) {
            appendStuckSpeedDebug(sb, "Last stuck-speed sources", lastResult.getSimulationContext());
        }

        appendExternalMovementDetails(sb, result, lastResult);

        sb.append("\n\n");
        sb.append("Alternative results (diagnostic candidates; final effective flags are below): \n");
        for (PredictionResult allowedVel : result.getAnyReality()) {
            sb.append(allowedVel.getInitialStartingVel());
            sb.append("\ncandidate flags:\n");
            for (PredictionResult.Flag flag : allowedVel.getFlags()) {
                sb.append(flag.getCheck().getCheckName())
                        .append(" - ")
                        .append(flag.getVerbose().getString());
                sb.append("\n");
            }
            sb.append("\n\n");
        }
        sb.append("\n\n");
    }

    /** The flags, both contexts and ticks' collisions, pistons, the bounding box and nearby entity boxes. */
    private void appendTail(DebugText.Builder sb, PredictionResult result, PredictionResult lastResult) {
        appendFlagDetails(sb, result);

        sb.append("================== context ==================\n\n");
        sb.append(result.getSimulationContext());

        if (lastResult != null) {
            sb.append("\n\n============= last context ==============\n\n");
            sb.append(lastResult.getSimulationContext());
        }

        sb.append("\n\n=============== collisions =================\n\n");
        sb.append(result.getCollideAxisData());

        sb.append("\n\n=========== last tick collisions ============\n\n");
        if (lastResult != null) {
            sb.append(lastResult.getCollideAxisData());
        }

        sb.append("\n\npistons: \n");
        for (PistonData piston : player.compensatedWorld.pistons.activePistons()) {
            for (SimpleCollisionBox box : piston.getBoxes()) {
                sb.append(box);
                sb.append(", ");
            }
        }

        sb.append("\n\n");
        sb.append("Bounding box: ");
        sb.append("minX=");
        sb.append(player.boundingBox.minX);
        sb.append(", minY=");
        sb.append(player.boundingBox.minY);
        sb.append(", minZ=");
        sb.append(player.boundingBox.minZ);
        sb.append(", maxX=");
        sb.append(player.boundingBox.maxX);
        sb.append(", maxY=");
        sb.append(player.boundingBox.maxY);
        sb.append(", maxZ=");
        sb.append(player.boundingBox.maxZ);
        sb.append('}');
        sb.append("\n");
        appendNearbyEntityBoxes(sb, result);
    }

    /**
     * One tick of the movement history: the predicted and actual movement, where the player was, and {@code state},
     * which packs the tick's exempt, teleport and ground bits with the low {@link #TICK_BITS} bits of its
     * {@link SuperDebug#tickIndex}. Its vectors and location are immutable, so a log keeps the frame itself.
     */
    private record MovementFrame(Vec3 predicted, Vec3 actual, Location location, int state) implements DebugText.Part {
        private static final int EXEMPT = 1;
        private static final int TELEPORT = 1 << 1;
        private static final int GROUND = 1 << 2;
        private static final int TICK_SHIFT = 3;
        static final int TICK_BITS = Integer.SIZE - TICK_SHIFT;
        private static final int TICK_MASK = (1 << TICK_BITS) - 1;

        static int state(long tick, boolean ground, boolean exempt, boolean teleport) {
            int state = (int) (tick & TICK_MASK) << TICK_SHIFT;
            if (exempt) state |= EXEMPT;
            if (teleport) state |= TELEPORT;
            if (ground) state |= GROUND;
            return state;
        }

        boolean exempt() {
            return (state & EXEMPT) != 0;
        }

        boolean teleport() {
            return (state & TELEPORT) != 0;
        }

        boolean ground() {
            return (state & GROUND) != 0;
        }

        /** Ticks from this frame's tick to {@code now}, a {@link SuperDebug#tickIndex} count; -1 for a later tick. */
        int age(long now) {
            int age = ((int) (now & TICK_MASK) - (state >>> TICK_SHIFT)) & TICK_MASK;
            return age > TICK_MASK >>> 1 ? -1 : age;
        }

        /** The frame as the trace a watch records for its tick. */
        String trace() {
            boolean teleport = teleport();
            return SuperDebug.trace(
                    new StringBuilder(192),
                    teleport ? null : predicted,
                    teleport ? null : actual,
                    location.x(),
                    location.y(),
                    location.z(),
                    location.xRot(),
                    location.yRot(),
                    ground(),
                    !teleport && exempt(),
                    teleport);
        }

        @Override
        public void appendTo(StringBuilder sb) {
            sb.append("Predicted: ");
            sb.append(predicted);
            sb.append("\nEnd: ");
            sb.append(actual);
            sb.append("\nLocation: ");
            sb.append("x: ")
                    .append(location.x())
                    .append(" y: ")
                    .append(location.y())
                    .append(" z: ")
                    .append(location.z())
                    .append(" xRot: ")
                    .append(location.xRot())
                    .append(" yRot: ")
                    .append(location.yRot())
                    .append(" world: ")
                    .append(location.world())
                    .append(location.marks());
            sb.append("\n\n");
        }
    }

    private void appendMovementHistory(DebugText.Builder sb) {
        for (int i = 0; i < movementHistory.size(); i++) sb.append(movementHistory.frame(i));
    }

    private static void appendFlagDetails(DebugText.Builder sb, PredictionResult result) {
        sb.append("==================== flags ==================\n\n");
        if (!result.isExempt()) {
            appendFlags(sb, result.getFlags());
        }
        sb.append("=============================================\n\n");

        if (result.isExempt() && !result.getFlags().isEmpty()) {
            sb.append("========= ignored diagnostic flags ==========\n\n");
            appendFlags(sb, result.getFlags());
            sb.append("=============================================\n\n");
        }
    }

    private static void appendFlags(DebugText.Builder sb, List<PredictionResult.Flag> resultFlags) {
        for (PredictionResult.Flag flag : resultFlags) {
            sb.append(flag.getCheck().getCheckName())
                    .append(" - ")
                    .append(flag.getVerbose().getString())
                    .append('\n');
        }
    }

    private void storeDebugLog(DebugText.Builder sb, PredictionResult result) {
        sized(sb);
        DebugText debugLog = sb.toText();
        flags[result.getIdentifier()] = debugLog;
        BedrockPredictionDebug.sendMovementVerbose(player, result, debugLog);
    }

    private void appendRideableControlDetails(DebugText.Builder sb, PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        PacketEntity vehicle = context == null ? null : context.getVehicle();
        if (vehicle == null) {
            return;
        }

        sb.append("\nRideable control: vehicleId=")
                .append(vehicle.getEntityId())
                .append(" vehicleType=")
                .append(vehicle.type)
                .append(" selfRiding=")
                .append(player.compensatedEntities.getSelf().getRiding() == vehicle)
                .append(" serverVehicle=")
                .append(player.compensatedEntities.vehicles.serverPlayerVehicle)
                .append(" serverVehicleTx=")
                .append(player.compensatedEntities.vehicles.serverPlayerVehicleTransaction)
                .append(" lastTxReceived=")
                .append(player.lastTransactionReceived.get())
                .append(" hasObservedServerVehicle=")
                .append(player.compensatedEntities.vehicles.hasClientObservedServerVehicle())
                .append(" canLocalVehicleControl=")
                .append(player.compensatedEntities.vehicles.canServerPlayerVehicleBeLocalAuthoritative());

        List<Vec3> inputVectors = debugRideableInputVectors(context, vehicle);
        if (!inputVectors.isEmpty()) {
            sb.append("\nRideable input vectors: ").appendAll(inputVectors);
        }
    }

    private List<Vec3> debugRideableInputVectors(SimulationContext context, PacketEntity vehicle) {
        if (!player.packetStateData.isVehicleMovementFromClientTick()
                || !player.compensatedEntities.vehicles.canServerPlayerVehicleBeLocalAuthoritative()
                || EntityTypeUtil.isBoat(vehicle.type)) {
            return List.of();
        }

        Vec3 riddenInput = null;
        if (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER) {
            riddenInput = new Vec3(0.0D, 0.0D, 1.0D);
        }

        if (riddenInput == null) {
            return List.of();
        }

        List<Vec3> vectors = new ArrayList<>(4);
        boolean anyFluid = false;

        for (boolean water : context.getWorldData().getInWater().getStates()) {
            if (!water) {
                continue;
            }

            anyFluid = true;
            addDistinctInputVector(
                    vectors,
                    inputVectorForSpeed(
                            context, riddenInput, context.getMoveRelativeSpeed(player, false, true, false)));
        }

        for (boolean lava : context.getWorldData().getInLava().getStates()) {
            if (!lava) {
                continue;
            }

            anyFluid = true;
            addDistinctInputVector(
                    vectors,
                    inputVectorForSpeed(
                            context, riddenInput, context.getMoveRelativeSpeed(player, false, false, true)));
        }

        if (!anyFluid) {
            for (boolean onGround : context.getWorldData().getLastOnGround().getStates()) {
                addDistinctInputVector(
                        vectors,
                        inputVectorForSpeed(
                                context, riddenInput, context.getMoveRelativeSpeed(player, onGround, false, false)));
            }
        }

        return vectors;
    }

    private Vec3 inputVectorForSpeed(SimulationContext context, Vec3 riddenInput, float speed) {
        Vec3 scaled = riddenInput.scale(speed);
        float yawRadians = context.getXRot() * ((float) Math.PI / 180F);
        float sin = player.trigHandler.clientSin(yawRadians);
        float cos = player.trigHandler.clientCos(yawRadians);
        return new Vec3(scaled.x * cos - scaled.z * sin, scaled.y, scaled.z * cos + scaled.x * sin);
    }

    private void addDistinctInputVector(List<Vec3> vectors, Vec3 candidate) {
        for (Vec3 existing : vectors) {
            if (existing.distanceToSqr(candidate) <= 1.0E-12D) {
                return;
            }
        }
        vectors.add(candidate);
    }

    private void appendExternalMovementDetails(
            DebugText.Builder sb, PredictionResult result, PredictionResult lastResult) {
        ExternalMovementUncertainty.Snapshot snapshot = ExternalMovementUncertainty.capture(result, lastResult);
        Vec3 positionOnlyDelta = result.getPositionOnlyDelta();
        if (!snapshot.hasExternalMove() && positionOnlyDelta.lengthSqr() <= 1.0E-14) {
            return;
        }

        sb.append("\n\n======= external movement uncertainty =======\n\n");
        sb.append("Target-space max abs external delta: ")
                .append(ExternalMovementUncertainty.formatVector(snapshot.maxAbsTargetDelta()))
                .append('\n');
        sb.append("Client/raw max abs position-only delta: ")
                .append(ExternalMovementUncertainty.formatVector(snapshot.maxAbsClientPositionOnlyDelta()))
                .append('\n');
        sb.append("Closest trace position-only delta: ")
                .append(ExternalMovementUncertainty.formatVector(positionOnlyDelta))
                .append('\n');

        if (snapshot.hasExternalMove()) {
            SimpleCollisionBox allowedTarget =
                    snapshot.combinedTargetEnvelopeCopy().offset(result.getInitialStartingVel());
            sb.append("Allowed target-space movement envelope around starting velocity: ")
                    .append(ExternalMovementUncertainty.formatBox(allowedTarget))
                    .append('\n');
        }

        sb.append("Combined target-space external envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.combinedTargetEnvelope()))
                .append('\n');
        sb.append("Combined client/raw position-only envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.combinedClientPositionOnlyEnvelope()))
                .append('\n');
        sb.append("Last tick piston target-space envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.lastPistonTargetEnvelope()))
                .append('\n');
        sb.append("Last tick shulker target-space envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.lastShulkerTargetEnvelope()))
                .append('\n');
        sb.append("This tick piston target-space envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.currentPistonTargetEnvelope()))
                .append('\n');
        sb.append("This tick shulker target-space envelope: ")
                .append(ExternalMovementUncertainty.formatBox(snapshot.currentShulkerTargetEnvelope()))
                .append('\n');
        sb.append("Last stuck-speed multiplier: ")
                .append(ExternalMovementUncertainty.formatVector(
                        result.getSimulationContext().getLastStuckSpeed()))
                .append('\n');
    }

    private void appendNearbyEntityBoxes(DebugText.Builder sb, PredictionResult result) {
        SimpleCollisionBox queryBox = queryScratch.set(player.boundingBox).expand(3.0);
        PacketEntity movingEntity = result.getSimulationContext().getVehicle();

        sb.append("\nNearby packet entity boxes:\n");
        for (PacketEntity entity : player.compensatedEntities.entityMap.values()) {
            if (player.compensatedEntities.isUntrackedRider(entity)) continue;
            SimpleCollisionBox box = entity.getPossibleCollisionBoxes(entityBox, entityScratch);
            if (!box.isCollided(queryBox)) {
                continue;
            }

            sb.append("id=")
                    .append(entity.getEntityId())
                    .append(" type=")
                    .append(entity.type)
                    .append(" moving=")
                    .append(entity == movingEntity)
                    .append(" dead=")
                    .append(entity.isDead)
                    .append(" riding=")
                    .append(
                            entity.getRiding() == null
                                    ? "none"
                                    : entity.getRiding().getEntityId())
                    .append(" passengers=");
            if (entity.passengers.isEmpty()) {
                sb.append("[]");
            } else {
                sb.append('[');
                for (int i = 0; i < entity.passengers.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(entity.passengers.get(i).getEntityId());
                }
                sb.append(']');
            }
            sb.append(" box=").append(box).append('\n');
        }
    }

    private void appendStuckSpeedDebug(DebugText.Builder sb, String label, SimulationContext context) {
        if (context == null) {
            return;
        }

        sb.append('\n').append(label).append(": ");
        Collisions.appendStuckSpeedSources(
                sb, player, context.getFromMaximumExtent(), context.getToMaximumExtent(), context.getTarget());
    }

    /**
     * Where the player was: {@code world} is null without a platform player, and {@code marks} notes an exempt or
     * teleport tick after the world's name.
     */
    private record Location(double x, double y, double z, float xRot, float yRot, String world, String marks) {
        static String marks(boolean exempt, boolean teleport) {
            if (exempt) return teleport ? " exempt! teleport!" : " exempt!";
            return teleport ? "  teleport!" : " ";
        }
    }

    /**
     * The last {@value #CAPACITY} ticks of movement, oldest first, held as values and read back as frames. A vector of
     * exactly {@link Vec3} is held as its coordinates; any other, or null, is held as itself, since it may print more.
     * On the packet thread.
     */
    private static final class MovementHistory {
        private static final int CAPACITY = 40;
        /** Marks a held null vector. */
        private static final Vec3 NO_VECTOR = new Vec3(0, 0, 0);

        /** Per slot: predicted, actual and location coordinates. */
        private double[] coordinates;
        /** Per slot: xRot, yRot. */
        private float[] rotations;
        /** Per slot: predicted, actual; null where the coordinates hold the vector. */
        private Vec3[] vectors;

        private String[] worlds;
        private String[] marks;
        /** Per slot: the tick's {@link MovementFrame#state}. */
        private int[] states;

        private int head;
        private int size;
        /** Ticks added since the history began; the newest tick is the {@code added}th. */
        private long added;

        void add(
                Vec3 predicted,
                Vec3 actual,
                double x,
                double y,
                double z,
                float xRot,
                float yRot,
                String world,
                String marks,
                int state) {
            if (coordinates == null) {
                coordinates = new double[CAPACITY * 9];
                rotations = new float[CAPACITY * 2];
                vectors = new Vec3[CAPACITY * 2];
                worlds = new String[CAPACITY];
                this.marks = new String[CAPACITY];
                states = new int[CAPACITY];
            }
            int slot;
            if (size < CAPACITY) {
                slot = size++;
            } else {
                slot = head;
                head = head + 1 == CAPACITY ? 0 : head + 1;
            }
            hold(slot * 2, slot * 9, predicted);
            hold(slot * 2 + 1, slot * 9 + 3, actual);
            coordinates[slot * 9 + 6] = x;
            coordinates[slot * 9 + 7] = y;
            coordinates[slot * 9 + 8] = z;
            rotations[slot * 2] = xRot;
            rotations[slot * 2 + 1] = yRot;
            if (worlds[slot] != world) worlds[slot] = world;
            if (this.marks[slot] != marks) this.marks[slot] = marks;
            states[slot] = state;
            added++;
        }

        private void hold(int vector, int at, Vec3 value) {
            Vec3 held = value == null ? NO_VECTOR : value.getClass() == Vec3.class ? null : value;
            if (vectors[vector] != held) vectors[vector] = held;
            if (held != null) return;
            coordinates[at] = value.x;
            coordinates[at + 1] = value.y;
            coordinates[at + 2] = value.z;
        }

        int size() {
            return size;
        }

        long added() {
            return added;
        }

        /** The {@code index}th tick, oldest first. */
        MovementFrame frame(int index) {
            int slot = head + index;
            if (slot >= CAPACITY) slot -= CAPACITY;
            int at = slot * 9;
            return new MovementFrame(
                    vector(slot * 2, at),
                    vector(slot * 2 + 1, at + 3),
                    new Location(
                            coordinates[at + 6],
                            coordinates[at + 7],
                            coordinates[at + 8],
                            rotations[slot * 2],
                            rotations[slot * 2 + 1],
                            worlds[slot],
                            marks[slot]),
                    states[slot]);
        }

        private Vec3 vector(int vector, int at) {
            Vec3 held = vectors[vector];
            if (held == NO_VECTOR) return null;
            return held != null ? held : new Vec3(coordinates[at], coordinates[at + 1], coordinates[at + 2]);
        }
    }
}
