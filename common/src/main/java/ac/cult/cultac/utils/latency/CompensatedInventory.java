package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsA;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.InventoryPackets.Content;
import ac.cult.cultac.network.packet.InventoryPackets.CreativeSlot;
import ac.cult.cultac.network.packet.InventoryPackets.MerchantOffer;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHeldSlot;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSelectBundleItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSelectTrade;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.ClientEquippable;
import ac.cult.cultac.utils.inventory.EquipmentType;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.InventoryStorage;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.UnsentSlotDrop;
import ac.cult.cultac.utils.inventory.inventory.AbstractContainerMenu;
import ac.cult.cultac.utils.inventory.inventory.GenericContainerMenu;
import ac.cult.cultac.utils.inventory.inventory.MenuType;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.inventory.slot.MountSaddleSlot;
import ac.cult.cultac.utils.inventory.slot.Slot;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.Getter;

// Updated to support modern 1.17 protocol
public class CompensatedInventory extends CultProcessor implements CheckListener {
    /** Item#ABSOLUTE_MAX_STACK_SIZE. */
    private static final int MAX_STACK_SIZE = 99;
    // "Temporarily" public for debugging
    public Inventory inventory;
    // "Temporarily" public for debugging
    public AbstractContainerMenu menu;
    // Mojang uses player inventory slot 40 as the SWAP button for offhand clicks.
    // Cult's compensated storage keeps the protocol offhand slot at 45.
    private static final int NMS_OFFHAND_SWAP_BUTTON = 40;
    public int openWindowID = 0;
    private int lastClickServerTick;
    private int clicksThisServerTick;
    private int maxClicksPerTick = 3;
    public int stateID = 0; // Player inventory state ID. Don't mess up the last sent state ID by changing it.
    // What the server sent or silently accepted; resynchronization resends only from this.
    private final ServerInventoryView serverView = new ServerInventoryView();
    private final UnsentSlotDrop unsentSlotDrop = new UnsentSlotDrop();
    private Runnable useWithDroppedStack;
    private boolean lastClickMirrored;
    private boolean lastClickDropped;
    private int observedWindowId;
    private AbstractContainerMenu observedMenu;
    // The server menu's slot count set by its open_screen or mount screen type, 0 when the type is unknown.
    private int observedMenuTypeSlots;
    private List<MerchantOffer> merchantOffers = List.of();
    private int selectedMerchantOffer = 0;

    public CompensatedInventory(CultPlayer playerData) {
        super(playerData);

        InventoryStorage storage = new ac.cult.cultac.utils.lists.CorrectingPlayerInventoryStorage(
                playerData, Inventory.STORAGE_SIZE, unsentSlotDrop);
        inventory = new Inventory(playerData, storage);

        menu = inventory;
        observedMenu = inventory;
    }

    /** The server's value for a player storage slot as last sent or silently accepted, or null if unknown. */
    public SimItemStack serverViewSlot(int storageSlot) {
        return serverView.playerSlot(storageSlot);
    }

    public int serverStateId() {
        return serverView.playerStateId();
    }

    /** The server's value for a player storage slot once every sent inventory packet is applied, else null. */
    public SimItemStack settledServerSlot(int storageSlot) {
        return serverView.settled() ? serverView.playerSlot(storageSlot) : null;
    }

    /** The container the server most recently opened for this player; 0 is its own inventory. */
    public int serverWindowId() {
        return observedWindowId;
    }

    public boolean hasPendingServerInventory() {
        return !serverView.settled();
    }

    /** Resends the server's value for a player storage slot, applied to the model at its proof. */
    public void correctPlayerSlot(int storageSlot) {
        SimItemStack item = serverView.playerSlot(storageSlot);
        int menuSlot = inventory.menuSlotForStorage(storageSlot);
        if (item == null || menuSlot < 0) return;
        BlockPredictionAckSender.sendCorrections(
                player,
                0,
                false,
                List.of(),
                List.of(new InventoryPackets.Slot(0, serverView.playerStateId(), menuSlot, item)),
                null);
    }

    /** {@code stacksUsed} is {@link BlockActionReconciler#stacksUsed} as the correction was sent. */
    public void applySlotCorrection(InventoryPackets.Slot correction, int stacksUsed) {
        Slot slot;
        if (correction.windowId() == 0) {
            stateID = correction.stateId();
            slot = inventory.getSlot(correction.slot());
        } else if (correction.windowId() == openWindowID) {
            slot = menu.getSlot(correction.slot());
        } else return;
        if (slot != null) {
            slot.set(ItemUtil.copy(correction.item()));
            stackAnswered(slot, stacksUsed);
            confirmHotbarSlot(slot);
        }
    }

    private void stackAnswered(Slot slot, int stacksUsed) {
        if (slot.isBackedBy(inventory.getInventoryStorage()))
            player.blockActionReconciler.stackAnswered(slot.getContainerSlot(), stacksUsed);
    }

    public void applyCursorCorrection(SimItemStack item) {
        setClientCarried(ItemUtil.copy(item));
    }

    private void observeServerSlot(boolean container, int index, Slot slot, SimItemStack item) {
        if (slot == null) return;
        if (slot.isBackedBy(inventory.getInventoryStorage())) {
            serverView.playerSlot(slot.getContainerSlot(), item);
        } else if (container) {
            serverView.containerSlot(index, item);
        }
    }

    /** A slot value the server itself sent, as opposed to a click claim it accepted silently. */
    private void observeSentServerSlot(
            PacketSendEvent<?> event, boolean container, int index, Slot slot, SimItemStack item) {
        observeServerSlot(container, index, slot, item);
        if (slot != null && slot.isBackedBy(inventory.getInventoryStorage()))
            player.itemUseBurst.serverSlotSent(slot.getContainerSlot(), item, event);
    }

    private SimItemStack serverMenuSlot(boolean container, int index, Slot slot) {
        if (slot == null) return null;
        if (slot.isBackedBy(inventory.getInventoryStorage())) return serverView.playerSlot(slot.getContainerSlot());
        return container ? serverView.containerSlot(index) : null;
    }

    @Override
    public void onReload(ac.grim.grimac.api.config.ConfigManager config) {
        maxClicksPerTick = config.getIntElse("max-clicks-per-tick", 3);
    }

    /**
     * Called after all click checks for a cancelled click. The client applied the click locally
     * (MultiPlayerGameMode#handleContainerInput) and the server never saw it, so the server will not
     * correct it. Resend the server's values for every slot the click touched, and the cursor.
     */
    public void resyncCancelledClick(InventoryClick click) {
        player.itemUseBurst.clickCancelled();
        if (player.isBedrockMovement() || click.windowId() != observedWindowId) return;
        boolean container = click.windowId() != 0;
        AbstractContainerMenu target = container ? observedMenu : inventory;
        int stateId = container ? serverView.containerStateId() : serverView.playerStateId();
        var touched = new java.util.LinkedHashSet<>(click.changedSlots().keySet());
        if (click.slot() >= 0) touched.add(click.slot());
        List<InventoryPackets.Slot> slots = new ArrayList<>();
        for (int index : touched) {
            SimItemStack item = serverMenuSlot(container, index, target.getSlot(index));
            if (item != null) slots.add(new InventoryPackets.Slot(click.windowId(), stateId, index, item));
        }
        BlockPredictionAckSender.sendCorrections(player, 0, false, List.of(), slots, serverView.carried());
    }

    /**
     * Resends every known slot of the server's open menu and its cursor from the observed server
     * view. Owner thread only. Returns the slots sent.
     */
    public int resyncFromServerView() {
        if (player.isBedrockMovement()) return 0;
        boolean container = observedWindowId != 0;
        AbstractContainerMenu target = container ? observedMenu : inventory;
        int stateId = container ? serverView.containerStateId() : serverView.playerStateId();
        List<InventoryPackets.Slot> slots = new ArrayList<>();
        for (int index = 0; index < target.getSlots().size(); index++) {
            SimItemStack item = serverMenuSlot(container, index, target.getSlot(index));
            if (item != null) slots.add(new InventoryPackets.Slot(observedWindowId, stateId, index, item));
        }
        BlockPredictionAckSender.sendCorrections(player, 0, false, List.of(), slots, serverView.carried());
        return slots.size();
    }

    /** Called after all click checks for a click forwarded to the server. */
    public void onClickForwarded(InventoryClick click) {
        player.itemUseBurst.clickForwarded();
        if (player.isBedrockMovement() || click.windowId() != observedWindowId) return;
        if (serverIgnoresClickedSlot(click)) return;
        // ServerGamePacketListenerImpl#handleContainerClick records the client's claimed slots as the
        // remote state and corrects only differences, so a click it accepts is never echoed back.
        boolean known = lastClickMirrored && click.windowId() == openWindowID;
        boolean container = click.windowId() != 0;
        AbstractContainerMenu target = container ? observedMenu : inventory;
        for (int index : click.changedSlots().keySet()) {
            Slot claimed = known ? menu.getSlot(index) : null;
            observeServerSlot(container, index, target.getSlot(index), claimed == null ? null : claimed.getItem());
        }
        serverView.carried(known ? menu.getCarried() : null);
    }

    /**
     * Whether AbstractContainerMenu#doClick drops a stack for {@code click} on the menu it has not changed yet: the
     * cursor stack outside the window, the stack of a slot under an empty cursor, or what a QUICK_MOVE of a result
     * leaves. While a drag is in progress every other click only ends it.
     */
    public boolean dropsStack(InventoryClick click) {
        if (click.windowId() != openWindowID || click.button() != 0 && click.button() != 1) return false;
        if (menu.isQuickCrafting()) return false;
        if (clickMayDropFromResultSlot(click)) return true;
        boolean cursorEmpty = menu.getCarried().isEmpty();
        return switch (click.clickType()) {
            case PICKUP, QUICK_MOVE -> click.slot() == -999 && !cursorEmpty;
            case THROW ->
                cursorEmpty
                        && click.slot() >= 0
                        && click.slot() < menu.getSlots().size()
                        && !menu.getSlot(click.slot()).getItem().isEmpty();
            default -> false;
        };
    }

    /** {@link #dropsStack} of the latest click, on the menu that click found. */
    public boolean lastClickDropped() {
        return lastClickDropped;
    }

    /**
     * ServerGamePacketListenerImpl#handleContainerClick returns without clicking or correcting anything when the
     * slot fails AbstractContainerMenu#isValidSlotIndex for the server's open menu, and CraftBukkit also when it is
     * below -1 and not outside the window. The vanilla client sends only a menu slot, -1 or -999.
     */
    private boolean serverIgnoresClickedSlot(InventoryClick click) {
        if (click.windowId() != observedWindowId) return false;
        int slot = click.slot();
        if (slot == -1 || slot == -999) return false;
        int slots = click.windowId() == 0
                ? inventory.getSlots().size()
                : observedMenuTypeSlots > 0
                        ? observedMenuTypeSlots
                        : observedMenu.getSlots().size();
        return slot < 0 || slot >= slots;
    }

    private void deferServerInventoryTask(PacketSendEvent<?> event, Runnable task) {
        serverView.packetSent();
        deferClientboundInventoryTask(event, () -> {
            try {
                applyServerUpdate(task);
            } finally {
                serverView.packetApplied();
            }
        });
    }

    /** Runs a server packet's change as the client handles it, and reports one that changes the item in a hand. */
    private void applyServerUpdate(Runnable update) {
        var mainHand = getClientSelectedHeldItem().getItem();
        var offHand = getOffHand().getItem();
        update.run();
        if (getClientSelectedHeldItem().getItem() != mainHand || getOffHand().getItem() != offHand) {
            player.compensatedEntities.vehicles.onServerHandChange();
        }
    }

    private void setClientCarried(SimItemStack stack) {
        menu.setCarried(stack == null ? SimItemStack.EMPTY : stack);
    }

    public void applyBedrockSlots(int windowId, java.util.Map<Integer, SimItemStack> changed) {
        if (windowId != 0 && windowId != openWindowID) return;
        var target = windowId == 0 ? inventory : menu;
        changed.forEach((index, item) -> {
            if (index >= 0 && index < target.getSlots().size())
                target.getSlot(index).set(item);
        });
    }

    public void applyBedrockCursor(SimItemStack item) {
        setClientCarried(item);
    }

    private void deferClientboundInventoryTask(PacketSendEvent<?> event, Runnable task) {
        if (!player.isBedrockMovement()) {
            // The flush bundle's ping is handled in the same ClientPacketListener#handleBundlePacket task as
            // the update, before the client can emit another tick or inventory click.
            int proof = player.appendFlushProofTransaction(event);
            if (proof > 0) player.latencyUtils.addRealTimeTask(proof, task);
            else task.run();
            return;
        }

        CultPlayer.TrackedTransaction transaction = player.createTrackedTransactionPacketForDeferredSend();
        if (transaction == null) {
            task.run();
            return;
        }

        player.latencyUtils.addRealTimeTask(transaction.transaction(), task);

        // PacketSendEvent<?> tasks run after the complete outbound group has been forwarded. Sending
        // the proof there keeps a ping out of the middle of a vanilla bundle while still placing it
        // after the inventory packet on the ordered clientbound stream.
        event.getTasksAfterSend().add(() -> {
            player.user.write(transaction.packet());
            player.markTrackedTransactionPacketSent(transaction);
        });
    }

    public SimItemStack getHandItem(Hand handType) {
        return handType == Hand.MAIN_HAND ? getHeldItem() : getOffHand();
    }

    public SimItemStack getHeldItem() {
        SimItemStack item = inventory.getHeldItem();
        return item == null ? SimItemStack.EMPTY : item;
    }

    public SimItemStack getOffHand() {
        SimItemStack item = inventory.getOffhand();
        return item == null ? SimItemStack.EMPTY : item;
    }

    public boolean hasClientSelectedHandItem(ItemDefinition material) {
        return getClientSelectedHeldItem().getItem() == material || getOffHand().getItem() == material;
    }

    public boolean hasClientSelectableHandItem(ItemDefinition material) {
        if (getOffHand().getItem() == material) {
            return true;
        }
        for (int slot = 0; slot < 9; slot++) {
            SimItemStack item = inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
            if (item.getItem() == material) {
                return true;
            }
        }
        return false;
    }

    public SimItemStack getClientSelectedHeldItem() {
        int selected = player.packetStateData.lastSlotSelected;
        if (selected < 0 || selected > 8) {
            selected = inventory.selected;
        }

        SimItemStack item = inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + selected);
        return item == null ? SimItemStack.EMPTY : item;
    }

    public SimItemStack getHelmet() {
        SimItemStack item = inventory.getHelmet();
        return item == null ? SimItemStack.EMPTY : item;
    }

    public SimItemStack getChestplate() {
        SimItemStack item = inventory.getChestplate();
        return item == null ? SimItemStack.EMPTY : item;
    }

    public SimItemStack getLeggings() {
        SimItemStack item = inventory.getLeggings();
        return item == null ? SimItemStack.EMPTY : item;
    }

    public SimItemStack getBoots() {
        SimItemStack item = inventory.getBoots();
        return item == null ? SimItemStack.EMPTY : item;
    }

    static int directPlayerInventorySlotToStorageSlot(int slot) {
        if (slot < 0) {
            return -1;
        }
        if (slot < 9) {
            return Inventory.HOTBAR_OFFSET + slot;
        }
        if (slot < 36) {
            return slot;
        }
        return switch (slot) {
            case 36 -> Inventory.SLOT_BOOTS;
            case 37 -> Inventory.SLOT_LEGGINGS;
            case 38 -> Inventory.SLOT_CHESTPLATE;
            case 39 -> Inventory.SLOT_HELMET;
            case 40 -> Inventory.SLOT_OFFHAND;
            case 41 -> Inventory.SLOT_BODY;
            case 42 -> Inventory.SLOT_SADDLE;
            default -> -1;
        };
    }

    private boolean isClientClickClaimSane(
            InventoryClick click,
            List<SimItemStack> beforeSlots,
            SimItemStack beforeCarried,
            List<SimItemStack> afterSlots,
            SimItemStack afterCarried,
            PredictedResultSlotValidator.ResultAllowance allowance) {
        // Some menus do not expose the offhand slot, but vanilla still uses button 40 for
        // offhand swaps. Include the compensated offhand stack so conservation sees both sides.
        if (isImplicitOffhandSwap(click, afterSlots.size())) {
            List<SimItemStack> beforeWithOffhand = new ArrayList<>(beforeSlots);
            List<SimItemStack> afterWithOffhand = new ArrayList<>(afterSlots);
            SimItemStack offhandBefore = ItemUtil.copy(getOffHand());
            beforeWithOffhand.add(offhandBefore);
            afterWithOffhand.add(
                    inferOffhandAfterSwap(beforeSlots.get(click.slot()), offhandBefore, afterSlots.get(click.slot())));
            beforeSlots = beforeWithOffhand;
            afterSlots = afterWithOffhand;
        }

        return PredictedResultSlotValidator.isClientClaimPlausible(
                inventoryValues(beforeSlots),
                ItemUtil.inventoryValue(beforeCarried),
                inventoryValues(afterSlots),
                ItemUtil.inventoryValue(afterCarried),
                permitsCreativeCreation(click, player.gamemode),
                allowance == null ? -1 : allowance.material(),
                allowance == null ? 0 : allowance.amount());
    }

    private static List<ac.cult.cultac.utils.inventory.InventoryItem> inventoryValues(List<SimItemStack> slots) {
        return slots.stream().map(ItemUtil::inventoryValue).toList();
    }

    static boolean permitsCreativeCreation(InventoryClick click, GameMode gameMode) {
        return gameMode == GameMode.CREATIVE
                && (click.clickType() == WindowClickType.CLONE
                        || click.clickType() == WindowClickType.QUICK_CRAFT && (click.button() >> 2 & 3) == 2);
    }

    private boolean isImplicitOffhandSwap(InventoryClick click, int menuSlotCount) {
        return click.clickType() == WindowClickType.SWAP
                && click.button() == NMS_OFFHAND_SWAP_BUTTON
                && click.slot() >= 0
                && click.slot() < menuSlotCount
                && !menuExposesOffhand(menu)
                && click.changedSlots().containsKey(click.slot());
    }

    /** AbstractContainerMenu#doClick puts an item into the mount's saddle slot only through ArmorSlot#mayPlace. */
    private boolean fitsSaddleSlots(
            InventoryClick click, List<SimItemStack> beforeSlots, List<SimItemStack> afterSlots) {
        for (int index : click.changedSlots().keySet()) {
            if (!(menu.getSlot(index) instanceof MountSaddleSlot saddle)) continue;
            SimItemStack after = afterSlots.get(index);
            if (after.isEmpty()) continue;
            if (after.getCount() > saddle.getMaxStackSize()) return false;
            SimItemStack before = beforeSlots.get(index);
            boolean placed = !ItemUtil.isSameItemSameTags(before, after) || after.getCount() > before.getCount();
            if (placed && !saddle.mayPlace(after)) return false;
        }
        return true;
    }

    private static List<SimItemStack> copyMenuSlots(AbstractContainerMenu menu) {
        List<SimItemStack> slots = new ArrayList<>(menu.getSlots().size());
        for (Slot slot : menu.getSlots()) {
            slots.add(ItemUtil.copy(slot.getItem()));
        }
        return slots;
    }

    private List<SimItemStack> resolveChangedSlots(
            InventoryClick click,
            List<SimItemStack> beforeSlots,
            SimItemStack beforeCarried,
            java.util.function.BiPredicate<Integer, SimItemStack> matches) {
        List<SimItemStack> afterSlots = new ArrayList<>(beforeSlots);
        SimItemStack clickedSource = click.slot() >= 0 && click.slot() < beforeSlots.size()
                ? beforeSlots.get(click.slot())
                : SimItemStack.EMPTY;
        int swapStorageSlot = swapStorageSlot(click);
        int swapMenuSlot = swapStorageSlot < 0 ? -1 : menuSlotOf(swapStorageSlot);
        boolean exchangesCursor = exchangesCursor(click, clickedSource, beforeCarried);
        for (Map.Entry<Integer, SimItemStack> entry : click.changedSlots().entrySet()) {
            int slot = entry.getKey();
            if (slot < 0 || slot >= afterSlots.size()) {
                return null;
            }
            // AbstractContainerMenu#doClick's SWAP moves the button's Inventory item into the clicked slot and the
            // clicked slot's item into the button's; the swapped stack is the claim's first source.
            SimItemStack swapped = SimItemStack.EMPTY;
            if (swapStorageSlot >= 0 && slot == click.slot()) {
                swapped = inventory.getInventoryStorage().getItem(swapStorageSlot);
            } else if (swapMenuSlot >= 0 && slot == swapMenuSlot) {
                swapped = clickedSource;
            } else if (exchangesCursor && slot == click.slot()) {
                swapped = beforeCarried;
            }
            SimItemStack resolved = resolveClaimedStack(
                    entry.getValue(),
                    swapped,
                    beforeSlots.get(slot),
                    beforeSlots,
                    clickedSource,
                    beforeCarried,
                    candidate -> matches.test(slot, candidate));
            if (resolved == null) return null;
            afterSlots.set(slot, resolved);
        }
        return afterSlots;
    }

    /**
     * Whether AbstractContainerMenu#doClick's PICKUP exchanges the clicked slot's stack with the cursor's: both are
     * present and ItemStack#isSameItemSameComponents finds them different. Where the exchange is refused the claim
     * changes no slot.
     */
    private static boolean exchangesCursor(InventoryClick click, SimItemStack clicked, SimItemStack carried) {
        return click.clickType() == WindowClickType.PICKUP
                && click.changedSlots().containsKey(click.slot())
                && !clicked.isEmpty()
                && !carried.isEmpty()
                && !ItemUtil.isSameItemSameTags(clicked, carried);
    }

    /** The Inventory slot a SWAP click's button names: a hotbar slot, or the offhand for button 40. */
    private static int swapStorageSlot(InventoryClick click) {
        if (click.clickType() != WindowClickType.SWAP || click.slot() < 0) return -1;
        int button = click.button();
        if (button == NMS_OFFHAND_SWAP_BUTTON) return Inventory.SLOT_OFFHAND;
        return button >= 0 && button < 9 ? Inventory.HOTBAR_OFFSET + button : -1;
    }

    /** The open menu's slot backed by {@code storageSlot} of the player's Inventory, or -1 if it exposes none. */
    private int menuSlotOf(int storageSlot) {
        List<Slot> slots = menu.getSlots();
        for (int index = 0; index < slots.size(); index++) {
            Slot slot = slots.get(index);
            if (slot.isBackedBy(inventory.getInventoryStorage()) && slot.getContainerSlot() == storageSlot)
                return index;
        }
        return -1;
    }

    private SimItemStack resolveAfterCarried(
            InventoryClick click,
            List<SimItemStack> beforeSlots,
            SimItemStack beforeCarried,
            java.util.function.BiPredicate<Integer, SimItemStack> matches) {
        SimItemStack clickedSource = click.slot() >= 0 && click.slot() < beforeSlots.size()
                ? beforeSlots.get(click.slot())
                : SimItemStack.EMPTY;
        return resolveClaimedStack(
                click.carriedItem(),
                exchangesCursor(click, clickedSource, beforeCarried) ? clickedSource : SimItemStack.EMPTY,
                beforeCarried,
                beforeSlots,
                clickedSource,
                SimItemStack.EMPTY,
                candidate -> matches.test(-1, candidate));
    }

    private SimItemStack resolveClaimedStack(
            SimItemStack claim,
            SimItemStack swapped,
            SimItemStack previous,
            List<SimItemStack> beforeSlots,
            SimItemStack primarySource,
            SimItemStack secondarySource,
            java.util.function.Predicate<SimItemStack> matches) {
        if (claim == null || claim.isEmpty()) {
            return SimItemStack.EMPTY;
        }

        for (SimItemStack candidate : new SimItemStack[] {swapped, previous, primarySource, secondarySource}) {
            SimItemStack resolved = copyWithAmountIfMaterialMatches(candidate, claim.getItem(), claim.getCount());
            if (!resolved.isEmpty() && matches.test(resolved)) {
                return resolved;
            }
        }

        for (SimItemStack candidate : beforeSlots) {
            SimItemStack candidateCopy = copyWithAmountIfMaterialMatches(candidate, claim.getItem(), claim.getCount());
            if (!candidateCopy.isEmpty() && matches.test(candidateCopy)) {
                return candidateCopy;
            }
        }

        return matches.test(claim) ? ItemUtil.copy(claim) : null;
    }

    private static SimItemStack copyWithAmountIfMaterialMatches(
            SimItemStack source, ItemDefinition material, int amount) {
        if (source == null || source.isEmpty() || material == null || source.getItem() != material || amount <= 0) {
            return SimItemStack.EMPTY;
        }
        SimItemStack copy = ItemUtil.copy(source);
        copy.setCount(amount);
        return copy;
    }

    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        boolean ignoredByServer = false;
        lastClickDropped = dropsStack(packet);
        if (player.isBedrockMovement()) {
            if (event.isCancelled()) return;
        } else {
            ignoredByServer = serverIgnoresClickedSlot(packet);
            if (ignoredByServer) event.setCancelled(true);
            int currentTick = ac.cult.cultac.CultAPI.INSTANCE.getTickManager().currentTick;
            if (lastClickServerTick != currentTick) {
                clicksThisServerTick = 0;
                lastClickServerTick = currentTick;
            }
            if (maxClicksPerTick > 0 && clicksThisServerTick >= maxClicksPerTick) {
                event.setCancelled(true);
            } else if (packet.clickType() != WindowClickType.PICKUP_ALL
                    && packet.clickType() != WindowClickType.QUICK_CRAFT
                    && (packet.clickType() != WindowClickType.QUICK_MOVE
                            || menu.getCarried().isEmpty()
                            || packet.button() != 0)) {
                clicksThisServerTick++;
            }
        }
        if (ignoredByServer) {
            lastClickMirrored = false;
            return;
        }
        // MultiPlayerGameMode#handleContainerInput applies the click before sending it.
        // Cancelling server processing does not undo that local prediction. Keep validating
        // and mirroring it until an authoritative clientbound inventory update arrives.

        // Only changes of item type can reset Player#attackStrengthTicker. Use the existing
        // validated inventory prediction, not the packet's unvalidated changed-slot claims.
        String[] hotbarBefore = new String[9];
        for (int slot = 0; slot < 9; slot++) {
            hotbarBefore[slot] = inventory
                    .getInventoryStorage()
                    .getItem(Inventory.HOTBAR_OFFSET + slot)
                    .itemKey();
        }
        boolean mirrored = applyContainerClick(packet);
        lastClickMirrored = mirrored;
        if (!player.isBedrockMovement()) {
            // Retain the possible reset if the local click could not be reconstructed. The
            // selected slot can trail the client by one tick, so compare every hotbar slot.
            boolean changed = !mirrored;
            for (int slot = 0; slot < 9 && !changed; slot++) {
                changed = !hotbarBefore[slot].equals(inventory
                        .getInventoryStorage()
                        .getItem(Inventory.HOTBAR_OFFSET + slot)
                        .itemKey());
            }
            if (!mirrored) {
                for (int slot = 0; slot < 9; slot++) player.attackStrength.onUnconfirmedMainHandChange(slot);
            } else if (changed) {
                player.attackStrength.onPossibleReset();
            }
        }
    }

    public boolean applyContainerClick(InventoryClick click) {
        var matches = click.matches();
        if (click.windowId() != openWindowID) {
            return false;
        }

        if (click.clickType() == WindowClickType.QUICK_CRAFT) {
            int slot = menu.quickCraft(click.slot(), click.button(), player.canInstabuild);
            if (slot >= 0) {
                return applyContainerClick(new InventoryClick(
                        click.windowId(),
                        click.stateId(),
                        slot,
                        menu.quickcraftType(),
                        WindowClickType.PICKUP,
                        click.changedSlots(),
                        click.carriedItem(),
                        matches));
            }
        } else if (menu.endQuickCraft()) {
            return true;
        }

        if (mirrorBundleClick(click)) {
            return true;
        }

        List<SimItemStack> beforeSlots = copyMenuSlots(menu);
        SimItemStack beforeCarried = ItemUtil.copy(menu.getCarried());
        List<SimItemStack> afterSlots = resolveChangedSlots(click, beforeSlots, beforeCarried, matches);
        if (afterSlots == null) {
            return false;
        }
        SimItemStack afterCarried = resolveAfterCarried(click, beforeSlots, beforeCarried, matches);
        if (afterCarried == null) return false;

        int resultSlot = PredictedResultSlotValidator.resultSlot(serverContainerType);
        boolean sameResultComponents = resultSlot >= 0
                && resultSlot < beforeSlots.size()
                && resultSlot < afterSlots.size()
                && ItemUtil.isSameItemSameTags(beforeSlots.get(resultSlot), afterSlots.get(resultSlot));
        PredictedResultSlotValidator.ResultAllowance allowance = PredictedResultSlotValidator.dialogResultAllowance(
                serverContainerType,
                click.slot(),
                inventoryValues(beforeSlots),
                ItemUtil.inventoryValue(beforeCarried),
                inventoryValues(afterSlots),
                ItemUtil.inventoryValue(afterCarried),
                PredictedMerchantInventory.values(merchantOffers),
                selectedMerchantOffer,
                sameResultComponents);
        if (!isClientClickClaimSane(click, beforeSlots, beforeCarried, afterSlots, afterCarried, allowance)) {
            return false;
        }
        if (!fitsSaddleSlots(click, beforeSlots, afterSlots)) {
            return false;
        }

        // The client already ran the same menu click code and sent the changed slot set.
        // The server treats this as remote prediction state, so Cult mirrors it only after a conservation check.
        SimItemStack clickedObject = SimItemStack.EMPTY;
        SimItemStack clickedBefore = SimItemStack.EMPTY;
        SimItemStack offhandBefore = ItemUtil.copy(getOffHand());
        if (click.slot() >= 0) {
            Slot clickedSlot = menu.getSlot(click.slot());
            if (clickedSlot != null) {
                clickedObject = clickedSlot.getItem();
                clickedBefore = ItemUtil.copy(clickedObject);
            }
        }

        click.changedSlots().forEach((slot, item) -> {
            SimItemStack resolved = afterSlots.get(slot);
            menu.getSlot(slot).set(resolved);
        });
        mirrorImplicitOffhandSwap(click, clickedObject, clickedBefore, offhandBefore);
        setClientCarried(afterCarried);
        if (serverContainerType == MenuType.MERCHANT && click.slot() != 2) {
            PredictedMerchantInventory.mirrorTrade(menu, merchantOffers, selectedMerchantOffer);
        }
        return true;
    }

    private boolean mirrorBundleClick(InventoryClick click) {
        if (click.clickType() != WindowClickType.PICKUP
                || (click.button() != 0 && click.button() != 1)
                || click.slot() < 0) {
            return false;
        }

        Slot slot = menu.getSlot(click.slot());
        if (slot == null) {
            return false;
        }

        SimItemStack clickedBefore = ItemUtil.copy(slot.getItem());
        SimItemStack carriedBefore = ItemUtil.copy(menu.getCarried());
        if (!isBundle(clickedBefore) && !isBundle(carriedBefore)) {
            return false;
        }

        BundleClickResult result = predictBundleClick(slot, clickedBefore, carriedBefore, click.button() == 0);
        if (result == null || !bundlePredictionMatchesPacket(click, result)) {
            return false;
        }

        slot.set(result.slot());
        menu.setCarried(result.carried());
        return true;
    }

    private BundleClickResult predictBundleClick(
            Slot slot, SimItemStack clickedBefore, SimItemStack carriedBefore, boolean primary) {
        SimItemStack clicked = clickedBefore.copy();
        SimItemStack carried = carriedBefore.copy();

        if (hasBundleContents(carried)) {
            var mutable = new ac.cult.blocksim.engine.MutableBundleContents(
                    carried.components().bundle(), ItemUtil.modelItems(), ClientBlockActions.rules(player));
            if (primary && !clicked.isEmpty()) {
                mutable.tryInsert(clicked);
                carried.bundleContents(mutable.toImmutable());
                return new BundleClickResult(clicked, carried);
            }
            if (!primary && clicked.isEmpty()) {
                ac.cult.blocksim.engine.SimItemStack removed = mutable.removeOne();
                if (removed == null) {
                    carried.bundleContents(mutable.toImmutable());
                    return new BundleClickResult(SimItemStack.EMPTY, carried);
                }
                SimItemStack removedBukkit = removed;
                if (slot.mayPlace(removedBukkit)) {
                    clicked = removed;
                } else {
                    mutable.tryInsert(removed);
                }
                carried.bundleContents(mutable.toImmutable());
                return new BundleClickResult(clicked, carried);
            }
        }

        if (hasBundleContents(clicked)) {
            var mutable = new ac.cult.blocksim.engine.MutableBundleContents(
                    clicked.components().bundle(), ItemUtil.modelItems(), ClientBlockActions.rules(player));
            if (primary && !carried.isEmpty()) {
                mutable.tryInsert(carried);
                clicked.bundleContents(mutable.toImmutable());
                return new BundleClickResult(clicked, carried);
            }
            if (!primary && carried.isEmpty()) {
                ac.cult.blocksim.engine.SimItemStack removed = mutable.removeOne();
                if (removed != null) {
                    carried = removed;
                }
                clicked.bundleContents(mutable.toImmutable());
                return new BundleClickResult(clicked, carried);
            }
        }

        return null;
    }

    private boolean bundlePredictionMatchesPacket(InventoryClick click, BundleClickResult result) {
        SimItemStack changedSlot = click.changedSlots().get(click.slot());
        boolean slotChanged = !sameStack(menu.getSlot(click.slot()).getItem(), result.slot());
        if (slotChanged != click.changedSlots().containsKey(click.slot())) {
            return false;
        }
        return (!slotChanged || sameMaterialAndAmount(changedSlot, result.slot()))
                && sameMaterialAndAmount(click.carriedItem(), result.carried());
    }

    private static boolean isBundle(SimItemStack stack) {
        return hasBundleContents(stack);
    }

    private static boolean hasBundleContents(ac.cult.blocksim.engine.SimItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.components().has("minecraft:bundle_contents");
    }

    private static boolean sameMaterialAndAmount(SimItemStack first, SimItemStack second) {
        if (first == null || first.isEmpty()) {
            return second == null || second.isEmpty();
        }
        return second != null
                && !second.isEmpty()
                && first.getItem() == second.getItem()
                && first.getCount() == second.getCount();
    }

    private record BundleClickResult(SimItemStack slot, SimItemStack carried) {}

    @CultPacketHandler
    public void onSelectBundleItem(
            PacketReceiveEvent<ServerboundSelectBundleItem> event,
            CultPlayer player,
            ServerboundSelectBundleItem packet) {
        selectBundleItem(packet.slotId(), packet.selectedItemIndex());
    }

    @CultPacketHandler
    public void onSelectTrade(
            PacketReceiveEvent<ServerboundSelectTrade> event, CultPlayer player, ServerboundSelectTrade packet) {
        if (!event.isCancelled()) selectTrade(packet.offer());
    }

    public void selectTrade(int offer) {
        if (serverContainerType != MenuType.MERCHANT) return;
        selectedMerchantOffer = offer;
        PredictedMerchantInventory.mirrorTradeSelection(menu, merchantOffers, selectedMerchantOffer);
    }

    // Bedrock equipment dispatch is independent of Java's queued block actions.
    public void useItem(Hand hand, float yaw, float pitch) {
        mirrorEquipmentUse(hand, getHandItem(hand));
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (event.isCancelled()) {
            return;
        }

        if (packet.action() == InteractAction.ATTACK) {
            return;
        }

        mirrorEntityBucketInteraction(packet);
    }

    private void mirrorEntityBucketInteraction(ServerboundInteract interact) {
        PacketEntity entity = player.compensatedEntities.getEntity(interact.entityId());
        if (entity == null || entity.isDead) {
            return;
        }

        Hand hand = interact.hand();
        SimItemStack held = getHandItem(hand);
        if (held == null || held.isEmpty()) {
            return;
        }

        SimItemStack filledBucket = entityInteractionBucketResult(entity, held.getItem());
        if (filledBucket == null || filledBucket.isEmpty()) {
            return;
        }

        // From 26.4 MultiPlayerGameMode#interact skips Player#interactOn while the held stack is on cooldown, and
        // Player#interactOn passes on its own for the server, which then sends no slot.
        boolean testsCooldown =
                !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
        CompensatedCooldown cooldowns = player.checkManager.getCompensatedCooldown();
        if (testsCooldown && cooldowns.hasItem(held)) {
            return;
        }
        // In a client reality where an unproven completion started the cooldown, the slot keeps what it held.
        boolean possiblySkipped = testsCooldown && cooldowns.possiblyHasItem(held);

        SimItemStack handAfter;
        List<SimItemStack> addedItems;
        if (held.getCount() <= 1) {
            handAfter = filledBucket;
            addedItems = List.of();
        } else {
            handAfter = ItemUtil.copy(held);
            handAfter.setCount(held.getCount() - 1);
            addedItems = List.of(filledBucket);
        }

        applyClientSideUseItemOnResult(hand, handAfter, addedItems);
        if (possiblySkipped) player.clientItemUse.markPossiblyChanged(getHandItem(hand), 0);
    }

    private SimItemStack entityInteractionBucketResult(PacketEntity entity, ItemDefinition heldType) {
        if (heldType == ItemTypes.BUCKET && !entity.isBaby && isMilkable(entity.type)) {
            return ItemUtil.of(ItemTypes.MILK_BUCKET, 1);
        }

        if (heldType != ItemTypes.WATER_BUCKET) {
            return null;
        }

        ItemDefinition bucket = bucketMaterialFor(entity.type);
        return bucket == null ? null : ItemUtil.of(bucket, 1);
    }

    private static boolean isMilkable(int type) {
        return type == EntityTypeIds.COW || type == EntityTypeIds.MOOSHROOM || type == EntityTypeIds.GOAT;
    }

    private static ItemDefinition bucketMaterialFor(int type) {
        if (type == EntityTypeIds.COD) return ItemTypes.COD_BUCKET;
        if (type == EntityTypeIds.SALMON) return ItemTypes.SALMON_BUCKET;
        if (type == EntityTypeIds.PUFFERFISH) return ItemTypes.PUFFERFISH_BUCKET;
        if (type == EntityTypeIds.TROPICAL_FISH) return ItemTypes.TROPICAL_FISH_BUCKET;
        if (type == EntityTypeIds.AXOLOTL) return ItemTypes.AXOLOTL_BUCKET;
        if (type == EntityTypeIds.TADPOLE) return ItemTypes.TADPOLE_BUCKET;
        return null;
    }

    private boolean mirrorEquipmentUse(Hand hand, SimItemStack use) {
        EquipmentType equipmentType = EquipmentType.getEquipmentSlotForItem(use);
        if (equipmentType == null) {
            return false;
        }

        int slot;
        switch (equipmentType) {
            case HEAD:
                slot = Inventory.SLOT_HELMET;
                break;
            case CHEST:
                slot = Inventory.SLOT_CHESTPLATE;
                break;
            case LEGS:
                slot = Inventory.SLOT_LEGGINGS;
                break;
            case FEET:
                slot = Inventory.SLOT_BOOTS;
                break;
            default:
                return false;
        }

        inventory
                .getInventoryStorage()
                .setItem(handStorageSlot(hand), ItemUtil.copy(getByEquipmentType(equipmentType)));
        inventory.getInventoryStorage().setItem(slot, ItemUtil.copy(use));
        return true;
    }

    private SimItemStack getByEquipmentType(EquipmentType type) {
        return switch (type) {
            case HEAD -> getHelmet();
            case CHEST -> getChestplate();
            case LEGS -> getLeggings();
            case FEET -> getBoots();
            case OFFHAND -> getOffHand();
            case MAINHAND -> getHeldItem();
            default -> SimItemStack.EMPTY;
        };
    }

    private int handStorageSlot(Hand hand) {
        return hand == Hand.MAIN_HAND ? inventory.selected + Inventory.HOTBAR_OFFSET : Inventory.SLOT_OFFHAND;
    }

    /**
     * The player storage slots MultiPlayerGameMode#interact can change on the client: Player#interactOn changes the
     * hand, and ItemUtils#createFilledResult or Allay#mobInteract hands over one item, which Inventory#add puts in the
     * first empty slot. A spectator changes nothing.
     */
    public List<Integer> interactionSlots(Hand hand) {
        if (player.gamemode == GameMode.SPECTATOR) return List.of();
        int handSlot = handStorageSlot(hand);
        SimItemStack held = getHandItem(hand);
        boolean handsOver = held == null || held.isEmpty()
                ? hand == Hand.MAIN_HAND
                : held.getCount() > 1 || player.gamemode == GameMode.CREATIVE;
        int free = handsOver ? inventory.getFreeSlot() : -1;
        return free < 0 || free == handSlot ? List.of(handSlot) : List.of(handSlot, free);
    }

    public void applyClientSideUseItemOnResult(Hand hand, SimItemStack handAfter, List<SimItemStack> addedItems) {
        SimItemStack before = getHandItem(hand);
        if (!sameStack(before, handAfter)) {
            inventory.getInventoryStorage().setItem(handStorageSlot(hand), handAfter);
        }

        if (addedItems != null) {
            for (SimItemStack addedItem : addedItems) {
                if (addedItem == null || addedItem.isEmpty()) {
                    continue;
                }
                inventory.add(ItemUtil.copy(addedItem));
            }
        }
    }

    private static boolean sameStack(SimItemStack first, SimItemStack second) {
        if (first == null || first.isEmpty()) {
            return second == null || second.isEmpty();
        }
        return second != null
                && !second.isEmpty()
                && first.getCount() == second.getCount()
                && ItemUtil.isSameItemSameTags(first, second);
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        PlayerAction action = packet.action();
        if (action != PlayerAction.DROP_ITEM && action != PlayerAction.DROP_ALL_ITEMS) return;
        boolean wholeStack = action == PlayerAction.DROP_ALL_ITEMS;
        if (!event.isCancelled()) {
            // ServerPlayer#drop(boolean) removes from the selected slot and records the rest with
            // AbstractContainerMenu#setRemoteSlot, so the server never sends it.
            int storageSlot = inventory.selected + Inventory.HOTBAR_OFFSET;
            SimItemStack server = serverView.playerSlot(storageSlot);
            if (server != null) serverView.playerSlot(storageSlot, afterDrop(server, wholeStack));
        }
        dropHeldItem(wholeStack);
    }

    public void dropHeldItem(boolean wholeStack) {
        SimItemStack previous = getHeldItem();
        SimItemStack held = afterDrop(previous, wholeStack);
        if (held.isEmpty()) {
            inventory.setHeldItem(null);
            if (!previous.isEmpty()) player.clientItemUse.droppedLast(previous);
            if (!previous.isEmpty() && dropsBeforeSendingItsSlot()) {
                unsentSlotDrop.dropped(
                        inventory.selected + Inventory.HOTBAR_OFFSET,
                        previous,
                        player.packetStateData.acceptedClientTick);
            }
        } else {
            inventory.setHeldItem(held);
            carryPossibleChange(previous, held);
        }
    }

    /** From 26.3 MultiPlayerGameMode#dropItem calls ensureHasSentCarriedItem before it sends the drop. */
    private boolean dropsBeforeSendingItsSlot() {
        return !player.isBedrockMovement() && player.getClientVersion().isOlderThan(ClientVersion.V_26_3);
    }

    /**
     * The main hand is empty, unless an {@link UnsentSlotDrop} left the client its stack. A use_item_on of an empty hand
     * looks the same, but Minecraft#startUseItem swings right after it only when the use succeeded.
     */
    public boolean mayHoldDroppedStack() {
        return getHeldItem().isEmpty()
                && unsentSlotDrop.droppedFrom(inventory.selected + Inventory.HOTBAR_OFFSET) != null;
    }

    /** {@code again} predicts the use_item_on just received with the stack the drop left, once the client swings for it. */
    public void awaitUseSwing(Runnable again) {
        useWithDroppedStack = again;
    }

    /** The server does not receive the use {@code again} was given for. */
    public void stopAwaitingUseSwing(Runnable again) {
        if (useWithDroppedStack == again) useWithDroppedStack = null;
    }

    /** The client swung its main hand right after the last use, or sent something else, which ends the wait. */
    public void useAnswered(boolean swung) {
        Runnable again = useWithDroppedStack;
        useWithDroppedStack = null;
        if (again == null || !swung || !mayHoldDroppedStack()) return;
        settleUnsentSlotDrop();
        again.run();
    }

    /** Settles an {@link UnsentSlotDrop} from the selected slot when the client uses its main hand. */
    public void settleUnsentSlotDrop() {
        if (!getHeldItem().isEmpty()) return;
        SimItemStack dropped = unsentSlotDrop.droppedFrom(inventory.selected + Inventory.HOTBAR_OFFSET);
        if (dropped != null) inventory.setHeldItem(dropped);
    }

    /** Inventory#removeFromSelected: the whole stack, or one item. */
    private static SimItemStack afterDrop(SimItemStack stack, boolean wholeStack) {
        if (wholeStack || stack.isEmpty() || stack.getCount() <= 1) return SimItemStack.EMPTY;
        SimItemStack rest = ItemUtil.copy(stack);
        rest.setCount(rest.getCount() - 1);
        return rest;
    }

    private void carryPossibleChange(SimItemStack previous, SimItemStack replacement) {
        player.clientItemUse.carryPossibleChange(previous, replacement);
    }

    @CultPacketHandler
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        selectHotbarSlot(packet.slot());
        unsentSlotDrop.carried(packet.slot() + Inventory.HOTBAR_OFFSET, player.packetStateData.acceptedClientTick);
        player.compensatedWorld.unsentSlotStart().carried(packet.slot());
        // A claim after the tick's first cannot name a slot the previous Player#tick saw.
        if (player.packetStateData.carriedItemClaimedThisClientTick) {
            player.attackStrength.onSelectedSlotSent();
            return;
        }
        player.packetStateData.carriedItemClaimedThisClientTick = true;
        player.attackStrength.onOpeningSlot(getHeldItem());
    }

    public void selectHotbarSlot(int slot) {
        if (slot < 0 || slot > 8) return;
        if (inventory.selected != slot) player.packetStateData.carriedItemChangedThisClientTick = true;
        inventory.selected = slot;
        player.packetStateData.lastSlotSelected = slot;
        player.compensatedEntities.vehicles.markItemControlledVehicleControlSwitch();
        player.compensatedEntities.vehicles.onSlotClaimed();
    }

    @CultPacketHandler
    public void onSetCreativeModeSlot(PacketReceiveEvent<CreativeSlot> event, CultPlayer player, CreativeSlot packet) {
        if (!event.isCancelled()) setCreativeSlot(packet.slot(), packet.item());
    }

    public void setCreativeSlot(int slot, SimItemStack stack) {
        if (player.gamemode == GameMode.CREATIVE
                && player.serverGamemode == GameMode.CREATIVE
                && slot >= 1
                && slot <= 45) {
            inventory.getSlot(slot).set(ItemUtil.copy(stack));
            // ServerGamePacketListenerImpl#handleSetCreativeModeSlot sets the remote slot without echoing.
            observeServerSlot(false, slot, inventory.getSlot(slot), stack);
        }
    }

    @CultPacketHandler
    public void onContainerClose(
            PacketReceiveEvent<ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose> event,
            CultPlayer player,
            ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose packet) {
        if (!event.isCancelled()) {
            // The server's container closes when it handles this packet.
            observedWindowId = 0;
            observedMenu = inventory;
            observedMenuTypeSlots = 0;
            serverView.containerClosed();
        }
        closeContainer();
    }

    /** Player#drop and LivingEntity#drop swing on the wire until inventory clicks use Prediction.PREDICTED. */
    private boolean sendsDropSwing() {
        if (player.isBedrockMovement()) return false;
        var version = player.getClientVersion();
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_2) && version.isOlderThan(ClientVersion.V_26_3);
    }

    /** AbstractContainerMenu#doClick splits the button stack before Inventory#add tries the displaced stack. */
    public boolean clickDropsDisplacedStack(InventoryClick click) {
        int source = swapStorageSlot(click);
        if (source < 0
                || click.windowId() != openWindowID
                || menu.isQuickCrafting()
                || !menu.getCarried().isEmpty()
                || !click.carriedItem().isEmpty()
                || player.canInstabuild
                || player.gamemode == GameMode.CREATIVE
                || player.gamemode == GameMode.SPECTATOR
                || !sendsDropSwing()) return false;

        Slot target = menu.getSlot(click.slot());
        if (target == null || target.getItem().isEmpty()) return false;
        SimItemStack old = target.getItem();
        var storage = inventory.getInventoryStorage();
        SimItemStack incoming = storage.getItem(source);
        if (incoming.isEmpty() || incoming.getCount() <= 1) return false;

        int destination = target.isBackedBy(storage) ? target.getContainerSlot() : -1;
        int limit;
        if (destination == -1 && takesOneItem(click.slot(), incoming)) {
            limit = 1;
        } else if (menu == inventory && click.slot() >= 5 && click.slot() <= 8) {
            EquipmentSlot armor = EquipmentSlot.valueOf(EquipmentType.byArmorID(click.slot() - 5).name());
            if (ItemUtil.enchantmentLevel(old, "minecraft:binding_curse") > 0
                    || !ClientEquippable.fitsSlot(player, player.compensatedEntities.getSelf(), incoming, armor))
                return false;
            limit = 1;
        } else if (destination >= Inventory.ITEMS_START && destination <= Inventory.SLOT_OFFHAND) {
            limit = incoming.getMaxStackSize();
        } else {
            return false;
        }
        if (destination == source || limit < 1 || incoming.getCount() <= limit) return false;

        SimItemStack placed = incoming.copyWithCount(limit);
        SimItemStack left = incoming.copyWithCount(incoming.getCount() - limit);
        int buttonSlot = menuSlotOf(source);
        boolean changed = !sameStack(old, placed);
        if (changed && !claimsStack(click, click.slot(), placed)
                || buttonSlot >= 0 && !claimsStack(click, buttonSlot, left)) return false;
        int changes = (changed ? 1 : 0) + (buttonSlot >= 0 ? 1 : 0);

        // Inventory#add can leave a remainder only after filling every matching stack. The offhand can
        // merge, but getFreeSlot never puts a new stack there and only InventoryMenu reports its change.
        int remaining = old.getCount();
        int mergeLimit = old.isStackable() ? old.getMaxStackSize() : 0;
        for (int i = Inventory.ITEMS_START; i <= Inventory.SLOT_OFFHAND; i++) {
            SimItemStack stack = i == source ? left : i == destination ? placed : storage.getItem(i);
            if (stack.isEmpty() && i != Inventory.SLOT_OFFHAND) return false;
            if (stack.getCount() >= mergeLimit || !ItemUtil.isSameItemSameTags(old, stack)) continue;
            remaining -= mergeLimit - stack.getCount();
            if (remaining <= 0 || i == source || i == destination) return false;
            int slot = menuSlotOf(i);
            if (slot >= 0) {
                if (!claimsStack(click, slot, stack.copyWithCount(mergeLimit))) return false;
                changes++;
            }
        }
        return click.changedSlots().size() == changes;
    }

    /** Slots whose mayPlace and getMaxStackSize let a SWAP split one item from the button stack. */
    private boolean takesOneItem(int slot, SimItemStack incoming) {
        return switch (serverContainerType) {
            case ENCHANTMENT -> slot == 0;
            case FURNACE, BLAST_FURNACE, SMOKER -> slot == 1 && incoming.getItem() == ItemTypes.BUCKET;
            case BREWING_STAND -> slot >= 0 && slot < 3 && switch (incoming.itemKey()) {
                case "minecraft:glass_bottle", "minecraft:potion", "minecraft:splash_potion", "minecraft:lingering_potion" ->
                    true;
                default -> false;
            };
            case BEACON -> slot == 0 && ClientFluidQueries.clientTags(player)
                    .items()
                    .getOrDefault("minecraft:beacon_payment_items", List.of())
                    .contains(incoming.itemKey());
            default -> false;
        };
    }

    /** From 1.21.5 a HashedStack names a changed slot's item and count; its components are hashes. */
    private static boolean claimsStack(InventoryClick click, int slot, SimItemStack expected) {
        SimItemStack claim = click.changedSlots().get(slot);
        return claim != null
                && claim.isEmpty() == expected.isEmpty()
                && (claim.isEmpty()
                        || claim.getItem() == expected.getItem() && claim.getCount() == expected.getCount())
                && click.matches().test(slot, expected);
    }

    /**
     * Whether the client refills the open menu's result slot itself: MerchantResultSlot#onTake sets the payment back,
     * which recomputes the trade, and LoomMenu#slotsChanged sets the pattern's banner again.
     */
    public boolean refillsResult() {
        return sendsDropSwing()
                && (serverContainerType == MenuType.MERCHANT || serverContainerType == MenuType.LOOM);
    }

    /**
     * Whether AbstractContainerMenu#doClick repeats this THROW while the refilled result slot holds the same item. Each
     * round drops a stack, and every drop swings before the click is sent. A round uses up at least one item of a
     * payment slot, so the click claims such a slot changed and no more rounds than a slot holds items.
     */
    public boolean throwsRefilledResult(InventoryClick click, int drops) {
        return refillsResult()
                && click.windowId() == openWindowID
                && click.clickType() == WindowClickType.THROW
                && click.button() == 1
                && click.slot() == (serverContainerType == MenuType.MERCHANT ? 2 : 3)
                && drops <= MAX_STACK_SIZE
                && (click.changedSlots().containsKey(0) || click.changedSlots().containsKey(1));
    }

    /** Only defer consecutive swings while there is a result that can drop multiple stacks. */
    public boolean hasHoneyResult() {
        if (serverContainerType != MenuType.CRAFTING || !sendsDropSwing()
                || menu.getSlots().size() != 46) return false;
        var item = menu.getSlot(0).getItem().getItem();
        if (item == ItemTypes.HONEY_BLOCK) return true;
        if (item != ItemTypes.SUGAR) return false;
        for (int i = 1; i <= (openWindowID == 0 ? 4 : 9); i++) {
            if (menu.getSlot(i).getItem().getItem() == ItemTypes.HONEY_BOTTLE) return true;
        }
        return false;
    }

    public int honeyResultDrops(InventoryClick click) {
        if (click.windowId() != openWindowID || player.canInstabuild) return 0;
        int selected = player.packetStateData.lastSlotSelected;
        if (selected < 0 || selected > 8) selected = inventory.selected;
        return HoneyCraft.drops(menu, click, selected, getOffHand());
    }

    /**
     * Whether a 1.21.2 to 26.2 client's own QUICK_MOVE of this click drops part of a result stack, which swings the main
     * hand before MultiPlayerGameMode#handleInventoryMouseClick sends the click. InventoryMenu
     * and CraftingMenu#quickMoveStack drop from slot 0 and StonecutterMenu#quickMoveStack from slot 1 what
     * moveItemStackTo leaves after placing part of the result; the client does not recompute the result, so the
     * click's doClick loop moves the result stack once.
     */
    public boolean clickMayDropFromResultSlot(InventoryClick click) {
        if (!sendsDropSwing()) return false;
        if (click.windowId() != openWindowID || click.clickType() != WindowClickType.QUICK_MOVE) return false;
        boolean resultSlot = switch (serverContainerType) {
            case CRAFTING -> click.slot() == 0;
            case STONECUTTER -> click.slot() == 1;
            default -> false;
        };
        return resultSlot && resultPartlyMoved(click);
    }

    /**
     * AbstractContainerMenu#moveItemStackTo tops up every main slot holding the result's item to its max stack size
     * and fills empty slots with it before it leaves a remainder, so a partial move changes only slots that gain the
     * result's item, leaves every main slot filled and every result-item slot at max stack, and keeps the remainder
     * of the result in its slot.
     */
    private boolean resultPartlyMoved(InventoryClick click) {
        List<SimItemStack> beforeSlots = copyMenuSlots(menu);
        SimItemStack result = beforeSlots.get(click.slot());
        if (result.isEmpty()) return false;
        List<SimItemStack> afterSlots =
                resolveChangedSlots(click, beforeSlots, ItemUtil.copy(menu.getCarried()), click.matches());
        if (afterSlots == null) return false;
        int mainSlots = 0;
        int moved = 0;
        List<Slot> slots = menu.getSlots();
        for (int index = 0; index < slots.size(); index++) {
            Slot slot = slots.get(index);
            if (!slot.isBackedBy(inventory.getInventoryStorage())) continue;
            int storageSlot = slot.getContainerSlot();
            if (storageSlot < Inventory.ITEMS_START || storageSlot >= Inventory.ITEMS_END) continue;
            SimItemStack before = beforeSlots.get(index);
            SimItemStack after = afterSlots.get(index);
            if (after.isEmpty()) return false;
            boolean resultItem = ItemUtil.isSameItemSameTags(result, after);
            if (resultItem && after.getCount() != slot.getMaxStackSize(after)) return false;
            boolean unchanged = ItemUtil.isSameItemSameTags(before, after) && after.getCount() == before.getCount();
            if (!unchanged) {
                if (!resultItem) return false;
                if (!before.isEmpty() && !ItemUtil.isSameItemSameTags(before, after)) return false;
                if (after.getCount() <= before.getCount()) return false;
                moved += after.getCount() - before.getCount();
            }
            mainSlots++;
        }
        if (mainSlots != Inventory.ITEMS_END - Inventory.ITEMS_START) return false;
        SimItemStack remainder = afterSlots.get(click.slot());
        return moved > 0
                && moved < result.getCount()
                && ItemUtil.isSameItemSameTags(result, remainder)
                && remainder.getCount() == result.getCount() - moved;
    }

    public void closeContainer() {
        menu = inventory;
        openWindowID = 0;
        serverContainerType = MenuType.CRAFTING;
        if (!keepsInventoryCursorOnClose()) menu.setCarried(SimItemStack.EMPTY);
        merchantOffers = List.of();
        selectedMerchantOffer = 0;
    }

    /**
     * LocalPlayer#clientSideCloseContainer only points Player#containerMenu back at its InventoryMenu, and
     * AbstractContainerMenu#removed returns the carried stack only for a ServerPlayer: the client's own inventory keeps
     * its cursor until the server's ClientboundSetCursorItem.
     */
    private boolean keepsInventoryCursorOnClose() {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement() && version != null && version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    private void mirrorImplicitOffhandSwap(
            InventoryClick click, SimItemStack clickedObject, SimItemStack clickedBefore, SimItemStack offhandBefore) {
        if (click.clickType() != WindowClickType.SWAP
                || click.button() != NMS_OFFHAND_SWAP_BUTTON
                || click.slot() < 0) {
            return;
        }
        if (menuExposesOffhand(menu) || !click.changedSlots().containsKey(click.slot())) {
            return;
        }

        Slot clickedSlot = menu.getSlot(click.slot());
        if (clickedSlot == null) {
            return;
        }

        SimItemStack clickedAfter = ItemUtil.copy(clickedSlot.getItem());
        SimItemStack offhandAfter = inferOffhandAfterSwap(clickedBefore, offhandBefore, clickedAfter);
        SimItemStack offhandObject = getOffHand();
        inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, offhandAfter);
        // The click proves the clicked slot's contents, not the offhand inferred from them.
        carryPossibleChange(clickedObject, offhandAfter);
        carryPossibleChange(offhandObject, offhandAfter);
    }

    public void selectBundleItem(int slotId, int selectedItemIndex) {
        if (slotId < 0 || slotId >= menu.getSlots().size()) {
            return;
        }

        Slot slot = menu.getSlot(slotId);
        if (slot == null) {
            return;
        }

        SimItemStack item = slot.getItem().copy();
        if (!item.components().has("minecraft:bundle_contents")) {
            return;
        }

        var mutable = new ac.cult.blocksim.engine.MutableBundleContents(
                item.components().bundle(), ItemUtil.modelItems(), ClientBlockActions.rules(player));
        mutable.toggleSelectedItem(selectedItemIndex);
        item.bundleContents(mutable.toImmutable());
        slot.set(item);
    }

    private boolean menuExposesOffhand(AbstractContainerMenu sourceMenu) {
        if (sourceMenu == null) {
            return false;
        }

        for (Slot slot : sourceMenu.getSlots()) {
            if (slot.isBackedBy(inventory.getInventoryStorage()) && slot.getContainerSlot() == Inventory.SLOT_OFFHAND) {
                return true;
            }
        }
        return false;
    }

    private SimItemStack inferOffhandAfterSwap(
            SimItemStack clickedBefore, SimItemStack offhandBefore, SimItemStack clickedAfter) {
        SimItemStack clicked = ItemUtil.copy(clickedBefore);
        SimItemStack source = ItemUtil.copy(offhandBefore);
        SimItemStack target = ItemUtil.copy(clickedAfter);

        if (source.isEmpty()) {
            return target.isEmpty() ? clicked : SimItemStack.EMPTY;
        }

        if (!ItemUtil.isSameItemSameTags(source, target)) {
            return source;
        }

        int remaining = source.getCount() - target.getCount();
        if (remaining > 0) {
            SimItemStack leftover = ItemUtil.copy(source);
            leftover.setCount(remaining);
            return leftover;
        }

        return clicked.isEmpty() ? SimItemStack.EMPTY : clicked;
    }

    public void onBlockPlace(BlockPlace place) {
        if (player.gamemode != GameMode.CREATIVE && place.getItemStack().getItem() != ItemTypes.POWDER_SNOW_BUCKET) {
            int slot = place.getHand() == Hand.MAIN_HAND
                    ? inventory.selected + Inventory.HOTBAR_OFFSET
                    : Inventory.SLOT_OFFHAND;
            place.getItemStack().setCount(place.getItemStack().getCount() - 1);
            inventory.getInventoryStorage().setItem(slot, place.getItemStack());
        }
    }

    @Getter
    private MenuType serverContainerType = MenuType.CRAFTING;

    private AbstractContainerMenu menuFromContentSlots(int slotCount) {
        if (slotCount <= 0) {
            return new GenericContainerMenu(player, inventory, 0, false);
        }

        // The packet is the client-visible source of truth. Vanilla menus that expose the
        // player inventory append the 27 inventory slots and 9 hotbar slots after menu slots.
        boolean includesPlayerInventory = slotCount >= 36;
        int containerSlots = includesPlayerInventory ? slotCount - 36 : slotCount;
        return new GenericContainerMenu(player, inventory, containerSlots, includesPlayerInventory);
    }

    private AbstractContainerMenu menuFromOpenScreenType(MenuType menuType) {
        return switch (menuType) {
            case GENERIC_9x1 -> new GenericContainerMenu(player, inventory, 9);
            case GENERIC_9x2 -> new GenericContainerMenu(player, inventory, 18);
            case GENERIC_9x3, SHULKER_BOX, JUKEBOX -> new GenericContainerMenu(player, inventory, 27);
            case GENERIC_9x4 -> new GenericContainerMenu(player, inventory, 36);
            case GENERIC_9x5 -> new GenericContainerMenu(player, inventory, 45);
            case GENERIC_9x6 -> new GenericContainerMenu(player, inventory, 54);
            case GENERIC_3x3 -> new GenericContainerMenu(player, inventory, 9);
            case CRAFTER_3x3 -> new GenericContainerMenu(player, inventory, 9, 1);
            case CRAFTING -> new GenericContainerMenu(player, inventory, 10);
            case ANVIL, FURNACE, BLAST_FURNACE, SMOKER, GRINDSTONE, MERCHANT, CARTOGRAPHY_TABLE ->
                new GenericContainerMenu(player, inventory, 3);
            case SMITHING, LOOM -> new GenericContainerMenu(player, inventory, 4);
            case BEACON -> new GenericContainerMenu(player, inventory, 1);
            case BREWING_STAND -> new GenericContainerMenu(player, inventory, 5);
            case ENCHANTMENT, STONECUTTER -> new GenericContainerMenu(player, inventory, 2);
            case HOPPER -> new GenericContainerMenu(player, inventory, 5);
            case LECTERN -> new GenericContainerMenu(player, inventory, 1, false);
            case UNKNOWN -> new GenericContainerMenu(player, inventory, 0, false);
        };
    }

    private AbstractContainerMenu menuFromMountScreen(int inventoryColumns) {
        return new GenericContainerMenu(player, inventory, 2 + Math.max(0, inventoryColumns) * 3);
    }

    /**
     * ClientPacketListener#handleMountScreenOpen builds the menu over the client's mount. From 1.21.5 its slot 0 is the
     * mount's EquipmentSlot.SADDLE; older clients read the saddle from the horse flags and Geyser from set_equipment.
     */
    private AbstractContainerMenu clientMenuFromMountScreen(PacketEntity mount, int inventoryColumns) {
        if (player.isBedrockMovement() || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)) {
            return menuFromMountScreen(inventoryColumns);
        }
        AbstractContainerMenu mountMenu = new GenericContainerMenu(player, inventory, 0, false);
        mountMenu.addSlot(new MountSaddleSlot(player, mount));
        InventoryStorage mountStorage = new InventoryStorage(1 + Math.max(0, inventoryColumns) * 3);
        for (int slot = 0; slot < mountStorage.getSize(); slot++) mountMenu.addSlot(new Slot(mountStorage, slot));
        mountMenu.addFourRowPlayerInventory();
        return mountMenu;
    }

    @CultPacketHandler
    public void onOpenScreen(
            PacketSendEvent<ClientboundOpenScreen> event, CultPlayer player, ClientboundOpenScreen packet) {
        // Not 1:1 MCP, based on Wiki.VG to be simpler as we need less logic...
        // For example, we don't need permanent storage, only storing data until the client closes the window
        // We also don't need a lot of server-sided only logic
        MenuType menuType = MenuType.fromRegistryKey(packet.menuType());
        observedWindowId = packet.containerId();
        observedMenu = menuFromOpenScreenType(menuType);
        observedMenuTypeSlots =
                menuType == MenuType.UNKNOWN ? 0 : observedMenu.getSlots().size();
        serverView.containerOpened(observedMenu.getSlots().size());
        // There doesn't seem to be a check against using 0 as the window ID - let's consider that an invalid packet
        // It will probably mess up a TON of logic both client and server sided, so don't do that!
        deferClientboundInventoryTask(event, () -> {
            this.serverContainerType = menuType;
            openWindowID = packet.containerId();
            menu = menuFromOpenScreenType(menuType);
            merchantOffers = List.of();
            selectedMerchantOffer = 0;
        });
    }

    @CultPacketHandler
    public void onMountScreenOpen(
            PacketSendEvent<ClientboundMountScreenOpen> event, CultPlayer player, ClientboundMountScreenOpen packet) {
        observedWindowId = packet.containerId();
        observedMenu = menuFromMountScreen(packet.inventoryColumns());
        observedMenuTypeSlots = observedMenu.getSlots().size();
        serverView.containerOpened(observedMenu.getSlots().size());
        deferClientboundInventoryTask(event, () -> {
            PacketEntity mount = player.compensatedEntities.getEntity(packet.entityId());
            if (mount == null
                    || (!EntityTypeUtil.isHorseFamily(mount.type)
                            && !EntityTypeUtil.isType(mount.type, "nautilus")
                            && !EntityTypeUtil.isType(mount.type, "zombie_nautilus"))) {
                return;
            }
            serverContainerType = MenuType.UNKNOWN;
            menu = clientMenuFromMountScreen(mount, packet.inventoryColumns());
            openWindowID = packet.containerId();
            merchantOffers = List.of();
            selectedMerchantOffer = 0;
        });
    }

    @CultPacketHandler
    public void onMerchantOffers(
            PacketSendEvent<InventoryPackets.Offers> event, CultPlayer player, InventoryPackets.Offers packet) {
        List<MerchantOffer> immutableOffers = packet.offers();
        int containerId = packet.windowId();
        deferClientboundInventoryTask(event, () -> {
            if (containerId == openWindowID && serverContainerType == MenuType.MERCHANT) {
                merchantOffers = immutableOffers;
                selectedMerchantOffer = 0;
                PredictedMerchantInventory.mirrorTrade(menu, merchantOffers, selectedMerchantOffer);
            }
        });
    }

    @CultPacketHandler
    public void onContainerClose(
            PacketSendEvent<ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose> event,
            CultPlayer player,
            ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose packet) {
        observedWindowId = 0;
        observedMenu = inventory;
        observedMenuTypeSlots = 0;
        serverView.containerClosed();
        // Disregard provided window ID, client doesn't care...
        // We need to do this because the client doesn't send a packet when closing the window
        deferClientboundInventoryTask(event, () -> {
            openWindowID = 0;
            serverContainerType = MenuType.CRAFTING;
            menu = inventory;
            if (!keepsInventoryCursorOnClose()) menu.setCarried(SimItemStack.EMPTY);
            merchantOffers = List.of();
            selectedMerchantOffer = 0;
        });
    }

    @CultPacketHandler
    public void onContainerSetContent(PacketSendEvent<Content> event, CultPlayer player, Content items) {
        List<SimItemStack> slots = items.items();
        AbstractContainerMenu contentMenu = items.windowId() == 0 ? inventory : menuFromContentSlots(slots.size());
        if (items.windowId() == 0) {
            serverView.playerStateId(items.stateId());
            for (int i = 0; i < slots.size(); i++)
                observeSentServerSlot(event, false, i, inventory.getSlot(i), slots.get(i));
            if (observedWindowId == 0) serverView.carried(items.carriedItem());
        } else if (items.windowId() == observedWindowId) {
            if (observedMenu.getSlots().size() != slots.size()) {
                observedMenu = contentMenu;
                serverView.containerOpened(slots.size());
            }
            serverView.containerStateId(items.stateId());
            for (int i = 0; i < slots.size(); i++)
                observeSentServerSlot(event, true, i, observedMenu.getSlot(i), slots.get(i));
            serverView.carried(items.carriedItem());
        }

        int stacksUsed = player.blockActionReconciler.stacksUsed();
        if (items.windowId() == 0) { // Player inventory
            deferServerInventoryTask(event, () -> {
                stateID = items.stateId();
                for (int i = 0; i < slots.size(); i++) {
                    Slot slot = inventory.getSlot(i);
                    slot.set(slots.get(i));
                    stackAnswered(slot, stacksUsed);
                    confirmHotbarSlot(slot);
                }
                setClientCarried(items.carriedItem());
            });
        } else {
            deferServerInventoryTask(event, () -> {
                if (!isApplicableContainerMirror(items.windowId())) {
                    return;
                }

                if (menu.getSlots().size() != slots.size()) {
                    menu = contentMenu;
                }
                for (int i = 0; i < slots.size(); i++) {
                    Slot menuSlot = menu.getSlot(i);
                    if (menuSlot != null) {
                        menuSlot.set(slots.get(i));
                        stackAnswered(menuSlot, stacksUsed);
                        confirmHotbarSlot(menuSlot);
                    }
                }
                setClientCarried(items.carriedItem());
                if (serverContainerType == MenuType.MERCHANT && slots.size() <= 2) {
                    PredictedMerchantInventory.mirrorTrade(menu, merchantOffers, selectedMerchantOffer);
                }
            });
        }
    }

    @CultPacketHandler
    public void onSetPlayerInventory(
            PacketSendEvent<InventoryPackets.PlayerInventory> event,
            CultPlayer player,
            InventoryPackets.PlayerInventory packet) {
        int storageSlot = directPlayerInventorySlotToStorageSlot(packet.slot());
        if (storageSlot != -1) {
            serverView.playerSlot(storageSlot, packet.item());
            player.itemUseBurst.serverSlotSent(storageSlot, packet.item(), event);
            int stacksUsed = player.blockActionReconciler.stacksUsed();
            deferServerInventoryTask(event, () -> {
                inventory.getInventoryStorage().setItem(storageSlot, packet.item());
                player.blockActionReconciler.stackAnswered(storageSlot, stacksUsed);
                player.attackStrength.confirmHotbarSlot(storageSlot - Inventory.HOTBAR_OFFSET);
            });
        }
    }

    @CultPacketHandler
    public void onSetCursorItem(
            PacketSendEvent<InventoryPackets.Cursor> event, CultPlayer player, InventoryPackets.Cursor packet) {
        serverView.carried(packet.item());
        deferServerInventoryTask(event, () -> setClientCarried(packet.item()));
    }

    @CultPacketHandler
    public void onSetHeldSlot(
            PacketSendEvent<ClientboundSetHeldSlot> event, CultPlayer player, ClientboundSetHeldSlot packet) {
        int slot = packet.slot();
        if (slot >= 0 && slot <= 8) {
            deferClientboundInventoryTask(event, () -> {
                inventory.selected = slot;
                // A clientbound selected-slot packet changes the client's inventory.
                // It does not prove the server has stopped its outstanding use.
                player.packetStateData.lastSlotSelected = slot;
                int carried = player.checkManager.getListener(BadPacketsA.class).carriedIndex();
                player.packetStateData.heldSlotEcho = slot != carried ? slot : -1;
                player.packetStateData.heldSlotSetWithScreenOpen = player.openWindow.mustBeOpen();
                player.compensatedEntities.vehicles.onServerHandChange();
            });
        }
    }

    /**
     * MultiPlayerGameMode#tick, ahead of what the client tick sends, sends a slot the server set unless it is the last
     * one sent: a tick without it shows that MouseHandler#onScroll, before that tick, went back to that one.
     */
    public void settleHeldSlotEcho() {
        PacketStateData state = player.packetStateData;
        if (state.heldSlotEcho < 0 || state.carriedItemClaimedThisClientTick || player.isBedrockMovement()) return;
        state.heldSlotEcho = -1;
        int carried = player.checkManager.getListener(BadPacketsA.class).carriedIndex();
        if (carried < 0 || carried > 8) return;
        inventory.selected = carried;
        state.lastSlotSelected = carried;
        player.compensatedEntities.vehicles.onServerHandChange();
    }

    @CultPacketHandler
    public void onContainerSetSlot(
            PacketSendEvent<InventoryPackets.Slot> event, CultPlayer player, InventoryPackets.Slot slotData) {
        if (slotData.windowId() == 0) {
            serverView.playerStateId(slotData.stateId());
            observeSentServerSlot(event, false, slotData.slot(), inventory.getSlot(slotData.slot()), slotData.item());
        } else if (slotData.windowId() == observedWindowId) {
            serverView.containerStateId(slotData.stateId());
            observeSentServerSlot(event, true, slotData.slot(), observedMenu.getSlot(slotData.slot()), slotData.item());
        }
        int stacksUsed = player.blockActionReconciler.stacksUsed();
        Runnable task = () -> {
            if (!isApplicableContainerMirror(slotData.windowId())) {
                return;
            }
            if (slotData.windowId() == 0) {
                stateID = slotData.stateId();
            }
            if (slotData.windowId() == 0) {
                // This packet can only be used to edit the hotbar and offhand of the player's inventory if
                // window ID is set to 0 (slots 36 through 45) if the player is in creative, with their inventory open,
                // and not in their survival inventory tab. Otherwise, when window ID is 0, it can edit any slot in the
                // player's inventory.
                if (slotData.slot() >= 0 && slotData.slot() <= 45) {
                    Slot slot = inventory.getSlot(slotData.slot());
                    slot.set(slotData.item());
                    stackAnswered(slot, stacksUsed);
                    confirmHotbarSlot(slot);
                }
            } else if (slotData.windowId() == openWindowID) { // Opened inventory (if not valid, client crashes)
                Slot s = menu.getSlot(slotData.slot());
                if (s != null) {
                    s.set(slotData.item());
                    stackAnswered(s, stacksUsed);
                    confirmHotbarSlot(s);
                    if (serverContainerType == MenuType.MERCHANT && (slotData.slot() == 0 || slotData.slot() == 1)) {
                        PredictedMerchantInventory.mirrorTrade(menu, merchantOffers, selectedMerchantOffer);
                    }
                } else {
                    LogUtil.error(player.getName() + " tried to set slot " + slotData.slot() + " in window "
                            + openWindowID + " | type=" + serverContainerType);
                }
            }
        };

        deferServerInventoryTask(event, task);
    }

    private boolean isApplicableContainerMirror(int windowId) {
        return isApplicableContainerMirror(openWindowID, windowId);
    }

    private void confirmHotbarSlot(Slot slot) {
        if (slot.isBackedBy(inventory.getInventoryStorage())) {
            player.attackStrength.confirmHotbarSlot(slot.getContainerSlot() - Inventory.HOTBAR_OFFSET);
        }
    }

    static boolean isApplicableContainerMirror(int openWindowId, int windowId) {
        return windowId == 0 || windowId == openWindowId;
    }
}
