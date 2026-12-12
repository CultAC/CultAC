package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.engine.FluidQueries;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.util.HashMap;
import java.util.List;

/** Vanilla liquid-presence, body-depth, and eye queries have different bounds. */
public final class ClientFluidQueries {
    private static final String CAN_FLOAT_WHILE_RIDDEN = "minecraft:can_float_while_ridden";

    private ClientFluidQueries() {}

    /** Immutable generated fluid snapshots, shared by states with the same fluid. */
    private static final class ModelFluids {
        private static final SimFluidState[] STATES = snapshots();

        private static SimFluidState[] snapshots() {
            var registry = DataTables.defaults().registry();
            var states = new SimFluidState[registry.stateCount()];
            var shared = new HashMap<SimFluidState, SimFluidState>();
            for (int id = 0; id < states.length; id++) {
                var fluid = SimFluidState.of(registry.facts(id));
                states[id] = shared.computeIfAbsent(fluid, value -> value);
            }
            return states;
        }
    }

    public static SimFluidState modelFluid(int state) {
        return ModelFluids.STATES[state];
    }

    public static SimFluidState fluidAt(CompensatedWorld world, BlockPos pos) {
        return modelFluid(world.getBlockStateIdAt(pos));
    }

    /** Uses the same owned shape cache as action raycasts. Ordinary fluid height queries stay uncached. */
    public static VoxelShape raycastShape(CompensatedWorld world, BlockPos pos, int state) {
        return FluidQueries.shape(
                modelFluid(state), () -> modelFluid(world.getBlockStateIdAt(pos.getX(), pos.getY() + 1, pos.getZ())));
    }

    public static float height(CompensatedWorld world, BlockPos pos, SimFluidState fluid) {
        return fluid.isEmpty()
                ? 0.0F
                : fluid.height(modelFluid(world.getBlockStateIdAt(pos.getX(), pos.getY() + 1, pos.getZ())));
    }

    /** 1.21.2–1.21.11's Entity#updateFluidHeightAndDoFluidPushing measures fluid depth from the deflated box. */
    public static boolean usesLegacyFluidDepth(CultPlayer player) {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement()
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && version.isOlderThan(ClientVersion.V_26_1);
    }

    /** 1.21.2–1.21.11 add the block Y and float fluid height before widening to double. */
    public static double fluidSurfaceY(CultPlayer player, int blockY, double fluidHeight) {
        return usesLegacyFluidDepth(player) ? (double) ((float) blockY + (float) fluidHeight) : blockY + fluidHeight;
    }

    public static boolean usesTagBasedFluidRules(CultPlayer player) {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
    }

    public static boolean is(CultPlayer player, SimFluidState state, FluidTags tag) {
        if (usesTagBasedFluidRules(player)) {
            return clientTags(player)
                    .fluids()
                    .getOrDefault(tag.key(), List.of())
                    .contains(state.type());
        }
        // Older clients retain the model's default fluid-tag membership.
        return tag.test(state);
    }

    public static ClientComponentRegistries.Tags clientTags(CultPlayer player) {
        player.registryState();
        // RegistryTags is decoded into dispatcher MODEL values on both platforms.
        // The observed wire can be older than that native representation.
        var connection = player.user.getCultConnection();
        var model = connection.dispatcher().runtime().data().version();
        var client = ProtocolVersion.of(player.getClientVersion().getProtocolVersion());
        return player.registryState.clientTags(model, client);
    }

    /** Classify one compensated cell without changing the caller's body-query bounds. */
    public static Sample sample(CultPlayer player, int block, BlockPos pos) {
        return sample(player, block, pos.getX(), pos.getY(), pos.getZ());
    }

    public static Sample sample(CultPlayer player, int block, int x, int y, int z) {
        if (usesTagBasedFluidRules(player)) {
            CompensatedWorld world = player.compensatedWorld;
            SimFluidState fluid = modelFluid(world.getBlockStateIdAt(x, y, z));
            if (fluid.isEmpty()) return Sample.EMPTY;
            return new Sample(
                    is(player, fluid, FluidTags.WATER),
                    is(player, fluid, FluidTags.LAVA),
                    fluid.height(modelFluid(world.getBlockStateIdAt(x, y + 1, z))));
        }
        // Older clients and Bedrock use the material and height rules,
        // including waterlogged blocks and the amount/9 height calculation.
        SimFluidState fluid = modelFluid(block);
        if (fluid.is("minecraft:water") || fluid.is("minecraft:flowing_water")) {
            return new Sample(true, false, player.compensatedWorld.getWaterFluidLevelAt(x, y, z));
        }
        if (BlockIds.is(block, BlockIds.LAVA)) {
            return new Sample(false, true, player.compensatedWorld.getLavaFluidLevelAt(x, y, z));
        }
        return Sample.EMPTY;
    }

    public record Sample(boolean water, boolean lava, double height) {
        private static final Sample EMPTY = new Sample(false, false, 0.0D);
    }

    public static boolean eyesInWater(CultPlayer player, SimpleCollisionBox body, Vec3 feet, double eyeY) {
        return eyesInWater(
                player, body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ, feet.x, feet.z, eyeY);
    }

    /** {@link #eyesInWater(CultPlayer, SimpleCollisionBox, Vec3, double)} on the body's bounds and the feet's X and Z. */
    public static boolean eyesInWater(
            CultPlayer player,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            double feetX,
            double feetZ,
            double eyeY) {
        if (!player.isBedrockMovement()) {
            // EntityFluidInteraction#update samples the eye from 26.1.
            if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1)) {
                return eyesInside(player, minX, minY, minZ, maxX, maxY, maxZ, feetX, feetZ, eyeY, FluidTags.WATER);
            }
            // Entity#updateFluidOnEyes: the float top of the fluid in the eye's block is over the eye.
            if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_20_5)) {
                float level = (float) player.compensatedWorld.getWaterFluidLevelAt(feetX, eyeY, feetZ);
                return (float) Math.floor(eyeY) + level > eyeY;
            }
        }
        // Before 1.20.5 Entity#updateFluidOnEyes samples 0.11111111F under the eye; Bedrock movement keeps that rule.
        double legacyEyeY = eyeY - 0.1111111119389534D;
        return legacyEyeY
                < (float) Math.floor(legacyEyeY)
                        + player.compensatedWorld.getWaterFluidLevelAt(feetX, legacyEyeY, feetZ);
    }

    public static DesyncStatus floatWhileRidden(
            CultPlayer player,
            SimulationContext context,
            boolean inWater,
            double waterDepth,
            boolean waterTimingUncertain) {
        var vehicle = context.getVehicle();
        if (vehicle == null) return DesyncStatus.FALSE;
        // LivingEntity#floatInLiquidWhileRidden reads the pre-travel body depth.
        // 26.3 selects both the entity and the fluid through synchronized tags.
        if (usesTagBasedFluidRules(player)) {
            return DesyncStatus.fromBoolean(clientTags(player)
                            .entities()
                            .getOrDefault(CAN_FLOAT_WHILE_RIDDEN, List.of())
                            .contains(EntityTypeUtil.modelType(vehicle.type).key())
                    && depth(player, context.getFromMinimumExtent(), FluidTags.ENTITY_FLOATABLE) > 0.4D);
        }
        if (!EntityTypeUtil.canFloatWhileRidden(vehicle.type) || !(waterDepth > 0.4D)) return DesyncStatus.FALSE;
        return waterTimingUncertain ? DesyncStatus.UNKNOWN : DesyncStatus.fromBoolean(inWater);
    }

    public static double depth(CultPlayer player, SimpleCollisionBox entityBox, FluidTags tag) {
        SimpleCollisionBox box = entityBox.copy().expand(-0.001D);
        if (!player.compensatedWorld.mayHaveFluid(
                (int) Math.floor(box.minX),
                (int) Math.floor(box.minY),
                (int) Math.floor(box.minZ),
                (int) Math.ceil(box.maxX) - 1,
                (int) Math.ceil(box.maxY) - 1,
                (int) Math.ceil(box.maxZ) - 1)) return 0.0D;
        double depth = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = (int) Math.floor(box.minX); x < Math.ceil(box.maxX); x++) {
            for (int y = (int) Math.floor(box.minY); y < Math.ceil(box.maxY); y++) {
                for (int z = (int) Math.floor(box.minZ); z < Math.ceil(box.maxZ); z++) {
                    SimFluidState fluid = fluidAt(player.compensatedWorld, pos.set(x, y, z));
                    if (fluid.isEmpty() || !is(player, fluid, tag)) continue;
                    double top = (double) y + height(player.compensatedWorld, pos, fluid);
                    if (top >= box.minY) depth = Math.max(depth, top - entityBox.minY);
                }
            }
        }
        return depth;
    }

    public static boolean eyesInside(
            CultPlayer player, SimpleCollisionBox body, Vec3 feet, double eyeY, FluidTags tag) {
        return eyesInside(
                player, body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ, feet.x, feet.z, eyeY, tag);
    }

    private static boolean eyesInside(
            CultPlayer player,
            double bodyMinX,
            double bodyMinY,
            double bodyMinZ,
            double bodyMaxX,
            double bodyMaxY,
            double bodyMaxZ,
            double feetX,
            double feetZ,
            double eyeY,
            FluidTags tag) {
        // SimpleCollisionBox#expand(-0.001D) on a copy of the body.
        double inflate = -0.001D;
        double minX = bodyMinX - inflate, minY = bodyMinY - inflate, minZ = bodyMinZ - inflate;
        double maxX = bodyMaxX + inflate, maxY = bodyMaxY + inflate, maxZ = bodyMaxZ + inflate;
        int x = (int) Math.floor(feetX), z = (int) Math.floor(feetZ);
        if (x < Math.floor(minX) || x >= Math.ceil(maxX) || z < Math.floor(minZ) || z >= Math.ceil(maxZ)) return false;
        // 26.1+ reads the eye inside EntityFluidInteraction#update, behind the gate on the whole body's cells.
        if (!player.compensatedWorld.mayHaveFluid(
                (int) Math.floor(minX),
                (int) Math.floor(minY),
                (int) Math.floor(minZ),
                (int) Math.ceil(maxX) - 1,
                (int) Math.ceil(maxY) - 1,
                (int) Math.ceil(maxZ) - 1)) return false;
        for (int y = (int) Math.floor(minY); y < Math.ceil(maxY); y++) {
            BlockPos pos = new BlockPos(x, y, z);
            SimFluidState fluid = fluidAt(player.compensatedWorld, pos);
            if (fluid.isEmpty() || !is(player, fluid, tag)) continue;
            float ordinaryHeight = height(player.compensatedWorld, pos, fluid);
            if ((double) y + ordinaryHeight < minY || eyeY < y) continue;
            BlockPos above = pos.above();
            // 26.3 measures the eye against FluidState#getHeightForCamera, 26.1 and 26.2 against FluidState#getHeight.
            float eyeHeight = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                            && fluid.isSource()
                            && player.compensatedWorld
                                    .geometry()
                                    .isFaceSturdy(
                                            player.compensatedWorld.getBlockStateIdAt(above), above, Direction.DOWN)
                    ? 1.0F
                    : ordinaryHeight;
            if (eyeY <= (double) y + eyeHeight) return true;
        }
        return false;
    }
}
