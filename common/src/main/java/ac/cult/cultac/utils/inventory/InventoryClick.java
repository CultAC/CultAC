package ac.cult.cultac.utils.inventory;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;

/**
 * A menu action and its claimed results, independent of the transport packet. {@code matches} says whether a stack
 * can be the one claimed for a changed slot, or for the cursor at {@link #CARRIED}.
 */
public record InventoryClick(
        int windowId,
        int stateId,
        int slot,
        int button,
        WindowClickType clickType,
        Map<Integer, SimItemStack> changedSlots,
        SimItemStack carriedItem,
        BiPredicate<Integer, SimItemStack> matches)
        implements ServerboundPacket {
    public static final int CARRIED = -1;

    public InventoryClick {
        changedSlots = Map.copyOf(changedSlots);
        Objects.requireNonNull(matches);
    }

    public InventoryClick(
            int windowId,
            int stateId,
            int slot,
            int button,
            WindowClickType clickType,
            Map<Integer, SimItemStack> changedSlots,
            SimItemStack carriedItem) {
        this(windowId, stateId, slot, button, clickType, changedSlots, carriedItem, (index, item) -> true);
    }
}
