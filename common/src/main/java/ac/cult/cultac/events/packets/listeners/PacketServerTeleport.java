package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerLookAt;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerRotation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;

public class PacketServerTeleport {
    private static final double MOVE_VEHICLE_SNAP_EPSILON = 1.0E-5D;
    // Mth#RAD_TO_DEG: Entity#lookAt multiplies the double arctangent by this float.
    private static final float RAD_TO_DEG = 180.0F / (float) Math.PI;

    // LOW

    @CultPacketHandler
    public void onAcceptTeleportation(
            PacketReceiveEvent<ServerboundAcceptTeleportation> event,
            CultPlayer player,
            ServerboundAcceptTeleportation ack) {
        if (player.isBedrockMovement()) {
            // Geyser's Java acknowledgement does not prove Bedrock processed the teleport.
            return;
        }
        event.setFirstTeleportAcknowledgment(
                player.getSetbackTeleportUtil().javaTeleports().teleportAnswered(ack.id(), ack.position() != null));
        // The wire packet is ID-only through 26.2 and carries position in
        // 26.3. The transport preserves the intercepted endpoint's wire format.
        if (ack.position() == null) {
            return;
        }

        TeleportAcceptData accepted = player.getSetbackTeleportUtil()
                .javaTeleports()
                .checkExactJavaTeleportQueue(
                        ack.position().x(), ack.position().y(), ack.position().z(), ack.id());
        if (!accepted.isTeleport()) {
            // In 26.3 Paper applies these coordinates as movement after the ID.
            // A mismatched or transaction-unproven receipt must never reach it.
            event.setCancelled(true);
            return;
        }
        // An accepted passenger's answer is not matched against its coordinates; it is forwarded from the seat.
        Vec3 forwarded = accepted.getForwardedPosition();
        Vec3d reported = ack.position();
        if (forwarded != null
                && (forwarded.x != reported.x() || forwarded.y != reported.y() || forwarded.z != reported.z())) {
            event.replace(new ServerboundAcceptTeleportation(
                    ack.id(), new Vec3d(forwarded.x, forwarded.y, forwarded.z), ack.yaw(), ack.pitch()));
        }
        if (accepted.isMatchedTeleportPosition()) player.compensatedEntities.onAcceptedPosition();
        player.checkManager.getSimulationProcessor().getUnsentLook().teleportAnswered(accepted.getTeleportData());
        CheckManagerListener.applyTeleportResponse(player, accepted, ack.yaw(), ack.pitch());
    }

    @CultPacketHandler
    public void onPlayerPosition(
            PacketSendEvent<ClientboundPlayerPosition> event, CultPlayer player, ClientboundPlayerPosition packet) {
        if (player.isBedrockMovement()) return;
        handlePlayerPosition(event, player, packet);
    }

    @CultPacketHandler
    public void onPlayerRotation(
            PacketSendEvent<ClientboundPlayerRotation> event, CultPlayer player, ClientboundPlayerRotation packet) {
        if (player.isBedrockMovement()) return;
        handlePlayerRotation(event, player, packet);
    }

    @CultPacketHandler
    public void onPlayerLookAt(
            PacketSendEvent<ClientboundPlayerLookAt> event, CultPlayer player, ClientboundPlayerLookAt packet) {
        if (player.isBedrockMovement()) return;
        CultPlayer.TrackedTransaction proof = player.appendTrailingProofTransaction(event);
        int transaction = proof == null ? player.lastTransactionSent.get() : proof.transaction();
        // The next Rot carries the look only if no client tick runs between the packet and its proof.
        if (proof != null && !event.isInsideBundle()) event.bundle();
        Runnable followDisplay =
                packet.atEntity() ? player.compensatedEntities.displays.follow(packet.entityId()) : null;
        if (followDisplay != null) player.latencyUtils.addRealTimeTask(transaction, followDisplay);
        player.latencyUtils.addRealTimeTask(transaction, () -> applyLookAt(player, packet));
    }

    /**
     * ClientPacketListener#handleLookAt turns the player with Entity#lookAt from where it stands, and sends nothing:
     * LocalPlayer#sendPosition reports the new look on the next tick. A look at an entity aims at the client's own copy
     * of it, and at the sent point when the client has none.
     */
    private static void applyLookAt(CultPlayer player, ClientboundPlayerLookAt packet) {
        player.serverTurns++;
        player.horseMountLook.clear();
        Vec3 from = player.pickPosition();
        double targetX = packet.x();
        double targetY = packet.y();
        double targetZ = packet.z();
        if (packet.atEntity()) {
            if (packet.entityId() == player.entityID) {
                targetX = from.x;
                targetY = from.y + (packet.toEyes() ? player.getEyeHeight() : 0.0);
                targetZ = from.z;
            } else {
                PacketEntity entity = player.compensatedEntities.getEntity(packet.entityId());
                if (entity != null) {
                    // EntityAnchorArgument.Anchor#apply takes the copy's Entity#position().
                    Vec3 feet = entity.clientPhysicalPosition;
                    // A rider's Entity#lookAt measures from its seat, not the vehicle position player.x/y/z holds.
                    if (player.compensatedEntities.getSelf().getRiding() != null
                            || player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                            || packet.toEyes()
                            || !placedOnlyByServer(entity)
                            || entity.getRiding() != null
                            || feet == null
                            || !entity.clientPhysicalPositionExact) return;
                    targetX = feet.x;
                    targetY = feet.y;
                    targetZ = feet.z;
                }
            }
        }
        double xd = targetX - from.x;
        double yd = targetY - (from.y + (packet.fromEyes() ? player.getEyeHeight() : 0.0));
        double zd = targetZ - from.z;
        double sd = Math.sqrt(xd * xd + zd * zd);
        float pitch = CultMath.wrapDegrees((float) (-(VanillaMath.atan2(yd, sd) * RAD_TO_DEG)));
        float yaw = CultMath.wrapDegrees((float) (VanillaMath.atan2(zd, xd) * RAD_TO_DEG) - 90.0F);
        // Entity#setYRot and Entity#setXRot discard a rotation that is not finite.
        if (Float.isFinite(yaw)) {
            player.xRot = yaw;
            player.lastTickXRot = yaw;
            player.headYaw = yaw;
            player.unclampedHeadYaw = Float.NaN;
            player.headArcFrom = Float.NaN;
            player.mountYaw = Float.NaN;
        }
        if (Float.isFinite(pitch)) {
            player.yRot = clamp(pitch % 360.0F, -90.0F, 90.0F);
            player.lastTickYRot = player.yRot;
        }
    }

    /** Kinds whose client copy moves only on the server's packets. */
    private static boolean placedOnlyByServer(PacketEntity entity) {
        if (entity instanceof PacketEntityPlayer remote && !remote.actionPresent) return false;
        return entity.isLivingEntity()
                || entity.isBoat()
                || entity.isDisplay()
                || entity.type == EntityTypeIds.INTERACTION
                || entity.type == EntityTypeIds.END_CRYSTAL;
    }

    @CultPacketHandler
    public void onMoveVehicle(
            PacketSendEvent<ClientboundMoveVehicle> event, CultPlayer player, ClientboundMoveVehicle packet) {
        if (player.isBedrockMovement()) {
            handleBedrockMoveVehicle(event, player, packet);
            return;
        }
        handleMoveVehicle(event, player, packet);
    }

    /**
     * ServerGamePacketListenerImpl#handleMoveVehicle keeps the vehicle where it was when it rejects a move, and answers
     * with that position. Geyser relays the answer as a teleporting actor move, which a Bedrock client does not snap
     * its predicted vehicle to: a capture shows it close a third of the distance on each tick an answer arrives. A
     * prediction correction places a predicted vehicle, as for a teleport of it, so the answer becomes one.
     */
    private void handleBedrockMoveVehicle(
            PacketSendEvent<ClientboundMoveVehicle> event, CultPlayer player, ClientboundMoveVehicle vehicleMove) {
        PacketEntity vehicle = BedrockVehicleControl.controlledVehicle(player);
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        if (vehicle == null || serverVehicle == null || serverVehicle != vehicle.getEntityId() || event.isCancelled())
            return;
        // Observing sends no correction of its own, so the server's answer goes to the client as it is.
        if (player.isObserveOnly()) return;
        event.setCancelled(true);
        int vehicleId = vehicle.getEntityId();
        Vec3 position = new Vec3(
                vehicleMove.position().x(),
                vehicleMove.position().y(),
                vehicleMove.position().z());
        // Only the position is the server's: it took its rotation from the move it rejected.
        int transaction = player.lastTransactionSent.get();
        player.runSafely(() -> player.bedrockState.movementCorrections.requestServerPosition(
                player, vehicleId, position, transaction));
    }

    private void handlePlayerPosition(
            PacketSendEvent<ClientboundPlayerPosition> event, CultPlayer player, ClientboundPlayerPosition teleport) {
        Vec3 pos = new Vec3(
                teleport.position().x(),
                teleport.position().y(),
                teleport.position().z());
        Vec3 deltaMovement = new Vec3(
                teleport.delta().x(), teleport.delta().y(), teleport.delta().z());
        RelativeFlag flags = new RelativeFlag(Relative.pack(teleport.relatives()));
        // The rotation reported so far; the acceptance resolves the one the client handles the packet with.
        float sourceYaw = player.xRot;
        float sourcePitch = player.yRot;
        float finalYaw = calculateRotation(sourceYaw, teleport.yaw(), flags, RelativeFlag.Y_ROT);
        float finalPitch =
                clamp(calculateRotation(sourcePitch, teleport.pitch(), flags, RelativeFlag.X_ROT), -90.0F, 90.0F);
        boolean initialSpawnTeleport = player.getSetbackTeleportUtil().getRequiredSetBack() == null;

        // This is the first packet sent to the client which we need to track
        if (initialSpawnTeleport) {
            // Player teleport event gets called AFTER player join event
            player.x = pos.x;
            player.y = pos.y;
            player.z = pos.z;
            player.xRot = finalYaw;
            player.yRot = finalPitch;

            player.lastX = pos.x;
            player.lastY = pos.y;
            player.lastZ = pos.z;
            player.lastTickXRot = finalYaw;
            player.lastTickYRot = finalPitch;

            player.pollData();
        }

        // Keep the pre-teleport ping adjacent even inside a replacement packet group.
        // Both the old PosRot and the 26.3 acknowledgement follow its pong.
        CultPlayer.TrackedTransaction proof =
                player.createTrackedTransactionPacketForDeferredSend(CultPlayer.PING_LEADING);
        if (proof != null) {
            event.getWritesBeforeSend().add(proof.packet());
            event.getTasksAfterSend().add(() -> player.markTrackedTransactionPacketSent(proof));
        }
        int lastTransactionSent = proof == null ? player.lastTransactionSent.get() : proof.transaction();
        event.getTasksAfterSend().add(player::sendTrailingTransaction);

        player.getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(
                        pos,
                        deltaMovement,
                        lastTransactionSent,
                        flags,
                        true,
                        teleport.teleportId(),
                        sourceYaw,
                        sourcePitch,
                        finalYaw,
                        finalPitch,
                        teleport.yaw(),
                        teleport.pitch());
    }

    private void handlePlayerRotation(
            PacketSendEvent<ClientboundPlayerRotation> event, CultPlayer player, ClientboundPlayerRotation rotation) {
        RelativeFlag flags = rotationTeleportFlags(rotation);
        float sourceYaw = player.xRot;
        float sourcePitch = player.yRot;
        float finalYaw = calculateRotation(sourceYaw, rotation.yaw(), flags, RelativeFlag.Y_ROT);
        float finalPitch =
                clamp(calculateRotation(sourcePitch, rotation.pitch(), flags, RelativeFlag.X_ROT), -90.0F, 90.0F);
        // A ping earlier in the bundle is answered in the task that handles the rotation, so the next Rot after its
        // pong is the echo.
        int bundleTransaction = player.appendLeadingFlushProofTransaction(event);
        // The pong must follow the Rot that ClientPacketListener#handleRotatePlayer sends, so the proof never
        // shares an earlier ping in the bundle.
        CultPlayer.TrackedTransaction proof = player.appendResponseProofTransaction(event);
        int proofTransaction = proof == null ? -1 : proof.transaction();

        player.getSetbackTeleportUtil()
                .javaTeleports()
                .addImmediatePlayerRotationTeleport(
                        flags,
                        bundleTransaction,
                        proofTransaction,
                        sourceYaw,
                        sourcePitch,
                        finalYaw,
                        finalPitch,
                        rotation);
    }

    private void handleMoveVehicle(
            PacketSendEvent<ClientboundMoveVehicle> event, CultPlayer player, ClientboundMoveVehicle vehicleMove) {
        // The client handles the add_entity and set_passengers written before this packet before it answers.
        Integer unprovenVehicle = player.compensatedEntities.vehicles.unprovenServerVehicleOfFirstPassenger();
        PacketEntity controlledRoot =
                unprovenVehicle != null ? null : clientVisibleLocalAuthoritativeVehicleRoot(player);
        if (unprovenVehicle == null && controlledRoot == null) {
            if (player.getSetbackTeleportUtil().isSendingSetback()) endUnansweredCorrection(player);
            return;
        }

        Vec3 finalPos = new Vec3(
                vehicleMove.position().x(),
                vehicleMove.position().y(),
                vehicleMove.position().z());
        float finalYaw = vehicleMove.yaw();
        float finalPitch = vehicleMove.pitch();
        int rootVehicleId = unprovenVehicle != null ? unprovenVehicle : controlledRoot.getEntityId();
        Vec3 currentSerializedPosition =
                controlledRoot == null ? null : currentSerializedVehiclePosition(controlledRoot);
        boolean snaps = clientboundMoveVehicleSnaps(currentSerializedPosition, finalPos);
        Vec3 expectedResponsePosition =
                snaps || currentSerializedPosition == null ? finalPos : currentSerializedPosition;

        if (event.isCancelled()) {
            return;
        }

        // ClientPacketListener#handleMoveVehicle sends the vehicle's MoveVehicle from the handler. Only a ping after
        // the packet orders its pong after that echo, so a later packet in the flush, such as a dismount, never
        // shares an earlier ping. A setback's echo keeps the transaction of the setback it completes.
        int lastSent = player.lastTransactionSent.get();
        CultPlayer.TrackedTransaction response = player.appendResponseProofTransaction(event);
        boolean answeredBefore = response != null && !player.getSetbackTeleportUtil().isSendingSetback();
        int proofTransaction = answeredBefore ? response.transaction() : lastSent;
        trackClientboundMoveVehicle(
                player,
                rootVehicleId,
                finalPos,
                expectedResponsePosition,
                finalYaw,
                finalPitch,
                proofTransaction,
                answeredBefore,
                snaps);
    }

    private void trackClientboundMoveVehicle(
            CultPlayer player,
            int rootVehicleId,
            Vec3 finalPos,
            Vec3 expectedResponsePosition,
            float finalYaw,
            float finalPitch,
            int proofTransaction,
            boolean answeredBefore,
            boolean snaps) {
        player.latencyUtils.addRealTimeTask(proofTransaction, () -> {
            Integer currentServerVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
            if (currentServerVehicle == null || currentServerVehicle != rootVehicleId) {
                return;
            }

            PacketEntity controlledRoot = player.compensatedEntities.getEntity(rootVehicleId);
            // A pig or strider whose rider holds no item at that moment is left alone, any other move was answered.
            if (controlledRoot != null && player.compensatedEntities.vehicles.isSteeredWithItem(controlledRoot)) {
                if (answeredBefore) {
                    player.getSetbackTeleportUtil()
                            .vehicleTeleports()
                            .dropUnanswered(rootVehicleId, proofTransaction, expectedResponsePosition);
                }
                return;
            }
            if (controlledRoot != null) {
                // The handler compares with the root as every earlier packet left it, which its proof shows.
                if (player.compensatedEntities.vehicles.comparesMoveVehicleWithClientPosition()
                        ? player.compensatedEntities.vehicles.moveVehicleSnaps(controlledRoot, finalPos)
                        : snaps) {
                    controlledRoot.setPositionRaw(
                            GetBoundingBox.getPacketEntityBoundingBox(
                                    player, finalPos.x, finalPos.y, finalPos.z, controlledRoot),
                            finalYaw,
                            finalPitch);
                    if (controlledRoot instanceof PacketEntityTrackXRot yawTrackedRoot) {
                        // ClientPacketListener#handleMoveVehicle snaps rotation with position.
                        yawTrackedRoot.packetYaw = finalYaw;
                        yawTrackedRoot.interpYaw = finalYaw;
                        yawTrackedRoot.steps = 0;
                    }
                    // The snapped yaw is the one AbstractBoat#controlBoat turns in the client's next tick.
                    PacketEntity riding = player.compensatedEntities.getSelf().getRiding();
                    if (controlledRoot.isBoat() && controlledRoot == riding) {
                        player.boatData.endWithheldTurn(player);
                        player.boatYawBeforeTurn = finalYaw;
                    }
                }
            }
        });
        // An unsnapped response serializes the current physical position.
        player.getSetbackTeleportUtil()
                .vehicleTeleports()
                .addVehicleSnap(
                        rootVehicleId, proofTransaction, expectedResponsePosition, finalYaw, MOVE_VEHICLE_SNAP_EPSILON);
        player.getSetbackTeleportUtil()
                .updateSafeVehiclePosition(rootVehicleId, proofTransaction, expectedResponsePosition);
    }

    /** The client sends no answer from a seat that does not control the vehicle; the next pong shows it read the move. */
    private static void endUnansweredCorrection(CultPlayer player) {
        if (player.isBedrockMovement()) return;
        int transaction = player.lastTransactionSent.get();
        player.latencyUtils.addRealTimeTaskNext(
                () -> player.getSetbackTeleportUtil().vehicleTeleports().correctionNeedsNoAnswer(transaction));
    }

    private PacketEntity clientVisibleLocalAuthoritativeVehicleRoot(CultPlayer player) {
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        PacketEntity root = player.compensatedEntities.getSelf().getRiding();
        PacketEntity serverVehicle = vehicles.serverVehicleEntity();
        // The client reads the set_passengers of a mount already written before this move.
        boolean mountsFirst = !player.isBedrockMovement()
                && vehicles.serverPlayerVehicle != null
                && vehicles.isServerPlayerPassengerOf(vehicles.serverPlayerVehicle)
                && (serverVehicle == null
                        || !serverVehicle.passengers.contains(player.compensatedEntities.getSelf()));
        if (root == null || mountsFirst) root = serverVehicle;

        // ClientPacketListener#handleMoveVehicle uses the client's root vehicle.
        return player.compensatedEntities.vehicles.canClientEchoLocalAuthoritativeMoveVehiclePacket(root) ? root : null;
    }

    private static boolean clientboundMoveVehicleSnaps(Vec3 currentSerializedPosition, Vec3 packetPosition) {
        return currentSerializedPosition == null
                || packetPosition.distanceTo(currentSerializedPosition) > MOVE_VEHICLE_SNAP_EPSILON;
    }

    private static Vec3 currentSerializedVehiclePosition(PacketEntity vehicle) {
        if (vehicle.newPacketLocation != null && vehicle.newPacketLocation.hasActiveInterpolationTarget()) {
            SimpleCollisionBox exactCurrent = vehicle.newPacketLocation.getExactMovementLocation();
            return positionFromPacketEntityBox(
                    exactCurrent == null ? vehicle.newPacketLocation.getTargetLocation() : exactCurrent);
        }
        return vehicle.clientPhysicalPosition != null ? vehicle.clientPhysicalPosition : vehicle.desyncClientPos;
    }

    private static Vec3 positionFromPacketEntityBox(SimpleCollisionBox box) {
        return new Vec3((box.maxX - box.minX) / 2.0D + box.minX, box.minY, (box.maxZ - box.minZ) / 2.0D + box.minZ);
    }

    private static float calculateRotation(float current, float change, RelativeFlag flags, RelativeFlag relativeFlag) {
        return (flags.isSet(relativeFlag.getMask()) ? current : 0.0F) + change;
    }

    private static RelativeFlag rotationTeleportFlags(ClientboundPlayerRotation rotation) {
        int mask = RelativeFlag.X.getMask() | RelativeFlag.Y.getMask() | RelativeFlag.Z.getMask();
        // 1.21.2-1.21.3 rotations are always absolute and expose only yRot/xRot.
        if (rotation.relativeYaw()) {
            mask |= RelativeFlag.Y_ROT.getMask();
        }
        if (rotation.relativePitch()) {
            mask |= RelativeFlag.X_ROT.getMask();
        }
        return new RelativeFlag(mask);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
