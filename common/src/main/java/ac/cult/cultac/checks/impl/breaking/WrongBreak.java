package ac.cult.cultac.checks.impl.breaking;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.grim.grimac.api.storage.verbose.Verbose;

@CheckData(
        name = "WrongBreak",
        stableKey = "cult.breaking.wrong_break",
        description = "Sent block break progress for a different block than the one being mined")
public class WrongBreak extends Check implements BlockBreakListener {
    private static final Verbose V = Verbose.of("action={digging}, last=[{mcpos}|null], pos={mcpos}");

    private boolean lastBlockWasInstantBreak = false;
    private BlockPos lastBlock, lastCancelledBlock, lastLastBlock = null;

    public WrongBreak(final CultPlayer player) {
        super(player);
    }

    // The digging that began unseen is judged as an instant break until the next start.
    @Override
    protected void onResume() {
        lastBlockWasInstantBreak = true;
        lastBlock = lastCancelledBlock = lastLastBlock = null;
    }

    // The client sometimes sends a weird cancel packet
    private boolean shouldExempt(final int block) {
        // lastLastBlock is always null when this happens, and lastBlock isn't
        if (lastLastBlock != null || lastBlock == null) return false;

        // and if this block is not an instant break
        // getBlockDamage might not return the correct value if the player
        // switched slots before this, check all slots just to be safe
        return !BlockBreakSpeed.couldInstantlyBreakBlock(player, block);
    }

    public void onBlockBreak(BlockBreak blockBreak) {
        if (blockBreak.action == PlayerAction.START_DESTROY_BLOCK) {
            final BlockPos pos = blockBreak.position;

            // getBlockDamage might not return the correct value if the player
            // switched slots before this, check all slots just to be safe
            lastBlockWasInstantBreak = BlockBreakSpeed.couldInstantlyBreakBlock(player, blockBreak.block);
            lastCancelledBlock = null;
            lastLastBlock = lastBlock;
            lastBlock = pos;
        }

        if (blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK) {
            final BlockPos pos = blockBreak.position;

            if (!shouldExempt(blockBreak.block) && !pos.equals(lastBlock)) {
                // https://github.com/GrimAnticheat/Grim/issues/1512
                if (!lastBlockWasInstantBreak && pos.equals(lastCancelledBlock)) {
                    var buf = V.write(verbose())
                            .uint(VerboseCodecs.digging(PlayerAction.ABORT_DESTROY_BLOCK))
                            .bool(lastBlock != null)
                            .mcPos(
                                    lastBlock == null ? 0 : lastBlock.getX(),
                                    lastBlock == null ? 0 : lastBlock.getY(),
                                    lastBlock == null ? 0 : lastBlock.getZ())
                            .mcPos(pos.getX(), pos.getY(), pos.getZ());
                    if (flag(buf)) {
                        if (shouldModifyPackets()) {
                            blockBreak.cancel();
                        }
                    }
                }
            }

            lastCancelledBlock = pos;
            lastLastBlock = null;
            lastBlock = null;
            return;
        }

        if (blockBreak.action == PlayerAction.STOP_DESTROY_BLOCK) {
            final BlockPos pos = blockBreak.position;

            // when a player looks away from the mined block, they send a cancel, and if they look at it again, they
            // don't send another start. (thanks mojang!)
            if (!pos.equals(lastCancelledBlock) && !lastBlockWasInstantBreak && !pos.equals(lastBlock)) {
                var buf = V.write(verbose())
                        .uint(VerboseCodecs.digging(PlayerAction.STOP_DESTROY_BLOCK))
                        .bool(lastBlock != null)
                        .mcPos(
                                lastBlock == null ? 0 : lastBlock.getX(),
                                lastBlock == null ? 0 : lastBlock.getY(),
                                lastBlock == null ? 0 : lastBlock.getZ())
                        .mcPos(pos.getX(), pos.getY(), pos.getZ());
                if (flag(buf)) {
                    if (shouldModifyPackets()) {
                        blockBreak.cancel();
                    }
                }
            }
        }
    }
}
