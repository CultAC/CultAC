package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.FluidCurrent;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;

public class FluidPush implements UncertaintyHandler {
    private static final double WATER_CURRENT_RADIUS = 0.014D;
    private static final double WATER_ENTRY_RADIUS = 0.028D;

    private final boolean beforeCollision;

    public FluidPush() {
        this(false);
    }

    /**
     * {@code beforeCollision} selects the instance that pushes a Java vehicle, which runs before
     * {@link CollisionModifier}: Entity#updateFluidHeightAndDoFluidPushing adds the current to the velocity that
     * Entity#collide then clips.
     */
    public FluidPush(boolean beforeCollision) {
        this.beforeCollision = beforeCollision;
    }

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !pushes(context) || flowingCurrentRadius(player, context, lastResult) <= 0.0D;
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector start,
            Vec3 end) {
        if (!pushes(context)) return start;
        double waterRadius = flowingCurrentRadius(player, context, lastContext);
        double verticalRadius = FluidPush.verticalRadius(waterRadius, start, end);
        if (waterRadius <= 0.0D) {
            return start;
        }

        PredVector adjusted = current(start, end, waterRadius, lastFlowing(lastContext));
        return verticalRadius > 0.0D ? UncertaintyHelper.handleVertical(adjusted, end, verticalRadius) : adjusted;
    }

    private static PredVector current(PredVector start, Vec3 end, double radius, DesyncStatus lastFlowing) {
        PredVector moved = UncertaintyHelper.handleCircular(start, end, radius);
        return moved == start ? start : new Current(start, moved, radius, lastFlowing);
    }

    private static DesyncStatus lastFlowing(PredictionResult lastContext) {
        return lastContext == null
                ? DesyncStatus.UNKNOWN
                : lastContext.getSimulationContext().getWorldData().getInFlowingLiquid();
    }

    /**
     * {@code before} moved towards the target across the disk of currents Entity#updateFluidHeightAndDoFluidPushing
     * can add, in a direction this handler does not resolve; {@link #resolvedCurrent} resolves it where it can.
     */
    public static final class Current extends PredVector {
        private final PredVector before;
        private final double radius;
        private final DesyncStatus lastFlowing;

        Current(PredVector before, Vec3 moved, double radius, DesyncStatus lastFlowing) {
            super(moved, before, UncertaintyHelper.CIRCULAR);
            this.before = before;
            this.radius = radius;
            this.lastFlowing = lastFlowing;
        }

        public PredVector before() {
            return before;
        }

        public double radius() {
            return radius;
        }

        /**
         * {@link #before} with the current this disk leaves on {@code x} or on z alone: the share of the one axis that
         * keeps the pushed velocity where the other axis is set afterwards.
         */
        Current along(boolean x, double y, Vec3 end) {
            Vec3 moved = x
                    ? new Vec3(CultMath.clamp(end.x, before.x - radius, before.x + radius), y, before.z)
                    : new Vec3(before.x, y, CultMath.clamp(end.z, before.z - radius, before.z + radius));
            return new Current(before, moved, radius, lastFlowing);
        }

        /**
         * The radius of last tick's current that the carried velocity may or may not hold: on the tick the player
         * enters the current while the engine could not tell whether last tick's box touched flowing fluid.
         */
        public double carriedReach() {
            return radius >= WATER_ENTRY_RADIUS && lastFlowing != DesyncStatus.FALSE ? WATER_CURRENT_RADIUS : 0.0D;
        }
    }

    /** The current whose disk leaves {@code vector} at its x and z, or null. */
    public static Current currentAt(PredVector vector) {
        Current current = vector.firstInLineage(Current.class);
        return current != null && current.x == vector.x && current.z == vector.z ? current : null;
    }

    /**
     * The current Entity#updateInWaterStateAndDoFluidPushing adds to the player's velocity before travel: the mean of
     * the normalized FlowingFluid#getFlow vectors of the fluid cells its box touches, times the fluid's scale. Null
     * where the flows the client reads may differ from the engine's: a chunk around the box not loaded, a block change
     * or block prediction there the client may not have applied, a flight toggle this tick, a vehicle or Bedrock
     * movement. Zero in flight: Player#isPushedByFluid is false while Abilities#flying holds at baseTick, which runs
     * before LocalPlayer#aiStep toggles it.
     */
    public static Vec3 resolvedCurrent(CultPlayer player, SimulationContext context, Current current) {
        if (context.getWorldData().getInFlowingLiquid() != DesyncStatus.TRUE
                && !FlightToggle.flyingBeforeAiStep(player)) return null;
        return resolvedCurrent(player, context, current.before().carriedStart());
    }

    /**
     * {@link #resolvedCurrent(CultPlayer, SimulationContext, Current)} for the {@code velocity} baseTick pushes,
     * whether or not a lower pose would touch the flow too.
     */
    static Vec3 resolvedCurrent(CultPlayer player, SimulationContext context, Vec3 velocity) {
        Vec3 start = context.getStart();
        if (start == null
                || context.getVehicle() != null
                || player.isBedrockMovement()
                || player.packetStateData.flyingStartBeforeTravel
                || player.packetStateData.flightStopThisClientTick) {
            return null;
        }
        if (FlightToggle.flyingBeforeAiStep(player)) return Vec3.ZERO;
        SimpleCollisionBox box = WaterCurrent.getWaterCurrentInteractionBox(player, context, start);
        // FlowingFluid#getFlow reads each touched cell's horizontal neighbours, the cells below and above them.
        if (!settled(
                player.compensatedWorld,
                (int) Math.floor(box.minX + 0.001D) - 1,
                (int) Math.floor(box.minY + 0.001D) - 1,
                (int) Math.floor(box.minZ + 0.001D) - 1,
                (int) Math.ceil(box.maxX - 0.001D),
                (int) Math.ceil(box.maxY - 0.001D),
                (int) Math.ceil(box.maxZ - 0.001D))) {
            return null;
        }
        if (WaterCurrent.sumsImpulses(player)) {
            Vec3 impulse = WaterCurrent.calculateImpulse(player, context, start);
            return impulse == null ? Vec3.ZERO : FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse);
        }
        Vec3 push = Vec3.ZERO;
        Vec3 water = WaterCurrent.calculateWaterCurrent(player, context, start, velocity);
        if (water != null) {
            push = water;
            velocity = velocity.add(water);
        }
        Vec3 lava = WaterCurrent.calculateLavaCurrent(player, context, start, velocity);
        return lava == null ? push : push.add(lava);
    }

    private static boolean settled(CompensatedWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) return false;
            }
        }
        SimpleCollisionBox cells = new SimpleCollisionBox(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
        if (world.hasRecentClientFluidChanges(cells) || world.hasRecentClientCollisionChanges(cells)) return false;
        if (!world.hasPendingBlockPredictions()) return true;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (world.hasPendingBlockPrediction(pos.set(x, y, z))) return false;
                }
            }
        }
        return true;
    }

    @Override
    public void positionInto(
            double[] xyz,
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector carrier,
            double endX,
            double endY,
            double endZ) {
        if (!pushes(context)) return;
        double waterRadius = flowingCurrentRadius(player, context, lastContext);
        double verticalRadius = endY < xyz[1] ? waterRadius : 0.0D;
        if (waterRadius <= 0.0D) {
            return;
        }

        UncertaintyHelper.circularInto(xyz, endX, endZ, waterRadius);
        if (verticalRadius > 0.0D) UncertaintyHelper.verticalInto(xyz, endY, verticalRadius);
    }

    private boolean pushes(SimulationContext context) {
        return CollisionModifier.isJavaVehicleMove(context) == beforeCollision;
    }

    private double flowingCurrentRadius(
            CultPlayer player, SimulationContext context, PredictionResult lastContext) {
        WorldData curWorldData = context.getWorldData();
        WorldData lastWorldData =
                lastContext == null ? null : lastContext.getSimulationContext().getWorldData();
        boolean inFlowingLiquid = curWorldData.getInFlowingLiquid().determineOptimistically();
        boolean enteredFlowingLiquid = inFlowingLiquid
                && (lastWorldData == null || !lastWorldData.getInFlowingLiquid().determinePessimistically());
        if (isPigOrStriderWater(context) || enteredFlowingLiquid) {
            return WATER_ENTRY_RADIUS + lavaCurrentWithWater(player, context);
        }

        return inFlowingLiquid ? WATER_CURRENT_RADIUS + lavaCurrentWithWater(player, context) : 0.0D;
    }

    /**
     * The length of the lava current an on-foot player in water gets as well: Entity#baseTick pushes once for each
     * fluid the box touches, and a slow player by at least the minimum push. From 26.4 the fluids share that minimum.
     */
    private static double lavaCurrentWithWater(CultPlayer player, SimulationContext context) {
        WorldData world = context.getWorldData();
        if (context.getStart() == null
                || player.isBedrockMovement()
                || context.getVehicle() != null
                || world.getInWater() == DesyncStatus.FALSE
                || world.getInLava() == DesyncStatus.FALSE) return 0.0D;
        Vec3 lava = WaterCurrent.calculateLavaCurrent(player, context, context.getStart(), Vec3.ZERO);
        if (lava == null) return 0.0D;
        return WaterCurrent.sumsImpulses(player)
                ? Math.min(lava.length(), WaterCurrent.lavaCurrentScale(player))
                : lava.length();
    }

    static double verticalRadius(double waterRadius, PredVector start, Vec3 end) {
        return end.y < start.y ? waterRadius : 0.0D;
    }

    private boolean isPigOrStriderRoot(SimulationContext context) {
        PacketEntity vehicle = context.getVehicle();
        return vehicle != null && (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER);
    }

    private boolean isPigOrStriderWater(SimulationContext context) {
        return isPigOrStriderRoot(context)
                && (context.getWorldData().getInWater().determineOptimistically()
                        || context.getWorldData().getInFlowingLiquid().determineOptimistically());
    }
}
