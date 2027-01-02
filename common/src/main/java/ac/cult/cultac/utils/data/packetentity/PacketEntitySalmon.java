package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;

/** Salmon#getDefaultDimensions scales the type's size by its DATA_TYPE. */
public final class PacketEntitySalmon extends PacketEntity {
    // Salmon.Variant's id less MEDIUM's: PacketEntity's constructor sizes the box while this is still 0.
    private int aboveMedium;

    public PacketEntitySalmon(CultPlayer player, int id, int type, Vec3 position) {
        super(player, id, type, position.x, position.y, position.z);
    }

    public void variant(int id) {
        aboveMedium = id - 1;
    }

    /** Salmon.Variant#boundingBoxScale; BY_ID clamps an unknown id. */
    public float variantScale() {
        return aboveMedium < 0 ? 0.5F : aboveMedium == 0 ? 1.0F : 1.5F;
    }
}
