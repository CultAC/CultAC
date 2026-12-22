package ac.cult.cultac.network.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import org.junit.jupiter.api.Test;

/** A 1.21.11 container click's HashedStack claims name the component types of each claimed stack's patch. */
class ClickClaimComponentTypesTest {
    private static final ProtocolVersion VERSION = ProtocolVersion.V1_21_11;
    // 01a29725 seq 7125, after its packet ID: PICKUP on slot 13 claims a plain golden_apple x4 there and a golden_apple
    // x2 with seven added components on the cursor.
    private static final String PICKUP_SWAP = "00cd0c000d000001000d01da0704000001da070207"
            + "18823e536917bb1858e20662642c7a44da9f343509ebfc436a1a907f484d0a0a4f5c2f00";
    // PICKUP on slot 13 that changes no slot, up to the cursor's golden_apple x2 claim.
    private static final String CURSOR_CLAIM = "00cd0c000d00000001da0702";

    @Test
    void aClaimWithoutComponentsMatchesOnlyAStackWithoutAPatch() {
        var click = RecordedInventoryValues.click(VERSION, PICKUP_SWAP);
        assertEquals("minecraft:golden_apple", click.changedSlots().get(13).itemKey());
        assertEquals(4, click.changedSlots().get(13).count());

        assertTrue(click.matches().test(13, apple()));
        assertFalse(click.matches().test(13, withCooldown()));
        assertFalse(click.matches().test(13, withoutFood()));
    }

    @Test
    void aClaimWithComponentsDoesNotMatchAStackWithoutThem() {
        var click = RecordedInventoryValues.click(VERSION, PICKUP_SWAP);
        assertEquals(2, click.carriedItem().count());
        assertFalse(click.matches().test(InventoryClick.CARRIED, apple()));
    }

    @Test
    void aClaimWithARemovedTypeMatchesOnlyAStackThatRemovedIt() {
        var click = RecordedInventoryValues.click(VERSION, CURSOR_CLAIM + "00" + "01" + "17"); // removes food
        assertTrue(click.matches().test(InventoryClick.CARRIED, withoutFood()));
        assertFalse(click.matches().test(InventoryClick.CARRIED, apple()));
        assertFalse(click.matches().test(InventoryClick.CARRIED, withCooldown()));
    }

    @Test
    void anUnknownComponentTypeIsAMalformedClick() {
        String unknownType = "ffff03"; // 65535
        assertThrows(
                MalformedPacketException.class,
                () -> RecordedInventoryValues.click(VERSION, CURSOR_CLAIM + "01" + unknownType + "00000000" + "00"));
        assertThrows(
                MalformedPacketException.class,
                () -> RecordedInventoryValues.click(VERSION, CURSOR_CLAIM + "00" + "01" + unknownType));
    }

    private static SimItemStack apple() {
        return ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
    }

    private static SimItemStack withCooldown() {
        var stack = apple();
        stack.setComponent(
                "minecraft:use_cooldown", CanonicalSnbt.parse("{seconds:10.0f,cooldown_group:'example:head'}"));
        return stack;
    }

    private static SimItemStack withoutFood() {
        var stack = apple();
        stack.removeComponent("minecraft:food");
        return stack;
    }
}
