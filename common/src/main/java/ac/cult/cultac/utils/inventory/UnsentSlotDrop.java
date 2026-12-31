package ac.cult.cultac.utils.inventory;

import ac.cult.blocksim.engine.SimItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * A drop whose slot the client and the server may disagree on.
 *
 * <p>Before 26.3, Minecraft#handleKeybinds selects a hotbar key's slot, then LocalPlayer#drop removes from that slot and
 * sends the drop without MultiPlayerGameMode#ensureHasSentCarriedItem. The slot follows in the same tick with an attack
 * or use, or first thing in the next one (MultiPlayerGameMode#tick). The server drops from the slot it knew, and
 * ServerPlayer#drop records the removal as known to the client.
 */
public final class UnsentSlotDrop {
    private static final int NONE = -1;

    private int slot = NONE;
    private int tick;
    private SimItemStack stack = SimItemStack.EMPTY;
    private boolean slotChanged;

    /** A drop in client tick {@code tick} took {@code removed} out of storage slot {@code slot}, now empty. */
    public void dropped(int slot, SimItemStack removed, int tick) {
        this.slot = slot;
        this.stack = removed;
        this.tick = tick;
        slotChanged = false;
    }

    /** The client selects storage slot {@code selected} in client tick {@code tick}. */
    public void carried(int selected, int tick) {
        if (slot == NONE || slotChanged) return;
        if (selected == slot || tick - this.tick > 1) clear();
        else slotChanged = true;
    }

    /** Storage slot {@code written} takes another stack. */
    public void written(int written) {
        if (written == slot) clear();
    }

    /** The stack the last drop took from storage slot {@code used}, or null when no other slot followed it. */
    public @Nullable SimItemStack droppedFrom(int used) {
        return slotChanged && used == slot ? stack : null;
    }

    private void clear() {
        slot = NONE;
        stack = SimItemStack.EMPTY;
        slotChanged = false;
    }
}
