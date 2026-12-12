package ac.cult.cultac.utils.data;

import ac.cult.blocksim.engine.MutableBundleContents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;

/**
 * BundleItem#onUseTick on the client: while the client uses a bundle, LivingEntity#updateUsingItem drops one stack
 * from it on the first using tick and on every even remaining tick below 190. Player#drop swings the main hand on the
 * client, after the client tick's use_item and before its movement.
 */
public final class ClientBundleDrops {
    private static final int USE_DURATION = 200;
    private static final int TICKS_AFTER_FIRST_THROW = 10;
    private static final int TICKS_BETWEEN_THROWS = 2;
    private static final String BUNDLE_ITEM = "net.minecraft.world.item.BundleItem";

    private boolean using;
    private Hand hand = Hand.MAIN_HAND;
    private String itemKey = "";
    private int remaining;
    private boolean settled;
    private boolean dropSwing;

    /** Whether {@code stack} is a BundleItem, the plain bundle or a dyed one. */
    public static boolean isBundle(SimItemStack stack) {
        return !stack.isEmpty() && stack.definition().vanillaClass().equals(BUNDLE_ITEM);
    }

    /** BundleItem#use started using {@code bundle} in {@code hand} in this client tick: LivingEntity#startUsingItem. */
    public void started(Hand hand, SimItemStack bundle) {
        using = true;
        this.hand = hand;
        itemKey = bundle.itemKey();
        remaining = USE_DURATION;
        settled = false;
        dropSwing = false;
    }

    /** Whether a main-hand swing is this client tick's drop swing; the drop has one swing. */
    public boolean takeDropSwing(CultPlayer player) {
        settle(player);
        boolean swing = dropSwing;
        dropSwing = false;
        return swing;
    }

    /** LocalPlayer#sendPosition: the entity tick that drops has run. */
    public void movementSent(CultPlayer player) {
        settle(player);
        dropSwing = false;
    }

    /** ServerboundClientTickEndPacket: the client tick that drops has run. */
    public void clientTickEnded(CultPlayer player) {
        settle(player);
        dropSwing = false;
    }

    /** The engine counted the ended client tick: the next tick's LivingEntity#updateUsingItem counts one tick less. */
    public void clientTickCounted() {
        settled = false;
        if (using) remaining--;
    }

    private void settle(CultPlayer player) {
        if (settled || !using) return;
        settled = true;
        SimItemStack bundle = player.getInventory().getHandItem(hand);
        // LivingEntity#updatingUsingItem stops a use whose hand no longer holds the used item: ItemStack#isSameItem.
        if (!player.clientItemUse.everyCandidateUses(hand, itemKey) || !bundle.is(itemKey)) {
            using = false;
            return;
        }
        boolean firstTick = remaining == USE_DURATION;
        if (!firstTick
                && (remaining >= USE_DURATION - TICKS_AFTER_FIRST_THROW || remaining % TICKS_BETWEEN_THROWS != 0))
            return;
        var contents = bundle.components().bundle();
        if (contents == null || contents.items().isEmpty()) return;
        // BundleItem#removeOneItemFromBundle: the selected stack, or the first.
        SimItemStack after = bundle.copy();
        var mutable = new MutableBundleContents(contents, ItemUtil.modelItems(), ClientBlockActions.rules(player));
        if (mutable.removeOne() == null) return;
        after.bundleContents(mutable.toImmutable());
        var storage = player.getInventory().inventory;
        if (hand == Hand.MAIN_HAND) storage.setHeldItem(after);
        else storage.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, after);
        dropSwing = true;
    }
}
