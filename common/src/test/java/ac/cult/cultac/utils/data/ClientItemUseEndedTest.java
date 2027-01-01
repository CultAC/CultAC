package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.ItemUtil;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The multiplier of a use this state held, kept for the client ticks after its end. */
class ClientItemUseEndedTest {
    private static final int MEAL_TICKS = 32;

    private static final ClientVersion MODERN = ClientVersion.V_1_21_11;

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
