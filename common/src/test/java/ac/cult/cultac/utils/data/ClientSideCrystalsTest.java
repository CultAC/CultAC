package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientSideCrystalsTest {
    private static final int CRYSTAL = 2611;
    private static final int OTHER = CRYSTAL + 1;
    private static final int ANSWERED_AT = 100;

    @Test
    void anAnsweredCrystalIsShownThroughTheLastTickOfItsBound() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT - 1));
        crystals.serverAnswered(1, ANSWERED_AT, true);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT));
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER));
        assertFalse(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER + 1));
    }

    @Test
    void anUnclaimedAnsweredPlacementClaimsAnIdOnlyWithinItsBound() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        crystals.serverAnswered(1, ANSWERED_AT, true);
        assertFalse(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER + 1));

        crystals.placed(2);
        crystals.serverAnswered(2, ANSWERED_AT, true);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER));
    }

    @Test
    void aLaterAnswerKeepsTheTickOfTheFirst() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT - 1));
        crystals.serverAnswered(1, ANSWERED_AT, true);
        crystals.serverAnswered(2, ANSWERED_AT + 5, true);
        assertFalse(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER + 1));
    }

    @Test
    void aClientWhoseTicksAreNotCountedLosesTheCrystalWithTheAnswer() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(CRYSTAL, 0));
        crystals.serverAnswered(1, 0, false);
        assertFalse(crystals.isShownCrystal(CRYSTAL, 0));
        assertFalse(crystals.isShownCrystal(OTHER, 0));
    }

    @Test
    void aPlacementAwaitingItsAnswerClaimsAnIdBeforeAnAnsweredOne() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        crystals.serverAnswered(1, ANSWERED_AT, true);
        crystals.placed(2);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + 1));
        crystals.serverAnswered(2, ANSWERED_AT + 2, true);
        assertTrue(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + 2 + ClientSideCrystals.TICKS_AFTER_ANSWER));
        assertFalse(crystals.isShownCrystal(CRYSTAL, ANSWERED_AT + 3 + ClientSideCrystals.TICKS_AFTER_ANSWER));
    }
}
