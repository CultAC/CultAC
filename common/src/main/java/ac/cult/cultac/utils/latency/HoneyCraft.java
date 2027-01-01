package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.AbstractContainerMenu;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;

/** Client-side result take. Only the result and ingredients already present on the client can be used. */
final class HoneyCraft {
    private HoneyCraft() {}

    static int drops(AbstractContainerMenu menu, InventoryClick click, int selected, SimItemStack offhand) {
        boolean shift = click.clickType() == WindowClickType.QUICK_MOVE;
        boolean swap = click.clickType() == WindowClickType.SWAP;
        boolean throwing = click.clickType() == WindowClickType.THROW;
        if (!shift && !swap && !throwing && click.clickType() != WindowClickType.PICKUP) return 0;
        boolean swapOffhand = swap && click.button() == 40;
        if (click.button() < 0 || !swapOffhand && click.button() > (swap ? 8 : 1) || menu.isQuickCrafting()) return 0;
        boolean table = click.windowId() != 0;
        int start = table ? 10 : 9;
        int end = start + 36;
        if (menu.getSlots().size() != 46) return 0;
        SimItemStack result = menu.getSlot(0).getItem();
        boolean block = result.getItem() == ItemTypes.HONEY_BLOCK;
        if (result.getCount() != (block ? 1 : 3) || !block && result.getItem() != ItemTypes.SUGAR) return 0;

        int width = table ? 3 : 2;
        int mask = 0;
        int bottles = 0;
        int changes = 1; // result
        SimItemStack glass = ItemUtil.of(ItemTypes.GLASS_BOTTLE, 1);
        for (int i = 0; i < width * width; i++) {
            SimItemStack input = menu.getSlot(i + 1).getItem();
            if (input.isEmpty()) continue;
            if (input.getItem() != ItemTypes.HONEY_BOTTLE) return 0;
            mask |= 1 << i;
            SimItemStack left = glass;
            if (input.getCount() > 1) {
                left = input.copyWithCount(input.getCount() - 1);
                bottles++;
            }
            if (!matches(click, i + 1, left)) return 0;
            changes++;
        }
        // A shaped 2x2 square may be translated anywhere in the table. Sugar is shapeless.
        if (block) {
            int first = Integer.numberOfTrailingZeros(mask);
            if (mask == 0 || first % width == width - 1 || mask != ((3 | (3 << width)) << first)) return 0;
        } else if (Integer.bitCount(mask) != 1) return 0;

        SimItemStack cursor = menu.getCarried();
        int remaining = result.getCount();
        int empty = -1;
        // InventoryMenu and CraftingMenu move the result in reverse menu order before ResultSlot#onTake.
        for (int i = end - 1; i >= start; i--) {
            SimItemStack stack = menu.getSlot(i).getItem();
            if (stack.isEmpty()) {
                if (empty >= 0 || (!shift && !swap)) return 0;
                empty = i;
            } else if (shift && remaining > 0 && ItemUtil.isSameItemSameTags(result, stack)) {
                int gain = Math.min(remaining, menu.getSlot(i).getMaxStackSize(stack) - stack.getCount());
                if (gain <= 0) continue;
                if (!matches(click, i, stack.copyWithCount(stack.getCount() + gain))) return 0;
                changes++;
                remaining -= gain;
            }
        }
        if (throwing) {
            // ResultContainer removes the whole stack even for Q. The client cannot refill it for Ctrl-Q.
            if (!cursor.isEmpty()) return 0;
            remaining = 0;
        } else if (swap) {
            // AbstractContainerMenu fills the empty button slot before ResultSlot returns bottles.
            // Inventory#add cannot fill an empty offhand. Only the player menu exposes its change.
            if (!cursor.isEmpty()) return 0;
            if (swapOffhand) {
                if (!offhand.isEmpty() || empty >= 0) return 0;
                if (!table) {
                    if (!matches(click, 45, result)) return 0;
                    changes++;
                }
            } else {
                if (empty != start + 27 + click.button() || !matches(click, empty, result)) return 0;
                changes++;
            }
            remaining = 0;
        } else if (!shift) {
            if (!cursor.isEmpty() && !ItemUtil.isSameItemSameTags(cursor, result)) return 0;
            if (cursor.getCount() + remaining > result.getMaxStackSize()) return 0;
            cursor = result.copyWithCount(cursor.getCount() + remaining);
            remaining = 0;
        } else if (empty >= 0) {
            if (remaining == 0 || !matches(click, empty, result.copyWithCount(remaining))) return 0;
            changes++;
            remaining = 0;
        }
        if (remaining == result.getCount() || !matches(click, -1, cursor)
                || !matches(click, 0, remaining == 0 ? SimItemStack.EMPTY : result.copyWithCount(remaining))) return 0;

        // Inventory#add merges into selected, offhand, hotbar, then main. A table omits the offhand claim.
        int hotbar = start + 27;
        for (int j = -2; j < 36 && bottles > 0; j++) {
            if (j == selected) continue;
            int slot = switch (j) {
                case -2 -> hotbar + selected;
                case -1 -> 45;
                default -> j < 9 ? hotbar + j : start + j - 9;
            };
            SimItemStack stack = j == -1 ? offhand : menu.getSlot(slot).getItem();
            if (!ItemUtil.isSameItemSameTags(glass, stack)) continue;
            int gain = Math.min(bottles, Math.min(64, stack.getMaxStackSize()) - stack.getCount());
            if (gain <= 0) continue;
            if (j != -1 || !table) {
                if (!matches(click, slot, stack.copyWithCount(stack.getCount() + gain))) return 0;
                changes++;
            }
            bottles -= gain;
        }
        return changes == click.changedSlots().size() ? bottles + (throwing || remaining > 0 ? 1 : 0) : 0;
    }

    private static boolean matches(InventoryClick click, int slot, SimItemStack expected) {
        SimItemStack claim = slot == -1 ? click.carriedItem() : click.changedSlots().get(slot);
        return claim != null && claim.getItem() == expected.getItem() && claim.getCount() == expected.getCount()
                && click.matches().test(slot, expected);
    }
}
