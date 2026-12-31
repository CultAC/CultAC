package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.engine.FluidQueries;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;

/** A fluid current computed into owned scratch, allocating nothing once its player's view exists. */
public final class FluidCurrent {
    public double x;
    public double y;
    public double z;
    /** Contact exists even when its accumulated flow is zero or below the current cutoff. */
    public boolean touching;

    private static final double MINIMUM_PUSH = 0.0045000000000000005D;

    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final double[] flow = new double[3];
    private FluidQueries.View view;
    private CultPlayer viewPlayer;

    /**
     * Entity#updateFluidHeightAndDoFluidPushing's current from {@code fluidTag} on {@code entityBox} into x, y, z, or
     * false with none. {@code playerEntity} averages it as a player's; a slow horizontal velocity before it raises a
     * weak current to the minimum push.
     */
    public boolean compute(
            CultPlayer player,
            SimpleCollisionBox entityBox,
            boolean playerEntity,
            double velocityX,
            double velocityZ,
            FluidTags fluidTag,
            double scale) {
        return compute(player, entityBox, playerEntity, velocityX, velocityZ, fluidTag, scale,
                entityBox.minX + .001D, entityBox.minY + .001D, entityBox.minZ + .001D,
                entityBox.maxX - .001D, entityBox.maxY - .001D, entityBox.maxZ - .001D, true);
    }

    /**
     * EntityFluidInteraction.CurrentAccumulator#getImpulse for {@code fluidTag} on {@code entityBox} into x, y, z, or
     * false with none: {@link #compute} without the minimum push, which 26.4 applies once to the fluids' sum.
     */
    public boolean computeImpulse(
            CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity, FluidTags fluidTag, double scale) {
        return compute(player, entityBox, playerEntity, 0, 0, fluidTag, scale,
                entityBox.minX + .001D, entityBox.minY + .001D, entityBox.minZ + .001D,
                entityBox.maxX - .001D, entityBox.maxY - .001D, entityBox.maxZ - .001D, false);
    }

    /** {@link #computeImpulse} on the interaction box {@link #computePassenger} takes. */
    public boolean computePassengerImpulse(
            CultPlayer player, SimpleCollisionBox body, SimpleCollisionBox interaction, FluidTags tag, double scale) {
        return compute(player, body, true, 0, 0, tag, scale,
                interaction.minX, interaction.minY, interaction.minZ,
                interaction.maxX, interaction.maxY, interaction.maxZ, false);
    }

    /**
     * EntityFluidInteraction#applyCurrentsTo from 26.4 on the summed {@code impulse} of every touched fluid: while the
     * pushed horizontal velocity stays under 0.003, an impulse between 1.0E-5F and the minimum push grows to it.
     */
    public static Vec3 pushedImpulse(double velocityX, double velocityZ, Vec3 impulse) {
        double x = velocityX + impulse.x, z = velocityZ + impulse.z;
        return x * x + z * z < 9.0E-6 ? raisedImpulse(impulse) : impulse;
    }

    /** {@code impulse} at the minimum push when its length lies between 1.0E-5F and that push, else itself. */
    public static Vec3 raisedImpulse(Vec3 impulse) {
        double length = Math.sqrt(impulse.x * impulse.x + impulse.y * impulse.y + impulse.z * impulse.z);
        if (!(length > 1.0E-5F && length < MINIMUM_PUSH)) return impulse;
        return new Vec3(
                impulse.x / length * MINIMUM_PUSH, impulse.y / length * MINIMUM_PUSH, impulse.z / length * MINIMUM_PUSH);
    }

    /** Entity#getFluidInteractionBox after the ridden boat clips the already-deflated passenger box. */
    public boolean computePassenger(
            CultPlayer player, SimpleCollisionBox body, SimpleCollisionBox interaction,
            double velocityX, double velocityZ, FluidTags tag, double scale) {
        return compute(player, body, true, velocityX, velocityZ, tag, scale,
                interaction.minX, interaction.minY, interaction.minZ,
                interaction.maxX, interaction.maxY, interaction.maxZ, true);
    }

    private boolean compute(
            CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity,
            double velocityX, double velocityZ, FluidTags fluidTag, double scale,
            double minBoxX, double fluidMinY, double minBoxZ, double maxBoxX, double maxBoxY, double maxBoxZ,
            boolean minimumPush) {
        this.touching = false;
        if (!ClientFluidQueries.hasLoadedFluidNeighborhood(player, entityBox)) return false;
        int minX = (int) Math.floor(minBoxX);
        int minY = (int) Math.floor(fluidMinY);
        int minZ = (int) Math.floor(minBoxZ);
        int maxX = (int) Math.ceil(maxBoxX) - 1;
        int maxY = (int) Math.ceil(maxBoxY) - 1;
        int maxZ = (int) Math.ceil(maxBoxZ) - 1;
        // The old Entity updater also counts a tagged EmptyFluid, which a section without fluid still reads.
        if (!player.compensatedWorld.mayHaveFluid(minX, minY, minZ, maxX, maxY, maxZ)
                && !ClientFluidQueries.countsEmptyFluid(player, fluidTag)) return false;
        if (this.viewPlayer != player) {
            this.view = FluidTypeFlowing.view(player);
            this.viewPlayer = player;
        }

        double currentX = 0.0D;
        double currentY = 0.0D;
        double currentZ = 0.0D;
        int currentCount = 0;
        double height = 0.0D;
        boolean touched = false;
        boolean interaction = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1);
        // Entity measures from the deflated box; EntityFluidInteraction measures from the entity's box.
        double entityMinY = interaction ? entityBox.minY : fluidMinY;

        for (int blockX = minX; blockX <= maxX; blockX++) {
            for (int blockY = minY; blockY <= maxY; blockY++) {
                for (int blockZ = minZ; blockZ <= maxZ; blockZ++) {
                    this.pos.set(blockX, blockY, blockZ);
                    SimFluidState fluidState = ClientFluidQueries.fluidAt(player.compensatedWorld, this.pos);
                    // The old Entity updater counts tagged EmptyFluid's zero flow in its average; 26.1 skips it.
                    if (fluidState.isEmpty() && !ClientFluidQueries.usesLegacyFluidDepth(player)) continue;
                    // 26.3 tracks contact per fluid holder, apart from the one current accumulator it selects.
                    boolean contact = ClientFluidTagOrder.contactMatches(player, fluidState, fluidTag);
                    boolean current = ClientFluidTagOrder.currentMatches(player, fluidState, fluidTag);
                    if (!contact && !current) continue;

                    float fluidHeight = ClientFluidQueries.height(player.compensatedWorld, this.pos, fluidState);
                    // Entity's int + float rounds before promotion; EntityFluidInteraction adds to a double Y.
                    double fluidTop = interaction ? (double) blockY + fluidHeight : (double) (blockY + fluidHeight);
                    if (fluidTop < fluidMinY) {
                        continue;
                    }

                    touched |= contact;
                    if (!current) continue;
                    height = Math.max(fluidTop - entityMinY, height);
                    FluidTypeFlowing.flow(this.view, blockX, blockY, blockZ, fluidState, this.flow);
                    double flowX = this.flow[0];
                    double flowY = this.flow[1];
                    double flowZ = this.flow[2];
                    if (height < 0.4D) {
                        flowX *= height;
                        flowY *= height;
                        flowZ *= height;
                    }

                    currentX += flowX;
                    currentY += flowY;
                    currentZ += flowZ;
                    currentCount++;
                }
            }
        }

        double lengthSqr = currentX * currentX + currentY * currentY + currentZ * currentZ;
        this.touching = touched;
        // The accumulated-current cutoff belongs to EntityFluidInteraction, added in 26.1.
        if (currentCount == 0 || (interaction ? lengthSqr < 1.0E-5F : !(Math.sqrt(lengthSqr) > 0.0D))) {
            return false;
        }

        // Entity averages first for every entity. The newer accumulator averages only for players;
        // its non-player normalization reads the accumulated vector directly.
        if (playerEntity || !interaction) {
            double average = 1.0D / currentCount;
            currentX *= average;
            currentY *= average;
            currentZ *= average;
        }
        if (!playerEntity) {
            double length = Math.sqrt(currentX * currentX + currentY * currentY + currentZ * currentZ);
            // Vec3#normalize's exact threshold also applies after the older averaging step.
            if (length < 1.0E-5F) {
                currentX = 0.0D;
                currentY = 0.0D;
                currentZ = 0.0D;
            } else {
                currentX /= length;
                currentY /= length;
                currentZ /= length;
            }
        }
        currentX *= scale;
        currentY *= scale;
        currentZ *= scale;
        double length = Math.sqrt(currentX * currentX + currentY * currentY + currentZ * currentZ);
        if (minimumPush
                && Math.abs(velocityX) < 0.003
                && Math.abs(velocityZ) < 0.003
                && length < 0.0045000000000000005) {
            if (length < 1.0E-5F) {
                currentX = 0.0D;
                currentY = 0.0D;
                currentZ = 0.0D;
            } else {
                currentX = currentX / length * 0.0045000000000000005;
                currentY = currentY / length * 0.0045000000000000005;
                currentZ = currentZ / length * 0.0045000000000000005;
            }
        }
        // The contact stands; the claimed loader's build under simulation may apply no current to it.
        if (player.loaderFluids.omitsCurrent()) return false;
        this.x = currentX;
        this.y = currentY;
        this.z = currentZ;
        return true;
    }

    /**
     * False when {@link #compute} would find no current around {@code entityBox}: no section there holds fluid. A
     * tagged EmptyFluid has no flow.
     */
    static boolean mayTouchFluid(CultPlayer player, SimpleCollisionBox entityBox) {
        return player.compensatedWorld.mayHaveFluid(
                (int) Math.floor(entityBox.minX + 0.001D),
                (int) Math.floor(entityBox.minY + 0.001D),
                (int) Math.floor(entityBox.minZ + 0.001D),
                (int) Math.ceil(entityBox.maxX - 0.001D) - 1,
                (int) Math.ceil(entityBox.maxY - 0.001D) - 1,
                (int) Math.ceil(entityBox.maxZ - 0.001D) - 1);
    }
}
