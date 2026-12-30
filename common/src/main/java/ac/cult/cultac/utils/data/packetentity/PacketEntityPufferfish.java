package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;

/** Pufferfish#getDefaultDimensions scales the type's size by its PUFF_STATE. */
public final class PacketEntityPufferfish extends PacketEntity {
    public int puffState;

    public PacketEntityPufferfish(CultPlayer player, int id, int type, Vec3 position) {
        super(player, id, type, position.x, position.y, position.z);
    }

    /** Pufferfish#getScale. */
    public float scale() {
        return switch (puffState) {
            case 0 -> 0.5F;
            case 1 -> 0.7F;
            default -> 1.0F;
        };
    }
}
