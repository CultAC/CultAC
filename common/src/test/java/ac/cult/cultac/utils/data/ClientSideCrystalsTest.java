package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientSideCrystalsTest {
    private static final int OWN_CRYSTAL = 1_000;
    private static final int OTHER_CRYSTAL = 1_001;
    private static final int BELOW_ZERO = -35;

    private static ClientSideCrystals countingTicks() {
        var crystals = new ClientSideCrystals();
        crystals.clientTickEnded();
        return crystals;
    }

    private static void ticks(ClientSideCrystals crystals, int count) {
        for (int i = 0; i < count; i++) crystals.clientTickEnded();
    }

    @Test
    void anAnsweredCrystalIsShownThroughTheLastTickOfItsBound() {
        var crystals = countingTicks();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, 1);
        crystals.serverAnswered(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, 1);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));
    }

    @Test
    void anUnclaimedAnsweredPlacementClaimsAnIdOnlyWithinItsBound() {
        var crystals = countingTicks();
        crystals.placed(1);
        crystals.serverAnswered(1);
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER + 1);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));

        crystals.placed(2);
        crystals.serverAnswered(2);
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
    }

    @Test
    void aPlacementHasOneIdBelowOrAboveZero() {
        var crystals = countingTicks();
        assertFalse(crystals.isShownCrystal(BELOW_ZERO), "no crystal was placed");
        crystals.placed(1);
        assertFalse(crystals.isShownCrystal(0), "no entity has the id 0");
        assertTrue(crystals.isShownCrystal(BELOW_ZERO));
        assertTrue(crystals.isShownCrystal(BELOW_ZERO), "the same crystal again");
        assertFalse(crystals.isShownCrystal(BELOW_ZERO - 1), "a second id below 0");
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL), "a second id above 0");

        crystals.placed(2);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO - 1), "the second placement's crystal");
        assertFalse(crystals.isShownCrystal(BELOW_ZERO - 2));
    }

    @Test
    void aPlacementWithAnIdAboveZeroHasNoSecondId() {
        var crystals = countingTicks();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        assertFalse(crystals.isShownCrystal(BELOW_ZERO));
    }

    @Test
    void anIdBelowZeroEndsWithItsPlacement() {
        var crystals = countingTicks();
        crystals.placed(1);
        crystals.serverAnswered(1);
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO));
        ticks(crystals, 1);
        assertFalse(crystals.isShownCrystal(BELOW_ZERO));
    }

    /** Entity#ENTITY_COUNTER only counts up, so an id below 0 says nothing about the ids of later placements. */
    @Test
    void anIdBelowZeroIsNotOneOfTheCounter() {
        var crystals = countingTicks();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        crystals.placed(2);
        assertTrue(crystals.isShownCrystal(BELOW_ZERO));
        crystals.placed(3);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL - 1), "an id from before the first crystal");
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL + 2));
    }

    @Test
    void aLaterAnswerKeepsTheTickOfTheFirst() {
        var crystals = countingTicks();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, 1);
        crystals.serverAnswered(1);
        ticks(crystals, 5);
        crystals.serverAnswered(2);
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER - 4);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));
    }

    @Test
    void aClientWhoseTicksAreNotCountedLosesTheCrystalWithTheAnswer() {
        var crystals = new ClientSideCrystals();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        crystals.serverAnswered(1);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));
        assertFalse(crystals.isShownCrystal(OTHER_CRYSTAL));
    }

    @Test
    void aPlacementAwaitingItsAnswerClaimsAnIdBeforeAnAnsweredOne() {
        var crystals = countingTicks();
        crystals.placed(1);
        crystals.serverAnswered(1);
        crystals.placed(2);
        ticks(crystals, 1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, 1);
        crystals.serverAnswered(2);
        ticks(crystals, ClientSideCrystals.TICKS_AFTER_ANSWER);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        ticks(crystals, 1);
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));
    }

    @Test
    void aNewLevelEndsAnsweredCrystals() {
        var crystals = countingTicks();
        crystals.placed(1);
        assertTrue(crystals.isShownCrystal(OWN_CRYSTAL));
        crystals.serverAnswered(1);
        crystals.clear();
        assertFalse(crystals.isShownCrystal(OWN_CRYSTAL));
    }
}
