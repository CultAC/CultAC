package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.codec.RecordedInventoryValues;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import org.junit.jupiter.api.Test;

/**
 * 01a29725 seq 7120-7131 on a 1.21.11 client: it picks up the plain golden apples in slot 14, clicks them onto the
 * golden apples with a use cooldown in slot 13, which AbstractContainerMenu#doClick swaps because their components
 * differ, and puts the cooldown stack down in slot 14. Each click's HashedStack claims name the component types of
 * the claimed stack's patch; the cursor claim at 7125 names seven.
 */
class ClickClaimComponentMirrorTest {
    private static final ProtocolVersion VERSION = ProtocolVersion.V1_21_11;
    private static final int SLOT_13 = 13;
    private static final int SLOT_14 = 14;
    // The cooldown stack's container_set_slot item as 01a29725 recorded it at seq 6200: profile, use_cooldown,
    // consumable, item_model and food. Its profile carries no texture property and its cooldown group a neutral
    // namespace; both keep their component types.
    private static final String RECORDED_HEAD = "02da07050044" + "0000000000000000"
            + "1a412000000115" + "6578616d706c656e733a676f6c64656e5f68656164"
            + "183f800000019c05010100021500e01201010100090264010101003f800000"
            + "0a156d696e6563726166743a706c617965725f68656164" + "17063fcccccd01";
    // The same kind of stack, x2, as a game server sent it to an unmodified 1.21.11 client in container_set_slot: the
    // recorded five components plus custom_name and item_name, which a diag bundle leaves out of the stacks it records.
    private static final String CAPTURED_HEAD = "02da0707000a156d696e6563726166743a706c617965725f68656164183f4ccccd019c0501001a412000"
            + "0001136578616d706c653a676f6c64656e5f686561644400000100000001000000020000000300000004"
            + "000000000017063f800000010608000954657374204865616409080009546573742048656164";
    // That client's container_click frames for the same three clicks.
    private static final String CAPTURED_PICK_UP_PLAIN = "0046000e000001000e0001da07040000";
    private static final String CAPTURED_SWAP_ONTO_HEAD = "0046000d000001000d01da0704000001da07020709ef899487443b3138b11886be5d4606ef8994871a4e"
            + "1102b40a0a4f5c2f17826d667100";
    private static final String CAPTURED_PUT_DOWN_HEAD = "0046000e000001000e01da07020709ef899487443b3138b11886be5d4606ef8994871a4e1102b40a0a4f"
            + "5c2f17826d66710000";
    // The serverbound container_click frames after their packet ID.
    private static final String PICK_UP_PLAIN_7120 = "00cd0c000e000001000e0001da07040000";
    private static final String SWAP_ONTO_HEAD_7125 = "00cd0c000d000001000d01da0704000001da0702"
            + "0718823e536917bb1858e20662642c7a44da9f343509ebfc436a1a907f484d0a0a4f5c2f00";
    private static final String PUT_DOWN_HEAD_7131 = "00cd0c000e000001000e01da0702"
            + "0718823e536917bb1858e20662642c7a44da9f343509ebfc436a1a907f484d0a0a4f5c2f0000";
    // A pickup of slot 13 that empties it, with 7125's cursor claim.
    private static final String PICK_UP_HEAD =
            "00cd0c000d000001000d00" + SWAP_ONTO_HEAD_7125.substring(SWAP_ONTO_HEAD_7125.indexOf("01da0702"));
    // A pickup of slot 13 and a put down into slot 14, each claiming a golden_apple x2 without component types.
    private static final String PICK_UP_WITHOUT_TYPES = "00cd0c000d000001000d0001da07020000";
    private static final String PUT_DOWN_WITHOUT_TYPES = "00cd0c000e000001000e01da0702000000";

    @Test
    void theCapturedClicksKeepThePlainApplesAndTheCooldownStackApart() {
        assertCooldownStackMovesToSlot14(CAPTURED_PICK_UP_PLAIN, CAPTURED_SWAP_ONTO_HEAD, CAPTURED_PUT_DOWN_HEAD);
    }

    @Test
    void theRecordedClicksNameTheCapturedStacksComponentTypes() {
        assertCooldownStackMovesToSlot14(PICK_UP_PLAIN_7120, SWAP_ONTO_HEAD_7125, PUT_DOWN_HEAD_7131);
    }

    private static void assertCooldownStackMovesToSlot14(String pickUp, String swap, String putDown) {
        SimItemStack head = RecordedInventoryValues.stack(VERSION, CAPTURED_HEAD);
        assertTrue(RecordedInventoryValues.click(VERSION, swap).matches().test(InventoryClick.CARRIED, head));
        assertTrue(RecordedInventoryValues.click(VERSION, putDown).matches().test(SLOT_14, head));
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, CAPTURED_HEAD);
            click(f, pickUp);
            click(f, swap);
            var swapped = Snapshot.of(inventory);
            click(f, putDown);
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
    void theRecordedStacksKeepThePlainApplesOutOfTheCooldownStack() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, RECORDED_HEAD);
            click(f, PICK_UP_PLAIN_7120);
            click(f, SWAP_ONTO_HEAD_7125);
            var swapped = Snapshot.of(inventory);
            click(f, PUT_DOWN_HEAD_7131);
            var putDown = Snapshot.of(inventory);
            String states = "7125 " + swapped + ", 7131 " + putDown;

            assertPlain(swapped.slot13(), 4, states);
            assertPlain(putDown.slot13(), 4, states);
        }
    }

    @Test
    void aCursorClaimNoStackMatchesByTypeTakesTheItemAndCountPick() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, RECORDED_HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            storage.setItem(SLOT_14, SimItemStack.EMPTY);
            InventoryClick pickUp = RecordedInventoryValues.click(VERSION, PICK_UP_HEAD);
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
            CompensatedInventory inventory = start(f, RECORDED_HEAD);
            var storage = inventory.inventory.getInventoryStorage();
            storage.setItem(SLOT_14, SimItemStack.EMPTY);
            inventory.menu.setCarried(storage.getItem(SLOT_13).copy());
            storage.setItem(SLOT_13, SimItemStack.EMPTY);
            InventoryClick putDown = RecordedInventoryValues.click(VERSION, PUT_DOWN_HEAD_7131);
            assertFalse(putDown.matches().test(SLOT_14, inventory.menu.getCarried()));
            click(f, PUT_DOWN_HEAD_7131);
            var after = Snapshot.of(inventory);

            assertCooldown(after.slot14(), 2, after.toString());
            assertTrue(after.cursor().isEmpty(), after.toString());
        }
    }

    @Test
    void aCursorClaimWithoutTypesKeepsTheComponentsOfTheOnlyHeldStack() {
        try (var f = new RecordReceiveFixture(VERSION)) {
            CompensatedInventory inventory = start(f, CAPTURED_HEAD);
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
            CompensatedInventory inventory = start(f, CAPTURED_HEAD);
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
        storage.setItem(SLOT_13, RecordedInventoryValues.stack(VERSION, head));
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
        InventoryClick click = RecordedInventoryValues.click(VERSION, hex);
        @SuppressWarnings("unchecked")
        PacketType<InventoryClick> type =
                (PacketType<InventoryClick>) f.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
        f.player
                .getInventory()
                .onContainerClick(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, type, click), f.player, click);
    }
}
