package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.ItemUtil;
import com.google.gson.JsonParser;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A client that sends use_item before it has handled entity event 9 of the use it holds starts the next use on its own.
 * A restarted consumable may slow its travel until its use duration has passed; any other restarted use until the
 * client has handled the server's answer to that use_item.
 */
class ClientItemUseRestartTest {
    private static final int SEQUENCE = 7;
    private static final ClientVersion VERSION = ClientVersion.V_1_21_11;

    @Test
    void anItemWithoutAUseDurationStartsNoRestart() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.completionSent();
        state.restarted(Hand.MAIN_HAND, ItemUtil.modelItems().stack("minecraft:stone", 1), SEQUENCE, 0);
        state.restarted(Hand.MAIN_HAND, SimItemStack.EMPTY, SEQUENCE, 0);
        state.release();
        state.completionHandled();
        assertEquals(1.0F, prepare(state, food).slowestMultiplier());
    }

    /** Item#getUseDuration reads the consumable component of the stack, not a fixed count. */
    @Test
    void aRestartedConsumableUsesItsOwnComponentsDuration() {
        var quick = food();
        quick.setComponent("minecraft:consumable", CanonicalSnbt.parse("{consume_seconds:0.5f}"));
        assertEquals(10, ClientItemUseState.duration(quick));
        var state = restartedAndCompleted(quick, 0);
        assertEquals(0.2F, prepare(state, quick, 8).slowestMultiplier());
        assertEquals(1.0F, prepare(state, quick, 9).slowestMultiplier());
    }

    /** A trident's own use duration precedes its consumable component, so its restart is held until a release. */
    @Test
    void aTridentWithAConsumableComponentRestartsAsAUseHeldUntilARelease() {
        var trident = ItemUtil.modelItems().stack("minecraft:trident", 1);
        trident.setComponent("minecraft:consumable", CanonicalSnbt.parse("{consume_seconds:0.5f}"));
        var state = restartedAndCompleted(trident);
        assertEquals(0.2F, prepare(state, trident, 0).slowestMultiplier());
        state.serverAnswered(SEQUENCE);
        assertEquals(1.0F, prepare(state, trident, 1).slowestMultiplier());
    }

    /** One entry per hand and item; the latest use_item replaces it and starts its timer again. */
    @Test
    void manyUseItemsDuringOneCompletionKeepOneRestartPerHandAndItem() {
        var food = food();
        var state = new ClientItemUseState();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.completionSent();
        int last = 1000;
        for (int sequence = 1; sequence <= last; sequence++) {
            int tick = sequence == last ? 5 : 0;
            state.restarted(Hand.OFF_HAND, food, sequence, tick);
            state.restarted(Hand.MAIN_HAND, food, sequence, tick);
        }
        assertEquals(2, state.openRestarts());
        state.release();
        state.completionHandled();
        state.serverAnswered(last);
        assertEquals(2, state.openRestarts());
        assertEquals(0.2F, prepare(state, food, 35).slowestMultiplier());
        assertEquals(1.0F, prepare(state, food, 36).slowestMultiplier());
        assertEquals(0, state.openRestarts());
    }

    @Test
    void aReleaseEndsARestartedUseHeldUntilARelease() {
        var bow = bow();
        var state = restartedAndCompleted(bow);
        state.clientReleased();
        assertEquals(1.0F, prepare(state, bow).slowestMultiplier());
    }

    /** UseEffects#canSprint lets the client start sprinting while it uses the item. */
    @Test
    void aSprintStartKeepsTheRestartOfAnItemThatAllowsSprinting() {
        var food = food();
        food.components(food.components()
                .with(
                        "minecraft:use_effects",
                        JsonParser.parseString("{\"can_sprint\":true,\"speed_multiplier\":0.5}")));
        var state = restartedAndCompleted(food);
        state.startedSprinting(VERSION);
        assertEquals(0.5F, prepare(state, food).slowestMultiplier());
    }

    private static ClientItemUseState restartedAndCompleted(SimItemStack restartedStack) {
        return restartedAndCompleted(restartedStack, 0);
    }

    /**
     * A held offhand food use whose completion is in flight, restarted with {@code restartedStack}, then the completion
     * handled.
     */
    private static ClientItemUseState restartedAndCompleted(SimItemStack restartedStack, int tick) {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.completionSent();
        assertTrue(state.restartsBeforeCompletion());
        state.restarted(Hand.OFF_HAND, restartedStack, SEQUENCE, tick);
        state.release();
        state.completionHandled();
        assertFalse(state.restartsBeforeCompletion());
        return state;
    }

    private static ClientItemUseState.Snapshot prepare(ClientItemUseState state, SimItemStack off) {
        return prepare(state, off, 0);
    }

    private static ClientItemUseState.Snapshot prepare(ClientItemUseState state, SimItemStack off, int tick) {
        return state.prepare(tick, 3, VERSION, SimItemStack.EMPTY, off, hotbar());
    }

    private static SimItemStack food() {
        return ItemUtil.modelItems().stack("minecraft:golden_apple", 2);
    }

    /** No consumable component: LivingEntity holds its use until a release. */
    private static SimItemStack bow() {
        return ItemUtil.modelItems().stack("minecraft:bow", 1);
    }

    private static List<SimItemStack> hotbar() {
        return hotbar(SimItemStack.EMPTY);
    }

    private static List<SimItemStack> hotbar(SimItemStack stack) {
        return Collections.nCopies(9, stack);
    }
}
