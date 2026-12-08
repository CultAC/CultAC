package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.BlockSimClientVersion;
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
        // The model's tables serve every client; the view reads the fluid this client holds from them.
        var view = new FlowView(player);
        var result = FluidQueries.flow(
                view,
                new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ()),
                view.flowing(state, pos.getX(), pos.getY(), pos.getZ()));
        return new Vec3(result.x(), result.y(), result.z());
    }

    /** {@link #flow} at {@code x, y, z} into {@code out} as x, y, z through a {@link #view}, allocating nothing. */
    public static void flow(FluidQueries.View view, int x, int y, int z, SimFluidState state, double[] out) {
        FluidQueries.flow(view, x, y, z, view instanceof FlowView own ? own.flowing(state, x, y, z) : state, out);
    }

    /** The world queries {@link #flow} reads for {@code player}, reusable across calls. */
    public static FluidQueries.View view(CultPlayer player) {
        return new FlowView(player);
    }

    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();

    private record FlowView(CultPlayer player) implements FluidQueries.View {
        /**
         * The fluid FlowingFluid#getFlow reads for the model's {@code state} at a cell. Through 26.3
         * WaterloggedTransparentBlock#getFluidState holds a falling source, whose flow points down beside a sturdy
         * face; from 26.4 it holds the plain source of the model's tables.
         */
        private SimFluidState flowing(SimFluidState state, int x, int y, int z) {
            if (state.isEmpty() || !fallsWhenWaterlogged()) return state;
            return REGISTRY.fluid(player.compensatedWorld.getBlockStateIdAt(x, y, z), BlockSimClientVersion.V26_3);
        }

        private boolean fallsWhenWaterlogged() {
            return player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_26_4);
        }

        @Override
        public SimFluidState fluidAt(int x, int y, int z) {
            int state = player.compensatedWorld.getBlockStateIdAt(x, y, z);
            return fallsWhenWaterlogged()
                    ? REGISTRY.fluid(state, BlockSimClientVersion.V26_3)
                    : ClientFluidQueries.modelFluid(state);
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
