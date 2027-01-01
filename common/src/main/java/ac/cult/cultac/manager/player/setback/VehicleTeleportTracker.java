package ac.cult.cultac.manager.player.setback;

import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMovementCorrection;
import ac.cult.cultac.manager.player.SetbackTeleportUtil.HandledVehicleTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.VehicleTeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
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
 *   <li>A correction within the no-snap window of the place the client's last tick reported is answered with that
 *       place; the engine and the server take the correction's target.
 *   <li>A Cult vehicle correction ignored until the server had the player on another vehicle is not sent again for
 *       that vehicle; it moves the player once the client is off.
 *   <li>A Bedrock vehicle correction interrupted by a dismount moves the player to where it rode the corrected
 *       vehicle.
 * </ul>
 */
public final class VehicleTeleportTracker {
    // From 1.21.2 ClientPacketListener#handleMoveVehicle snaps the vehicle only to a position farther from it than this.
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
    // A snap nudge retired unanswered at its ping; an echo of it arrives after that ping.
    private VehicleTeleport retiredNudge;
    // Where the client has the vehicle, while the engine holds it at another place.
    private ReportedPlace reported;
    // The yaw a boat's withheld ticks turned it to on the client, NaN without one; a correction that snaps ends it.
    private float turnedYaw = Float.NaN;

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

        VehicleTeleport lateNudge = retiredNudge;
        if (lateNudge != null
                && !tickMove
                && (vehicleId == null || lateNudge.vehicleId() == vehicleId)
                && matchesVehicleTeleportPosition(lateNudge.position(), x, y, z, 0.0D)) {
            retiredNudge = null;
            resyncVehicleOf(lateNudge);
            return acceptData;
        }

        while (true) {
            VehicleTeleport teleportPos = vehicleTeleports.peek();
            if (teleportPos == null) break;
            // Bedrock corrections complete after rewind prediction, without a Java position echo.
            if (teleportPos.rewind()) break;
            // ClientPacketListener answers the ping ahead of a mount before it handles the mount's own moves.
            if (teleportPos.mountMove()
                    && !player.isBedrockMovement()
                    && lastTransaction < teleportPos.transaction() - 1) break;
            if (vehicleId != null && teleportPos.vehicleId() != vehicleId) {
                if (lastTransaction >= teleportPos.transaction()) {
                    vehicleTeleports.poll();
                    if (isRequiredSetbackVehicleTeleport(teleportPos)) keepRequired();
                    continue;
                }
                break;
            }

            Vec3 position = teleportPos.position();
            double tolerance =
                    lastTransaction < teleportPos.unsnappedFrom() ? 0.0D : teleportPos.responseDistanceTolerance();

            // ClientPacketListener#handleMoveVehicle answers the nudge and the resync behind it from one bundle, both
            // before the ping that closes it.
            if (teleportPos == resyncAfterNudge) {
                resyncAfterNudge = null;
                vehicleTeleports.poll();
                if (!tickMove && matchesVehicleTeleportPosition(position, x, y, z, tolerance)) {
                    return completeMountMove(teleportPos, x, y, z);
                }
                resyncVehicleOf(teleportPos);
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
                    resyncVehicleOf(teleportPos);
                    return acceptData;
                }
                if (paired) resyncAfterNudge = resync;
                return completeMountMove(teleportPos, x, y, z);
            }

            VehicleTeleportData state = teleportPos.mountMove() ? null : teleportPos.state();
            if (teleportPos.handled() != null) {
                // A response comes from the handler, before any later tick; a tick move follows the proof that
                // resolved it.
                state = teleportPos.handled().state(!tickMove);
                position = state == null ? null : state.getPosition();
            }
            boolean correction =
                    state != null && state.getApplication() != VehicleTeleportData.Application.ENTITY_TELEPORT;
            if (correction) {
                // Receipt can follow more client ticks than send. handleMoveVehicle compares the target it has NOW.
                Vec3 serialized = serializedPosition(teleportPos.vehicleId());
                boolean snaps = snaps(serialized, state.getPosition());
                position = snaps ? state.getPosition() : serialized;
                state = VehicleTeleportData.correction(
                        state.getEntityId(), state.getPosition(), state.getYaw(), state.getPitch(), snaps);
            }

            if (reissue.isDebug() && position != null) {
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

            if (position != null && matchesVehicleTeleportPosition(position, x, y, z, tolerance)) {
                if (!tickMove) {
                    vehicleTeleports.poll();
                    if (teleportPos.mountMove()) return completeMountMove(teleportPos, x, y, z);
                    if (correction) return completeCorrection(teleportPos, state);
                    return completeVehicleTeleport(teleportPos, position, state);
                }
                // A ticking boat interpolates onto a TELEPORT_ENTITY target and the client sends no response for it.
                if (state != null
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
            } else if (lastTransaction > teleportPos.transaction() + 1 || correction) {
                boolean ignoredRequiredSetbackVehicleTeleport = isRequiredSetbackVehicleTeleport(teleportPos);
                vehicleTeleports.poll();

                // A correction written now places the vehicle the server has the player on, not the one this was for.
                if (ignoredRequiredSetbackVehicleTeleport && serverMovedOnFrom(teleportPos)) {
                    keepRequired();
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

    /** Whether the server sent a mount, or the removal of this vehicle, behind {@code teleport}. */
    private boolean serverMovedOnFrom(VehicleTeleport teleport) {
        if (player.isBedrockMovement()) return false;
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        Integer serverVehicle = vehicles.serverPlayerVehicle;
        return serverVehicle == null
                || serverVehicle != teleport.vehicleId()
                || vehicles.seatedAgainAfter(teleport.transaction());
    }

    /** A required correction the client passed over stays pending until it is off its vehicle. */
    private void keepRequired() {
        if (!player.isBedrockMovement()) droppedVehicleSetback = corrections.required();
    }

    private void resyncVehicleOf(VehicleTeleport nudge) {
        if (!serverMovedOnFrom(nudge)) reissue.resyncVehicle("vehicle-snap-nudge-unanswered");
    }

    /** The client's own tick left {@code root} at {@code place}, wherever the engine holds it. */
    public void moveReported(PacketEntity root, Vec3 place) {
        Vec3 held = root.clientPhysicalPosition;
        reported = held == null || held.equals(place) ? null : new ReportedPlace(root, held, place);
    }

    /** The client has its vehicle where the engine holds it, or changed vehicles. */
    public void forgetReportedPlace() {
        reported = null;
        turnedYaw = Float.NaN;
    }

    /** AbstractBoat#controlBoat turned the withheld {@code boat} by {@code deltaRotation} on the client. */
    public void boatTurned(PacketEntity boat, float deltaRotation) {
        turnedYaw = (Float.isNaN(turnedYaw) ? boat.clientPhysicalYaw : turnedYaw) + deltaRotation;
    }

    /** What ServerboundMoveVehiclePacket#fromEntity reports for the vehicle now, or null while it is not known. */
    private @Nullable Vec3 serializedPosition(int vehicleId) {
        PacketEntity root = player.compensatedEntities.getEntity(vehicleId);
        ReportedPlace place = reported;
        // A place the engine has since moved the vehicle from is not the client's either.
        if (root != null
                && place != null
                && place.root() == root
                && place.held().equals(root.clientPhysicalPosition)
                && (root.newPacketLocation == null || !root.newPacketLocation.hasActiveInterpolationTarget())) {
            return place.at();
        }
        return heldPosition(vehicleId);
    }

    /** {@link #serializedPosition} of a client that has the vehicle where the engine holds it. */
    private @Nullable Vec3 heldPosition(int vehicleId) {
        var root = player.compensatedEntities.getEntity(vehicleId);
        if (root == null) return null;
        return root.newPacketLocation != null && root.newPacketLocation.hasActiveInterpolationTarget()
                ? root.newPacketLocation.targetPosition()
                : root.clientPhysicalPosition;
    }

    private boolean snaps(@Nullable Vec3 serialized, Vec3 position) {
        return serialized == null || alwaysSnaps() || position.distanceTo(serialized) > NO_SNAP_DISTANCE;
    }

    /** Whether ClientPacketListener#handleMoveVehicle moves the vehicle without comparing positions. */
    private boolean alwaysSnaps() {
        return !player.isBedrockMovement() && player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2);
    }

    /**
     * A mount resync's or its nudge's answer: one off its position comes from a vehicle that did not snap to it, and
     * one from a vehicle that did carries the yaw it was sent with.
     */
    private TeleportAcceptData completeMountMove(VehicleTeleport move, double x, double y, double z) {
        VehicleTeleportData state;
        if (!matchesVehicleTeleportPosition(move.position(), x, y, z, 0.0D)) {
            state = VehicleTeleportData.correction(move.vehicleId(), move.position(), 0.0F, 0.0F, false);
        } else {
            boolean snaps = snaps(serializedPosition(move.vehicleId()), move.position());
            state = snaps ? move.state() : null;
            if (snaps) forgetReportedPlace();
        }
        if (!move.snapNudge()) endPassedOverCorrection();
        return completeVehicleTeleport(move, move.position(), state);
    }

    /**
     * A correction's answer. Without a snap the client's vehicle is within {@link #NO_SNAP_DISTANCE} of the target. The
     * engine keeps its own place only where that is too; a correction names the place one simulated tick further.
     */
    private TeleportAcceptData completeCorrection(VehicleTeleport teleport, VehicleTeleportData state) {
        Vec3 target = state.getPosition();
        if (state.getApplication() == VehicleTeleportData.Application.MOVE_VEHICLE_SNAP) {
            forgetReportedPlace();
            return completeVehicleTeleport(teleport, target, state);
        }
        float yaw = turnedYaw;
        turnedYaw = Float.NaN;
        PacketEntity root = player.compensatedEntities.getEntity(teleport.vehicleId());
        if (root != null && !Float.isNaN(yaw)) root.clientPhysicalYaw = yaw;
        Vec3 held = heldPosition(teleport.vehicleId());
        if (held != null && target.distanceTo(held) <= NO_SNAP_DISTANCE) {
            return completeVehicleTeleport(teleport, held, state);
        }
        ReportedPlace place = reported;
        reported = place == null ? null : new ReportedPlace(place.root(), target, place.at());
        return completeVehicleTeleport(
                teleport,
                target,
                VehicleTeleportData.correction(
                        state.getEntityId(),
                        target,
                        Float.isNaN(yaw) ? state.getYaw() : yaw,
                        state.getPitch(),
                        true));
    }

    /** The answer to a mount's resync places the client on the vehicle the server has it on. */
    private void endPassedOverCorrection() {
        SetBackData dropped = droppedVehicleSetback;
        if (dropped == null) return;
        droppedVehicleSetback = null;
        if (corrections.required() == dropped && !dropped.isComplete()) corrections.complete(dropped);
    }

    private TeleportAcceptData completeVehicleTeleport(VehicleTeleport teleport) {
        return completeVehicleTeleport(teleport, teleport.position(), teleport.state());
    }

    private TeleportAcceptData completeVehicleTeleport(
            VehicleTeleport teleport, Vec3 position, VehicleTeleportData state) {
        TeleportAcceptData accepted = new TeleportAcceptData();
        TeleportData data = new TeleportData(position, new RelativeFlag(0), player.lastTransactionReceived.get(), 0);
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
        accepted.setForwardedPosition(position);
        accepted.setVehicleTeleportData(state);
        accepted.setVehicleTeleportId(teleport.vehicleId());
        accepted.setVehicleTeleportTransaction(teleport.transaction());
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
                && BedrockVehicleControl.isSupported(player.compensatedEntities.getEntity(vehicleId))) {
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
                null));
    }

    /** A teleport of {@code vehicleId} whose target the client fixes only when it handles it. */
    public void addVehicleTeleport(int vehicleId, int transaction, HandledVehicleTeleport teleport) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, null, null, 0.0D, Integer.MIN_VALUE, false, false, teleport));
    }

    /**
     * A Java mount resync, which ClientPacketListener#handleMoveVehicle answers. {@code transaction} is the first ping
     * after it: an answer that is not at {@code position}, from a vehicle too close to it to snap, follows the pong
     * before that one.
     */
    public void addMountResync(int vehicleId, int transaction, Vec3 position, float yaw, float pitch) {
        addMountMove(vehicleId, transaction, position, yaw, pitch, false);
    }

    /**
     * A Java mount resync's snap nudge, answered only together with the resync queued right behind it, at the same
     * transaction.
     */
    public void addSnapNudge(int vehicleId, int transaction, Vec3 position, float yaw, float pitch) {
        forgetSnapNudges();
        addMountMove(vehicleId, transaction, position, yaw, pitch, true);
    }

    private void addMountMove(
            int vehicleId, int transaction, Vec3 position, float yaw, float pitch, boolean snapNudge) {
        // Entity#absSnapRotationTo keeps the yaw within one turn. Geyser moves a Bedrock rider's vehicle itself.
        VehicleTeleportData state = player.isBedrockMovement()
                ? null
                : VehicleTeleportData.correction(vehicleId, position, yaw % 360.0F, pitch, true);
        double tolerance = alwaysSnaps() ? 0.0D : NO_SNAP_DISTANCE;
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, position, state, tolerance, transaction - 1, false, snapNudge, null));
    }

    public void addBedrockVehicleTeleport(int vehicleId, int transaction, Vec3 position) {
        vehicleTeleports.add(new VehicleTeleport(
                vehicleId, transaction, position, null, 0.0D, Integer.MIN_VALUE, true, false, null));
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

    /**
     * The client left the vehicle or its level: Entity#stopRiding or the level's replacement ends any snap nudge pair,
     * whose echoes ClientPacketListener#handleMoveVehicle no longer sends.
     */
    public void forgetSnapNudges() {
        resyncAfterNudge = null;
        retiredNudge = null;
    }

    /** A trailing passenger proof follows every correction response in that mount/dismount sequence. */
    public void retireVehicleTeleports(int transaction) {
        VehicleTeleport halfAnswered = null;
        for (var iterator = vehicleTeleports.iterator(); iterator.hasNext(); ) {
            VehicleTeleport teleport = iterator.next();
            if (teleport.rewind()
                    || teleport.transaction() > transaction
                    || isRequiredSetbackVehicleTeleport(teleport)) continue;
            iterator.remove();
            if (teleport == resyncAfterNudge) {
                resyncAfterNudge = null;
                halfAnswered = teleport;
            } else if (teleport.snapNudge()) {
                retiredNudge = teleport;
            }
        }
        if (halfAnswered != null) resyncVehicleOf(halfAnswered);
    }

    /** The client removed {@code vehicleId} and answers no move of it sent before; a setback among them moves the player. */
    public void vehicleRemoved(int vehicleId) {
        int handled = player.lastTransactionReceived.get();
        vehicleTeleports.removeIf(teleport -> {
            if (teleport.vehicleId() != vehicleId || teleport.transaction() > handled) return false;
            if (isRequiredSetbackVehicleTeleport(teleport)) droppedVehicleSetback = corrections.required();
            return true;
        });
        reissueDroppedVehicleSetback();
    }

    public void clearVehicleTeleports() {
        if (!player.isBedrockMovement() && vehicleTeleports.stream().anyMatch(this::isRequiredSetbackVehicleTeleport)) {
            droppedVehicleSetback = corrections.required();
        }
        vehicleTeleports.clear();
        forgetSnapNudges();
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

    private record ReportedPlace(PacketEntity root, Vec3 held, Vec3 at) {}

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
            @Nullable HandledVehicleTeleport handled) {
        /** Whether this is a Java mount resync or its snap nudge. */
        boolean mountMove() {
            return unsnappedFrom != Integer.MIN_VALUE;
        }
    }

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
