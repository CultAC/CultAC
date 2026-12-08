package ac.cult.cultac.protocol.packet.clientbound;

import ac.cult.cultac.protocol.value.Vec3d;
import java.util.Objects;

/** ClientPacketListener#handleAddEntityMotion adds {@code impulse} to the entity's delta movement. */
public record ClientboundAddEntityMotion(int entityId, Vec3d impulse) implements ClientboundPacket {
    public ClientboundAddEntityMotion {
        Objects.requireNonNull(impulse);
    }
}
