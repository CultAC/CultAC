package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class TravelVelocityTransformer {
    private TravelVelocityTransformer() {}

    public static List<Vec3> transform(
            CultPlayer player,
            boolean onGround,
            Vec3 from,
            Vec3 playerVelocity,
            PredictionResult result,
            float additionalBlockFriction) {
        // Boat friction is special, not handled here
        if (isBoatVehicle(result)) {
            return Collections.singletonList(boatVelocity(player, playerVelocity, additionalBlockFriction));
        }

        List<Vec3> frictions = new ArrayList<>(4);
        transformInto(player, onGround, from, playerVelocity, result, additionalBlockFriction, frictions);
        return frictions;
    }

    /** Whether a Java client's travel started upward and a ceiling took that velocity. */
    private static boolean roseIntoCeiling(CultPlayer player, PredictionResult result) {
        MovementTrace trace = player.isBedrockMovement() || result.getValidMovements() == null
                ? null
                : result.getValidMovements().getClosestTrace();
        return trace != null
                && trace.preCollisionMovement() != null
                && trace.preCollisionMovement().y > 0.0D
                && trace.position().y < trace.preCollisionMovement().y;
    }

    private static boolean isBoatVehicle(PredictionResult result) {
        return result.getSimulationContext().getVehicle() != null
                && EntityTypeUtil.isBoat(result.getSimulationContext().getVehicle().type);
    }

    private static Vec3 boatVelocity(CultPlayer player, Vec3 playerVelocity, float additionalBlockFriction) {
        // Entity#move scales a boat's deltaMovement by getBlockSpeedFactor like any other entity's.
        Vec3 movedVelocity = additionalBlockFriction == 1.0F
                ? playerVelocity
                : playerVelocity.multiply(additionalBlockFriction, 1, additionalBlockFriction);
        // edge case with teleporting to top of water
        return player.boatData.nullifyNextY ? new Vec3(movedVelocity.x, 0, movedVelocity.z) : movedVelocity;
    }

    /** Appends the same transformed velocities as {@link #transform} into {@code frictions} (expected empty). */
    public static void transformInto(
            CultPlayer player,
            boolean onGround,
            Vec3 from,
            Vec3 playerVelocity,
            PredictionResult result,
            float additionalBlockFriction,
            List<Vec3> frictions) {
        // Boat friction is special, not handled here
        if (isBoatVehicle(result)) {
            frictions.add(boatVelocity(player, playerVelocity, additionalBlockFriction));
            return;
        }

        DesyncStatus carriedInWater = result.getSneakEdgeInWater();
        SneakEdgeBackoff.OpenWaterCarries openWater = result.getSneakEdgeOpenWater();
        boolean wetCarry = openWater != null && openWater.wet().contains(playerVelocity);
        boolean dryCarry = openWater != null && openWater.dry().contains(playerVelocity);
        if (wetCarry != dryCarry) carriedInWater = DesyncStatus.fromBoolean(wetCarry);
        List<Boolean> inWaterStates = (carriedInWater != null
                        ? carriedInWater
                        : result.getSimulationContext().getWorldData().getInWater())
                .getStates();
        List<Boolean> inLavaStates =
                result.getSimulationContext().getWorldData().getInLava().getStates();

        for (int waterIndex = 0, waterSize = inWaterStates.size(); waterIndex < waterSize; waterIndex++) {
            boolean inWater = inWaterStates.get(waterIndex);
            int travelled = frictions.size();
            for (int lavaIndex = 0, lavaSize = inLavaStates.size(); lavaIndex < lavaSize; lavaIndex++) {
                boolean inLava = inLavaStates.get(lavaIndex);
                Vec3 movedVelocity = playerVelocity;
                // Entity#move applies horizontal collision zeroing and then
                // getBlockSpeedFactor before LivingEntity#travel applies air/water friction.
                // Multiplying by an exact 1 keeps every component's bits.
                if (additionalBlockFriction != 1.0F || movedVelocity.getClass() != Vec3.class) {
                    movedVelocity = movedVelocity.multiply(additionalBlockFriction, 1, additionalBlockFriction);
                }

                // Water/lava overrides gliding status
                if (result.getSimulationContext().usesFallFlyingMovement() && !inWater && !inLava) {
                    if (!result.isGliderSwam()) frictions.add(movedVelocity);
                    continue;
                }

                // LivingEntity#getEffectiveGravity uses stored deltaMovement,
                // not the collision-clipped packet displacement. This matters
                // when a slow-falling player hits a ceiling.
                // LivingEntity#travelInFluid reads both before the move.
                boolean falling =
                        movedVelocity.y <= 0.0D && !((inWater || inLava) && roseIntoCeiling(player, result));
                double grav = player.compensatedEntities.getEntityInControl().gravity;
                if (falling && result.getSimulationContext().getEntities().getSlowFallingAmplifier() != null) {
                    grav = Math.min(grav, 0.01D);
                }
                if (!player.compensatedEntities.getEntityInControl().hasGravity) grav = 0;
                // The climb replaces the returned Y, not the stored deltaMovement getEffectiveGravity read.
                if (result.isJavaClimbBoost()) movedVelocity = new Vec3(movedVelocity.x, 0.2D, movedVelocity.z);
                Friction.applyTravelDrag(
                        player,
                        onGround,
                        from,
                        movedVelocity,
                        result.getSimulationContext(),
                        falling,
                        grav,
                        inWater,
                        inLava,
                        frictions);
            }
            if (inWater ? wetCarry : dryCarry) {
                openWater.nextStarts(inWater).addAll(frictions.subList(travelled, frictions.size()));
            }
        }

        // Player#travel replaces the travelled Y with 0.6 of the Y it travelled with, without gravity.
        if (result.getSimulationContext().getVehicle() == null
                && player.isFlying
                && result.getInitialStartingVel() != null) {
            // Player#tick gives a spectator noPhysics: its travel adds no Y and its move never clips, so the moved Y is
            // the Y the travel started with.
            double travelledY =
                    player.gamemode == GameMode.SPECTATOR ? playerVelocity.y : result.getInitialStartingVel().y;
            double flightY = travelledY * 0.6;
            frictions.replaceAll(velocity -> new Vec3(velocity.x, flightY, velocity.z));
        }

        // MCP-Reborn Strider#floatStrider only rewrites deltaMovement from the
        // post-travel Strider#tick path while the strider is actually in lava.
        if (!JavaMovementEngine.contextUsesExactEffects(result.getSimulationContext())
                && result.getSimulationContext().getVehicle() != null
                && result.getSimulationContext().getVehicle().type == EntityTypeIds.STRIDER
                && result.getSimulationContext()
                        .getWorldData()
                        .getInLava()
                        .getStates()
                        .contains(true)
                && !(Above.isAbove(player.y)
                        && player.compensatedWorld.getLavaFluidLevelAt(
                                        (int) Math.floor(player.x), (int) Math.floor(player.y + 1), (int)
                                                Math.floor(player.z))
                                == 0)) {
            int size = frictions.size();
            for (int i = 0; i < size; i++) {
                Vec3 friction = frictions.get(i);
                frictions.add(friction.scale(0.5).add(new Vec3(0, 0.05, 0)));
            }
        }
    }
}
