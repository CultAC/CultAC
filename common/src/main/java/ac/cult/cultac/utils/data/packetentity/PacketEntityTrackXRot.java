package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;

public class PacketEntityTrackXRot extends PacketEntity {
    public float packetYaw;
    public float interpYaw;
    public int steps = 0;

    public PacketEntityTrackXRot(CultPlayer player, int entityId, int type, double x, double y, double z, float xRot) {
        super(player, entityId, type, x, y, z);
        this.packetYaw = xRot;
        this.interpYaw = xRot;
    }

    @Override
    public void onMovement(CultPlayer player, boolean highBound) {
        super.onMovement(player, highBound);
        if (player.isBedrockMovement() && bedrockRuntimeId != -1) {
            packetYaw = interpYaw = clientPhysicalYaw;
            steps = 0;
            return;
        }
        stepYaw();
    }

    private void stepYaw() {
        if (steps > 0) {
            // MCP-Reborn InterpolationHandler#interpolate uses CultMath.rotLerp, which wraps yaw deltas.
            interpYaw = interpYaw + (CultMath.wrapDegrees(packetYaw - interpYaw) / steps--);
        }
    }

    /**
     * The client holds one yRot: a running InterpolationHandler steps it before the client's own travel turns it, and
     * moves its target by that turn with the next step.
     */
    @Override
    public void moveLocallyControlledRoot(SimpleCollisionBox box, float yaw, float pitch) {
        if (!hasActiveLocalRootInterpolation()) steps = 0;
        else if (yaw != interpYaw) stepYaw();
        super.moveLocallyControlledRoot(box, yaw, pitch);
        packetYaw += CultMath.wrapDegrees(yaw - interpYaw);
        interpYaw = yaw;
    }
}
