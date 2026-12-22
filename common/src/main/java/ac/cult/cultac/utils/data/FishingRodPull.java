package ac.cult.cultac.utils.data;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import org.jetbrains.annotations.Nullable;

/**
 * One {@code FishingHook#pullEntity} of the local player: the hook owner's possible box, and the hook's possible
 * positions, or null when the hook pulls from the player's {@code Entity#getY(0.8)}.
 */
public record FishingRodPull(SimpleCollisionBox owner, @Nullable SimpleCollisionBox hookPositions) {}
