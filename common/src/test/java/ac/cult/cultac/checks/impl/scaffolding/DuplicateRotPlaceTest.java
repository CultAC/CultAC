package ac.cult.cultac.checks.impl.scaffolding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DuplicateRotPlaceTest {
    /** The mouse counts of a large turn. */
    private static final double COUNTS = 300;

    private static float turn(float fromYaw, float toYaw) {
        return Math.abs(toYaw - fromYaw);
    }

    @Test
    void equalMouseCountTurnsOnTwoPlacesDoNotFlag() {
        DuplicateRotPlace.RepeatedTurns turns = new DuplicateRotPlace.RepeatedTurns();

        // 26 mouse counts at the default sensitivity before each of the first two places.
        assertFalse(turns.place(turn(-94.2001724243164F, -98.10017395019531F), COUNTS, 100));
        assertFalse(turns.place(turn(-130.05018615722656F, -133.9501953125F), COUNTS, 104));
        assertFalse(turns.place(turn(-137.25018310546875F, -153.30018615722656F), COUNTS, 106));
        assertFalse(turns.place(turn(-172.80018615722656F, -191.25018310546875F), COUNTS, 108));
    }

    @Test
    void fixedTurnOnEveryPlaceFlagsFromTheFourthPlace() {
        DuplicateRotPlace.RepeatedTurns turns = new DuplicateRotPlace.RepeatedTurns();
        float yaw = 37.5F;
        float target = yaw + 135.0F;

        assertFalse(turns.place(turn(yaw, target), COUNTS, 10));
        assertFalse(turns.place(turn(yaw, target), COUNTS, 13));
        assertFalse(turns.place(turn(yaw, target), COUNTS, 16));
        assertTrue(turns.place(turn(yaw, target), COUNTS, 19));
        assertTrue(turns.place(turn(yaw, target), COUNTS, 22));
    }

    @Test
    void aDifferentTurnASmallTurnOrALongPauseStartsTheRunAgain() {
        DuplicateRotPlace.RepeatedTurns turns = new DuplicateRotPlace.RepeatedTurns();
        float fixed = 45.0F;
        int gap = DuplicateRotPlace.RepeatedTurns.MAX_PLACE_GAP_TICKS;

        assertNoFlag(turns, fixed, 0, 2, 4);
        assertFalse(turns.place(fixed + 0.15F, COUNTS, 6));
        assertNoFlag(turns, fixed, 8, 10, 12);

        assertFalse(turns.place(1.5F, COUNTS, 14));
        assertNoFlag(turns, fixed, 16, 18, 20);

        assertNoFlag(turns, fixed, 21 + gap, 23 + gap, 25 + gap);
    }

    /** At the highest sensitivity a turn of 2.46 degrees is four mouse counts. */
    @Test
    void aRunOfAFewMouseCountsNeedsMorePlaces() {
        DuplicateRotPlace.RepeatedTurns turns = new DuplicateRotPlace.RepeatedTurns();
        for (int repeats = 0; repeats < 15; repeats++)
            assertEquals(repeats >= 10, turns.place(2.4576F, 4, repeats * 2), "repeats " + repeats);
    }

    /** Turns of one size alone teach a count of that size, which no mouse sensitivity has. */
    @Test
    void aCountLargerThanAnyMouseTurnsByDoesNotExcuseARun() {
        DuplicateRotPlace.RepeatedTurns turns = new DuplicateRotPlace.RepeatedTurns();
        boolean flagged = false;
        for (int repeats = 0; repeats < 15; repeats++) flagged = turns.place(3, 1, repeats * 2);
        assertTrue(flagged);
    }

    private static void assertNoFlag(DuplicateRotPlace.RepeatedTurns turns, float turn, int... ticks) {
        for (int tick : ticks) {
            assertFalse(turns.place(turn, COUNTS, tick), "tick " + tick);
        }
    }
}
