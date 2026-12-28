package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.EngineCheck;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

@ToString
@RunsUnheld
@ReadsRide
public class PacketModHandler extends Check implements EngineCheck, PostPredictionListener {
    /** A later velocity replaces the client's delta movement, so only the newest overridden ones stay candidates. */
    static final int MAX_OVERRIDDEN_VELS = 16;

    /** LocalPlayer#onGameModeChanged zeroes the Y of every impulse the client wrote before that PlayerInfo update. */
    private long verticalResetSequence = Long.MIN_VALUE;

    double offsetToFlag;
    double maxAdvantage, immediate, ceiling, multiplier;

    @Getter
    double threshold;

    public transient List<TransactionVel> overriddenVels = new ArrayList<>();
    public TransactionVel firstBread = null;
    public transient TransactionVel secondBread = null;

    @Getter
    public transient TransactionVel lastSent = null;

    /** Java impulses in send order, from the oldest the client has not proven. */
    private final transient ArrayDeque<TransactionVel> unproven = new ArrayDeque<>();

    @Getter
    boolean canTickSkip = false;

    @Setter
    boolean isSetbackVal = false;

    public PacketModHandler(CultPlayer cultPlayer, CheckInfo info) {
        super(cultPlayer, info);
    }

    @Override
    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        if (firstBread == null && secondBread == null) return;

        PredVector start = result.getInitialStartingVel();
        boolean isPointThree = (start.hasPacketModifier(firstBread) || start.hasPacketModifier(secondBread))
                && result.getSimulationContext().isTestingPointThree()
                && result.getOffset() < player.getMovementThreshold();

        if (isPointThree) {
            canTickSkip = true;
        }
        if (result.getSimulationContext().isTestingPointThree()) return;

        double flags = result.getFlagSeverity();

        if (result.getInitialStartingVel().hasPacketModifier(secondBread)) {
            secondBread.addOffset(flags);
        } else if (result.getInitialStartingVel().hasPacketModifier(firstBread)) {
            firstBread.addOffset(flags);
        }
    }

    @Override
    public void reload() {
        super.reload();
        offsetToFlag = getConfig().getDoubleElse(getConfigName() + ".threshold", 0.001);
        String advantageConfigPath = getAdvantageConfigPath();
        this.maxAdvantage = getConfig().getDoubleElse(advantageConfigPath + ".max-advantage", 1);
        this.immediate = getConfig().getDoubleElse(advantageConfigPath + ".immediate-setback-threshold", 0.01);
        this.multiplier = getConfig().getDoubleElse(advantageConfigPath + ".setback-decay-multiplier", 0.98);
        this.ceiling = getConfig().getDoubleElse(advantageConfigPath + ".max-ceiling", 2);
    }

    protected String getAdvantageConfigPath() {
        return getConfigName();
    }

    private void handleAllDoneWithVels() {
        this.secondBread = null;
        overriddenVels.clear();

        // We don't need to flag this anymore
        if (lastSent != null && player.lastTransactionReceived.get() > lastSent.getTransaction()) {
            lastSent = null;
        }
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        this.wasExempt = false;
        if (predictionComplete.isTeleport() && player.isBedrockMovement()) {
            TeleportData teleport = predictionComplete.getPredictionResult().getSetBackData();
            // The Bedrock wire order, not the eventual auth-input arrival, determines
            // which motion the teleport replaces. Keep later motion for this actor tick.
            firstBread = afterBedrockTeleport(firstBread, teleport);
            secondBread = afterBedrockTeleport(secondBread, teleport);
            lastSent = afterBedrockTeleport(lastSent, teleport);
            overriddenVels.removeIf(velocity -> afterBedrockTeleport(velocity, teleport) == null);
            return;
        }
        if (predictionComplete.isTeleport()) {
            handleTeleport(predictionComplete.getPredictionResult().getSetBackData());
            // A velocity the teleport carries through is the client's delta movement for its next tick.
            if (this.wasExempt) handleAllDoneWithVels();
            return;
        }

        if (player.isBedrockMovement() && predictionComplete.getPreparedCommit() != null) {
            // The server applies the selected velocity; client convergence is tracked separately.
            var selected = predictionComplete.getPredictionResult().getInitialStartingVel();
            if (firstBread != null && selected.hasPacketModifier(firstBread)) {
                firstBread.setConsumed(true);
                firstBread = null;
            }
            handleAllDoneWithVels();
            return;
        }

        final boolean possibleSkip = this.canTickSkip;
        // If there is a velocity going to 0, and the player moved slow enough to reach 0, assume movement skipped.
        if (this.canTickSkip) {
            this.canTickSkip = false;
            if (this.firstBread != null) this.firstBread.addOffset(0);
            if (this.secondBread != null) this.secondBread.addOffset(0);
        }

        if (predictionComplete.getPredictionResult().getInitialStartingVel().hasPacketModifier(this.firstBread)) {
            List<PredictionResult> realities =
                    predictionComplete.getPredictionResult().getRealities();
            boolean hasValidNonBreadVector = false;

            for (PredictionResult vector : realities) {
                if (!vector.getInitialStartingVel().hasPacketModifier(this.firstBread)
                        && vector.getFlagSeverity() == 0) {
                    hasValidNonBreadVector = true;
                    break;
                }
            }
            // Prevent abuse by replaying the first bread over and over
            if (!hasValidNonBreadVector) {
                this.firstBread.setConsumed(true);
                this.firstBread = null;
            }
        }

        boolean usedSecondBread =
                predictionComplete.getPredictionResult().getInitialStartingVel().hasPacketModifier(this.secondBread);

        // A pending correction replaces the state an exempt move starts from. On a column the server has unloaded the
        // client may still collide with blocks the prediction lacks. MovementGate withholds both moves.
        var setbacks = player.getSetbackTeleportUtil();
        boolean unjudged =
                predictionComplete.isExempt() && (setbacks.isPendingSetback() || setbacks.tooFarFromUnloadedChunk());
        if (this.secondBread != null
                && this.secondBread.getOffset() > offsetToFlag
                && !unjudged
                && !player.compensatedEntities.getSelf().isDead
                && player.gamemode != GameMode.SPECTATOR) {
            // TODO: Perhaps if the velocity overrode other velocities, we flag multiple times?
            // TODO: Perhaps add maximum latency for velocity.
            if (player.getSetbackTeleportUtil().isDebug()) {
                LogUtil.info("Velocity flag: " + this.secondBread.getOffset() + " skip=" + possibleSkip);
            }
            if (!this.secondBread.isSetbackVel()) {
                final double offset = this.secondBread.getOffset();
                this.threshold = Math.min(this.threshold + offset, ceiling);
                String offsetDescription =
                        offset == Double.MAX_VALUE ? "ignored" : NumFormatter.formatNumberStandard(offset);
                boolean flagged = flag(
                        "offset=" + offsetDescription + " threshold=" + NumFormatter.formatNumberStandard(threshold));
                if (flagged && (offset >= immediate || threshold >= maxAdvantage)) {
                    setbackIfAboveSetbackVL();
                }

            } else { // We still need to increase violations.
                player.getSetbackTeleportUtil().executeViolationSetback(this);
            }
        }

        if (this.secondBread != null && offsetToFlag > this.secondBread.getOffset()) {
            threshold *= multiplier;
        }

        handleAllDoneWithVels();
    }

    private TransactionVel afterBedrockTeleport(TransactionVel velocity, TeleportData teleport) {
        if (velocity == null || teleport == null) return null;
        long revision = teleport.getBedrockTransportRevision();
        if (revision >= 0 && velocity.getBedrockTeleportRevision() >= revision) return velocity;
        velocity.setConsumed(true);
        return null;
    }

    public void exempt() {
        handleTeleport(null);
    }

    private boolean wasExempt = false;

    private void markVelocityOverriddenByTeleport() {
        // The teleport overrode this velocity completely, don't bother with it
        this.secondBread = null;
        this.wasExempt = true;
    }

    public void handleTeleport(TeleportData data) {
        if (data == null) {
            markVelocityOverriddenByTeleport();
        } else {
            if (!hasRelativeDelta(data)) {
                markVelocityOverriddenByTeleport();
                return;
            }
            // MCP-Reborn ClientPacketListener#setValuesFromPositionPacket
            // applies PositionMoveRotation#calculateAbsolute to the current
            // delta movement. Relative delta flags preserve packet-applied
            // client velocity through the teleport, one axis at a time.
            transformPendingPacketVelocities(data);
        }
    }

    private boolean hasRelativeDelta(TeleportData data) {
        return data.isRelativeDeltaX() || data.isRelativeDeltaY() || data.isRelativeDeltaZ();
    }

    private void transformPendingPacketVelocities(TeleportData data) {
        if (shouldTransformPacketVelocity(data, this.secondBread)) {
            this.secondBread.setVel(transformPendingPacketVelocity(data, this.secondBread));
        }
        if (shouldTransformPacketVelocity(data, this.firstBread)) {
            this.firstBread.setVel(transformPendingPacketVelocity(data, this.firstBread));
        }
        for (TransactionVel overriddenVel : this.overriddenVels) {
            if (shouldTransformPacketVelocity(data, overriddenVel)) {
                // MovementModifiers starts from each overridden vector as a whole delta movement.
                overriddenVel.setVel(data.applyToVelocity(overriddenVel.getVel()));
            }
        }
    }

    private boolean shouldTransformPacketVelocity(TeleportData data, TransactionVel velocity) {
        return velocity != null && velocity.getTransaction() <= data.getTransaction();
    }

    private Vec3 transformPendingPacketVelocity(TeleportData data, TransactionVel velocity) {
        // A replacement becomes the whole delta movement; an explosion's addend takes only the linear part.
        return velocity.isVelocity()
                ? data.applyToVelocity(velocity.getVel())
                : data.transformInheritedVelocity(velocity.getVel());
    }

    protected boolean shouldUseBundledProof() {
        return MovementProfiles.forPlayer(player).shouldUseBundledPacketProof(player);
    }

    protected <R extends ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket>
            CultPlayer.TrackedTransaction bundlePacketWithTrailingTransaction(PacketSendEvent<R> event, R packet) {
        CultPlayer.TrackedTransaction transaction = player.appendTrailingProofTransaction(event);
        if (transaction == null) return null;
        // The original record must keep its bytes: legacy velocity quantization is lossy.
        if (packet != event.getOriginalPacket()) event.replace(packet);
        return transaction;
    }

    protected int handleEvent(Vec3 playerVelocity, boolean isVel, PacketSendEvent<?> event, int sourceEntityId) {
        // Wrap velocity between two transactions, matching Cult3.0-clean's
        // uncertainty model for clients where the packet is not bundle-proven.
        int transaction = registerTransactionSandwich(playerVelocity, isVel, sourceEntityId);
        TransactionVel velocity = lastSent;
        event.getTasksAfterSend().add(() -> velocity.setProofTransaction(player.sendTrailingTransaction()));
        return transaction;
    }

    public int handleDebugPseudoEvent(Vec3 playerVelocity, boolean isVel, int sourceEntityId) {
        player.sendTransaction();
        int transaction = registerTransactionSandwich(playerVelocity, isVel, sourceEntityId);
        lastSent.setProofTransaction(player.sendTransactionAndGetId());
        return transaction;
    }

    protected int registerTransactionSandwich(Vec3 playerVelocity, boolean isVel, int sourceEntityId) {
        int transaction = player.lastTransactionSent.get();
        TransactionVel velocity = new TransactionVel(
                playerVelocity, transaction, isVel, isSetbackVal, sourceEntityId, player.nextImpulseSequence());
        sent(velocity);
        player.latencyUtils.addRealTimeTaskWithNextTransaction(
                transaction,
                () -> makeVelocityPossible(velocity, playerVelocity),
                () -> confirmVelocity(velocity, playerVelocity));
        return transaction + 1;
    }

    /** LocalPlayer#onGameModeChanged to spectator, written after every impulse sent before {@code sequence}. */
    public void resetVerticalBefore(long sequence) {
        verticalResetSequence = Math.max(verticalResetSequence, sequence);
        resetVertical(firstBread);
        resetVertical(secondBread);
        resetVertical(lastSent);
        overriddenVels.forEach(this::resetVertical);
    }

    private void resetVertical(TransactionVel velocity) {
        if (velocity != null) velocity.setVel(resetVertical(velocity, velocity.getVel()));
    }

    private Vec3 resetVertical(TransactionVel velocity, Vec3 original) {
        return velocity.getOutboundSequence() < verticalResetSequence ? original.with(Direction.Axis.Y, 0) : original;
    }

    protected void makeVelocityPossible(TransactionVel velocity, Vec3 originalVelocity) {
        if (!velocity.isVelocity()) {
            Vec3 original = resetVertical(velocity, originalVelocity);
            if (shouldCarryPreviousPacketModifier(secondBread, false, velocity)) {
                velocity.setVel(original.add(secondBread.getVel()));
            } else if (original != originalVelocity) velocity.setVel(original);
        } else resetVertical(velocity);
        firstBread = velocity;
    }

    protected void confirmVelocity(TransactionVel velocity, Vec3 originalVelocity) {
        // The callback owns this entry. A later write may already occupy firstBread.
        if (velocity.isConsumed()) return;
        if (velocity.isVelocity() && !player.isBedrockMovement()) {
            // Entity#lerpMotion replaces the whole delta. Once proven, it leaves no earlier
            // explosion for this travel to take, even when one ping proves both packets.
            ExplosionHandler explosions = player.checkManager.getExplosionHandler();
            if (explosions.secondBread != null
                    && TransactionVel.compareClientOrder(explosions.secondBread, velocity) < 0) {
                explosions.secondBread = null;
            }
        }
        if (secondBread != null
                && velocity.isVelocity()
                && shouldCarryPreviousPacketModifier(secondBread, true, velocity)) {
            if (overriddenVels.size() >= MAX_OVERRIDDEN_VELS) overriddenVels.remove(0);
            overriddenVels.add(secondBread);
        }
        if (!velocity.isVelocity()) {
            Vec3 original = resetVertical(velocity, originalVelocity);
            velocity.setVel(
                    shouldCarryPreviousPacketModifier(secondBread, false, velocity)
                            ? original.add(secondBread.getVel())
                            : original);
        } else resetVertical(velocity);
        if (firstBread == velocity) firstBread = null;
        secondBread = velocity;
    }

    protected void handleEventAfterTransaction(
            Vec3 playerVelocity, boolean isVel, int transaction, int sourceEntityId) {
        if (transaction <= 0) return;
        TransactionVel velocity = new TransactionVel(
                playerVelocity, transaction, isVel, isSetbackVal, sourceEntityId, player.nextImpulseSequence());
        sent(velocity);
        player.latencyUtils.addRealTimeTask(transaction, () -> confirmVelocity(velocity, playerVelocity));
    }

    /** {@code velocity} is the newest impulse the server sent the player. */
    protected void sent(TransactionVel velocity) {
        lastSent = velocity;
        oldestUnproven();
        unproven.addLast(velocity);
    }

    /** The oldest impulse the client has not proven, or null; the client proves them in send order. */
    public TransactionVel oldestUnproven() {
        while (!unproven.isEmpty() && proven(unproven.peekFirst())) unproven.pollFirst();
        return unproven.peekFirst();
    }

    /** Leaves every impulse sent so far out of {@link #oldestUnproven}. */
    public void forgetUnproven() {
        unproven.clear();
    }

    private boolean proven(TransactionVel velocity) {
        return player.lastTransactionReceived.get()
                >= Math.max(velocity.getTransaction(), velocity.getProofTransaction());
    }

    private boolean shouldCarryPreviousPacketModifier(
            TransactionVel previous, boolean currentIsVelocity, TransactionVel current) {
        if (previous == null) {
            return false;
        }

        // MCP-Reborn applies velocity/explosion packets immediately to delta movement,
        // then LocalPlayer#tick consumes that delta before Minecraft#tick sends
        // ServerboundClientTickEndPacket. Once Cult has seen that tick-end after the
        // packet's proof transaction, the previous modifier is already consumed. Before the
        // client has loaded, LocalPlayer#tick returns at once and only Entity#rideTick zeroes
        // the delta, so an explosion's Entity#push adds to a push before an unridden tick; a
        // velocity's Entity#lerpMotion replaces the delta at any tick. A push the client's own
        // tick applies after its travel is consumed by the next tick.
        int consumedThrough = currentIsVelocity || player.isBedrockMovement()
                ? player.packetStateData.lastClientTickEndTransaction
                : player.packetStateData.lastDeltaConsumedTickEndTransaction;
        if (previous.isAppliedAfterTravel()
                ? player.packetStateData.acceptedClientTick >= previous.getConsumedAtClientTick()
                : consumedThrough >= previous.getTransaction()) {
            return false;
        }

        // ClientboundSetEntityMotionPacket calls setDeltaMovement, so a velocity
        // packet after an explosion replaces the earlier explosion delta. Do not
        // fold that earlier explosion into the next explosion; MovementModifiers
        // will apply the newer velocity as the replacement state.
        return currentIsVelocity || !hasVelocityOverrideBetween(previous, current);
    }

    private boolean hasVelocityOverrideBetween(TransactionVel previous, TransactionVel current) {
        KnockbackHandler knockbackHandler = player.checkManager.getKnockbackHandler();
        return isVelocityOverrideBetween(previous, knockbackHandler.firstBread, current)
                || isVelocityOverrideBetween(previous, knockbackHandler.secondBread, current);
    }

    private boolean isVelocityOverrideBetween(
            TransactionVel previous, TransactionVel velocity, TransactionVel current) {
        return velocity != null
                && velocity.isVelocity()
                && TransactionVel.compareClientOrder(velocity, previous) > 0
                && TransactionVel.compareClientOrder(velocity, current) <= 0;
    }

    public boolean hasPacketVelocity() {
        return firstBread != null || secondBread != null;
    }

    /**
     * {@link #lastSent} if the client tick being predicted began with it applied, else null. Minecraft#runTick handles
     * a Java velocity's bundle, proof ping included, before it ticks; a push applied after travel is taken next tick.
     */
    public TransactionVel lastSentAppliedBeforeTick() {
        TransactionVel sent = lastSent;
        if (sent == null || player.isBedrockMovement()) return null;
        if (sent.isAppliedAfterTravel()) {
            return player.packetStateData.acceptedClientTick + 1 >= sent.getConsumedAtClientTick() ? sent : null;
        }
        // A velocity whose trailing ping could not be sent has no proof.
        int proof = sent.getProofTransaction();
        return proof >= sent.getTransaction() && player.lastTransactionReceived.get() >= proof ? sent : null;
    }

    public void clearVelocitiesFromSourceEntity(int entityId) {
        if (firstBread != null && firstBread.getSourceEntityId() == entityId) {
            firstBread.setConsumed(true);
            firstBread = null;
        }
        if (secondBread != null && secondBread.getSourceEntityId() == entityId) {
            secondBread = null;
        }
        if (lastSent != null && lastSent.getSourceEntityId() == entityId) {
            lastSent = null;
        }
        overriddenVels.removeIf(vel -> vel.getSourceEntityId() == entityId);
        unproven.removeIf(vel -> vel.getSourceEntityId() == entityId);
    }
}
