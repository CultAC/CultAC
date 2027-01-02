package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.impl.movement.VehiclePredictionRunner;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.Vec3;

// Player velocity packets use a bundle proof when available, otherwise the Cult3.0-clean transaction sandwich.
@BedrockSupported
public class KnockbackHandler extends PacketModHandler {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("AntiKB")
            .stableKey("cult.velocity.anti_knockback")
            .altName("AntiKnockback")
            .configName("Knockback")
            .description("Did not take the expected entity knockback")
            .setback(0)
            .decay(0.025)
            .build();

    public KnockbackHandler(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    public int handleEntityVelocity(PacketSendEvent<ClientboundEntityMotion> event, ClientboundEntityMotion velocity) {
        if (player.isBedrockMovement()) {
            // The Geyser wire observer owns Bedrock motion and its receipt proof.
            return -1;
        }
        var motion = velocity;
        // The client handles a sent dismount or removal of its vehicle before this packet, so the player's own
        // velocity moves the player. Entity#rideTick clears it for a rider, also of a vehicle the client still has
        // to spawn.
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        boolean ownVelocity = motion.entityId() == player.entityID;
        boolean onFoot = vehicles.serverPlayerVehicle == null || vehicles.hasPendingServerDismount();
        if (ownVelocity && !onFoot) return -1;
        PacketEntity vehicle = ownVelocity ? null : vehicles.getVelocityMovementVehicle();
        int movementEntityId = vehicle != null ? vehicle.getEntityId() : player.entityID;
        if (motion.entityId() != movementEntityId) {
            return -1;
        }

        if (vehicle != null) {
            player.checkManager.getListener(VehiclePredictionRunner.class).onVehicleVelocity();
        }
        if (vehicle != null && vehicle.noAI) {
            return -1;
        }

        Vec3 playerVelocity = PacketCodecUtil.clientVelocityFromObserved(
                event.getDecodedProtocol(),
                player.getClientVersion(),
                new Vec3(
                        motion.velocity().x(),
                        motion.velocity().y(),
                        motion.velocity().z()));
        if (vehicle != null) {
            return -1;
        }

        if (shouldUseBundledProof()) {
            CultPlayer.TrackedTransaction transaction = bundlePacketWithTrailingTransaction(event, velocity);
            if (transaction != null) {
                handleEventAfterTransaction(playerVelocity, true, transaction.transaction(), motion.entityId());
                return transaction.transaction();
            }
        }

        player.sendTransaction();
        return handleEvent(playerVelocity, true, event, motion.entityId());
    }

    public void handleObservedEntityVelocity(
            Vec3 velocity,
            int entityId,
            long teleportRevision,
            CultPlayer.BedrockTransaction before,
            CultPlayer.BedrockTransaction receipt) {
        var entry = new TransactionVel.Bedrock(
                velocity,
                receipt.transaction(),
                isSetbackVal,
                entityId,
                teleportRevision,
                player.nextImpulseSequence());
        player.runSafely(() -> {
            lastSent = entry;
            player.addBedrockTransactionTask(before, () -> makeVelocityPossible(entry, velocity));
            player.addBedrockTransactionTask(receipt, () -> confirmVelocity(entry, velocity));
        });
    }
}
