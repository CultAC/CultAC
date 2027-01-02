package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAnimate;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSwingAnimation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientSleepingPosition;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class PacketSelfMetadataListener {

    // HIGH

    @CultPacketHandler
    public void onSetEntityData(PacketSendEvent<EntityMetadata> event, CultPlayer player, EntityMetadata packet) {
        handleSetEntityData(event, player, packet);
    }

    @CultPacketHandler
    public void onAnimate(PacketSendEvent<ClientboundAnimate> event, CultPlayer player, ClientboundAnimate packet) {
        handleAnimate(event, player, packet);
    }

    // ViaBackwards' 26.3-to-26.2 rewriter animates a non-NONE swing and cancels an off-hand ServerboundSwingPacket.
    @CultPacketHandler
    public void onSwingAnimation(
            PacketSendEvent<ClientboundSwingAnimation> event, CultPlayer player, ClientboundSwingAnimation packet) {
        if (player.entityID == packet.entityId()
                && packet.animationType() != 0
                && packet.hand() == 0
                && !event.isCancelled()) {
            expectSwingEcho(event, player, Hand.MAIN_HAND);
        }
    }

    private void handleSetEntityData(
            PacketSendEvent<EntityMetadata> event, CultPlayer player, EntityMetadata entityMetadataPacket) {
        // The packet's list is immutable; it is copied only to be changed.
        List<EntityMetadata.Entry> packedItems = entityMetadataPacket.packedItems();
        final boolean spoofHealth = player.spoofHealth;
        final int observedEntityId = entityMetadataPacket.id();
        if (observedEntityId != player.entityID) trackRemoteSleeper(player, observedEntityId, packedItems);

        if (observedEntityId == player.entityID) {
            // If we send multiple transactions, we are very likely to split them
            boolean hasSendTransaction = false;
            boolean changed = false;
            Runnable bundledSharedFlags = null;

            // 1.14+ poses:
            // - Client: I am sneaking
            // - Client: I am no longer sneaking
            // - Server: You are now sneaking
            // - Client: Okay, I am now sneaking.
            // - Server: You are no longer sneaking
            // - Client: Okay, I am no longer sneaking
            //
            // 1.13- poses:
            // - Client: I am sneaking
            // - Client: I am no longer sneaking
            // - Server: Okay, got it.
            //
            // Why mojang, why. Why are you so incompetent at netcode.
            //
            // Also, mojang. This system makes movement ping dependent!
            // A player using or exiting an elytra, or using or exiting sneaking will have different movement
            // to a player because of sending poses! ViaVersion works fine without sending these poses
            // to the player on old servers... because the player just overrides this pose the very next tick
            //
            // It makes no sense to me why mojang is doing this, it has to be a bug.
            if (WatchableIndexUtil.getIndex(packedItems, WatchableIndexUtil.ENTITY_POSE) != null) {
                packedItems = new ArrayList<>(packedItems);
                packedItems.removeIf(element -> element.id() == WatchableIndexUtil.ENTITY_POSE);
                changed = true;
            }
            List<EntityMetadata.Entry> entityMetadata = packedItems;

            EntityMetadata.Entry watchable =
                    WatchableIndexUtil.getIndex(entityMetadata, WatchableIndexUtil.ENTITY_SHARED_FLAGS);
            if (watchable != null) {
                // The newest flags the server sent; resyncPose resends them as server truth.
                player.serverSentSelfSharedFlags = watchable.detach();
                Object zeroBitField = watchable.value();
                if (zeroBitField instanceof Byte fieldByte) {
                    final byte field = fieldByte;
                    boolean isGliding = (field & 0x80) == 0x80;
                    boolean isSwimming = (field & 0x10) == 0x10;
                    boolean isSprinting = (field & 0x8) == 0x8;

                    final Runnable applySharedFlags = () -> {
                        player.swimState.onServerFlag(isSwimming);
                        player.packetStateData.swimmingPossible = isSwimming;
                        player.sprintState.onServerFlag(isSprinting);
                        // Minecraft#runTick applies the flag before the next tick's
                        // camel travel reads the controller's sprint.
                        player.vehicleData.camelSprintingState =
                                isSprinting ? SprintingState.STARTED : SprintingState.STOPPED;
                        // Protect this due to players being able to get the server to spam this packet a lot
                        if (player.isGliding != isGliding) {
                            // no-op
                        }
                        player.isGliding = isGliding;
                        // The local pose changes only in Player#updatePlayerPose, after the tick's aiStep.
                    };
                    bundledSharedFlags = applySharedFlags;
                }
            }

            // Java applies frozen ticks with the entity data. A synchronous ping here would reach the wire
            // ahead of the earlier transaction reserved for that bundle and prove its attributes too soon.
            if (player.isBedrockMovement()) {
                EntityMetadata.Entry frozen =
                        WatchableIndexUtil.getIndex(entityMetadata, WatchableIndexUtil.ENTITY_TICKS_FROZEN);
                if (frozen != null) {
                    if (!hasSendTransaction) player.sendTransaction();
                    hasSendTransaction = true;
                    player.latencyUtils.addRealTimeTaskNow(() -> player.powderSnowFrozenTicks = (int) frozen.value());
                }
            }

            EntityMetadata.Entry bedObject =
                    WatchableIndexUtil.getIndex(entityMetadata, WatchableIndexUtil.LIVING_SLEEPING_POS);
            if (bedObject != null) {
                Optional<BlockPos> bed = (Optional<BlockPos>) bedObject.value();
                // The Bedrock actor's sleep flag is delivered separately by
                // the bridge after the client acknowledges its own metadata.
                Runnable applyBedMetadata = () -> {
                    if (bed.isPresent()) {
                        player.isInBed = true;
                        BlockPos bedPos = bed.get();
                        player.bedPosition = new Vec3(
                                bedPos.getX() + 0.5,
                                bedPos.getY()
                                        + (player.getClientVersion()
                                                                .isNewerThanOrEquals(
                                                                        ac.cult.cultac.network.protocol.ClientVersion
                                                                                .V_26_3)
                                                        && ac.cult.blocksim.data.BlockIds.is(
                                                                player.compensatedWorld.getBlockStateIdAt(bedPos),
                                                                ac.cult.blocksim.data.BlockIds.STRAW_BED)
                                                ? 0.375
                                                : 0.6875),
                                bedPos.getZ() + 0.5);
                    } else {
                        player.isInBed = false;
                    }
                    player.refreshPlayerPose();
                };
                // LivingEntity#onSyncedDataUpdated runs setPosToBed as the data is handled, before the next aiStep. The
                // Bedrock bridge delivers its own sleep state later and keeps the ping after the packet's group.
                if (player.isBedrockMovement()) addTaskAfterPacketProof(event, player, applyBedMetadata);
                else addTaskBeforeNextTick(event, player, applyBedMetadata);
            }

            EntityMetadata.Entry handState =
                    WatchableIndexUtil.getIndex(entityMetadata, WatchableIndexUtil.LIVING_ENTITY_FLAGS);

            // This one only present if it changed
            if (handState != null && handState.value() instanceof Byte) {
                Object handValue = handState.value();
                boolean isRiptiding = (((byte) handValue) & 0x04) > 0;
                // resyncItemUse repeats the server's byte: the client reacts to it, the server view does not change.
                boolean resent = player.resendingSelfLivingFlags;
                if (!resent) player.serverSentSelfLivingFlags = handState.detach();

                if (player.usesModernJavaItemUse()) {
                    boolean stops = ((byte) handValue & 0x01) == 0;
                    int preceding = player.lastTransactionSent.get();
                    var proof = player.appendTrailingProofTransaction(event);
                    if (!resent) player.itemUseBurst.serverFlags((byte) handValue, proof);
                    else if (((byte) handValue & 1) != 0) player.itemUseBurst.flagsResent(proof);
                    if (proof != null) {
                        if (!event.isInsideBundle()) event.bundle();
                        if (stops)
                            player.latencyUtils.addRealTimeTask(preceding, player.clientItemUse::stopReachable);
                        player.latencyUtils.addRealTimeTask(proof.transaction(), () -> {
                            if (stops) player.clientItemUse.stopHandled();
                            // LivingEntity#onSyncedDataUpdated leaves the pose to Player#updatePlayerPose after aiStep.
                            player.isRiptidePose = isRiptiding;
                            boolean clientUsing = player.clientItemUse.definitelyUsing();
                            ac.cult.cultac.utils.data.ItemUseInventory.metadata(player, (byte) handValue);
                            RiptideUtil.serverUseFlags(player, (byte) handValue, clientUsing);
                        });
                    }
                } else {
                    if (!hasSendTransaction) player.sendTransaction();
                    player.latencyUtils.addRealTimeTaskNow(() -> {
                        player.isRiptidePose = isRiptiding;
                        player.refreshPlayerPose();
                    });
                }
            }

            if (bundledSharedFlags != null) {
                bundleSharedFlagsWithProof(event, player, bundledSharedFlags);
            }

            if (changed) {
                event.replace(new EntityMetadata(entityMetadataPacket.id(), packedItems));
            }
        } else if (spoofHealth) {
            boolean changed = false;
            for (int i = 0; i < packedItems.size(); i++) {
                EntityMetadata.Entry packedItem = packedItems.get(i);
                if (packedItem.id() == WatchableIndexUtil.LIVING_HEALTH && packedItem.value() instanceof Float health) {
                    TrackerData tracked = player.compensatedEntities.getTrackedEntity(observedEntityId);
                    // This index is health only on a living entity; an Interaction keeps its height there.
                    if (tracked == null || !EntityTypeUtil.isLiving(tracked.getEntityType())) break;
                    if (health <= 0.0f) {
                        break;
                    } // don't spoof dead entities
                    tracked.setHealth(health);
                    // don't spoof health of rideable entities if they aren't tracked
                    if (PacketEntityUtil.isRideable(tracked.getEntityType())
                            && player.lastTransactionSent.get() <= tracked.getLastTransactionHung()) {
                        break;
                    }
                    // show true health for players with health permission
                    if (player.healthPermission) {
                        break;
                    }
                    // don't spoof health of entities we're riding
                    if (player.getRidingVehicleId() == observedEntityId) break;
                    if (player.isObserveOnly()) break;

                    if (!changed) packedItems = new ArrayList<>(packedItems);
                    packedItems.set(i, EntityMetadata.Entry.health(packedItem.id(), event.getDecodedProtocol(), 1.0f));
                    changed = true;
                }
            }
            if (changed) {
                event.replace(new EntityMetadata(entityMetadataPacket.id(), packedItems));
            }
        }
    }

    private void handleAnimate(
            PacketSendEvent<ClientboundAnimate> event, CultPlayer player, ClientboundAnimate animation) {
        int action = animation.action();
        // ClientboundAnimatePacket moved WAKE_UP from 2 to 0 in 26.3 when
        // swings became a separate packet. Use the format decoded at this hook.
        boolean swingsInAnimate = !event.getDecodedProtocol().atLeast(ProtocolVersion.V26_3);
        int wakeUp = swingsInAnimate ? 2 : 0;
        if (player.entityID == animation.entityId()
                && swingsInAnimate
                && (action == 0 || action == 3)
                && !event.isCancelled()) {
            expectSwingEcho(event, player, action == 0 ? Hand.MAIN_HAND : Hand.OFF_HAND);
        }
        if (player.entityID == animation.entityId() && action == wakeUp) {
            // Geyser's LEAVE_BED animation changes only the upstream pose. Its
            // movement translator continues dropping auth movement while the
            // entity bed position is non-null, so Bedrock release is owned by
            // the later sleeping-position metadata boundary.
            // Geyser: JavaAnimateTranslator.java:106-110;
            // BedrockMovePlayer.java:74-79.
            if (player.isBedrockMovement()) {
                return;
            }
            addTaskBeforeNextTick(event, player, () -> {
                if (player.isInBed && player.bedPosition != null) {
                    ClientSleepingPosition.stopSleeping(
                            player,
                            BlockPos.containing(player.bedPosition.x, player.bedPosition.y, player.bedPosition.z));
                }
                player.isInBed = false;
                player.refreshPlayerPose();
            });
        } else if (action == wakeUp && !player.isBedrockMovement()) {
            int sleeperId = animation.entityId();
            TrackerData tracked = player.compensatedEntities.getTrackedEntity(sleeperId);
            // ClientPacketListener#handleAnimate casts the entity it wakes to Player.
            if (tracked == null || tracked.getEntityType() != EntityTypeIds.PLAYER) return;
            BlockPos bed = tracked.getSleepingPos();
            // LivingEntity#stopSleeping ends in clearSleepingPos, whatever its synced data is sent next.
            tracked.setSleepingPos(null);
            addTaskBeforeNextTick(event, player, () -> {
                PacketEntity sleeper = player.compensatedEntities.getEntity(sleeperId);
                if (sleeper == null) return;
                // LivingEntity#stopSleeping sets Pose.STANDING whether or not it finds a bed, and the pose data the
                // server sends for the wake-up comes after this packet.
                int handled = player.lastTransactionReceived.get();
                sleeper.onPose(EntityPose.STANDING, handled);
                sleeper.onSizeHandled(handled);
                if (bed != null) ClientSleepingPosition.stopSleeping(player, bed);
            });
        }
    }

    /** The sleeping position another player's synced data holds once the client has handled this packet. */
    private static void trackRemoteSleeper(CultPlayer player, int entityId, List<EntityMetadata.Entry> packedItems) {
        EntityMetadata.Entry bed = WatchableIndexUtil.getIndex(packedItems, WatchableIndexUtil.LIVING_SLEEPING_POS);
        if (bed == null || !(bed.value() instanceof Optional<?> position)) return;
        // Only AbstractBedBlock#onStopSleeping of a 26.3+ client changes the world a remote sleeper wakes in.
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) return;
        TrackerData tracked = player.compensatedEntities.getTrackedEntity(entityId);
        if (tracked == null || tracked.getEntityType() != EntityTypeIds.PLAYER) return;
        tracked.setSleepingPos((BlockPos) position.orElse(null));
    }

    // Before 26.3, LocalPlayer#swing sends ServerboundSwingPacket from ClientPacketListener#handleAnimate.
    private static void expectSwingEcho(PacketSendEvent<?> event, CultPlayer player, Hand hand) {
        ClientVersion client = player.getClientVersion();
        // Proof needs the client to handle the pings and the animate as one bundle, which starts at 1.19.4.
        if (player.isBedrockMovement()
                || !client.isOlderThan(ClientVersion.V_26_3)
                || client.isOlderThan(ClientVersion.V_1_19_4)) return;
        int lead = player.appendLeadingFlushProofTransaction(event);
        if (lead <= 0) return;
        CultPlayer.TrackedTransaction response = player.appendResponseProofTransaction(event);
        if (response == null) return;
        int responseTransaction = response.transaction();
        player.serverSwingEcho.expect(hand, lead, responseTransaction);
        player.latencyUtils.addRealTimeTask(
                responseTransaction, () -> player.serverSwingEcho.expire(hand, responseTransaction));
    }

    private static void bundleSharedFlagsWithProof(PacketSendEvent<?> event, CultPlayer player, Runnable task) {
        CultPlayer.TrackedTransaction proof = player.appendTrailingProofTransaction(event);
        if (proof == null) {
            player.sendTransaction();
            player.latencyUtils.addRealTimeTaskNow(task);
            return;
        }
        player.latencyUtils.addRealTimeTask(proof.transaction(), task);
    }

    /**
     * Runs {@code task} once the client has handled the event's packet and before its next tick: the client handles
     * a bundle in one task, so a ping bundled after the packet is answered with no tick in between. With no ping to
     * bundle, the next one sent after the packet proves it, without that bound.
     */
    private static void addTaskBeforeNextTick(PacketSendEvent<?> event, CultPlayer player, Runnable task) {
        CultPlayer.TrackedTransaction proof = player.appendTrailingProofTransaction(event);
        if (proof == null) {
            addTaskAfterPacketProof(event, player, task);
            return;
        }
        if (!event.isInsideBundle()) event.bundle();
        player.latencyUtils.addRealTimeTask(proof.transaction(), task);
    }

    private static void addTaskAfterPacketProof(PacketSendEvent<?> event, CultPlayer player, Runnable task) {
        // Register against the next transaction at after-send time. Metadata
        // handling later in this listener may synchronously send its own
        // pre-packet transactions, so registering earlier could bind the task
        // to a proof that precedes the packet whose state it applies.
        event.getTasksAfterSend().add(() -> {
            player.latencyUtils.addRealTimeTaskNext(task);
            player.sendTrailingTransaction();
        });
    }
}
