package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Above;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;

/**
 * Strider#floatStrider on the controlled root, which Strider#tick runs after LivingEntity#tick. In lava, a strider
 * above the lower half of its block with no lava over that block gets Entity#setOnGround(true), whatever its own move
 * did. Any other strider in lava is buoyed instead.
 */
public final class JavaStriderFloat {
    private JavaStriderFloat() {}

    /** Whether floatStrider sets the root of {@code context} on the ground at {@code end}, where its travel left it. */
    public static DesyncStatus grounds(CultPlayer player, SimulationContext context, Vec3 end) {
        return isJavaStrider(player, context) && onSurface(player, end)
                ? inLava(player, context, end)
                : DesyncStatus.FALSE;
    }

    /** Whether floatStrider halves the root's deltaMovement and adds 0.05 to its Y at {@code end}. */
    static boolean buoys(CultPlayer player, SimulationContext context, Vec3 end) {
        return isJavaStrider(player, context)
                && !onSurface(player, end)
                && inLava(player, context, end).determinePessimistically();
    }

    private static boolean isJavaStrider(CultPlayer player, SimulationContext context) {
        return !player.isBedrockMovement()
                && context.getVehicle() != null
                && context.getVehicle().isStrider();
    }

    private static boolean onSurface(CultPlayer player, Vec3 at) {
        return Above.isAbove(at.y)
                && !ClientFluidQueries.is(
                        player,
                        ClientFluidQueries.fluidAt(
                                player.compensatedWorld,
                                BlockPos.containing(at.x, at.y, at.z).above()),
                        FluidTags.LAVA);
    }

    /**
     * Entity#isInLava as floatStrider reads it. Entity#baseTick set it at the tick's start. In 26.1 to 26.3
     * LivingEntity#checkFallDamage sets it again at the end of the move of a strider out of water, but
     * Strider#checkFallDamage does not call that for a strider in lava.
     */
    static DesyncStatus inLava(CultPlayer player, SimulationContext context, Vec3 end) {
        DesyncStatus atStart = context.getWorldData().getInLava();
        ClientVersion version = context.getVersion();
        if (atStart == DesyncStatus.TRUE
                || version.isOlderThan(ClientVersion.V_26_1)
                || JavaFallDistance.fallsInBlockPass(version)
                || context.getWorldData().getInWater().determinePessimistically()) return atStart;
        Vec3 to = context.getEnd();
        SimpleCollisionBox box =
                context.getToActualPose(new SimpleCollisionBox()).offset(end.x - to.x, end.y - to.y, end.z - to.z);
        if (player.compensatedWorld.hasRecentClientLavaChanges(box)) return DesyncStatus.UNKNOWN;
        DesyncStatus atEnd = DesyncStatus.fromBoolean(ClientFluidQueries.depth(player, box, FluidTags.LAVA) > 0.0);
        return atStart == atEnd || atEnd == DesyncStatus.TRUE ? atEnd : atStart;
    }
}
