package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientSideCrystalsTest {
    private static final int CRYSTAL = 2611;
    private static final int OTHER = CRYSTAL + 1;
    private static final int ANSWERED_AT = 100;
    private static final int BELOW_ZERO = -35;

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
    void aPlacementHasOneIdBelowOrAboveZero() {
        var crystals = new ClientSideCrystals();
        assertFalse(crystals.isShownCrystal(BELOW_ZERO, 0), "no crystal was placed");
        crystals.placed(1);
        assertFalse(crystals.isShownCrystal(0, 0), "no entity has the id 0");
        assertTrue(crystals.isShownCrystal(BELOW_ZERO, 0));
        assertTrue(crystals.isShownCrystal(BELOW_ZERO, 1), "the same crystal again");
        assertFalse(crystals.isShownCrystal(BELOW_ZERO - 1, 1), "a second id below 0");
        assertFalse(crystals.isShownCrystal(CRYSTAL, 1), "a second id above 0");

        crystals.placed(2);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO - 1, 2), "the second placement's crystal");
        assertFalse(crystals.isShownCrystal(BELOW_ZERO - 2, 2));
    }

    @Test
    void aPlacementWithAnIdAboveZeroHasNoSecondId() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(CRYSTAL, 0));
        assertFalse(crystals.isShownCrystal(BELOW_ZERO, 0));
    }

    @Test
    void anIdBelowZeroEndsWithItsPlacement() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        crystals.serverAnswered(1, ANSWERED_AT, true);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER));
        assertFalse(crystals.isShownCrystal(BELOW_ZERO, ANSWERED_AT + ClientSideCrystals.TICKS_AFTER_ANSWER + 1));
    }

    /** Entity#ENTITY_COUNTER only counts up, so an id below 0 says nothing about the ids of later placements. */
    @Test
    void anIdBelowZeroIsNotOneOfTheCounter() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(CRYSTAL, 0));
        crystals.placed(2);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO, 1));
        crystals.placed(3);
        assertFalse(crystals.isShownCrystal(CRYSTAL - 1, 2), "an id from before the first crystal");
        assertTrue(crystals.isShownCrystal(CRYSTAL + 2, 2));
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
