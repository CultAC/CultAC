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

    @Test
    void swordNeedsElevenTicksSinceTheReset() {
        SimItemStack sword = item("minecraft:diamond_sword");
        // (10 + 0.5) / 12.5 = 0.84; (11 + 0.5) / 12.5 = 0.92
        assertFalse(holding(sword, 10).canBeFullStrength(SWORD_DELAY));
        assertTrue(holding(sword, 11).canBeFullStrength(SWORD_DELAY));
        assertTrue(holding(sword, 11).isFullStrength(SWORD_DELAY));
    }

    @Test
    void possibleMissResetOnlyLowersTheMinimum() {
        SimItemStack sword = item("minecraft:diamond_sword");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onPossibleReset();
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));
        assertFalse(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void aSwingInATickWithoutAnAttackMayBeAMissAtItsEnd() {
        SimItemStack sword = item("minecraft:diamond_sword");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onPossibleMiss();
        strength.onClientTickEnd();
        strength.onClientTick(sword, false);
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));
        assertFalse(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void aSwingInATickThatAttacksIsNoMiss() {
        SimItemStack sword = item("minecraft:diamond_sword");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onPossibleMiss();
        strength.onEntityAttack();
        assertTrue(strength.isFullStrength(SWORD_DELAY));
        strength.onClientTickEnd();
        strength.onClientTick(sword, false);
        assertTrue(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void aSwingBeforeATickEndTheModelDidNotSeeStillMayBeAMiss() {
        SimItemStack sword = item("minecraft:diamond_sword");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onPossibleMiss();
        strength.onClientTick(sword, false);
        assertFalse(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void claimedItemChangeMayHaveResetInThePreviousTick() {
        SimItemStack sword = item("minecraft:diamond_sword");
        SimItemStack axe = item("minecraft:diamond_axe");
        ClientAttackStrength strength = holding(sword, 20);
        // SetCarriedItem arrives at the start of the tick after a hotbar key changed the slot.
        strength.onClaimedMainHand(axe);
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));
        assertFalse(strength.isFullStrength(SWORD_DELAY));
        // Player#tick resets on the different item, here or in the previous tick.
        strength.onClientTick(axe, true);
        for (int i = 0; i < 10; i++) strength.onClientTick(axe, false);
        // At most 11 ticks (reset one tick earlier), at least 10.
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));
        assertFalse(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void hotbarKeyToTheSameItemAfterTheServerEmptiedTheSlotKeepsTheMaximum() {
        SimItemStack trident = item("minecraft:trident");
        float tridentDelay = ClientAttackStrength.delay(1.1);
        // 01a29397 seq 1598: attack; 1612: the thrown trident's slot empties; 1615: SetCarriedItem to a second trident.
        ClientAttackStrength strength = holding(trident, 15);
        strength.onClientTick(SimItemStack.EMPTY, false);
        strength.onClaimedMainHand(trident);
        strength.onClientTick(trident, true);
        for (int i = 0; i < 14; i++) strength.onClientTick(trident, false);
        // A hotbar key in seq 1614 runs before Player#tick, which then compares trident with trident: no reset.
        assertTrue(strength.canBeFullStrength(tridentDelay));
        assertFalse(strength.isFullStrength(tridentDelay));
    }

    @Test
    void hotbarKeyFromADifferentItemStillBoundsTheMaximum() {
        SimItemStack trident = item("minecraft:trident");
        float tridentDelay = ClientAttackStrength.delay(1.1);
        ClientAttackStrength strength = holding(SimItemStack.EMPTY, 20);
        strength.onClientTick(SimItemStack.EMPTY, false);
        strength.onClaimedMainHand(trident);
        strength.onClientTick(trident, true);
        // (15 + 0.5) / 18.18 = 0.85: Player#tick reset on the trident here or in the previous tick.
        for (int i = 0; i < 14; i++) strength.onClientTick(trident, false);
        assertFalse(strength.canBeFullStrength(tridentDelay));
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
    void theHitOfTheTickTheSlotReturnsInSamplesTheKeptMaximum() {
        SimItemStack sword = item("minecraft:diamond_sword");
        SimItemStack axe = item("minecraft:diamond_axe");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onOpeningSlot(axe);
        strength.onClientTick(axe, true);
        strength.onOpeningSlot(sword);
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));
    }

    @Test
    void anActionInTheSwapTickProvesTheSwap() {
        assertFalse(canBeFull(axeSentThenSword(ClientAttackStrength::onSelectedSlotSent), 5));
        // A miss resets; the swing of a held dig follows MultiPlayerGameMode#continueDestroyBlock's slot.
        assertFalse(canBeFull(axeSentThenSword(ClientAttackStrength::onPossibleMiss), 5));
    }

    @Test
    void aReturnThatDoesNotOpenTheNextTickKeepsTheReset() {
        ClientAttackStrength late = axeSentThenSword(s -> {});
        late.onSelectedSlotSent();
        assertFalse(canBeFull(late, 5));

        ClientAttackStrength held = axeSentThenSword(s -> {});
        held.onClientTick(item("minecraft:diamond_axe"), false);
        assertFalse(canBeFull(held, 5));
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
    void serverConfirmedChangeKeepsTheMaximum() {
        SimItemStack food = item("minecraft:golden_apple");
        ClientAttackStrength strength = holding(food, 20);
        // LivingEntity#completeUsingItem emptied the hand earlier; the slot update only now arrives.
        strength.onClientTick(SimItemStack.EMPTY, false);
        float fistDelay = ClientAttackStrength.delay(4.0);
        assertTrue(strength.canBeFullStrength(fistDelay));
        assertFalse(strength.isFullStrength(fistDelay));
    }

    @Test
    void sameItemWithNewComponentsDoesNotReset() {
        SimItemStack sword = item("minecraft:diamond_sword");
        ClientAttackStrength strength = holding(sword, 20);
        strength.onClientTick(sword.copyWithCount(2), false);
        assertTrue(strength.isFullStrength(SWORD_DELAY));
    }

    @Test
    void completionReplacementResetsAtPlayerTickAndSurvivesAnInterveningAttack() {
        SimItemStack food = item("minecraft:golden_apple");
        ClientAttackStrength strength = holding(food, 20);
        strength.onPossibleMainHandChange();
        // Player#attack before Player#tick samples the original ticker, even after the completion packet.
        assertTrue(strength.isFullStrength(SWORD_DELAY));
        strength.onClientTick(food, false);
        assertFalse(strength.isFullStrength(SWORD_DELAY));
        assertTrue(strength.canBeFullStrength(SWORD_DELAY));

        strength.onPossibleMainHandChange();
        strength.onReset();
        strength.onClientTick(food, false);
        float fastDelay = ClientAttackStrength.delay(20.0);
        assertFalse(strength.isFullStrength(fastDelay));
        assertTrue(strength.canBeFullStrength(fastDelay));
        strength.reset();
        strength.onClientTick(food, false);
        strength.onReset();
        strength.onClientTick(food, false);
        assertTrue(strength.isFullStrength(fastDelay));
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

    @Test
    void onlyAProvenSpinTouchResets() {
        SimItemStack sword = item("minecraft:diamond_sword");
        // Player#onAttack resets before Player#tick increments, so one tick after the touch the ticker is 1.
        ClientAttackStrength touched = holding(sword, 20);
        touched.onPossibleTouchAttack();
        touched.onClientTick(sword, false);
        assertTrue(touched.isFullStrength(SWORD_DELAY));
        touched.settleTouchAttack(true);
        assertFalse(touched.canBeFullStrength(SWORD_DELAY));
        for (int i = 0; i < 9; i++) touched.onClientTick(sword, false);
        assertFalse(touched.canBeFullStrength(SWORD_DELAY));
        touched.onClientTick(sword, false);
        assertTrue(touched.isFullStrength(SWORD_DELAY));

        ClientAttackStrength untouched = holding(sword, 20);
        untouched.onPossibleTouchAttack();
        untouched.onClientTick(sword, false);
        untouched.settleTouchAttack(false);
        assertTrue(untouched.isFullStrength(SWORD_DELAY));
    }
}
