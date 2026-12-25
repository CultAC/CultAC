package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import org.jetbrains.annotations.Nullable;

public class PacketEntityTrackXRot extends PacketEntity {
    public float packetYaw;
    public float interpYaw;
    public int steps = 0;
    /** Where this tick's Entity#baseTick ran: before the interpolation step through 26.2, after it from 26.3. */
    private @Nullable Vec3 baseTickPosition;

    private int baseTickClientTick = Integer.MIN_VALUE;

    public PacketEntityTrackXRot(CultPlayer player, int entityId, int type, double x, double y, double z, float xRot) {
        super(player, entityId, type, x, y, z);
        this.packetYaw = xRot;
        this.interpYaw = xRot;
    }

    /** Entity#setYRot outside the interpolation: its running path lerps on from the yaw set here. */
    @Override
    public void setClientPhysicalRotation(float yaw, float pitch) {
        super.setClientPhysicalRotation(yaw, pitch);
        interpYaw = yaw;
    }

    /** Entity#isPushedByFluid. */
    protected boolean isPushedByFluid() {
        return true;
    }

    @Override
    public Vec3 withBaseTickCurrents(CultPlayer player, Vec3 velocity) {
        if (baseTickPosition == null
                || baseTickClientTick != player.packetStateData.acceptedClientTick
                || player.isBedrockMovement()
                || !isPushedByFluid()) return velocity;
        SimpleCollisionBox box = GetBoundingBox.getPacketEntityBoundingBox(
                player, baseTickPosition.x, baseTickPosition.y, baseTickPosition.z, this);
        return WaterCurrent.withNonPlayerCurrents(player, box, velocity);
    }

    @Override
    public void onMovement(CultPlayer player) {
        boolean commonInterpolation = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
        if (!commonInterpolation) baseTickPosition = clientPhysicalPosition;
        super.onMovement(player);
        if (commonInterpolation) baseTickPosition = clientPhysicalPosition;
        baseTickClientTick = player.packetStateData.acceptedClientTick;
        if (player.isBedrockMovement() && bedrockRuntimeId != -1) {
            packetYaw = interpYaw = clientPhysicalYaw;
            steps = 0;
            return;
        }
        if (steps > 0) {
            // MCP-Reborn InterpolationHandler#interpolate uses CultMath.rotLerp, which wraps yaw deltas.
            interpYaw = interpYaw + (CultMath.wrapDegrees(packetYaw - interpYaw) / steps--);
        }
    }
}
