package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A server-opened screen keeps the client's item use running: Minecraft#tick runs handleKeybinds, which releases it,
 * only without a screen. A stack thrown out of the menu swings the main hand before its container_click.
 */
class MultiActionsEContainerDropTest {
    enum Client {
        V1_21_11,
        V26_2;

        JavaTickFixture fixture() throws Exception {
            return this == V1_21_11
                    ? JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)
                    : JavaTickFixture.olderHost(ProtocolVersion.V26_2, ClientVersion.V_26_2);
        }
    }

    private static final Vec3 STANDING = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final int CHEST = 7;
    private static final int OUTSIDE = -999;

    @ParameterizedTest
    @EnumSource(Client.class)
    void theSwingOfAStackThrownOutOfAChestIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            swing(f, check);
            click(f, check, 0, WindowClickType.THROW);
            swing(f, check);
            click(f, check, 1, WindowClickType.THROW);
            tickEnd(f, check);
            assertEquals(0, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theSwingOfTheCursorStackDroppedOutsideIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, stone());
            swing(f, check);
            click(f, check, OUTSIDE, WindowClickType.PICKUP);
            tickEnd(f, check);
            assertEquals(0, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingWithoutAClickIsFlaggedInItsTick(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            swing(f, check);
            tickEnd(f, check);
            assertEquals(1, check.violations);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aClickThatDropsNothingLeavesItsSwingFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            swing(f, check);
            click(f, check, 5, WindowClickType.THROW);
            assertEquals(1, check.violations);
            swing(f, check);
            click(f, check, OUTSIDE, WindowClickType.PICKUP);
            assertEquals(2, check.violations);
            swing(f, check);
            click(f, check, 0, WindowClickType.PICKUP);
            assertEquals(3, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondSwingBeforeTheClickIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            swing(f, check);
            swing(f, check);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void anAttackSwingBeforeAThrowIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            attack(f, check);
            swing(f, check);
            assertEquals(1, check.violations);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theSwingOfAStackThrownOutOfTheOwnInventoryIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eat(f);
            f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET + 3, stone());
            swing(f, check);
            click(f, check, 0, Inventory.HOTBAR_OFFSET + 3, WindowClickType.THROW);
            tickEnd(f, check);
            assertEquals(0, check.violations);
            swing(f, check);
            click(f, check, 0, Inventory.HOTBAR_OFFSET + 3, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    /** From 26.3 a client sends no swing for a stack it drops. */
    @Test
    void aSwingBeforeAThrowOfANewerClientIsFlagged() throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            swing(f, check);
            assertEquals(1, check.violations);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    /** InventoryMenu#quickMoveStack drops from the result slot what the inventory does not take. */
    @Test
    void theSwingOfACraftingResultThatDoesNotFitIsNotFlagged() throws Exception {
        try (var f = Client.V1_21_11.fixture()) {
            var check = eat(f);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            for (int slot = Inventory.ITEMS_START; slot < Inventory.ITEMS_END; slot++) storage.setItem(slot, stone());
            storage.setItem(Inventory.HOTBAR_OFFSET, ItemUtil.of(ItemTypes.FIRE_CHARGE, 63));
            f.player.getInventory().menu.getSlots().get(0).set(ItemUtil.of(ItemTypes.FIRE_CHARGE, 3));

            swing(f, check);
            Map<Integer, SimItemStack> claims = Map.of(
                    0, ItemUtil.of(ItemTypes.FIRE_CHARGE, 2), 36, ItemUtil.of(ItemTypes.FIRE_CHARGE, 64));
            var click = new InventoryClick(0, 0, 0, 0, WindowClickType.QUICK_MOVE, claims, SimItemStack.EMPTY);
            click(f, check, click);
            tickEnd(f, check);
            assertEquals(0, check.violations);
        }
    }

    /** AbstractContainerMenu#doClick only ends a drag for a click of another type. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingBeforeAClickThatOnlyEndsADragIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = eatWithOpenChest(f, stone());
            click(f, check, OUTSIDE, WindowClickType.QUICK_CRAFT);
            swing(f, check);
            click(f, check, OUTSIDE, WindowClickType.PICKUP);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = PlayerAction.class,
            names = {"STAB", "START_DESTROY_BLOCK"})
    void theSwingOfAStabOrADigBeforeAThrowIsFlagged(PlayerAction action) throws Exception {
        try (var f = Client.V1_21_11.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            var packet = new ServerboundPlayerAction(action, new BlockPos(0, 0, 0), Direction.DOWN, 0);
            check.onPlayerAction(f.event(ServerboundPackets.PLAYER_ACTION, packet), f.player, packet);
            swing(f, check);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    @Test
    void theSwingOfAUseOnABlockBeforeAThrowIsFlagged() throws Exception {
        try (var f = Client.V1_21_11.fixture()) {
            var check = eatWithOpenChest(f, SimItemStack.EMPTY);
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, new BlockPos(0, 0, 0), Direction.UP, new Vec3d(0.5, 1, 0.5), false, false, 0);
            check.onUseItemOn(f.event(ServerboundPackets.USE_ITEM_ON, packet), f.player, packet);
            swing(f, check);
            click(f, check, 0, WindowClickType.THROW);
            assertEquals(1, check.violations);
        }
    }

    /** A client that eats from its off hand while the server opens a chest holding two stacks. */
    private static MultiActionsE eatWithOpenChest(JavaTickFixture f, SimItemStack cursor) {
        var check = eat(f);
        openChest(f, cursor);
        assertTrue(f.player.isClientUsingItem());
        return check;
    }

    private static MultiActionsE eat(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        f.place(STANDING, Vec3.ZERO);
        var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, food);
        f.useItem(Hand.OFF_HAND, f.player.xRot, f.player.yRot);
        f.tick(STANDING, true);
        assertTrue(f.player.isClientUsingItem());
        return f.player.checkManager.getCheck(MultiActionsE.class);
    }

    private static void openChest(JavaTickFixture f, SimItemStack cursor) {
        var open = new ClientboundOpenScreen(CHEST, "minecraft:generic_9x3");
        var openEvent = new PacketSendEvent<>(
                f.player.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, open, false);
        f.player.getInventory().onOpenScreen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);
        var items = new ArrayList<>(Collections.nCopies(63, SimItemStack.EMPTY));
        items.set(0, stone());
        items.set(1, stone());
        var content = new InventoryPackets.Content(CHEST, 1, items, cursor);
        var contentEvent = new PacketSendEvent<>(
                f.player.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static SimItemStack stone() {
        return ItemUtil.modelItems().stack("minecraft:stone", 1);
    }

    private static void swing(JavaTickFixture f, MultiActionsE check) {
        var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
        check.onSwing(f.event(ServerboundPackets.SWING, packet), f.player, packet);
    }

    private static void tickEnd(JavaTickFixture f, MultiActionsE check) {
        var packet = ServerboundPackets.CLIENT_TICK_END.opaqueValue();
        check.onClientTickEnd(f.event(ServerboundPackets.CLIENT_TICK_END, packet), f.player, packet);
    }

    private static void click(JavaTickFixture f, MultiActionsE check, int slot, WindowClickType type) {
        click(f, check, CHEST, slot, type);
    }

    private static void click(JavaTickFixture f, MultiActionsE check, int window, int slot, WindowClickType type) {
        Map<Integer, SimItemStack> changed = slot == OUTSIDE ? Map.of() : Map.of(slot, SimItemStack.EMPTY);
        click(f, check, new InventoryClick(window, 0, slot, 0, type, changed, SimItemStack.EMPTY));
    }

    private static void click(JavaTickFixture f, MultiActionsE check, InventoryClick click) {
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        check.onContainerClick(event, f.player, click);
        f.player.getInventory().onContainerClick(event, f.player, click);
    }

    private static void attack(JavaTickFixture f, MultiActionsE check) {
        var packet = new ServerboundInteract(100, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        check.onInteractEntity(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketType<T> type(Class<T> record) {
        return (PacketType<T>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == record)
                .findFirst()
                .orElseThrow();
    }
}
