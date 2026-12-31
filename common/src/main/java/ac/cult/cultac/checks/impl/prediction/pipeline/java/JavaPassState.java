package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;

/**
 * The local player's Entity fields a block entity's Entity#move reads and writes: position, deltaMovement, onGround,
 * mainSupportingBlockPos with onGroundNoBlocks, stuckSpeedMultiplier (null when zero), fallDistance and the piston
 * deltas, plus the powder contact accumulated since this tick's Entity#baseTick cleared it. Water/lava contact is
 * the fluid refresh state left by travel and each reached virtual fall callback, not a fresh position query.
 * The player eye cache belongs to the local player even when this pass moves its root vehicle. sweptWater is
 * EntityFluidInteraction's touchedWhileMoving for a water, set by any block pass since this tick's Entity#baseTick.
 */
public record JavaPassState(
        Vec3 position,
        Vec3 velocity,
        boolean onGround,
        MainSupportingBlockData support,
        Vec3 stuckSpeed,
        double fallDistance,
        ClientPistonDeltas pistonDeltas,
        boolean powderContact,
        boolean inWater,
        boolean inLava,
        int playerEyeFluidContact,
        boolean sweptWater) {

    /** WATER membership at refresh; queries across tag updates use playerEyeFluidContact. */
    public boolean playerEyeInWater() {
        return (playerEyeFluidContact & 1) != 0;
    }

    public JavaPassState(
            Vec3 position,
            Vec3 velocity,
            boolean onGround,
            MainSupportingBlockData support,
            Vec3 stuckSpeed,
            double fallDistance,
            ClientPistonDeltas pistonDeltas,
            boolean powderContact,
            boolean inWater,
            boolean inLava,
            boolean playerEyeInWater) {
        this(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                inWater,
                inLava,
                ClientFluidQueries.eyeContactFromWater(playerEyeInWater),
                false);
    }

    public JavaPassState(
            Vec3 position,
            Vec3 velocity,
            boolean onGround,
            MainSupportingBlockData support,
            Vec3 stuckSpeed,
            double fallDistance,
            ClientPistonDeltas pistonDeltas,
            boolean powderContact,
            boolean inWater,
            boolean inLava) {
        this(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                inWater,
                inLava,
                0,
                false);
    }

    public JavaPassState(
            Vec3 position,
            Vec3 velocity,
            boolean onGround,
            MainSupportingBlockData support,
            Vec3 stuckSpeed,
            double fallDistance,
            ClientPistonDeltas pistonDeltas,
            boolean powderContact) {
        this(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                false,
                false);
    }

    public JavaPassState(
            Vec3 position,
            Vec3 velocity,
            boolean onGround,
            MainSupportingBlockData support,
            Vec3 stuckSpeed,
            double fallDistance,
            ClientPistonDeltas pistonDeltas) {
        this(position, velocity, onGround, support, stuckSpeed, fallDistance, pistonDeltas, false);
    }

    /** This state with {@code swept} for whether the actor's block passes met a water this tick. */
    public JavaPassState withSweptWater(boolean swept) {
        return swept == sweptWater
                ? this
                : new JavaPassState(
                        position,
                        velocity,
                        onGround,
                        support,
                        stuckSpeed,
                        fallDistance,
                        pistonDeltas,
                        powderContact,
                        inWater,
                        inLava,
                        playerEyeFluidContact,
                        swept);
    }

    public JavaPassState withPosition(Vec3 position) {
        return new JavaPassState(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                inWater,
                inLava,
                playerEyeFluidContact,
                sweptWater);
    }

    public JavaPassState withVelocity(Vec3 velocity) {
        return new JavaPassState(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                inWater,
                inLava,
                playerEyeFluidContact,
                sweptWater);
    }

    public JavaPassState withPistonDeltas(ClientPistonDeltas pistonDeltas) {
        return new JavaPassState(
                position,
                velocity,
                onGround,
                support,
                stuckSpeed,
                fallDistance,
                pistonDeltas,
                powderContact,
                inWater,
                inLava,
                playerEyeFluidContact,
                sweptWater);
    }
}
