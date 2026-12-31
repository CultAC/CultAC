package ac.cult.cultac.checks.impl.badpackets;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSpectatorAction;

@CheckData(
        name = "BadPacketsW",
        stableKey = "cult.badpackets.invalid_entity_target",
        description = "Interacted with non-existent entity",
        experimental = true)
public class BadPacketsW extends Check implements CheckListener {
    public BadPacketsW(CultPlayer player) {
        super(player);
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        validateTarget(event, packet);
    }

    @CultPacketHandler
    public void onSpectatorAction(
            PacketReceiveEvent<ServerboundSpectatorAction> event,
            CultPlayer player,
            ServerboundSpectatorAction packet) {
        packet.target().ifPresent(entityId -> {
            if (isInvalidEntityTarget(entityId)) {
                handleInvalidTarget(event, entityId);
            }
        });
    }

    public void handleInvalidTarget(PacketReceiveEvent event, int entityId) {
        if (flag("entityId=" + entityId) && shouldModifyPackets()) {
            event.setCancelled(true);
            player.onPacketCancel();
        }
    }

    private void validateTarget(PacketReceiveEvent event, ServerboundInteract interact) {
        // ServerGamePacketListenerImpl disconnects a player that attacks itself.
        if (interact != null && isOwnPlayerUnderAnotherCamera(interact.entityId()) && shouldModifyPackets()) {
            event.setCancelled(true);
            return;
        }
        if (interact != null
                && isInvalidEntityTarget(interact.entityId())
                && !player.clientSideCrystals.isShownCrystal(
                        interact.entityId(), player.packetStateData.acceptedClientTick)
                && !player.clientSideProjectiles.isShownProjectile(
                        interact.entityId(), player.compensatedEntities.clientTicks())) {
            handleInvalidTarget(event, interact.entityId());
        }
    }

    /** LocalPlayer#raycastHitResult leaves out the camera alone: from another entity's eyes it may hit the own player. */
    private boolean isOwnPlayerUnderAnotherCamera(int entityId) {
        return entityId == player.entityID && !player.cameraEntity.isSelf();
    }

    private boolean isInvalidEntityTarget(int entityId) {
        if (isOwnPlayerUnderAnotherCamera(entityId)) return false;
        return !player.compensatedEntities.entityMap.containsKey(entityId)
                && !player.compensatedEntities.serverPositionsMap.containsKey(entityId)
                && player.compensatedEntities.enderDragonOfPart(entityId).isEmpty();
    }
}
