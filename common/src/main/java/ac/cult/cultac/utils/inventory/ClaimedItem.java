package ac.cult.cultac.utils.inventory;

import ac.cult.blocksim.data.ComponentPatch;
import ac.cult.blocksim.engine.SimItemStack;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * A container click's claimed stack: its item and count, and the data component types the claim's patch adds and
 * removes (ServerboundContainerClickPacket's HashedStack), or null types when the claim carries none.
 */
public record ClaimedItem(
        SimItemStack stack,
        @Nullable Set<String> added,
        @Nullable Set<String> removed) {
    public ClaimedItem {
        added = added == null ? null : Set.copyOf(added);
        removed = removed == null ? null : Set.copyOf(removed);
    }

    public static ClaimedItem untyped(SimItemStack stack) {
        return new ClaimedItem(stack, null, null);
    }

    /**
     * HashedPatchMap#matches: the removed types and the added types of the stack's patch equal the claim's before any
     * hash is compared, so a stack whose patch has other types is not the claimed one.
     */
    public boolean patchTypesMatch(SimItemStack candidate) {
        if (added == null || removed == null) return true;
        var patch = candidate.isEmpty()
                ? ComponentPatch.EMPTY
                : ComponentPatch.between(candidate.capturedPrototype(), candidate.components());
        return patch.added().keys().equals(added) && patch.removed().equals(removed);
    }
}
