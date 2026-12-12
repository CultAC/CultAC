package ac.cult.blocksim.interaction;

import ac.cult.blocksim.behavior.ItemBehaviorRegistry;
import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.data.ItemTemplates;
import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.blocksim.engine.SimCooldowns;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.engine.SimPlayer;
import java.util.Objects;

/** ItemStack's client wrappers, before item dispatch and after the item result. */
public final class ItemStackActions implements StackActions {
    private final ItemBehaviorRegistry behaviors;
    private final AdventureRuleMatcher adventure;
    private final SimCooldowns cooldowns;
    private final ItemTemplates templates;
    public ItemStackActions(ItemBehaviorRegistry behaviors, AdventureRuleMatcher adventure, SimCooldowns cooldowns, ItemTemplates templates) {
        this.behaviors = Objects.requireNonNull(behaviors); this.adventure = Objects.requireNonNull(adventure);
        this.cooldowns = Objects.requireNonNull(cooldowns); this.templates = Objects.requireNonNull(templates);
    }

    @Override
    public SimInteraction useOn(SimItemStack original, UseContext context) {
        if (context.player() != null && !context.player().state().mayBuild()
            && !adventure.test(original, "minecraft:can_place_on", context.level(), context.clickedPos())) return SimInteraction.PASS;
        var before = original.copy();
        var item = behaviors.itemForStack(original);
        var result = behaviors.behavior(item).useOn(context.forItem(item));
        // Older ItemStack.useOn only awards stats; use() already has its own after-use hooks.
        if (context.level().clientVersion().atLeast(BlockSimClientVersion.V26_3)
            && context.player() != null && result.consumesAction() && result.itemInteraction()) {
            var transformed = result.transformedStack() == null ? original : result.transformedStack();
            return result.transformedTo(afterUse(transformed, context.player(), before, context.level().clientVersion()));
        }
        return result;
    }

    @Override
    public SimInteraction use(SimItemStack original, UseContext context) {
        var before = original.copy();
        var item = behaviors.itemForStack(original);
        var behavior = behaviors.behavior(item);
        boolean instant = behavior.useDuration(original, context.player()) <= 0;
        var result = behavior.use(context.forItem(item));
        if (instant && result.consumesAction()) {
            var transformed = result.transformedStack() == null ? original : result.transformedStack();
            return result.transformedTo(afterUse(transformed, context.player(), before, context.level().clientVersion()));
        }
        return result;
    }

    public SimItemStack finishUsingItem(SimItemStack original, UseContext context) {
        var before = original.copy();
        return afterUse(behaviors.finishUsingItem(context), context.player(), before, context.level().clientVersion());
    }

    private SimItemStack afterUse(SimItemStack used, SimPlayer player, SimItemStack before, BlockSimClientVersion version) {
        var remainder = before.components().get("minecraft:use_remainder");
        var cooldown = ItemComponents.useCooldown(before.components());
        SimItemStack result = used;
        if (remainder != null) result = remainder(used, before, player, version);
        if (cooldown != null) cooldowns.add(before, cooldown.ticks());
        return result;
    }

    private SimItemStack remainder(SimItemStack used, SimItemStack before, SimPlayer player, BlockSimClientVersion version) {
        if (player.state().infiniteMaterials() || used.count() >= before.count()) return used;
        var components = before.components();
        var remainder = templates.create(ItemComponents.useRemainder(components), version);
        if (used.isEmpty()) return remainder;
        extraCreatedRemainder(remainder);
        return used;
    }

    private void extraCreatedRemainder(SimItemStack remainder) {
        // Neither Player, AbstractClientPlayer nor LocalPlayer overrides this empty callback.
    }
}
