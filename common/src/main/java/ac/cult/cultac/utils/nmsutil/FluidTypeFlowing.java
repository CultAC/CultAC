package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.engine.FluidQueries;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;

public class FluidTypeFlowing {
    public static Vector3dm getFlow(CultPlayer player, int originalX, int originalY, int originalZ) {
        BlockPos pos = new BlockPos(originalX, originalY, originalZ);
        SimFluidState fluidState = ClientFluidQueries.fluidAt(player.compensatedWorld, pos);
        if (fluidState.isEmpty()) return new Vector3dm();

        Vec3 flow = flow(player, pos, fluidState);
        return new Vector3dm(flow.x, flow.y, flow.z);
    }

    public static Vec3 flow(CultPlayer player, BlockPos pos, SimFluidState state) {
        // The dispatcher model is pinned to 26.3, including for older clients.
        var view = new FlowView(player);
        var result = FluidQueries.flow(
                view, new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ()), view.flowing(state));
        return new Vec3(result.x(), result.y(), result.z());
    }

    /** {@link #flow} at {@code x, y, z} into {@code out} as x, y, z through a {@link #view}, allocating nothing. */
    public static void flow(FluidQueries.View view, int x, int y, int z, SimFluidState state, double[] out) {
        FluidQueries.flow(view, x, y, z, view instanceof FlowView own ? own.flowing(state) : state, out);
    }

    /** The world queries {@link #flow} reads for {@code player}, reusable across calls. */
    public static FluidQueries.View view(CultPlayer player) {
        return new FlowView(player);
    }

    private record FlowView(CultPlayer player) implements FluidQueries.View {
        /**
         * The fluid FlowingFluid#getFlow reads for {@code state}. Only WaterloggedTransparentBlock#getFluidState
         * holds a falling source, and from 26.4 it is a plain source without the downward flow.
         */
        private SimFluidState flowing(SimFluidState state) {
            return state.source()
                            && state.falling()
                            && !player.isBedrockMovement()
                            && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)
                    ? new SimFluidState(state.type(), state.amount(), false, state.legacyBlock(), true)
                    : state;
        }

        @Override
        public SimFluidState fluidAt(int x, int y, int z) {
            return ClientFluidQueries.modelFluid(player.compensatedWorld.getBlockStateIdAt(x, y, z));
        }

        @Override
        public boolean blocksFlow(int x, int y, int z) {
            return BlockTags.BLOCKS_FLUID_FLOW.test(player.compensatedWorld.getBlockStateIdAt(x, y, z));
        }

        @Override
        public boolean isIce(int x, int y, int z) {
            return BlockFamilies.ICE.test(player.compensatedWorld.getBlockStateIdAt(x, y, z));
        }

        @Override
        public boolean isFaceSturdy(int x, int y, int z, ac.cult.blocksim.engine.Direction face) {
            var position = new BlockPos(x, y, z);
            return player.compensatedWorld
                    .geometry()
                    .isFaceSturdy(
                            player.compensatedWorld.getBlockStateIdAt(position),
                            position,
                            Direction.values()[face.ordinal()]);
        }
    }
}
