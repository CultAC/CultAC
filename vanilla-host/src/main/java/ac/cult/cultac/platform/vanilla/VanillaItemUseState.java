package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.ItemUseState;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.component.UseEffects;

/** Interprets the active item's use effects, or a version's legacy use animations. */
final class VanillaItemUseState {
    private static final DataComponentType<UseEffects> EFFECTS = component();

    private VanillaItemUseState() {}

    static ItemUseState read(ServerPlayer player) {
        if (!player.isUsingItem()) return ItemUseState.NONE;
        ItemStack stack = player.getUseItem();
        if (stack.isEmpty()) return ItemUseState.NONE;
        Hand hand = player.getUsedItemHand() == InteractionHand.OFF_HAND ? Hand.OFF_HAND : Hand.MAIN_HAND;
        if (EFFECTS != null) {
            UseEffects effects = stack.getOrDefault(EFFECTS, UseEffects.DEFAULT);
            return new ItemUseState(true, hand, effects.canSprint(), effects.speedMultiplier());
        }
        ItemUseAnimation animation = stack.getUseAnimation();
        boolean slow = animation == ItemUseAnimation.EAT
                || animation == ItemUseAnimation.DRINK
                || animation == ItemUseAnimation.BLOCK;
        return new ItemUseState(true, hand, !slow, slow ? 0.2F : 1.0F);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static DataComponentType<UseEffects> component() {
        try {
            return (DataComponentType) DataComponents.class.getField("USE_EFFECTS").get(null);
        } catch (ReflectiveOperationException absent) {
            return null;
        }
    }
}
