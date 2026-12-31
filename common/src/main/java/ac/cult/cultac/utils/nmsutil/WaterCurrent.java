package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;

public final class WaterCurrent {
    private WaterCurrent() {}

    public static Vec3 calculateWaterCurrent(
            CultPlayer player, SimulationContext context, Vec3 position, Vec3 velocityBeforeCurrent) {
        SimpleCollisionBox fluidInteractionBox =
                getWaterCurrentInteractionBox(scratchBox(player), player, context, position);
        PacketEntity vehicle = context.getVehicle();
        if (vehicle != null) {
            if (EntityTypeUtil.isBoat(vehicle.type)) {
                return null;
            }

            // MCP-Reborn Entity#baseTick calls updateFluidInteraction on the
            // controlled root vehicle before LivingEntity#travelRidden, and
            // EntityFluidInteraction.Tracker#applyCurrentTo uses the non-player
            // current rule for that vehicle entity. Mounted non-boat motion in
            // water therefore starts from the vehicle box and normalized current,
            // not from the passenger player's box/current path.
            return calculateWaterCurrent(player, fluidInteractionBox, false, velocityBeforeCurrent);
        }

        return calculateWaterCurrent(player, fluidInteractionBox, true, velocityBeforeCurrent);
    }

    public static Vec3 calculateLavaCurrent(
            CultPlayer player, SimulationContext context, Vec3 position, Vec3 velocityBeforeCurrent) {
        PacketEntity vehicle = context.getVehicle();
        if (vehicle instanceof ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus) {
            return null;
        }
        SimpleCollisionBox entityBox = getWaterCurrentInteractionBox(scratchBox(player), player, context, position);
        return calculateFluidCurrent(
                player, entityBox, vehicle == null, velocityBeforeCurrent, FluidTags.LAVA, lavaCurrentScale(player));
    }

    /** LavaFluid#getFlowScale: the dimension's fast_lava attribute triples it. */
    public static double lavaCurrentScale(CultPlayer player) {
        return player.compensatedWorld.hasFastLava() ? 0.007D : 0.0023333333333333335D;
    }

    /** Whether EntityFluidInteraction#applyCurrentsTo sums the fluids' impulses under one minimum push, as from 26.4. */
    public static boolean sumsImpulses(CultPlayer player) {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
    }

    /**
     * The impulses EntityFluidInteraction#applyCurrentsTo sums from 26.4, one for each fluid touching the player or its
     * controlled root at {@code position}, before the minimum push; null where no fluid has one.
     */
    public static Vec3 calculateImpulse(CultPlayer player, SimulationContext context, Vec3 position) {
        SimpleCollisionBox box = getWaterCurrentInteractionBox(scratchBox(player), player, context, position);
        return calculateImpulse(player, box, context.getVehicle() == null);
    }

    /** {@link #calculateImpulse(CultPlayer, SimulationContext, Vec3)} for the entity whose box is {@code entityBox}. */
    public static Vec3 calculateImpulse(CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity) {
        if (!FluidCurrent.mayTouchFluid(player, entityBox)) return null;
        return calculateImpulse(scratchCurrent(player), player, entityBox, playerEntity);
    }

    /** {@link #calculateImpulse(CultPlayer, SimpleCollisionBox, boolean)} computed in {@code current}'s scratch. */
    public static Vec3 calculateImpulse(
            FluidCurrent current, CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity) {
        Vec3 impulse = null;
        if (current.computeImpulse(player, entityBox, playerEntity, FluidTags.WATER, 0.014D)) {
            impulse = new Vec3(current.x, current.y, current.z);
        }
        if (current.computeImpulse(player, entityBox, playerEntity, FluidTags.LAVA, lavaCurrentScale(player))) {
            impulse = impulse == null
                    ? new Vec3(current.x, current.y, current.z)
                    : impulse.add(current.x, current.y, current.z);
        }
        return impulse;
    }

    /**
     * {@code velocity} after a 26.4 Entity#updateFluidInteraction pushes a non-player entity in {@code entityBox} by
     * the one sum of its fluids' impulses.
     */
    public static Vec3 withSummedNonPlayerCurrents(CultPlayer player, SimpleCollisionBox entityBox, Vec3 velocity) {
        Vec3 impulse = calculateImpulse(player, entityBox, false);
        return impulse == null ? velocity : velocity.add(FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse));
    }

    /** {@code velocity} after Entity#updateFluidInteraction pushes a non-player entity in {@code entityBox}. */
    public static Vec3 withNonPlayerCurrents(CultPlayer player, SimpleCollisionBox entityBox, Vec3 velocity) {
        if (sumsImpulses(player)) return withSummedNonPlayerCurrents(player, entityBox, velocity);
        Vec3 water = calculateNonPlayerWaterCurrent(player, entityBox, velocity);
        if (water != null) velocity = velocity.add(water);
        Vec3 lava = calculateFluidCurrent(player, entityBox, false, velocity, FluidTags.LAVA, lavaCurrentScale(player));
        return lava == null ? velocity : velocity.add(lava);
    }

    public static Vec3 calculateNonPlayerWaterCurrent(
            CultPlayer player, SimpleCollisionBox entityBox, Vec3 velocityBeforeCurrent) {
        return calculateWaterCurrent(player, entityBox, false, velocityBeforeCurrent);
    }

    public static SimpleCollisionBox getWaterCurrentInteractionBox(
            CultPlayer player, SimulationContext context, Vec3 position) {
        return getWaterCurrentInteractionBox(new SimpleCollisionBox(), player, context, position);
    }

    /** The player's scratch box, read only within one current computation, or a fresh box without one. */
    private static SimpleCollisionBox scratchBox(CultPlayer player) {
        PredictionScratch scratch = PredictionScratch.of(player);
        return scratch == null ? new SimpleCollisionBox() : scratch.fluidBox;
    }

    /** The player's scratch current, read only within one current computation, or a fresh one without one. */
    private static FluidCurrent scratchCurrent(CultPlayer player) {
        PredictionScratch scratch = PredictionScratch.of(player);
        return scratch == null ? new FluidCurrent() : scratch.fluidCurrent;
    }

    /** {@link #getWaterCurrentInteractionBox(CultPlayer, SimulationContext, Vec3)} written into {@code out}. */
    public static SimpleCollisionBox getWaterCurrentInteractionBox(
            SimpleCollisionBox out, CultPlayer player, SimulationContext context, Vec3 position) {
        PacketEntity vehicle = context.getVehicle();
        if (vehicle != null) {
            return GetBoundingBox.getPacketEntityBoundingBox(out, player, position.x, position.y, position.z, vehicle);
        }

        // MCP-Reborn Entity#getFluidInteractionBox deflates the entity's
        // current bounding box. For players, that box comes from the exact
        // tick pose already chosen before Entity#baseTick updates fluid
        // interaction, so water current must sample the frozen simulation pose
        // rather than the mutable live CultPlayer pose.
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out,
                position.x,
                position.y,
                position.z,
                context.getPose().width * context.getScale(),
                context.getPose().height * context.getScale());
    }

    private static Vec3 calculateWaterCurrent(
            CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity, Vec3 velocityBeforeCurrent) {
        return calculateFluidCurrent(player, entityBox, playerEntity, velocityBeforeCurrent, FluidTags.WATER, 0.014D);
    }

    private static Vec3 calculateFluidCurrent(
            CultPlayer player,
            SimpleCollisionBox entityBox,
            boolean playerEntity,
            Vec3 velocityBeforeCurrent,
            FluidTags fluidTag,
            double scale) {
        if (!FluidCurrent.mayTouchFluid(player, entityBox)) return null;
        FluidCurrent current = scratchCurrent(player);
        return current.compute(
                        player,
                        entityBox,
                        playerEntity,
                        velocityBeforeCurrent.x,
                        velocityBeforeCurrent.z,
                        fluidTag,
                        scale)
                ? new Vec3(current.x, current.y, current.z)
                : null;
    }
}
