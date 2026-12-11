package ac.cult.cultac.checks.impl.crystal;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.grim.grimac.api.storage.verbose.Verbose;

/** The end crystal attacks MultiActionsD leaves out: a place or dig after attacking an end crystal in one tick. */
@CheckData(
        name = "CrystalA",
        stableKey = "cult.crystal.attack_and_block_action",
        description = "Attacked an end crystal and interacted with a block in the same tick",
        experimental = true)
public class CrystalA extends BlockPlaceCheck {
    private static final Verbose V = Verbose.of("action=place").or("action=dig");

    private static final int ACTION_PLACE = 0;
    private static final int ACTION_DIG = 1;

    public CrystalA(CultPlayer player) {
        super(player);
    }

    public void onPlaceAfterAttack(BlockPlace place) {
        if (flag(V.write(verbose(), ACTION_PLACE)) && shouldModifyPackets() && shouldCancel()) {
            place.resync();
        }
    }

    public void onDigAfterAttack(BlockBreak blockBreak) {
        if (flag(V.write(verbose(), ACTION_DIG)) && shouldModifyPackets()) {
            blockBreak.cancel();
        }
    }
}
