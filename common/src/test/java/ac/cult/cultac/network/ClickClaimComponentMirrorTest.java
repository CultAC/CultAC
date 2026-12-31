package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.codec.GoldenAppleWire;
import ac.cult.cultac.network.codec.InventoryWireValues;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client picks up the plain golden apples in slot 14, clicks them onto the golden apples with a use cooldown
 * in slot 13, which AbstractContainerMenu#doClick swaps because their components differ, and puts the cooldown stack
 * down in slot 14. Each click's HashedStack claims name the component types of the claimed stack's patch; the cursor
 * claim of the swap names seven.
 */
class ClickClaimComponentMirrorTest {
    private static final ProtocolVersion VERSION = ProtocolVersion.V1_21_11;
    private static final int SLOT_13 = 13;
    private static final int SLOT_14 = 14;
    private static final String HEAD = GoldenAppleWire.stack(true);
    // The same stack without custom_name and item_name, so no claim of seven types matches it.
    private static final String UNNAMED_HEAD = GoldenAppleWire.stack(false);
    private static final String PICK_UP_PLAIN =
            GoldenAppleWire.click(1, SLOT_14, GoldenAppleWire.NONE, GoldenAppleWire.plain(4));
    private static final String SWAP_ONTO_HEAD =
            GoldenAppleWire.click(1, SLOT_13, GoldenAppleWire.plain(4), GoldenAppleWire.named());
    private static final String PUT_DOWN_HEAD =
            GoldenAppleWire.click(1, SLOT_14, GoldenAppleWire.named(), GoldenAppleWire.NONE);
    // A pickup of slot 13 that empties it, with the swap's cursor claim.
    private static final String PICK_UP_HEAD =
            GoldenAppleWire.click(1, SLOT_13, GoldenAppleWire.NONE, GoldenAppleWire.named());
    // A pickup of slot 13 and a put down into slot 14, each claiming a golden_apple x2 without component types.
    private static final String PICK_UP_WITHOUT_TYPES =
            GoldenAppleWire.click(1, SLOT_13, GoldenAppleWire.NONE, GoldenAppleWire.untyped());
    private static final String PUT_DOWN_WITHOUT_TYPES =
            GoldenAppleWire.click(1, SLOT_14, GoldenAppleWire.untyped(), GoldenAppleWire.NONE);

    @Test
    void theClaimedComponentTypesKeepThePlainApplesAndTheCooldownStackApart() {
        SimItemStack head = InventoryWireValues.stack(VERSION, HEAD);
        assertTrue(InventoryWireValues.click(VERSION, SWAP_ONTO_HEAD)
                .matches()
                .test(InventoryClick.CARRIED, head));
        assertTrue(InventoryWireValues.click(VERSION, PUT_DOWN_HEAD).matches().test(SLOT_14, head));
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, HEAD);
            click(f, PICK_UP_PLAIN);
            click(f, SWAP_ONTO_HEAD);
            var swapped = Snapshot.of(inventory);
            click(f, PUT_DOWN_HEAD);
            var after = Snapshot.of(inventory);
            String states = "swap " + swapped + ", put down " + after;

            assertPlain(swapped.slot13(), 4, states);
            assertCooldown(swapped.cursor(), 2, states);
            assertPlain(after.slot13(), 4, states);
            assertCooldown(after.slot14(), 2, states);
            assertTrue(after.cursor().isEmpty(), states);
        }
    }

    @Test
    void anUnmatchedStackKeepsThePlainApplesOutOfTheCooldownStack() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, UNNAMED_HEAD);
            click(f, PICK_UP_PLAIN);
            click(f, SWAP_ONTO_HEAD);
            var swapped = Snapshot.of(inventory);
            click(f, PUT_DOWN_HEAD);
            var putDown = Snapshot.of(inventory);
            String states = "swap " + swapped + ", put down " + putDown;

            assertPlain(swapped.slot13(), 4, states);
            assertPlain(putDown.slot13(), 4, states);
        }
    }

    @Test
    void aCursorClaimNoStackMatchesByTypeTakesTheItemAndCountPick() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, UNNAMED_HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            storage.setItem(SLOT_14, SimItemStack.EMPTY);
            InventoryClick pickUp = InventoryWireValues.click(VERSION, PICK_UP_HEAD);
            assertFalse(pickUp.matches().test(InventoryClick.CARRIED, storage.getItem(SLOT_13)));
            click(f, PICK_UP_HEAD);
            var after = Snapshot.of(inventory);

            assertCooldown(after.cursor(), 2, after.toString());
            assertTrue(after.slot13().isEmpty(), after.toString());
        }
    }

    @Test
    void aSlotClaimNoStackMatchesByTypeTakesTheItemAndCountPick() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, UNNAMED_HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            storage.setItem(SLOT_14, SimItemStack.EMPTY);
            inventory.menu.setCarried(storage.getItem(SLOT_13).copy());
            storage.setItem(SLOT_13, SimItemStack.EMPTY);
            InventoryClick putDown = InventoryWireValues.click(VERSION, PUT_DOWN_HEAD);
            assertFalse(putDown.matches().test(SLOT_14, inventory.menu.getCarried()));
            click(f, PUT_DOWN_HEAD);
            var after = Snapshot.of(inventory);

            assertCooldown(after.slot14(), 2, after.toString());
            assertTrue(after.cursor().isEmpty(), after.toString());
        }
    }

    @Test
    void aCursorClaimWithoutTypesKeepsTheComponentsOfTheOnlyHeldStack() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            storage.setItem(SLOT_14, SimItemStack.EMPTY);
            SimItemStack head = storage.getItem(SLOT_13).copy();

            click(f, PICK_UP_WITHOUT_TYPES);
            var pickedUp = Snapshot.of(inventory);
            assertTrue(ItemUtil.isSameItemSameTags(head, pickedUp.cursor()), pickedUp.toString());
            assertEquals(2, pickedUp.cursor().count(), pickedUp.toString());
            assertTrue(pickedUp.slot13().isEmpty(), pickedUp.toString());
        }
    }

    @Test
    void aSlotClaimWithoutTypesKeepsTheComponentsOfTheOnlyHeldStack() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            SimItemStack head = storage.getItem(SLOT_13).copy();
            inventory.menu.setCarried(head.copy());
            storage.setItem(SLOT_13, SimItemStack.EMPTY);
            storage.setItem(SLOT_14, SimItemStack.EMPTY);

            click(f, PUT_DOWN_WITHOUT_TYPES);
            var putDown = Snapshot.of(inventory);
            assertTrue(ItemUtil.isSameItemSameTags(head, putDown.slot14()), putDown.toString());
            assertEquals(2, putDown.slot14().count(), putDown.toString());
            assertTrue(putDown.cursor().isEmpty(), putDown.toString());
        }
    }

    /** Copies of slots 13 and 14 and the cursor after a click. */
    private record Snapshot(SimItemStack slot13, SimItemStack slot14, SimItemStack cursor) {
        static Snapshot of(CompensatedInventory inventory) {
            var storage = inventory.inventory.getInventoryStorage();
            return new Snapshot(
                    storage.getItem(SLOT_13).copy(),
                    storage.getItem(SLOT_14).copy(),
                    inventory.menu.getCarried().copy());
        }

        @Override
        public String toString() {
            return "slot 13 " + describe(slot13) + ", slot 14 " + describe(slot14) + ", cursor " + describe(cursor);
        }

        private static String describe(SimItemStack stack) {
            if (stack.isEmpty()) return "empty";
            String cooldown = stack.components().has("minecraft:use_cooldown") ? " with use_cooldown" : " plain";
            return stack.itemKey() + " x" + stack.count() + cooldown;
        }
    }

    private static CompensatedInventory start(RecordReceiveFixture f, String head) {
        when(f.connection.platform().getClientProtocol()).thenReturn(VERSION);
        CompensatedInventory inventory = f.player.getInventory();
        var storage = inventory.inventory.getInventoryStorage();
        storage.setItem(SLOT_13, InventoryWireValues.stack(VERSION, head));
        storage.setItem(SLOT_14, ItemUtil.modelItems().stack("minecraft:golden_apple", 4));
        return inventory;
    }

    private static void assertPlain(SimItemStack stack, int count, String states) {
        assertEquals("minecraft:golden_apple", stack.itemKey(), states);
        assertEquals(count, stack.count(), states);
        assertFalse(stack.components().has("minecraft:use_cooldown"), states);
    }

    private static void assertCooldown(SimItemStack stack, int count, String states) {
        assertEquals("minecraft:golden_apple", stack.itemKey(), states);
        assertEquals(count, stack.count(), states);
        assertTrue(stack.components().has("minecraft:use_cooldown"), states);
    }

    private static void click(RecordReceiveFixture f, String hex) {
        InventoryClick click = InventoryWireValues.click(VERSION, hex);
        @SuppressWarnings("unchecked")
        PacketType<InventoryClick> type =
                (PacketType<InventoryClick>) f.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
        f.player
                .getInventory()
                .onContainerClick(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, type, click), f.player, click);
    }
}
