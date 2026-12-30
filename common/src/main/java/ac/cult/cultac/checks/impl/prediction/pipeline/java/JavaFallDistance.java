package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.List;

/** Mirrors Java Entity#baseTick/#move and LivingEntity#aiStep, in client tick order. */
public final class JavaFallDistance {
    private JavaFallDistance() {}

    private static PacketEntity actor(CultPlayer player, SimulationContext context) {
        return context.getVehicle() == null ? player.compensatedEntities.getSelf() : context.getVehicle();
    }

    /**
     * Entity#fallDistance of {@code actor} as its next controlled tick finds it: the carry's while it holds this
     * actor, else what the actor's last controlled tick left on it, which is zero for one never controlled.
     */
    public static double carried(PredictionCarry carry, PacketEntity actor) {
        return carry instanceof JavaPredictionCarry java && java.actor() == actor
                ? java.fallDistance()
                : actor.keptFallDistance;
    }

    /**
     * Keeps the distance {@code carry} holds on its actor when that is a living entity the player rides: the carry
     * moves on to another actor once the player leaves it.
     */
    public static void keepOnVehicle(CultPlayer player, PredictionCarry carry) {
        if (carry instanceof JavaPredictionCarry java
                && java.actor() != player.compensatedEntities.getSelf()
                && java.actor().isLivingEntity()) java.actor().keptFallDistance = java.fallDistance();
    }

    /**
     * Entity#baseTick of a living entity that holds a kept distance and that the player does not control this tick.
     * The client runs it for every entity, and through 26.3 it resets the distance in water and halves it in lava.
     */
    public static void tickKept(CultPlayer player, PacketEntity entity) {
        if (entity.keptFallDistance == 0.0 || fallsInBlockPass(player.getClientVersion())) return;
        PredictionCarry current = player.checkManager.getSimulationProcessor().getCurrentPredictionCarry();
        if (current instanceof JavaPredictionCarry carry && carry.actor() == entity) return;
        Vec3 at = entity.clientPhysicalPosition;
        SimpleCollisionBox box = GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, entity);
        entity.keptFallDistance = afterBaseTick(
                player.getClientVersion(),
                entity.keptFallDistance,
                touchesWater(player, box),
                ClientFluidQueries.depth(player, box, FluidTags.LAVA) > 0.0);
    }

    public static JavaCollisionState beforeMove(CultPlayer player, SimulationContext context, PredVector velocity) {
        PacketEntity actor = actor(player, context);
        double distance = carried(context.getProfileCarry(), actor);
        var world = context.getWorldData();
        boolean water = world.getInWater().determinePessimistically();
        boolean lava = world.getInLava().determinePessimistically();
        // handleOnClimbable runs in air travel, not water/lava travel. Use the START block.
        Vec3 start = context.getStart();
        boolean climb = actor.isLivingEntity()
                && !water
                && !lava
                && !context.usesFallFlyingMovement()
                && Collisions.onClimbable(player, start.x, start.y, start.z);
        // From 26.4 Entity#baseTick neither resets the distance in water nor halves it in lava.
        boolean baseTick = !fallsInBlockPass(context.getVersion());
        boolean reset = baseTick && water
                || climb
                || context.getVehicle() == null && player.isFlying
                || actor.isLivingEntity()
                        && (player.compensatedEntities.getSlowFallingAmplifier() != null
                                || player.compensatedEntities.getLevitationAmplifier() != null);
        distance = beforeMove(distance, baseTick && lava, reset, context.isGliding(), velocity.y);
        return JavaCollisionState.of(player, actor, storedDistance(context.getVersion(), distance));
    }

    /**
     * Whether Entity#applyEffectsFromBlocks owns the fall distance, as it does from 26.4: Entity#baseTick and
     * Entity#move no longer write it, and the pass accumulates it after its block callbacks ({@link BlockPass}).
     */
    public static boolean fallsInBlockPass(ClientVersion version) {
        return version.isNewerThanOrEquals(ClientVersion.V_26_4);
    }

    /**
     * Entity#applyEffectsFromBlocks' fall bookkeeping from 26.4 for an entity the client controls. During the pass
     * Entity#onInsideBlock resets the distance where the entity's path crosses a FALL_DAMAGE_RESETTING block, and
     * Entity#checkInsideBlocks notes each fluid the moving box meets. After its callbacks
     * Entity#updateFallDistanceAndCheckFallDamage adds the downward movement of the pass, scales the distance by
     * EntityFluidInteraction#getFallDistanceMultiplier and runs the actor's checkFallDamage.
     */
    public static final class BlockPass {
        private static final SimFluidState WATER = ClientFluidQueries.modelFluid(BlockIds.WATER.defaultState());

        private final double movedY;
        private final boolean inWater;
        private final boolean inLava;
        private boolean sweptWater;
        private Double boatLastYd;

        /**
         * {@code movedY} is the summed Y of the pass's movements; {@code inWater} and {@code inLava} are the fluids
         * Entity#baseTick's update found the actor in.
         */
        public BlockPass(double movedY, boolean inWater, boolean inLava) {
            this.movedY = movedY;
            this.inWater = inWater;
            this.inLava = inLava;
        }

        /** The pass of one move from {@code from} to {@code to}. */
        public static BlockPass of(Vec3 from, Vec3 to, boolean inWater, boolean inLava) {
            return new BlockPass(0.0 + (to.y - from.y), inWater, inLava);
        }

        /** Whether no block of the pass can change what it leaves of {@code distance}. */
        boolean settled(double distance) {
            return inWater || distance == 0 && !(movedY < 0.0);
        }

        /**
         * Entity#collidedWithFluid for the fluid of {@code block} at {@code pos} on the movement between the two boxes,
         * noting a water: EntityFluidInteraction#visitedFluidDuringMovement.
         */
        boolean sweepsFluid(
                CultPlayer player, SimpleCollisionBox from, SimpleCollisionBox to, BlockPos pos, int block) {
            SimFluidState fluid = ClientFluidQueries.modelFluid(block);
            if (fluid.isEmpty()) return false;
            double top = pos.getY() + ClientFluidQueries.height(player.compensatedWorld, pos, fluid);
            SimpleCollisionBox box =
                    new SimpleCollisionBox(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, top, pos.getZ() + 1.0);
            if (!from.collidedAlongVector(
                    new Vec3(to.minX - from.minX, to.minY - from.minY, to.minZ - from.minZ), List.of(box)))
                return false;
            if (fluid.isSame(WATER)) sweptWater = true;
            return true;
        }

        /**
         * Entity#onInsideBlock's centerInsideBlock for a FALL_DAMAGE_RESETTING block, whose inside shape is the full
         * cube: VoxelShape#clip of the entity's position between the two boxes.
         */
        static boolean centerPasses(SimpleCollisionBox from, SimpleCollisionBox to, BlockPos pos) {
            return Shapes.block()
                            .clip(
                                    new ac.cult.blocksim.engine.Vec3(
                                            (from.minX + from.maxX) * 0.5, from.minY, (from.minZ + from.maxZ) * 0.5),
                                    new ac.cult.blocksim.engine.Vec3(
                                            (to.minX + to.maxX) * 0.5, to.minY, (to.minZ + to.maxZ) * 0.5),
                                    new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ()))
                    != null;
        }

        /**
         * The distance the pass leaves of {@code distance} for {@code actor}, on the ground Entity#move left when
         * {@code landed}, with deltaMovement Y {@code velocityY}. HappyGhast#checkFallDamage does nothing, Strider's
         * resets in lava, and AbstractBoat's notes lastYd and resets only a boat that rides nothing.
         */
        double finish(PacketEntity actor, double distance, boolean landed, double velocityY) {
            if (movedY < 0.0) distance -= movedY;
            // EntityFluidInteraction#getFallDistanceMultiplier: a water met while moving, else the least of the fluids
            // the actor is in.
            distance *= inWater || sweptWater ? 0.0F : inLava ? 0.5F : 1.0F;
            if (actor instanceof PacketEntityHappyGhast) return distance;
            if (actor.isStrider() && inLava) return 0;
            if (actor.isBoat()) {
                boatLastYd = velocityY;
                return landed && actor.riding == null ? 0 : distance;
            }
            return landed ? 0 : distance;
        }

        /** AbstractBoat#lastYd as the pass's checkFallDamage left it, or null when it did not run for a boat. */
        public Double boatLastYd() {
            return boatLastYd;
        }
    }

    static double beforeMove(double distance, boolean lava, boolean reset, boolean gliding, double velocityY) {
        if (lava) distance *= 0.5;
        // LivingEntity#updateFallFlying -> Entity#checkFallDistanceAccumulation is BEFORE travel.
        if (gliding && velocityY > -0.5 && distance > 1.0) distance = 1.0;
        return reset ? 0.0 : distance;
    }

    /**
     * Entity#baseTick's own fall-distance writes, before the entity moves: water contact resets the distance in the
     * water update (updateFluidInteraction from 26.1), then lava contact halves it.
     */
    static double afterBaseTick(ClientVersion version, double distance, boolean water, boolean lava) {
        if (fallsInBlockPass(version)) return distance;
        return storedDistance(version, beforeMove(distance, lava, water, false, 0));
    }

    public record Moved(double fallDistance, Vec3 movement, boolean landed, DesyncStatus touchingWater) {}

    public static Moved afterCollision(CultPlayer player, PredictionResult result, Vec3 acceptedDiff) {
        SimulationContext context = result.getSimulationContext();
        PacketEntity actor = actor(player, context);
        double distance =
                beforeMove(player, context, result.getInitialStartingVel()).fallDistance();
        Vec3 movement = movement(result, acceptedDiff);
        boolean landed = landed(result, movement.y, context.getLastStuckSpeed().y);
        // From 26.4 Entity#move leaves the distance and the fluids as Entity#baseTick found them.
        if (fallsInBlockPass(context.getVersion()))
            return new Moved(distance, movement, landed, context.getWorldData().getInWater());
        if (distance != 0 && movement.lengthSqr() >= 1 && crossesResetBlock(player, context, movement)) distance = 0;
        boolean water = context.getWorldData().getInWater().determinePessimistically();
        Vec3 end = context.getStart().add(movement);
        // LivingEntity#checkFallDamage refreshes fluids BEFORE generic accumulation.
        if (actor.isLivingEntity() && !water && touchesWater(player, context, end)) {
            water = true;
            distance = 0;
        }
        boolean waterBelow = FluidTags.WATER.test(ClientFluidQueries.fluidAt(
                player.compensatedWorld,
                BlockPos.containing(end.x, end.y, end.z).below()));
        distance = afterMoveForActor(
                distance,
                movement.y,
                water,
                landed,
                actor.isBoat(),
                actor.riding != null,
                waterBelow,
                actor.isStrider() && context.getWorldData().getInLava().determinePessimistically());
        return new Moved(
                storedDistance(context.getVersion(), distance),
                movement,
                landed,
                water ? DesyncStatus.TRUE : context.getWorldData().getInWater());
    }

    static double afterMoveForActor(
            double distance,
            double dy,
            boolean water,
            boolean landed,
            boolean boat,
            boolean passenger,
            boolean waterBelow,
            boolean striderInLava) {
        if (striderInLava) return 0;
        if (boat) return passenger ? distance : afterMove(distance, dy, waterBelow, landed);
        return afterMove(distance, dy, water, landed);
    }

    private static boolean touchesWater(CultPlayer player, SimulationContext context, Vec3 end) {
        Vec3 to = context.getEnd();
        PredictionScratch scratch = PredictionScratch.of(player);
        var box = context.getToActualPose(scratch == null ? new SimpleCollisionBox() : scratch.fallWaterBox)
                .offset(end.x - to.x, end.y - to.y, end.z - to.z);
        return touchesWater(player, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    /** Entity#updateFluidHeightAndDoFluidPushing for water: whether {@code box} touches it. */
    public static boolean touchesWater(CultPlayer player, SimpleCollisionBox entityBox) {
        return touchesWater(
                player, entityBox.minX, entityBox.minY, entityBox.minZ, entityBox.maxX, entityBox.maxY, entityBox.maxZ);
    }

    /** The entity box's bounds deflated by 0.001, unsorted, as SimpleCollisionBox#expand(-0.001) leaves them. */
    private static boolean touchesWater(
            CultPlayer player, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double inset = -0.001;
        double lowX = minX - inset, lowY = minY - inset, lowZ = minZ - inset;
        double highX = maxX + inset, highY = maxY + inset, highZ = maxZ + inset;
        var world = player.compensatedWorld;
        for (int x = (int) Math.floor(lowX); x < Math.ceil(highX); x++)
            for (int y = (int) Math.floor(lowY); y < Math.ceil(highY); y++)
                for (int z = (int) Math.floor(lowZ); z < Math.ceil(highZ); z++) {
                    var fluid = ClientFluidQueries.modelFluid(world.getBlockStateIdAt(x, y, z));
                    if (FluidTags.WATER.test(fluid)
                            && y
                                            + (fluid.isEmpty()
                                                    ? 0.0F
                                                    : fluid.height(ClientFluidQueries.modelFluid(
                                                            world.getBlockStateIdAt(x, y + 1, z))))
                                    >= lowY) return true;
                }
        return false;
    }

    public static JavaPredictionCarry commit(CultPlayer player, PredictionResult result, Vec3 acceptedDiff) {
        SimulationContext context = result.getSimulationContext();
        double distance =
                beforeMove(player, context, result.getInitialStartingVel()).fallDistance();
        // Rejected packet endpoints must not manufacture a fall-distance reset.
        Vec3 movement = movement(result, acceptedDiff);
        var world = context.getWorldData();
        boolean water = world.getInWater().determinePessimistically();
        boolean landed = landed(result, movement.y, context.getLastStuckSpeed().y);
        // Entity#move's fall-damage-reset ray is after collision, before checkFallDamage.
        if (distance != 0.0 && movement.lengthSqr() >= 1.0 && crossesResetBlock(player, context, movement))
            distance = 0.0;
        distance = afterMove(distance, movement.y, water, landed);
        // entityInside -> makeStuckInBlock and the bubble/honey callbacks occur after landing.
        if (world.getStuckSpeed().getStuckSpeedMultiplier() != null
                || world.getBubbleColumn().hasBubbleColumn()
                || world.getHoneySlide().determinePessimistically()) distance = 0.0;
        return new JavaPredictionCarry(actor(player, context), storedDistance(context.getVersion(), distance));
    }

    static double storedDistance(ClientVersion version, double distance) {
        // Entity.fallDistance is a float through 1.21.4 and a double from 1.21.5.
        // Round each stored update: even a sub-1e-7 change can cross PowderSnowBlock's 2.5 threshold.
        return version.isOlderThan(ClientVersion.V_1_21_5) ? (float) distance : distance;
    }

    static double afterMove(double distance, double resolvedY, boolean water, boolean landed) {
        // 26.2 Entity#checkFallDamage promotes the FLOAT delta into its double accumulator.
        if (!water && resolvedY < 0.0) distance -= (float) resolvedY;
        return landed ? 0.0 : distance;
    }

    private static boolean landed(PredictionResult result, double movementY, double stuckY) {
        var down = result.getCollideAxisData().getYNeg();
        if (landsOnClip(down, movementY, stuckY)) return true;
        // Entity#collide can land on a lower shape and step over a corner in the same move.
        // Entity#move compares the requested fall with the final Y, even beyond the corner.
        if (down == null || !down.isLikelyCollide() || !Boolean.TRUE.equals(result.getSourceProvenStep())) return false;
        var trace = result.getValidMovements().getClosestTrace();
        return trace != null
                && trace.preCollisionMovement().y < 0.0D
                && trace.position().hasReason("step")
                && movementY > down.inMovementSpace(stuckY)
                && sameMoveY(movementY, trace.position().y * stuckY);
    }

    /**
     * True when this tick's packet-visible Y movement is exactly the probed downward clip, i.e. the
     * client landed on it. {@code movementY} is client space, so the clip (stored divided by
     * Entity#stuckSpeedMultiplier) must be scaled back first - see CollideAxisData.CollideResult.
     */
    static boolean landsOnClip(CollideAxisData.CollideResult down, double movementY, double stuckSpeedY) {
        return down != null && down.isLikelyCollide() && sameMoveY(movementY, down.inMovementSpace(stuckSpeedY));
    }

    /** Whether the packet-visible Y movement {@code movementY} is the Y movement {@code y} the model computes. */
    static boolean sameMoveY(double movementY, double y) {
        return Math.abs(movementY - y) <= 1.0E-7D;
    }

    /**
     * The move the tick commits: the packet's move, or the scaled prediction when the result flags and observe-only did
     * not accept the move in place of a setback.
     */
    static Vec3 movement(PredictionResult result, Vec3 acceptedDiff) {
        return result.hasEffectiveFlags() && !result.isAcceptedInPlaceOfSetback()
                ? result.getLegacyLikePredictionVector()
                        .multiply(result.getSimulationContext().getLastStuckSpeed())
                : acceptedDiff;
    }

    /**
     * Entity#move's verticalCollisionBelow, which sets a locally controlled actor's onGround: the requested Y is
     * downward and collision changed it, by landing on the probed clip or by a step-up. A requested Y of zero is never
     * below, even at rest on a block.
     */
    static boolean collidesBelow(double requestedY, Moved moved) {
        return requestedY < 0.0D && (moved.landed() || Math.abs(moved.movement().y - requestedY) > 1.0E-7D);
    }

    private static boolean crossesResetBlock(CultPlayer player, SimulationContext context, Vec3 movement) {
        Vec3 from = context.getStart();
        Vec3 to = from.add(movement.normalize().scale(Math.min(movement.length(), 8.0)));
        return player.compensatedWorld
                        .geometry()
                        .clipResetting(
                                from,
                                to,
                                id -> {
                                    return BlockTags.FALL_DAMAGE_RESETTING.test(id)
                                            || context.getVehicle() == null
                                                    && (BlockIds.is(id, BlockIds.END_PORTAL)
                                                            || BlockIds.is(id, BlockIds.END_GATEWAY));
                                },
                                id -> FluidTags.WATER.test(ClientFluidQueries.modelFluid(id)))
                != null;
    }
}
