package ac.cult.cultac.protocol.packet.clientbound;

import ac.cult.cultac.protocol.value.PositionPath;
import java.util.Objects;

/**
 * {@code headYaw} is the yHeadRot ClientPacketListener#handleEntityPositionSync gives Entity#lerpHeadTo from 26.4;
 * {@code hasHeadYaw} is false, and it 0, on earlier wires, which carry none.
 */
public record ClientboundEntityPositionSync(
        int entityId,
        PositionPath position,
        float yaw,
        float pitch,
        float headYaw,
        boolean hasHeadYaw,
        boolean onGround)
        implements ClientboundPacket {
    public ClientboundEntityPositionSync {
        Objects.requireNonNull(position);
    }

    /** A sync without a head yaw. */
    public ClientboundEntityPositionSync(
            int entityId, PositionPath position, float yaw, float pitch, boolean onGround) {
        this(entityId, position, yaw, pitch, 0, false, onGround);
    }
}
