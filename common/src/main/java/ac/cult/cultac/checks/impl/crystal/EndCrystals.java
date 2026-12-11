package ac.cult.cultac.checks.impl.crystal;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;

/** Reads end crystal targets from the player's compensated entities. */
public final class EndCrystals {
    private EndCrystals() {}

    public static boolean isEndCrystal(CultPlayer player, int entityId) {
        PacketEntity entity = player.compensatedEntities.getEntity(entityId);
        return entity != null && entity.type == EntityTypeIds.END_CRYSTAL;
    }

    /** Whether this client tick holds an attack and every attack of it hit an end crystal. */
    public static boolean attackedThisTick(CultPlayer player) {
        return player.packetOrderProcessor.isAttacking() && player.packetOrderProcessor.isAttackingOnlyEndCrystals();
    }
}
