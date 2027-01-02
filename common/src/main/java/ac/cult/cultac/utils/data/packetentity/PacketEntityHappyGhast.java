package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;

public class PacketEntityHappyGhast extends PacketEntityTrackXRot {
    private final CultPlayer player;
    public boolean hasBodyArmor = false;
    public boolean staysStill = false;
    public float movementSpeedAttribute = 0.05F;
    public float flyingSpeedAttribute = 0.05F;

    public PacketEntityHappyGhast(CultPlayer player, int entityId, int type, double x, double y, double z, float yaw) {
        super(player, entityId, type, x, y, z, yaw);
        this.player = player;
    }

    /**
     * HappyGhast#sanitizeScale caps the scale at 1. A client older than happy ghasts gets a ghast in its place and
     * Geyser sends Bedrock the uncapped scale, neither with a cap.
     */
    @Override
    protected float sanitizeScale(float scale) {
        boolean capped =
                !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_6);
        return capped ? Math.min(scale, 1.0F) : scale;
    }

    public float getRiddenTickYaw(float controllerYaw) {
        return turnedTowards(clientPhysicalYaw, controllerYaw);
    }

    private static float turnedTowards(float yaw, float controllerYaw) {
        return (yaw + CultMath.wrapDegrees(controllerYaw - yaw) * 0.08F) % 360.0F;
    }

    /** LivingEntity#travelRidden runs tickRidden on every client, after the interpolation step and before its riders tick. */
    @Override
    public void onMovement(CultPlayer player, boolean highBound) {
        super.onMovement(player, highBound);
        if (!player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_6)
                && !isDead
                && hasBodyArmor
                && !staysStill
                && !passengers.isEmpty()
                && passengers.getFirst() instanceof PacketEntityPlayer driver) {
            float turned = turnedTowards(interpYaw, driver.clientPhysicalYaw);
            // InterpolationHandler#interpolate moves its target by what turned the entity since its last step.
            if (steps > 0) packetYaw += CultMath.wrapDegrees(turned - interpYaw);
            interpYaw = turned;
        }
    }

    public Vec3 getRiddenInput(
            CultPlayer player, Vec3 rawInputState, float itemUse, boolean jumping, float controllerPitch) {
        Vec3 controllerInput = getExactControllerModifiedInput(rawInputState, itemUse);
        float xxa = (float) controllerInput.x;
        float zza = (float) controllerInput.z;
        float vertical = 0.0F;
        float forward = 0.0F;

        if (zza != 0.0F) {
            float pitchRadians = controllerPitch * ((float) Math.PI / 180F);
            vertical = -player.trigHandler.clientSin(pitchRadians);
            forward = player.trigHandler.clientCos(pitchRadians);
            if (zza < 0.0F) {
                vertical *= -0.5F;
                forward *= -0.5F;
            }
        }

        if (jumping) {
            vertical += 0.5F;
        }

        return new Vec3(xxa, vertical, forward).scale(3.9F * flyingSpeedAttribute);
    }

    public Vec3 getTravelInputVector(CultPlayer player, Vec3 riddenInput, float yaw) {
        double lengthSqr = riddenInput.lengthSqr();
        if (lengthSqr < 1.0E-7D) {
            return Vec3.ZERO;
        }

        Vec3 scaled =
                (lengthSqr > 1.0D ? riddenInput.normalize() : riddenInput).scale(flyingSpeedAttribute * 5.0F / 3.0F);
        float yawRadians = yaw * ((float) Math.PI / 180F);
        float sin = player.trigHandler.clientSin(yawRadians);
        float cos = player.trigHandler.clientCos(yawRadians);
        return new Vec3(scaled.x * cos - scaled.z * sin, scaled.y, scaled.z * cos + scaled.x * sin);
    }

    private Vec3 getExactControllerModifiedInput(Vec3 rawInputState, float itemUse) {
        float xxa = (float) rawInputState.x;
        float zza = (float) rawInputState.z;
        float rawLengthSqr = xxa * xxa + zza * zza;
        if (rawLengthSqr < 1.0E-7F) {
            return Vec3.ZERO;
        }

        float rawLength = CultMath.sqrt(rawLengthSqr);
        float normalizedX = xxa / rawLength;
        float normalizedZ = zza / rawLength;

        float modifiedX = normalizedX * 0.98F * itemUse;
        float modifiedZ = normalizedZ * 0.98F * itemUse;
        float modifiedLength = CultMath.sqrt(modifiedX * modifiedX + modifiedZ * modifiedZ);
        if (modifiedLength > 0.0F) {
            float unitX = modifiedX / modifiedLength;
            float unitZ = modifiedZ / modifiedLength;
            float absX = Math.abs(unitX);
            float absZ = Math.abs(unitZ);
            float ratio = absZ > absX ? absX / absZ : absZ / absX;
            float distanceToUnitSquare = CultMath.sqrt(1.0F + CultMath.square(ratio));
            float scale = Math.min(modifiedLength * distanceToUnitSquare, 1.0F);
            modifiedX = unitX * scale;
            modifiedZ = unitZ * scale;
        }

        return new Vec3(modifiedX, 0.0D, modifiedZ);
    }
}
