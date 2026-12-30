package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;

/** What LivingEntity#stopSleeping does to the client's own world when a player leaves its bed. */
public final class ClientSleepingPosition {
    private ClientSleepingPosition() {}

    /**
     * ClientPacketListener#handleAnimate's WAKE_UP runs Player#stopSleepInBed on whichever player it names: when the
     * client still has a bed at that player's sleeping position, LivingEntity#stopSleeping runs the bed's
     * onStopSleeping before it stands the player up.
     */
    public static void stopSleeping(CultPlayer player, BlockPos bed) {
        if (player.isBedrockMovement() || !player.compensatedWorld.isChunkLoaded(bed.getX() >> 4, bed.getZ() >> 4))
            return;
        onStopSleeping(player, bed, player.compensatedWorld.getBlockStateIdAt(bed));
    }

    /**
     * AbstractBedBlock#onStopSleeping on a 26.3+ client; before 26.3 LivingEntity#stopSleeping takes only a BedBlock,
     * which a straw bed is not. gameplay/straw_bed_rule is not syncable, so the client reads its default
     * DESTROY_ON_LEAVE in every dimension, and StrawBedBlock#destroyOnLeave replaces the bed's head with air through
     * Level#setBlockAndUpdate. Block#updateOrDestroy destroys nothing on a client, so the foot stays until the
     * server's block update. gameplay/bed_rule's default keeps a BedBlock.
     */
    private static void onStopSleeping(CultPlayer player, BlockPos bed, int state) {
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && BlockIds.is(state, BlockIds.STRAW_BED)) player.compensatedWorld.setClientBlockAndUpdate(bed, 0);
    }
}
