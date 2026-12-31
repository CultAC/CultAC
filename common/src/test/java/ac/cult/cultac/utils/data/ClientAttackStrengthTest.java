package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.utils.inventory.ItemUtil;
import com.google.gson.JsonPrimitive;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ClientAttackStrengthTest {
    // Diamond sword: 4.0 base attack speed with a -2.4 mainhand modifier.
    private static final float SWORD_DELAY = ClientAttackStrength.delay(4.0 + -2.4000000953674316);

    private static SimItemStack item(String key) {
        return ItemUtil.modelItems().stack(key, 1);
    }

    private static ClientAttackStrength holding(SimItemStack mainHand, int ticks) {
        ClientAttackStrength strength = new ClientAttackStrength();
        strength.onClientTick(mainHand, false);
        strength.onReset();
        for (int i = 0; i < ticks; i++) strength.onClientTick(mainHand, false);
        return strength;
    }

    /** The wheel selects the axe between two ticks, and the number key of the first one the sword again. */
    private static ClientAttackStrength axeSentThenSword(Consumer<ClientAttackStrength> inTheSwapTick) {
        SimItemStack axe = item("minecraft:diamond_axe");
        ClientAttackStrength strength = holding(item("minecraft:diamond_sword"), 5);
        strength.onOpeningSlot(axe);
        inTheSwapTick.accept(strength);
        strength.onClientTickEnd();
        strength.onClientTick(axe, true);
        return strength;
    }

    /** The sword's slot opens the tick; the hit falls {@code ticks} client ticks later. */
    private static boolean canBeFull(ClientAttackStrength strength, int ticks) {
        SimItemStack sword = item("minecraft:diamond_sword");
        strength.onOpeningSlot(sword);
        for (int i = 0; i < ticks; i++) strength.onClientTick(sword, i == 0);
        assertFalse(strength.isFullStrength(SWORD_DELAY));
        return strength.canBeFullStrength(SWORD_DELAY);
    }

    @Test
    void aSwapPlayerTickNeverSeesKeepsTheMaximum() {
        // Five ticks, the swap tick, then five more: (11 + 0.5) / 12.5 = 0.92.
        assertTrue(canBeFull(axeSentThenSword(s -> {}), 5));
        assertFalse(canBeFull(axeSentThenSword(s -> {}), 4));
        // LocalPlayer#drop swings before the slot of the number key is sent.
        assertTrue(canBeFull(
                axeSentThenSword(s -> {
                    s.onDrop();
                    s.onPossibleMiss();
                }),
                5));
    }

    @Test
    void anActionInTheSwapTickProvesTheSwap() {
        assertFalse(canBeFull(axeSentThenSword(ClientAttackStrength::onSelectedSlotSent), 5));
        // A miss resets; the swing of a held dig follows MultiPlayerGameMode#continueDestroyBlock's slot.
        assertFalse(canBeFull(axeSentThenSword(ClientAttackStrength::onPossibleMiss), 5));
    }

    @Test
    void aReturnToAnotherItemKeepsTheReset() {
        SimItemStack mace = item("minecraft:mace");
        ClientAttackStrength strength = axeSentThenSword(s -> {});
        strength.onOpeningSlot(mace);
        for (int i = 0; i < 5; i++) strength.onClientTick(mace, i == 0);
        assertFalse(strength.canBeFullStrength(SWORD_DELAY));
    }

    @Test
    void completionOnlyChangesItemForTheLastConsumableWithADifferentRemainder() {
        SimItemStack apple = item("minecraft:golden_apple");
        SimItemStack honey = item("minecraft:honey_bottle");
        assertTrue(ClientAttackStrength.changesItemOnUseCompletion(apple, false));
        assertTrue(ClientAttackStrength.changesItemOnUseCompletion(honey, false));
        assertFalse(ClientAttackStrength.changesItemOnUseCompletion(apple.copyWithCount(2), false));
        assertFalse(ClientAttackStrength.changesItemOnUseCompletion(honey, true));
        assertFalse(ClientAttackStrength.changesItemOnUseCompletion(item("minecraft:bow"), false));
        assertFalse(ClientAttackStrength.changesItemOnUseCompletion(SimItemStack.EMPTY, false));
        honey.components(
                honey.components().with("minecraft:use_remainder", new JsonPrimitive("minecraft:honey_bottle")));
        assertFalse(ClientAttackStrength.changesItemOnUseCompletion(honey, false));
    }
}
