package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTags;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.ItemTypes;

/** Immutable entity-dependent shape inputs; never backed by a live server entity. */
public record JavaCollisionState(
        double fallDistance, boolean walksOnPowderSnow, boolean descending, boolean fallingBlock, boolean strider) {
    private static final VoxelShape FALLING_SNOW = Shapes.create(0, 0, 0, 1, (double) 0.9F, 1);
    /** LiquidBlock#SHAPE_STABLE, from 26.1 Strider#getLiquidCollisionShape. */
    private static final VoxelShape STRIDER_LAVA = Shapes.create(0, 0, 0, 1, 0.5, 1);

    /** States with a +0.0 fall distance by {@link #flagIndex}. */
    private static final JavaCollisionState[] AT_REST = atRest();

    public static JavaCollisionState of(CultPlayer player, PacketEntity actor, double fallDistance) {
        return of(
                fallDistance,
                walksOnPowderSnow(player, actor),
                isDescending(player, actor),
                actor.type == EntityTypeIds.FALLING_BLOCK,
                actor.isStrider());
    }

    /** Whether a collision shape of {@code state} reads the entity that moves, besides its bottom. */
    public static boolean readsActor(int state) {
        return BlockIds.is(state, BlockIds.POWDER_SNOW) || BlockIds.is(state, BlockIds.LAVA);
    }

    /** PowderSnowBlock#canEntityWalkOnPowderSnow: the walkable tag, or leather boots in a living entity's FEET slot. */
    public static boolean walksOnPowderSnow(CultPlayer player, PacketEntity actor) {
        if (EntityTags.POWDER_SNOW_WALKABLE_MOBS.test(actor.type)) return true;
        SimItemStack feet = actor == player.compensatedEntities.getSelf()
                ? player.getInventory().getBoots()
                : actor.feetItem;
        return feet.getItem() == ItemTypes.LEATHER_BOOTS;
    }

    /** A state with these components; a shared one when the fall distance is +0.0. */
    static JavaCollisionState of(
            double fallDistance, boolean walksOnPowderSnow, boolean descending, boolean fallingBlock, boolean strider) {
        if (Double.doubleToRawLongBits(fallDistance) == 0L)
            return AT_REST[flagIndex(walksOnPowderSnow, descending, fallingBlock, strider)];
        return new JavaCollisionState(fallDistance, walksOnPowderSnow, descending, fallingBlock, strider);
    }

    private static int flagIndex(boolean walksOnPowderSnow, boolean descending, boolean fallingBlock, boolean strider) {
        return (walksOnPowderSnow ? 1 : 0) | (descending ? 2 : 0) | (fallingBlock ? 4 : 0) | (strider ? 8 : 0);
    }

    private static JavaCollisionState[] atRest() {
        JavaCollisionState[] states = new JavaCollisionState[16];
        for (int i = 0; i < states.length; i++)
            states[i] = new JavaCollisionState(0.0, (i & 1) != 0, (i & 2) != 0, (i & 4) != 0, (i & 8) != 0);
        return states;
    }

    /** Entity#isDescending: LocalPlayer's shift key, or another entity's shared crouching flag. */
    public static boolean isDescending(CultPlayer player, PacketEntity actor) {
        return actor == player.compensatedEntities.getSelf() ? player.isSneaking : (actor.actionSharedFlags & 2) != 0;
    }

    public static JavaCollisionState current(CultPlayer player) {
        if (player == null || player.compensatedWorld == null || player.isBedrockMovement()) return null;
        PacketEntity actor = player.compensatedEntities.getEntityInControl();
        PredictionCarry carry = player.checkManager.getSimulationProcessor().getCurrentPredictionCarry();
        return of(player, actor, JavaFallDistance.carried(carry, actor));
    }

    /**
     * LiquidBlock#getCollisionShape for lava: a source has a shape for a strider whose bottom is above it, unless more
     * lava is over it (EntityCollisionContext#canStandOnFluid, Strider#canStandOnFluid).
     */
    public VoxelShape lavaShape(CultPlayer player, int state, int x, int y, int z, double entityBottom) {
        if (!strider || !(entityBottom > y + 0.5 - (double) 1.0E-5F)) return Shapes.empty();
        SimFluidState fluid = ClientFluidQueries.modelFluid(state);
        if (!fluid.isSource() || !ClientFluidQueries.is(player, fluid, FluidTags.LAVA)) return Shapes.empty();
        SimFluidState above = ClientFluidQueries.fluidAt(player.compensatedWorld, new BlockPos(x, y + 1, z));
        return above.isSame(fluid) ? Shapes.empty() : STRIDER_LAVA;
    }

    public VoxelShape powderSnowShape(int blockY, double entityBottom) {
        // Java PowderSnowBlock#getCollisionShape: falling precedes the boots/descending branch.
        // Preserve the promoted FLOAT height, not the double literal 0.9.
        if (fallDistance > 2.5) return FALLING_SNOW;
        if (fallingBlock || walksOnPowderSnow && !descending && entityBottom > blockY + 1.0 - (double) 1.0E-5F)
            return Shapes.block();
        return Shapes.empty();
    }
}
