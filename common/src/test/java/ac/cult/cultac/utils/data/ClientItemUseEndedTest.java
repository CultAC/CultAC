package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.ItemUtil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The multiplier of a use this state held, kept for the client ticks after its end. */
class ClientItemUseEndedTest {
    private static final int MEAL_TICKS = 32;
    private static final ClientVersion MODERN = ClientVersion.V_1_21_11;

    @Test
    void anEndedUseKeepsItsMultiplierForItsWindow() {
        var food = food();
        var state = using(food);
        state.completed();
        for (int tick = 1; tick <= 11; tick++) assertEquals(0.2F, ended(state, tick, food), "tick " + tick);
        assertEquals(1.0F, ended(state, 12, food));
        assertEquals(1.0F, ended(state, 13, food));
    }

    @Test
    void aMealReleasedEarlyKeepsItsMultiplierForTheRestOfItsTimer() {
        var food = food();
        var state = using(food);
        state.release();
        int last = 0;
        for (int tick = 1; tick <= 2 * MEAL_TICKS; tick++) {
            if (ended(state, tick, food) == 0.2F) last = tick;
        }
        assertEquals(MEAL_TICKS, last, 1);
    }

    /** The hotbar's other stacks leave open whether the client still holds the use. */
    @Test
    void aUseTheClientOnlyMayHoldKeepsItsMultiplierAfterItsEnd() {
        var food = food();
        var state = new ClientItemUseState();
        state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), false);
        var hotbar = new ArrayList<>(hotbar());
        hotbar.set(0, food);
        state.prepare(0, 1, MODERN, food, SimItemStack.EMPTY, hotbar);
        state.release();
        assertEquals(0.2F, ended(state, 1, SimItemStack.EMPTY));
    }

    @Test
    void theTicksCountFromTheFirstTickAfterTheEnd() {
        var food = food();
        var state = using(food);
        state.completed();
        assertEquals(1.0F, state.prepare(0, 1, MODERN, SimItemStack.EMPTY, food, hotbar()).endedMultiplier());
        assertEquals(0.2F, ended(state, 40, food));
        assertEquals(0.2F, ended(state, 50, food));
        assertEquals(1.0F, ended(state, 51, food));
    }

    @Test
    void anObligationAloneIsAHeldUse() {
        var food = food();
        var state = new ClientItemUseState();
        state.serverFlags(true, Hand.OFF_HAND, SimItemStack.EMPTY, food, hotbar());
        state.prepare(0, 1, MODERN, SimItemStack.EMPTY, SimItemStack.EMPTY, hotbar());
        state.release();
        assertEquals(0.2F, ended(state, 1, food));
    }

    @Test
    void aUseStoppedByASlotChangeKeepsItsMultiplierPastTheServersClear() {
        var food = food();
        var stone = ItemUtil.modelItems().stack("minecraft:stone", 1);
        var state = new ClientItemUseState();
        state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
        state.claimedSlotChanged(0);
        for (int tick = 0; tick < 20; tick++) {
            var snapshot = state.prepare(tick, 1, MODERN, stone, SimItemStack.EMPTY, hotbar());
            assertFalse(snapshot.required());
            assertEquals(0.2F, snapshot.slowestMultiplier());
        }
        state.release();
        // The meal the slot change stopped had its whole timer left.
        for (int tick = 20; tick < 20 + MEAL_TICKS; tick++)
            assertEquals(0.2F, ended(state, tick, SimItemStack.EMPTY), "tick " + tick);
        assertEquals(1.0F, ended(state, 21 + MEAL_TICKS, SimItemStack.EMPTY));
    }

    @Test
    void aUseStoppedByASlotChangeEndsWithoutTheServersClear() {
        var state = stopped();
        // The answer to a later action proves no clear.
        state.serverAnswered(1);
        assertEquals(0.2F, slowest(state, 99));
        assertEquals(1.0F, slowest(state, 100));
        assertEquals(0.2F, ended(state, 110, SimItemStack.EMPTY));
        assertEquals(1.0F, ended(state, 111, SimItemStack.EMPTY));
    }

    private static ClientItemUseState stopped() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
        state.claimedSlotChanged(0);
        return state;
    }

    private static float slowest(ClientItemUseState state, int tick) {
        return state.prepare(tick, 1, MODERN, SimItemStack.EMPTY, SimItemStack.EMPTY, hotbar())
                .slowestMultiplier();
    }

    @Test
    void aReleaseWithoutAHeldUseOpensNothing() {
        var state = new ClientItemUseState();
        state.release();
        assertEquals(1.0F, ended(state, 1, food()));
    }

    @Test
    void aLaterReleaseWithoutAHeldUseKeepsTheEndedUse() {
        var food = food();
        var state = using(food);
        state.completed();
        assertEquals(0.2F, ended(state, 1, food));
        state.release();
        assertEquals(0.2F, ended(state, 2, food));
        assertEquals(0.2F, ended(state, 11, food));
        assertEquals(1.0F, ended(state, 12, food));
    }

    /** A use the client may have refused does not shorten the slowdown of the meal it ended before. */
    @Test
    void theEndOfAUseTheClientOnlyMayHoldKeepsTheEarlierMealsWindow() {
        for (boolean completed : new boolean[] {false, true}) {
            for (boolean prepared : new boolean[] {false, true}) {
                var food = food();
                var trident = ItemUtil.modelItems().stack("minecraft:trident", 1);
                var state = using(food);
                state.release();
                if (prepared) assertEquals(0.2F, ended(state, 1, food));
                state.start(Hand.MAIN_HAND, trident, ClientItemUseState.duration(trident), false);
                if (completed) state.completed();
                else state.release();
                for (int tick = 2; tick <= MEAL_TICKS; tick++) {
                    assertEquals(0.2F, ended(state, tick, food), completed + " " + prepared + " tick " + tick);
                }
                assertEquals(1.0F, ended(state, MEAL_TICKS + 3, food));
            }
        }
    }

    @Test
    void aUseHeldAgainReplacesTheEndedUse() {
        var food = food();
        var state = using(food);
        state.release();
        assertEquals(0.2F, ended(state, 1, food));
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        assertEquals(1.0F, ended(state, 2, food));
        state.completed();
        for (int tick = 3; tick <= 13; tick++) assertEquals(0.2F, ended(state, tick, food), "tick " + tick);
        assertEquals(1.0F, ended(state, 14, food));
    }

    @Test
    void aNewLocalPlayerEndsTheEndedUse() {
        var food = food();
        var state = using(food);
        state.release();
        assertEquals(0.2F, ended(state, 1, food));
        state.reset();
        assertEquals(1.0F, ended(state, 2, food));
    }

    @Test
    void clientsBefore12111KeepNoEndedUse() {
        var food = food();
        var state = using(food);
        state.release();
        assertEquals(
                1.0F,
                state.prepare(1, 1, ClientVersion.V_1_21_2, SimItemStack.EMPTY, food, hotbar()).endedMultiplier());
    }

    @Test
    void anEndedUseLeavesTheLegalAndRequiredMultipliers() {
        var food = food();
        var state = using(food);
        state.release();
        var snapshot = state.prepare(1, 1, MODERN, SimItemStack.EMPTY, food, hotbar());
        assertEquals(1.0F, snapshot.legalMultiplier());
        assertEquals(1.0F, snapshot.requiredMultiplier());
        assertEquals(1.0F, snapshot.slowestMultiplier());
    }

    private static ClientItemUseState using(SimItemStack food) {
        var state = new ClientItemUseState();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.prepare(0, 1, MODERN, SimItemStack.EMPTY, food, hotbar());
        return state;
    }

    private static float ended(ClientItemUseState state, int tick, SimItemStack off) {
        return state.prepare(tick, 1, MODERN, SimItemStack.EMPTY, off, hotbar()).endedMultiplier();
    }

    private static SimItemStack food() {
        return ItemUtil.modelItems().stack("minecraft:golden_apple", 2);
    }

    private static List<SimItemStack> hotbar() {
        return Collections.nCopies(9, SimItemStack.EMPTY);
    }
}
