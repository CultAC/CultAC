package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientSideCrystalsTest {
    private static final int OWN_CRYSTAL = 1_000;
    private static final int OTHER_CRYSTAL = 1_001;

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
