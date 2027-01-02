package ac.cult.cultac.checks.impl.scaffolding;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import java.util.function.Supplier;

@CheckData(
        name = "AirLiquidPlace",
        stableKey = "cult.scaffolding.air_liquid_place",
        description = "Placed a block against an invalid support")
public class AirLiquidPlace extends BlockPlaceCheck {
    public AirLiquidPlace(CultPlayer player) {
        super(player);
    }

    @Override
    public void onBlockPlace(final BlockPlace place) {
        if (player.gamemode == GameMode.CREATIVE) return;

        // A block only the client holds is the support its placement was made against; the server resolves the use
        // against its own liquid there, so the use goes no further.
        if (player.compensatedWorld.holdsSupportServerLacks(place.getPlacedAgainstBlockLocation())) {
            if (shouldModifyPackets() && shouldCancel()) place.withhold();
            return;
        }
        if (!isValidSupport(place) && flag() && shouldModifyPackets() && shouldCancel()) {
            place.resync();
        }
    }

    private boolean isValidSupport(BlockPlace place) {
        var world = player.compensatedWorld;
        if (world.lacksColumn(place.getPlacedAgainstBlockLocation())) return true;
        Supplier<Boolean> valid = () -> isValidSupport(world.getBlockStateIdAt(place.getPlacedAgainstBlockLocation()));
        return valid.get()
                || world.mayRefuseUnlitCrops() && world.withoutUnlitCrops(valid);
    }

    private static boolean isValidSupport(int state) {
        // The original material query inspected the block's default state.
        var registry = DataTables.defaults().registry();
        int defaultState = registry.block(state).defaultState();
        var facts = registry.facts(defaultState);
        return !facts.has(StateFacts.AIR)
                && !(BlockFamilies.LIQUID.test(defaultState) && facts.has(StateFacts.FLUID_SOURCE));
    }

    @Override
    protected int getDefaultCancelVL() {
        return 0;
    }
}
