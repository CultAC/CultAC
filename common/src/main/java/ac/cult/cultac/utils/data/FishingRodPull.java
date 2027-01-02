package ac.cult.cultac.utils.data;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * One {@code FishingHook#pullEntity} of the local player, or of the {@code vehicle} it steers: the hook owner's possible box, and the hook's possible
 * positions, or null when the hook pulls from the player's {@code Entity#getY(0.8)} at {@code hookedFeet}, or at the
 * player's own feet when that is null. {@code ownerPosition} is null when the owner's position is one of several. The
 * hook may be {@code hookHeightReach} above or below its positions.
 */
public record FishingRodPull(
        SimpleCollisionBox owner,
        @Nullable SimpleCollisionBox hookPositions,
        @Nullable Vec3 hookedFeet,
        @Nullable Vec3 ownerPosition,
        double hookHeightReach,
        @Nullable PacketEntity vehicle) {
    /** Room for the float width of an entity's box around a double position. */
    private static final double BOX_ROUNDING = 1.0E-6D;

    public FishingRodPull(SimpleCollisionBox owner, @Nullable SimpleCollisionBox hookPositions) {
        this(owner, hookPositions, null, null, 0.0D, null);
    }

    /** The pull of an owner {@code width} wide and {@code height} high somewhere in {@code owner}. */
    public static FishingRodPull of(
            SimpleCollisionBox owner,
            @Nullable SimpleCollisionBox hookPositions,
            @Nullable Vec3 hookedFeet,
            float width,
            float height,
            double hookHeightReach,
            @Nullable PacketEntity vehicle) {
        boolean known = owner.maxX - owner.minX - width < BOX_ROUNDING
                && owner.maxY - owner.minY - height < BOX_ROUNDING
                && owner.maxZ - owner.minZ - width < BOX_ROUNDING;
        return new FishingRodPull(
                owner,
                hookPositions,
                hookedFeet,
                known
                        ? new Vec3((owner.minX + owner.maxX) / 2.0D, owner.minY, (owner.minZ + owner.maxZ) / 2.0D)
                        : null,
                hookHeightReach,
                vehicle);
    }

    /**
     * What {@code FishingHook#pullEntity} adds to the delta movement of the player whose box is {@code hooked}, or null
     * when the owner's or the hook's position is one of several. Its y may differ by {@link #heightReach()}.
     */
    public @Nullable Vec3 delta(SimpleCollisionBox hooked) {
        if (ownerPosition == null) return null;
        Vec3 hook;
        if (hookPositions == null) {
            Vec3 feet = hookedFeet != null
                    ? hookedFeet
                    : new Vec3((hooked.minX + hooked.maxX) / 2.0D, hooked.minY, (hooked.minZ + hooked.maxZ) / 2.0D);
            hook = feet.add(0.0D, (hooked.maxY - hooked.minY) * 0.8D, 0.0D);
        } else {
            if (hookPositions.maxX - hookPositions.minX > BOX_ROUNDING
                    || hookPositions.maxY - hookPositions.minY > BOX_ROUNDING
                    || hookPositions.maxZ - hookPositions.minZ > BOX_ROUNDING) return null;
            hook = new Vec3(hookPositions.minX, hookPositions.minY, hookPositions.minZ);
        }
        return ownerPosition.subtract(hook).scale(0.1D);
    }

    /** How much more or less than {@link #delta} the pull may add to the y of the delta movement. */
    public double heightReach() {
        return hookHeightReach * 0.1D;
    }
}
