package ac.cult.cultac.manager.player.setback;

import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMovementCorrection;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.VehicleTeleportData;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/**
 * Vehicle teleports and their answers. ClientPacketListener#handleMoveVehicle answers a move_vehicle for the vehicle
 * the client controls with its exact position, or does not move it within its 1.0E-5 no-snap window; a vehicle the
 * client does not control needs no answer.
 *
 * <ul>
 *   <li>Only the packet handler's echo completes a vehicle teleport, never a ticked move.
 *   <li>A Java client's echo completes a Cult vehicle correction only after it answers the ping sent before it.
 *   <li>A snap nudge and the resync behind it are answered as a pair, in order, before the ping that follows them;
 *       a nudge answered alone returns the vehicle to the last safe position.
 *   <li>A Cult vehicle correction the client can no longer answer, because it left the vehicle, moves the player
 *       instead, with no vehicle velocity.
 *   <li>A Cult vehicle correction of a Java passenger behind the vehicle's first needs no answer; it ends at the ping
 *       after it.
 *   <li>A Cult vehicle correction ignored until the server had the player on another vehicle is not sent again for
 *       that vehicle; it moves the player once the client is off.
 *   <li>A Bedrock vehicle correction interrupted by a dismount moves the player to where it rode the corrected
 *       vehicle.
 * </ul>
 */
public final class VehicleTeleportTracker {
    // ClientPacketListener#handleMoveVehicle snaps the vehicle only to a position farther from it than this.
    private static final double NO_SNAP_DISTANCE = 1.0E-5F;

    private final CultPlayer player;
    private final CorrectionState corrections;
    private final SafePositionTracker safePositions;
    private final CorrectionReissue reissue;
    private final Supplier<BedrockCoordinateFrame> bedrockFrame;

    public VehicleTeleportTracker(
            CultPlayer player,
            CorrectionState corrections,
            SafePositionTracker safePositions,
            CorrectionReissue reissue,
            Supplier<BedrockCoordinateFrame> bedrockFrame) {
        this.player = player;
        this.corrections = corrections;
        this.safePositions = safePositions;
        this.reissue = reissue;
        this.bedrockFrame = bedrockFrame;
    }

    private final ConcurrentLinkedQueue<VehicleTeleport> vehicleTeleports = new ConcurrentLinkedQueue<>();
    // A required vehicle setback whose vehicle teleport was dropped, kept until the client is off the vehicle.
    private SetBackData droppedVehicleSetback = null;
    private volatile BedrockVehicleSetback bedrockVehicleSetback;
    // The resync behind an answered snap nudge: the client's next vehicle move must be its echo.
    private VehicleTeleport resyncAfterNudge;

    /**
     * @param x - Player X position
     * @param y - Player Y position
     * @param z - Player Z position
     * @return - Whether the player has completed a teleport by being at this position
     */
    public TeleportAcceptData checkVehicleTeleportQueue(Integer vehicleId, double x, double y, double z) {
        return checkVehicleTeleportQueue(vehicleId, x, y, z, false);
    }

    /**
     * @param tickMove whether LocalPlayer#sendChanges sent the packet after the rider's Rot, which no
     *     ClientPacketListener response is
     */
    public TeleportAcceptData checkVehicleTeleportQueue(
            Integer vehicleId, double x, double y, double z, boolean tickMove) {
        TeleportAcceptData acceptData = new TeleportAcceptData();

        int lastTransaction = player.lastTransactionReceived.get();

        while (true) {
            VehicleTeleport teleportPos = vehicleTeleports.peek();
            if (teleportPos == null) break;
            // Bedrock corrections complete after rewind prediction, without a Java position echo.
            if (teleportPos.rewind()) break;
            if (vehicleId != null && teleportPos.vehicleId() != vehicleId) {
                if (lastTransaction >= teleportPos.transaction()) {
                    keepRequired(List.of(vehicleTeleports.poll()));
                    continue;
                }
                break;
            }
            if (vehicleId == null && serverMovedOnFrom(teleportPos) && !reachedMove(teleportPos)) break;

            Vec3 position = teleportPos.position();
            double tolerance = answerTolerance(teleportPos);

            // A set_passengers that carries a mount resync takes a ping of its own written after the resync packets,
            // so ClientPacketListener#handleMoveVehicle answers the nudge and the resync behind it before that ping.
            if (teleportPos == resyncAfterNudge) {
                resyncAfterNudge = null;
                vehicleTeleports.poll();
                if (!tickMove && matchesVehicleTeleportPosition(position, x, y, z, tolerance)) {
                    return completeVehicleTeleport(teleportPos);
                }
                if (!serverMovedOnFrom(teleportPos)) reissue.resyncVehicle("vehicle-snap-nudge-unanswered");
                return acceptData;
            }
            if (teleportPos.snapNudge() && !tickMove && matchesVehicleTeleportPosition(position, x, y, z, tolerance)) {
                vehicleTeleports.poll();
                VehicleTeleport resync = vehicleTeleports.peek();
                boolean paired = resync != null
                        && resync.vehicleId() == teleportPos.vehicleId()
                        && resync.transaction() == teleportPos.transaction();
                if (lastTransaction >= teleportPos.transaction()) {
                    if (paired) vehicleTeleports.poll();
                    if (!serverMovedOnFrom(teleportPos)) reissue.resyncVehicle("vehicle-snap-nudge-unanswered");
                    return acceptData;
                }
                if (paired) resyncAfterNudge = resync;
                return completeVehicleTeleport(teleportPos);
            }

            if (reissue.isDebug()) {
                LogUtil.info("Vehicle queue: id: " + teleportPos.vehicleId() + " pt: " + teleportPos.transaction()
                        + " lt: " + lastTransaction + " | x=" + (position.x - x) + " y=" + (position.y - y) + " z="
                        + (position.z - z));
            }

            // A Cult correction's move_vehicle follows its ping, and ClientPacketListener#handleMoveVehicle answers it
            // from the handler, so a Java client answers it only after that ping. Geyser moves a Bedrock rider's
            // vehicle itself, outside the client's ping order.
            if (!player.isBedrockMovement()
                    && isRequiredSetbackVehicleTeleport(teleportPos)
                    && lastTransaction < teleportPos.transaction()) {
                break;
            }

            if (matchesVehicleTeleportPosition(position, x, y, z, tolerance)) {
                if (!tickMove) {
                    final VehicleTeleport matchedEntry = vehicleTeleports.poll();
                    return completeVehicleTeleport(teleportPos);
                }
                // A ticking boat interpolates onto a TELEPORT_ENTITY target and the client sends no response for it.
                if (teleportPos.state() != null
                        && !isRequiredSetbackVehicleTeleport(teleportPos)
                        && lastTransaction >= teleportPos.transaction()) {
                    vehicleTeleports.poll();
                    continue;
                }
            }

            // MCP-Reborn sends exact MoveVehicle responses from the packet
            // handler for local-authoritative vehicle teleports. A coordinate
            // match above is proof; otherwise wait for transaction ordering.
            if (lastTransaction < teleportPos.transaction()) {
                break;
            } else if (lastTransaction > teleportPos.transaction() + 1) {
                boolean ignoredRequiredSetbackVehicleTeleport = isRequiredSetbackVehicleTeleport(teleportPos);
                final VehicleTeleport ignoredEntry = vehicleTeleports.poll();

                // A correction written now places the vehicle the server has the player on, not the one this was for.
                if (serverMovedOnFrom(ignoredEntry)) {
                    if (ignoredRequiredSetbackVehicleTeleport) droppedVehicleSetback = corrections.required();
                } else if (ignoredRequiredSetbackVehicleTeleport) {
                    reissue.resendIgnored("vehicle-position-ignored");
                }

                // Vehicles have terrible netcode so just ignore it if the teleport wasn't from us setting the player
                // back
                // Players don't have to respond to vehicle teleports if they aren't controlling the entity anyways
                continue;
            }

            break;
        }

        return acceptData;
    }

    /** The vehicle of the next move the client has to answer, if it answers that move from this position. */
    @Nullable
    public Integer nextAnswerFrom(Vec3 at) {
        int lastTransaction = player.lastTransactionReceived.get();
        for (VehicleTeleport next : vehicleTeleports) {
            if (next.rewind() || !reachedMove(next)) return null;
            if (matchesVehicleTeleportPosition(next.position(), at.x, at.y, at.z, answerTolerance(next)))
                return next.vehicleId();
            // Past the ping after it, the client has handled a move it does not answer.
            if (lastTransaction <= next.transaction() + 1) return null;
        }
        return null;
    }

    /** Whether the client answered the ping before {@code teleport}, which it does before it handles the move. */
    private boolean reachedMove(VehicleTeleport teleport) {
        return player.lastTransactionReceived.get() >= teleport.transaction() - 1;
    }

    /** Whether the server sent a mount, or the removal of this vehicle, behind {@code teleport}. */
    private boolean serverMovedOnFrom(VehicleTeleport teleport) {
        if (player.isBedrockMovement()) return false;
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        Integer serverVehicle = vehicles.serverPlayerVehicle;
        return serverVehicle == null
                || serverVehicle != teleport.vehicleId()
                || vehicles.seatedAgainAfter(teleport.transaction());
    }

    /** A required correction among {@code dropped} stays pending until the client is off its vehicle. */
    private void keepRequired(List<VehicleTeleport> dropped) {
        if (!player.isBedrockMovement() && dropped.stream().anyMatch(this::isRequiredSetbackVehicleTeleport)) {
            droppedVehicleSetback = corrections.required();
        }
    }

    private double answerTolerance(VehicleTeleport teleport) {
        return player.lastTransactionReceived.get() < teleport.unsnappedFrom()
                ? 0.0D
                : teleport.responseDistanceTolerance();
    }

    private TeleportAcceptData completeVehicleTeleport(VehicleTeleport teleport) {
        TeleportAcceptData accepted = new TeleportAcceptData();
        TeleportData data =
                new TeleportData(teleport.position(), new RelativeFlag(0), player.lastTransactionReceived.get(), 0);
        if (reissue.isDebug()) {
            LogUtil.info("Vehicle queue accepted (size: " + vehicleTeleports.size() + ")");
        }
        SetBackData required = corrections.required();
        if (required != null && required.getTeleportData().getTransaction() == teleport.transaction()) {
            if (reissue.isDebug()) {
                LogUtil.info("Removed vehicle blockOffsets, previous=" + corrections.isBlockingOffsets());
            }
            corrections.complete(required);
            accepted.setSetback(required);
            data = required.getTeleportData();
        }
        accepted.setTeleportData(data);
        // The answer is forwarded at the queued target, never at the client's coordinates near it.
        accepted.setForwardedPosition(teleport.position());
        accepted.setVehicleTeleportData(teleport.state());
        accepted.setSnapYaw(teleport.snapYaw());
        accepted.setTeleport(true);
        return accepted;
    }

    private boolean matchesVehicleTeleportPosition(
            Vec3 position, double x, double y, double z, double responseDistanceTolerance) {
        return (matchesVehicleTeleportCoordinate(position.x, x)
                        && matchesVehicleTeleportCoordinate(position.y, y)
                        && matchesVehicleTeleportCoordinate(position.z, z))
                || matchesVehicleTeleportDistance(position, x, y, z, responseDistanceTolerance);
    }

    private boolean matchesVehicleTeleportCoordinate(double expected, double actual) {
        if (!Double.isFinite(expected) || !Double.isFinite(actual)) {
            return false;
        }

        // Cult sometimes reconstructs the same vanilla vehicle coordinate from
        // its collision-box shadow. One ULP covers that arithmetic representation
        // drift without accepting any measurable movement.
        return expected == actual || Math.abs(expected - actual) <= Math.max(Math.ulp(expected), Math.ulp(actual));
    }

    private boolean matchesVehicleTeleportDistance(Vec3 expected, double x, double y, double z, double tolerance) {
        if (tolerance <= 0.0D || !Double.isFinite(tolerance)) {
            return false;
        }
        if (!Double.isFinite(expected.x)
                || !Double.isFinite(expected.y)
                || !Double.isFinite(expected.z)
                || !Double.isFinite(x)
                || !Double.isFinite(y)
                || !Double.isFinite(z)) {
            return false;
        }
        // MCP-Reborn ClientPacketListener#handleMoveVehicle only snaps when the
        // packet is farther than 1.0E-5 from the current interpolation position.
        // The queued response for that clientbound packet, a mount resync's included, is therefore bounded to
        // the same no-snap radius; other vehicle teleports pass zero tolerance.
        return expected.distanceTo(new Vec3(x, y, z)) <= tolerance;
    }

    private boolean isRequiredSetbackVehicleTeleport(VehicleTeleport teleport) {
        return corrections.isAwaiting(teleport.transaction());
    }

    public void addVehicleTeleport(int vehicleId, int transaction, Vec3 position) {
        addVehicleTeleport(vehicleId, transaction, position, null);
    }

    public void addVehicleTeleport(int vehicleId, int transaction, Vec3 position, double responseDistanceTolerance) {
        addVehicleTeleport(vehicleId, transaction, position, null, responseDistanceTolerance);
    }

    public void addVehicleTeleport(int vehicleId, int transaction, Vec3 position, VehicleTeleportData state) {
        addVehicleTeleport(vehicleId, transaction, position, state, 0.0D);
    }

    public void addVehicleTeleport(
            int vehicleId,
            int transaction,
            Vec3 position,
            VehicleTeleportData state,
            double responseDistanceTolerance) {
        if (player.isBedrockMovement()
                && ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl.isSupported(
                        player.compensatedEntities.getEntity(vehicleId))) {
            Vec3 local = bedrockFrame.get().toLocal(position);
            position = bedrockFrame.get().toWorld(new Vec3((float) local.x, (float) local.y, (float) local.z));
            responseDistanceTolerance = 0.0D;
        }
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId,
                transaction,
                position,
                state,
                responseDistanceTolerance,
                Integer.MIN_VALUE,
                false,
                false,
                Float.NaN));
    }

    /**
     * A ClientboundMoveVehicle of the server's, which ClientPacketListener#handleMoveVehicle answers by snapping the
     * vehicle to {@code position} and {@code yaw}.
     */
    public void addVehicleSnap(
            int vehicleId, int transaction, Vec3 position, float yaw, double responseDistanceTolerance) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId,
                transaction,
                position,
                null,
                responseDistanceTolerance,
                Integer.MIN_VALUE,
                false,
                false,
                yaw));
    }

    /**
     * A Java mount resync, answered as {@link #addVehicleSnap}. {@code transaction} is the first ping after it: an
     * answer that is not at {@code position}, from a vehicle too close to it to snap, follows the pong before that one.
     */
    public void addMountResync(int vehicleId, int transaction, Vec3 position, float yaw) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, position, null, noSnapDistance(), transaction - 1, false, false, yaw));
    }

    /**
     * A Java mount resync's snap nudge, answered only together with the resync queued right behind it, at the same
     * transaction.
     */
    public void addSnapNudge(int vehicleId, int transaction, Vec3 position, float yaw) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, position, null, noSnapDistance(), transaction - 1, false, true, yaw));
    }

    /** Drops a mount's resync, and its snap nudge, that the client has not answered before their ping. */
    public boolean dropMountResync(int vehicleId, int transaction) {
        boolean dropped = vehicleTeleports.removeIf(
                teleport -> teleport.vehicleId() == vehicleId && teleport.transaction() == transaction);
        if (dropped) resyncAfterNudge = null;
        return dropped;
    }

    /**
     * Drops the move_vehicle of {@code vehicleId} to {@code position} if the client, which has answered the ping
     * {@code transaction} written behind it, has not answered it: the next answer is for another packet.
     */
    public void dropUnanswered(int vehicleId, int transaction, Vec3 position) {
        vehicleTeleports.removeIf(teleport -> teleport.vehicleId() == vehicleId
                && teleport.transaction() == transaction
                && !teleport.snapNudge()
                && teleport.position().equals(position));
    }

    /** How far from a move_vehicle's position the client can leave the vehicle: nowhere if it always snaps. */
    private double noSnapDistance() {
        return player.compensatedEntities.vehicles.comparesMoveVehicleWithClientPosition() ? NO_SNAP_DISTANCE : 0.0D;
    }

    public void addBedrockVehicleTeleport(int vehicleId, int transaction, Vec3 position) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, position, null, 0.0D, Integer.MIN_VALUE, true, false, Float.NaN));
    }

    /** Receipt alone cannot complete a rewind. Called only after movement from the corrected state passes. */
    public boolean completeBedrockMovementCorrection(BedrockMovementCorrection correction) {
        if (!player.isBedrockMovement()) return false;
        if (correction.teleportTransaction() < 0) return true;
        if (player.lastTransactionReceived.get() < correction.teleportTransaction()) return false;
        for (VehicleTeleport teleport : vehicleTeleports) {
            // A refresh targets the current simulated tick, not the original teleport position.
            if (teleport.rewind()
                    && teleport.vehicleId() == correction.vehicleId()
                    && teleport.transaction() == correction.teleportTransaction()
                    && vehicleTeleports.remove(teleport)) {
                completeVehicleTeleport(teleport);
                return true;
            }
        }
        // A repeated correction can refer to a teleport already completed by an earlier packet.
        SetBackData required = corrections.required();
        return required == null
                || required.isComplete()
                || required.getTeleportData().getTransaction() != correction.teleportTransaction();
    }

    public void clearVehicleTeleports() {
        if (!player.isBedrockMovement() && vehicleTeleports.stream().anyMatch(this::isRequiredSetbackVehicleTeleport)) {
            droppedVehicleSetback = corrections.required();
        }
        vehicleTeleports.clear();
        resyncAfterNudge = null;
        if (player.bedrockState != null) {
            player.runSafely(() -> player.bedrockState.movementCorrections.clear());
        }
        reissueDroppedVehicleSetback();
    }

    /** The client read the correction behind the ping {@code transaction} in a seat that answers no vehicle move. */
    public void correctionNeedsNoAnswer(int transaction) {
        if (corrections.isAwaiting(transaction)) corrections.complete(corrections.required());
    }

    /**
     * Drops the unanswered moves of the vehicles {@code left} accepts. Called once the client has handled the passenger
     * change or removal at {@code transaction} that took it off them: until then it answers every move sent before.
     */
    public void dropAnswersOf(IntPredicate left, int transaction) {
        List<VehicleTeleport> unanswered = vehicleTeleports.stream()
                .filter(teleport -> teleport.transaction() <= transaction && left.test(teleport.vehicleId()))
                .toList();
        if (unanswered.isEmpty()) return;
        keepRequired(unanswered);
        vehicleTeleports.removeAll(unanswered);
        if (resyncAfterNudge != null && unanswered.contains(resyncAfterNudge)) resyncAfterNudge = null;
    }

    /**
     * A client off the corrected vehicle never answers its move, so a dropped vehicle setback moves the player
     * instead. Called where the client-visible graph leaves a vehicle.
     */
    public void reissueDroppedVehicleSetback() {
        SetBackData dropped = droppedVehicleSetback;
        if (dropped == null || player.getRidingVehicleId() != Integer.MIN_VALUE) return;
        droppedVehicleSetback = null;
        // A respawn places the player anew.
        if (corrections.required() != dropped
                || dropped.isComplete()
                || dropped.isPlugin()
                || safePositions.current() == null) return;
        if (player.isObserveOnly()) {
            reissue.release(new Vec3(player.x, player.y, player.z));
            return;
        }
        // Entity#rideTick zeroes a passenger's delta movement every ride tick and Entity#removeVehicle leaves it, so
        // the player leaves the vehicle without the vehicle's velocity.
        dropped.setVelocity(Vec3.ZERO);
        reissue.sendDismounted(dropped);
    }

    public void transferBedrockVehicleSetback(int previousVehicleId) {
        BedrockVehicleSetback pending = bedrockVehicleSetback;
        if (pending == null
                || pending.vehicleId() != previousVehicleId
                || corrections.required() != pending.setback()
                || !corrections.isPending()
                || player.compensatedEntities.getSelf().inVehicle()) return;
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        if (serverVehicle != null && player.compensatedEntities.vehicles.isServerPlayerPassengerOf(serverVehicle))
            return;

        clearVehicleTeleports();
        SetBackData previous = pending.setback();
        SetBackData replacement = new SetBackData(
                new TeleportData(pending.ridingPosition(), new RelativeFlag(0b11000), 0, 0),
                previous.getXRot(),
                previous.getYRot(),
                Vec3.ZERO,
                false,
                false,
                false);
        reissue.sendDismounted(replacement);
    }

    private record BedrockVehicleSetback(SetBackData setback, int vehicleId, Vec3 ridingPosition) {}

    private record VehicleTeleport(
            int vehicleId,
            int transaction,
            Vec3 position,
            VehicleTeleportData state,
            double responseDistanceTolerance,
            int unsnappedFrom,
            boolean rewind,
            boolean snapNudge,
            float snapYaw) {}

    public boolean hasUnacknowledgedSetbackVehicleTeleport() {
        SetBackData required = corrections.required();
        if (required == null || required.isPlugin() || required.isComplete()) {
            return false;
        }

        for (VehicleTeleport teleport : vehicleTeleports) {
            if (isRequiredSetbackVehicleTeleport(teleport)
                    && player.lastTransactionReceived.get() < teleport.transaction()) {
                return true;
            }
        }
        return false;
    }

    public int queuedVehicleTeleportCount() {
        return vehicleTeleports.size();
    }
    /** A Bedrock vehicle correction was sent; a dismount before its answer moves the player to its seat instead. */
    public void bedrockSetbackSent(SetBackData setback, int vehicleId, Vec3 ridingPosition) {
        bedrockVehicleSetback = new BedrockVehicleSetback(setback, vehicleId, ridingPosition);
    }

    public void clearBedrockVehicleSetback() {
        bedrockVehicleSetback = null;
    }

    /** Forgets, when run, the vehicle teleports queued now. */
    public Runnable forgetQueued() {
        List<VehicleTeleport> earlierVehicles = List.copyOf(vehicleTeleports);
        return () -> vehicleTeleports.removeAll(earlierVehicles);
    }
}
