package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.utils.inventory.ItemUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ServerItemUseViewTest {
    private static final long TICK = 50_000_000L;
    private static final ServerItemUseView.Evidence SLOWED = multiplier -> 0;
    private static final ServerItemUseView.Evidence UNSLOWED = multiplier -> multiplier < 1 ? 0.05 : 0;
    private static final ServerItemUseView.Profile FOOD =
            new ServerItemUseView.Profile(0.2F, 32, "minecraft:golden_apple");
    private static final ServerItemUseView.Profile CROSSBOW =
            new ServerItemUseView.Profile(0.2F, 72000, "minecraft:crossbow");

    private static final class Harness {
        final List<ServerItemUseView.Outcome> finished = new ArrayList<>();
        final List<ServerItemUseView.Outcome> progress = new ArrayList<>();
        ServerItemUseView.Profile profile = FOOD;
        boolean settle;
        long now;
        long clock;
        final List<String> trace = new ArrayList<>();
        final ServerItemUseView view = new ServerItemUseView(
                (offhand, captured) -> profile,
                finished::add,
                outcome -> {
                    progress.add(outcome);
                    return settle;
                },
                message -> trace.add(message.get()));

        Harness() {
            view.threshold(1.0E-3);
            view.period(TICK);
        }

        void ticks(int count, ServerItemUseView.Evidence evidence, boolean clockFollows) {
            for (int i = 0; i < count; i++) {
                now += TICK;
                if (clockFollows) clock = now - TICK / 2;
                view.tickEnd(evidence, clock, now);
            }
        }

        /** ItemUseBurst#onPlayerTickEnd: whether the client-view hand holds the used item, then the tick. */
        void holding(int count, boolean holds, ServerItemUseView.Evidence evidence) {
            for (int i = 0; i < count; i++) {
                now += TICK;
                clock = now - TICK / 2;
                if (view.activeItem(false) != null) view.clientHolds(holds);
                view.tickEnd(evidence, clock, now);
            }
        }

        void start(int sequence) {
            view.use(false, sequence, now, List.of());
            view.serverFlags(true, false, 1, now + 1_000_000L);
        }

        ServerItemUseView.Outcome ticksThen(int count) {
            ticks(count, UNSLOWED, false);
            return last();
        }

        boolean traced(String fragment) {
            return trace.stream().anyMatch(line -> line.contains(fragment));
        }

        ServerItemUseView.Outcome last() {
            return finished.getLast();
        }
    }

    /** A use with 10 slowed ticks, then no tick end for {@code stall} periods, then {@code burst} tick ends at once. */
    private static Harness stalledUse(int stall, int burst, ServerItemUseView.Evidence evidence) {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.now += stall * TICK;
        for (int i = 0; i < burst; i++) h.view.tickEnd(evidence, 0, h.now);
        h.view.release(h.now);
        h.ticks(1, UNSLOWED, false);
        return h;
    }

    private static final int STALL = 48;
    private static final int BURST = 5;
    private static final int SHORT_STALL = 10;
    private static final int CONFIRMATION_DELAY = 60;
    private static final int LONG_CONFIRMATION = 100;

    /**
     * {@link #stalledUse} whose use flag the server sends only after the release: {@code quiet} periods later,
     * then {@code ticksAfter} tick ends after that.
     */
    private static Harness stalledUseConfirmedLate(
            int stall, int burst, ServerItemUseView.Evidence evidence, int quiet, int ticksAfter) {
        var h = new Harness();
        h.view.use(false, 1, h.now, List.of());
        h.ticks(10, SLOWED, false);
        h.now += stall * TICK;
        for (int i = 0; i < burst; i++) h.view.tickEnd(evidence, 0, h.now);
        h.view.release(h.now);
        h.now += quiet * TICK;
        h.ticks(ticksAfter, SLOWED, false);
        h.view.serverFlags(true, false, 1, h.now);
        return h;
    }

    private static void assertSameOutcome(ServerItemUseView.Outcome expected, ServerItemUseView.Outcome actual) {
        assertEquals(expected.expected(), actual.expected(), 1e-9);
        assertEquals(expected.ticks(), actual.ticks());
        assertEquals(expected.unslowed(), actual.unslowed());
        assertEquals(expected.debt(), actual.debt(), 1e-9);
    }

    @Test
    void aStallInAUseConfirmedPastTheEvidenceHistoryIsChargedByTheTicksSentForIt() {
        var h = stalledUseConfirmedLate(STALL, BURST, SLOWED, 0, LONG_CONFIRMATION);
        assertSameOutcome(stalledUse(STALL, BURST, SLOWED).last(), h.last());
    }

    @Test
    void aGapCaughtUpWithinOneFrameInALateConfirmedUseIsNoStall() {
        var h = stalledUseConfirmedLate(SHORT_STALL, 1, SLOWED, CONFIRMATION_DELAY, 0);
        assertSameOutcome(stalledUse(SHORT_STALL, 1, SLOWED).last(), h.last());
    }

    /**
     * A use the server completes inside a stall in the client's tick ends, then the held ticks with the client's
     * release among them, before the client acknowledges the end.
     */
    private static Harness releasedInTheBurstAfterAnEndInTheStall(int usingTicks, ServerItemUseView.Evidence using) {
        return stoppedInTheBurstAfterAnEndInTheStall(usingTicks, using, h -> h.view.release(h.now), 28);
    }

    private static Harness stoppedInTheBurstAfterAnEndInTheStall(
            int usingTicks, ServerItemUseView.Evidence using, Consumer<Harness> stop, int unslowedAfter) {
        var h = new Harness();
        h.start(1);
        h.ticks(2, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + 30 * TICK);
        h.now = stallFrom + 46 * TICK;
        for (int i = 0; i < usingTicks; i++) h.view.tickEnd(using, 0, h.now);
        stop.accept(h);
        for (int i = 0; i < unslowedAfter; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.acknowledge(2, h.now);
        return h;
    }

    private static void assertSameOutcome(ServerItemUseView.Outcome expected, Harness h) {
        assertEquals(1, h.finished.size());
        assertEquals(expected.expected(), h.last().expected(), 1e-9);
        assertEquals(expected.ticks(), h.last().ticks());
        assertEquals(expected.unslowed(), h.last().unslowed());
        assertEquals(expected.debt(), h.last().debt(), 1e-9);
    }

    @Test
    void anUnslowedUseHeldPastTheServersEndInAStallStillOwesItsTime() {
        var h = releasedInTheBurstAfterAnEndInTheStall(32, UNSLOWED);
        assertEquals(32, h.last().expected(), 1e-9);
        assertEquals(34, h.last().ticks());
        assertEquals(32, h.last().unslowed());
        assertEquals(30, h.last().debt(), 1e-9);
    }

    @Test
    void aReleaseAfterAStallThatEndedBeforeTheServersEndLeavesTheUseOpen() {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.now += 48 * TICK;
        h.view.tickEnd(SLOWED, 0, h.now);
        h.ticks(5, SLOWED, false);
        h.view.serverComplete(2, h.now);
        h.ticks(1, UNSLOWED, false);
        h.view.release(h.now);
        assertTrue(h.finished.isEmpty());
    }

    private static final int USING_TICKS = 10;

    /**
     * A use of 10 ticks on time, the first in the tick of its press, then a frame {@code late} periods after the last
     * whose first tick releases, and {@code behind} unslowed tick ends of that frame, then ticks on time again.
     */
    private static Harness releasedInALateFrame(double late, int behind, ServerItemUseView.Evidence using) {
        var h = pressed(using);
        h.now += (long) (late * TICK);
        h.view.release(h.now);
        for (int i = 0; i < behind; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        h.ticks(2, UNSLOWED, false);
        return h;
    }

    private static Harness pressed(ServerItemUseView.Evidence using) {
        var h = new Harness();
        h.start(1);
        h.view.tickEnd(using, 0, h.now);
        h.ticks(USING_TICKS - 1, using, false);
        return h;
    }

    @Test
    void dueTicksThatNeverArriveStayOwed() {
        assertEquals(7.5, releasedInALateFrame(8.5, 1, SLOWED).last().debt(), 1e-9);
        assertEquals(7.5, releasedInALateFrame(8.5, 0, SLOWED).last().debt(), 1e-9);
    }

    @Test
    void aLateFrameRunsAtMostTenTicks() {
        for (int withheld = 1; withheld <= 40; withheld++) {
            var h = releasedInALateFrame(withheld, withheld, SLOWED);
            double unslowed = withheld <= 10 ? withheld - 1 - h.last().debt() : 0;
            assertTrue(unslowed <= 9 + 1e-9);
            var lagging = releasedInALateFrame(withheld, Math.min(withheld, 10), SLOWED);
            assertEquals(lagging.last().debt(), h.last().debt(), 1e-9);
        }
    }

    /**
     * A use of 10 slowed ticks, then a stall of {@code stall} periods the server ends the use {@code end} periods into.
     * The late frame processes that end, or only presses again, before its {@code burst} tick ends.
     */
    private static Harness endedByTheFirstPacketBehindAStall(int stall, int end, boolean pressesAgain, int burst) {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + end * TICK);
        h.now = stallFrom + stall * TICK;
        if (pressesAgain) h.view.use(false, 2, h.now, List.of());
        else h.view.acknowledge(2, h.now);
        for (int i = 0; i < burst; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        return h;
    }

    private static double totalDebt(Harness h) {
        return h.finished.stream().mapToDouble(ServerItemUseView.Outcome::debt).sum();
    }

    @Test
    void ticksWithheldUntilTheEndIsProcessedStillPayForTheStall() {
        for (boolean pressesAgain : new boolean[] {false, true}) {
            assertEquals(1 + 21, totalDebt(endedByTheFirstPacketBehindAStall(48, 22, pressesAgain, 48)), 1e-9);
            assertEquals(1 + 5, totalDebt(endedByTheFirstPacketBehindAStall(48, 22, pressesAgain, 15)), 1e-9);
        }
    }

    /** Milliseconds since the press, as nanoseconds. */
    private static long ms(double millis) {
        return Math.round(millis * 1_000_000D);
    }

    private static void tickEnds(Harness h, ServerItemUseView.Evidence evidence, double... millis) {
        for (double at : millis) {
            h.now = ms(at);
            h.view.tickEnd(evidence, h.now - TICK, h.now);
        }
    }

    /** Taps of one tick each. The server handles the press 0.4 periods before the next tick end. */
    private static Harness taps(int count, boolean ackFirst, ServerItemUseView.Evidence pressed) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 200, "minecraft:brush");
        for (int i = 0; i < count; i++) {
            int sequence = i + 1;
            h.view.use(false, sequence, h.now, List.of());
            h.view.tickEnd(pressed, 0, h.now);
            long flagged = h.now + 6 * TICK / 10;
            if (ackFirst) h.view.serverAck(sequence);
            h.view.serverFlags(true, false, 2 * sequence, flagged);
            if (!ackFirst) h.view.serverAck(sequence);
            h.now += TICK;
            h.view.release(h.now);
            h.view.tickEnd(UNSLOWED, 0, h.now);
            h.view.serverFlags(false, false, 2 * sequence + 1, h.now + TICK / 2);
            h.ticks(3, UNSLOWED, false);
            h.view.acknowledge(2 * sequence, h.now);
            h.view.acknowledge(2 * sequence + 1, h.now);
            h.ticks(1, UNSLOWED, false);
        }
        assertEquals(count, h.finished.size());
        return h;
    }

    private static double debt(Harness h) {
        return h.finished.stream().mapToDouble(ServerItemUseView.Outcome::debt).sum();
    }

    @Test
    void tapsAcknowledgedBeforeTheirFlagsArePaidByTheTicksOfTheirPresses() {
        for (boolean ackFirst : new boolean[] {false, true})
            assertEquals(0, debt(taps(30, ackFirst, SLOWED)), 1e-6, "acknowledged first: " + ackFirst);
    }

    /** An apple press the server acknowledges at sequence 5 before any flag. */
    private static Harness acknowledgedPress(boolean offhand) {
        var h = new Harness();
        h.view.use(offhand, 5, h.now, List.of(ItemUtil.modelItems().stack("minecraft:apple", 1)));
        h.ticks(1, SLOWED, true);
        h.view.serverAck(5);
        return h;
    }

    private static void assertClientRestartsAtProof(Harness h, boolean offhand) {
        h.view.serverFlags(true, offhand, 1, h.now);
        assertTrue(h.traced("the client starts at proof 1"));
        assertFalse(h.traced("still using its acknowledged press"));
    }

    private static void assertClientStillUsing(Harness h, boolean offhand) {
        h.view.serverFlags(true, offhand, 1, h.now);
        assertTrue(h.traced("still using its acknowledged press"));
        assertFalse(h.traced("the client starts at proof 1"));
    }

    @Test
    void aReleasedOrSwitchedPressDoesNotCarryIntoALaterFlag() {
        List<Consumer<Harness>> stops = List.of(
                h -> h.view.release(h.now),
                h -> h.view.selectSlot(3, 0, h.now),
                h -> h.view.swapHands(h.now),
                h -> h.view.reset(),
                // LivingEntity#updatingUsingItem stops on another item in the used hand.
                h -> h.view.serverSentHand(false, "minecraft:stick"),
                // LocalPlayer#onSyncedDataUpdated stops the use at a flag clear the client processes.
                h -> {
                    h.view.serverFlags(false, false, 9, h.now);
                    h.view.acknowledge(9, h.now);
                });
        for (var stop : stops) {
            var h = acknowledgedPress(false);
            stop.accept(h);
            assertClientRestartsAtProof(h, false);
        }
    }

    @Test
    void anAcknowledgedPressCarriesOnlyIntoItsOwnHandsFlag() {
        assertClientStillUsing(acknowledgedPress(false), false);
        assertClientRestartsAtProof(acknowledgedPress(false), true);
        assertClientRestartsAtProof(acknowledgedPress(true), false);
        var offhand = acknowledgedPress(true);
        // A hotbar selection leaves the offhand use running.
        offhand.view.selectSlot(3, 0, offhand.now);
        assertClientStillUsing(offhand, true);
        var sameItem = acknowledgedPress(false);
        sameItem.view.serverSentHand(false, "minecraft:apple");
        sameItem.view.serverSentHand(true, "minecraft:stick");
        assertClientStillUsing(sameItem, false);
    }

    /**
     * Two bow taps four ticks apart on a 260 ms round trip, each acknowledged before its flag. The first tap's
     * clear is still unanswered at the second press, so the client processes it while drawing the second time.
     * Times in milliseconds.
     */
    private static Harness pressedBeforeAnEarlierClear(boolean clearAnswered) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 72000, "minecraft:bow");
        h.view.charge(0.95);
        var bow = List.of(ItemUtil.modelItems().stack("minecraft:bow", 1));
        h.view.use(false, 41, ms(40), bow);
        tickEnds(h, SLOWED, 45);
        h.view.serverAck(41);
        h.view.serverFlags(true, false, 2, ms(80));
        tickEnds(h, SLOWED, 90, 140);
        h.view.release(ms(190));
        tickEnds(h, SLOWED, 195);
        h.view.serverFlags(false, false, 3, ms(230));
        if (clearAnswered) h.view.acknowledge(3, ms(235));
        h.view.use(false, 42, ms(240), bow);
        tickEnds(h, SLOWED, 245);
        h.view.serverAck(42);
        h.view.serverFlags(true, false, 4, ms(280));
        tickEnds(h, SLOWED, 290);
        tickEnds(h, UNSLOWED, 340);
        h.view.release(ms(390));
        return h;
    }

    @Test
    void aPressSentBeforeTheClientProcessesAClearDoesNotCarryIntoItsFlag() {
        var h = pressedBeforeAnEarlierClear(false);
        assertTrue(h.traced("the client starts at proof 4"));
        assertEquals(2, h.last().ticks());
        assertEquals(1, h.last().unslowed());
        assertEquals((390.0 - 330.0) * 0.95 / 50 - 1, h.last().debt(), 1e-6);
    }

    /**
     * A meal pressed behind a clear the client has not processed, acknowledged ahead of its flag on a round trip longer
     * than the meal. The client's answers to the clear, the flag and the meal's end arrive together after the end.
     */
    private static ServerItemUseView.Outcome mealBehindAClear(ServerItemUseView.Evidence evidence) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 32, "minecraft:bread");
        h.view.serverFlags(false, false, 3, h.now);
        h.view.use(false, 42, h.now, List.of(ItemUtil.modelItems().stack("minecraft:bread", 1)));
        h.ticks(1, evidence, false);
        h.view.serverAck(42);
        h.view.serverFlags(true, false, 4, h.now);
        h.ticks(32, evidence, false);
        h.view.serverComplete(5, h.now);
        h.view.serverFlags(false, false, 6, h.now);
        h.ticks(1, UNSLOWED, false);
        for (int proof = 3; proof <= 6; proof++) h.view.acknowledge(proof, h.now);
        return h.last();
    }

    @Test
    void theSlowedTicksOfAPressBehindAnEarlierClearPayForItsUse() {
        assertEquals(0, mealBehindAClear(SLOWED).debt(), 1e-6);
        assertEquals(31, mealBehindAClear(UNSLOWED).debt(), 1e-6);
    }

    /** Ten meals the client can't start itself: it presses both hands, and the server's flag starts it. */
    private static double mealsTheClientRefuses(boolean pressesOffhand, ServerItemUseView.Evidence afterTheFlag) {
        return mealsPressed(pressesOffhand, true, afterTheFlag);
    }

    private static double mealsPressed(
            boolean pressesOffhand, boolean mayRefuse, ServerItemUseView.Evidence afterTheFlag) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 32, "minecraft:bread");
        var bread = List.of(ItemUtil.modelItems().stack("minecraft:bread", 1));
        for (int i = 0; i < 10; i++) {
            h.view.use(false, 3 * i + 1, h.now, bread, true, mayRefuse);
            if (pressesOffhand) h.view.use(true, 3 * i + 2, h.now, List.of(), false);
            h.view.serverFlags(true, false, 2 * i + 2, h.now);
            h.ticks(10, UNSLOWED, false);
            h.view.acknowledge(2 * i + 2, h.now);
            h.ticks(20, afterTheFlag, false);
            h.view.release(h.now);
            h.view.serverFlags(false, false, 2 * i + 3, h.now);
            h.view.acknowledge(2 * i + 3, h.now);
        }
        return debt(h);
    }

    @Test
    void anOffHandPressShowsThatTheClientsMainHandUseFailed() {
        assertEquals(0, mealsTheClientRefuses(true, SLOWED), 1e-6);
        assertEquals(100, mealsTheClientRefuses(false, SLOWED), 1e-6);
        assertEquals(200, mealsTheClientRefuses(true, UNSLOWED), 10);
    }

    @Test
    void anOffHandPressBehindAUseTheClientCertainlyStartedExcusesNothing() {
        assertEquals(100, mealsPressed(true, false, SLOWED), 1e-6);
    }

    /**
     * A use over six frames that each answer a ping and then run {@code ticksPerFrame} ticks 30 ms apart, with
     * {@code framePeriods} between two frames' starts. The release comes {@code releaseAfter} ticks into the last.
     */
    private static double framesOfSlowTicks(int ticksPerFrame, int framePeriods, int releaseAfter) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 72000, "minecraft:bow");
        long frame = h.now;
        h.view.acknowledge(-100, frame);
        h.view.use(false, 1, frame, List.of());
        h.view.serverFlags(true, false, 1, frame);
        for (int i = 0; i < 6; i++) {
            for (int tick = 1; tick <= ticksPerFrame; tick++) {
                long at = frame + tick * ms(30);
                if (i == 5 && tick == releaseAfter + 1) h.view.release(at);
                h.view.tickEnd(SLOWED, 0, at);
            }
            frame += framePeriods * TICK;
            h.view.acknowledge(-99 + i, frame);
        }
        h.view.tickEnd(SLOWED, 0, frame + TICK);
        h.view.acknowledge(-90, frame + 2 * TICK);
        assertEquals(1, h.finished.size());
        return debt(h);
    }

    /** Minecraft#runTick runs at most 10 of the ticks due in a frame and drops the rest. */
    @Test
    void aFrameOfTenTicksDropsTheTimeBeyondThem() {
        for (int releaseAfter : new int[] {0, 4, 9})
            assertEquals(0, framesOfSlowTicks(10, 13, releaseAfter), 2, "released after " + releaseAfter);
        assertTrue(framesOfSlowTicks(9, 13, 4) > 11);
        assertTrue(framesOfSlowTicks(6, 12, 4) > 11);
    }

    /**
     * Ten unslowed ticks, a freeze, and the ten ticks of its late frame. The use ends at the server inside the freeze,
     * or at the client's release in the late frame. Returns the debt of six uses.
     */
    private static double unslowedTicksAheadOfAFreeze(boolean serverEnds, int freezePeriods) {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 32, "minecraft:bread");
        for (int i = 0; i < 6; i++) {
            h.view.acknowledge(1000 + 3 * i, h.now);
            h.view.use(false, i + 1, h.now, List.of());
            h.view.serverFlags(true, false, 1001 + 3 * i, h.now);
            h.ticks(10, UNSLOWED, false);
            h.now += freezePeriods * TICK;
            if (serverEnds) h.view.serverFlags(false, false, 1002 + 3 * i, h.now - TICK);
            h.view.acknowledge(1001 + 3 * i, h.now);
            if (serverEnds) h.view.acknowledge(1002 + 3 * i, h.now);
            else h.view.release(h.now);
            for (int tick = 0; tick < 10; tick++) h.view.tickEnd(SLOWED, 0, h.now + tick);
            h.ticks(5, SLOWED, false);
        }
        assertEquals(6, h.finished.size());
        return debt(h);
    }

    /** The freeze is out of the use's time once, whether a stall or a full frame takes it out. */
    @Test
    void aFrameOfTenTicksBehindAFreezeKeepsTheDebtAheadOfIt() {
        for (boolean serverEnds : new boolean[] {false, true})
            for (int freeze : new int[] {15, 21, 30})
                assertTrue(
                        unslowedTicksAheadOfAFreeze(serverEnds, freeze) > 48, "server " + serverEnds + " " + freeze);
    }

    /** The flags go from the off hand's use to the main hand's with no clear between them. */
    @Test
    void theFlagsOfTheOtherHandEndAUse() {
        var h = new Harness();
        h.view.use(true, 1, h.now, List.of());
        h.view.serverFlags(true, true, 1, h.now);
        h.ticks(10, SLOWED, true);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 2, h.now);
        h.view.acknowledge(1, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(1, h.finished.size());
        assertEquals(0, h.last().debt(), 1e-6);
        h.ticks(10, UNSLOWED, true);
        h.view.release(h.now);
        assertEquals(2, h.finished.size());
        assertEquals(10, h.last().debt(), 1e-6);
    }

    /** Presses of both hands every four ticks while the client has not processed the main hand's use flag. */
    @Test
    void laterPressesOfBothHandsDoNotStartARefusedMainHandUse() {
        for (boolean pressesOffhand : new boolean[] {true, false}) {
            var h = new Harness();
            h.profile = new ServerItemUseView.Profile(0.2F, 72000, "minecraft:bow");
            int sequence = 0;
            for (int press = 0; press < 4; press++) {
                h.view.use(false, ++sequence, h.now, List.of());
                if (pressesOffhand) h.view.use(true, ++sequence, h.now, List.of(), false);
                if (press == 0) h.view.serverFlags(true, false, 1, h.now);
                h.ticks(4, UNSLOWED, false);
            }
            h.view.acknowledge(1, h.now);
            h.ticks(5, SLOWED, false);
            h.view.release(h.now);
            assertEquals(pressesOffhand ? 0 : 16, h.last().debt(), 1e-6, "off hand pressed: " + pressesOffhand);
        }
    }

    /** Ticks where the client view holds (or lost) the used item before each tick. */
    private static void ticks(Harness h, int count, boolean holds, ServerItemUseView.Evidence evidence) {
        for (int i = 0; i < count; i++) {
            h.view.clientHolds(holds);
            h.ticks(1, evidence, true);
        }
    }

    @Test
    void anUndisturbedHandNeedsNoUseFlags() {
        var h = new Harness();
        // Without a use, and for a slot that only repeats the held item.
        assertFalse(h.view.serverReturnedItem("server sent slot"));
        h.view.serverTookItem("server sent slot");
        h.start(1);
        ticks(h, 2, true, SLOWED);
        assertFalse(h.view.serverReturnedItem("server sent slot"));
    }

    @Test
    void aSlotSwitchAfterAConfirmedLocalStopKeepsTheEarlierEnd() {
        var h = new Harness();
        h.view.selectSlot(0, 0, h.now);
        h.start(1);
        ticks(h, 5, true, SLOWED);
        ticks(h, 2, false, UNSLOWED);
        h.view.selectSlot(3, 0, h.now);
        assertEquals(5, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        // Its clear was owed and is consumed.
        h.view.serverFlags(false, false, 9, h.now);
        assertEquals(1, h.finished.size());
    }

    /** A crossbow use released, then the next use sent before the client processed its clear (proof 5). */
    private static Harness afterReleaseWithStaleClear() {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(false, false, 5, h.now);
        return h;
    }

    /**
     * The next use arrives three ticks after the release's clear (proof 5) was sent, and its
     * confirming flag (proof 6) is sent with it; the client acknowledges the clear one tick later.
     */
    private static Harness pausedThreeTicksAfterTheClear(ServerItemUseView.Profile profile) {
        var h = new Harness();
        h.profile = profile;
        h.start(1);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        h.view.serverFlags(false, false, 5, h.now);
        h.ticks(3, SLOWED, true);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 6, h.now);
        h.ticks(1, SLOWED, true);
        h.view.acknowledge(5, h.now);
        return h;
    }

    /**
     * A use of {@code before} ticks that a stale clear then pauses. No tick arrives for {@code gap} periods, and the next
     * packet answers the confirming flag, sent {@code sendGap} periods after that clear.
     */
    private static Harness restartedBehindAGap(
            int before, ServerItemUseView.Evidence using, int sendGap, double gap) {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.view.release(h.now);
        h.view.serverFlags(false, false, 5, h.now);
        h.now += sendGap * TICK;
        h.view.tickEnd(SLOWED, 0, h.now);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 6, h.now);
        h.ticks(before, using, false);
        h.view.acknowledge(5, h.now);
        h.now += (long) (gap * TICK);
        h.view.acknowledge(6, h.now);
        return h;
    }

    private static void frame(Harness h, int ticks, ServerItemUseView.Evidence evidence) {
        for (int i = 0; i < ticks; i++) h.view.tickEnd(evidence, 0, h.now);
    }

    private static ServerItemUseView.Outcome releasedIntoTheFrame(Harness h, int behind) {
        h.view.release(h.now);
        frame(h, behind, UNSLOWED);
        return h.ticksThen(2);
    }

    @Test
    void unslowedTicksBehindAStallInThePauseAreOwed() {
        var h = restartedBehindAGap(9, SLOWED, 3, 20);
        frame(h, 10, UNSLOWED);
        assertTrue(releasedIntoTheFrame(h, 0).debt() >= 9);
    }

    /**
     * A use of two ticks that a stale clear pauses behind a gap of {@code gap} periods. {@code inPause} tick ends arrive
     * before the answer to the confirming flag, sent one period after that clear, and {@code behind} after it.
     */
    private static Harness tickedInThePauseBehindAGap(
            double gap, int inPause, int behind, ServerItemUseView.Evidence evidence) {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.view.release(h.now);
        h.view.serverFlags(false, false, 5, h.now);
        h.now += TICK;
        h.view.tickEnd(SLOWED, 0, h.now);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 6, h.now);
        h.ticks(2, evidence, false);
        h.now += (long) (gap * TICK);
        h.view.acknowledge(5, h.now);
        frame(h, inPause, UNSLOWED);
        h.view.acknowledge(6, h.now);
        frame(h, behind, evidence);
        h.view.release(h.now);
        h.ticks(3, UNSLOWED, false);
        return h;
    }

    @Test
    void aStallInThePauseExcludesNoTimeTwice() {
        for (double gap : new double[] {9, 11, 12, 22, 60}) {
            var paused = tickedInThePauseBehindAGap(gap, 1, 0, SLOWED).last();
            assertEquals(gap <= 10 ? 2 + gap - 1 : 2, paused.expected(), 1e-9);
        }
    }

    @Test
    void aStaleClearBeforeTheConfirmingFlagPausesTheCandidate() {
        var h = afterReleaseWithStaleClear();
        h.ticks(1, SLOWED, true);
        h.view.acknowledge(5, h.now);
        h.ticks(2, UNSLOWED, true);
        h.view.serverFlags(true, false, 6, h.now);
        h.view.acknowledge(6, h.now);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        assertEquals(11, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    /** A press the client's own stack starts no use at, confirmed by the server's flag at proof 7. */
    private static Harness unstartedPress(ServerItemUseView.Profile profile) {
        var h = new Harness();
        h.profile = profile;
        h.view.use(false, 1, h.now, List.of(), false);
        h.view.serverFlags(true, false, 7, h.now + 1_000_000L);
        return h;
    }

    private static final ServerItemUseView.Profile SHIELD =
            new ServerItemUseView.Profile(0.2F, 72000, "minecraft:shield");

    /**
     * A press confirmed by the flag at proof 7, {@code ticks} unslowed ticks, then {@code end} ends the use with
     * proof 11 before the client acknowledges 7.
     */
    private static ServerItemUseView.Outcome endedBeforeTheStart(
            ServerItemUseView.Profile profile, boolean clientCanStart, int ticks, Consumer<Harness> end) {
        var h = new Harness();
        h.profile = profile;
        h.view.use(false, 1, h.now, List.of(), clientCanStart);
        h.view.serverFlags(true, false, 7, h.now + 1_000_000L);
        h.ticks(ticks, UNSLOWED, true);
        end.accept(h);
        h.view.acknowledge(7, h.now);
        h.view.acknowledge(11, h.now);
        assertEquals(1, h.finished.size());
        assertFalse(h.view.tracking());
        return h.last();
    }

    @Test
    void aUseTheServerEndsBeforeTheClientStartedIsChargedAtItsStart() {
        Consumer<Harness> complete = h -> h.view.serverComplete(11, h.now);
        Consumer<Harness> select = h -> {
            h.view.selectSlot(3, 0, h.now);
            h.view.serverFlags(false, false, 11, h.now);
        };
        Consumer<Harness> swap = h -> {
            h.view.swapHands(h.now);
            h.view.serverFlags(false, false, 11, h.now);
        };
        Consumer<Harness> clear = h -> h.view.serverFlags(false, false, 11, h.now);
        // From the flag's send, a millisecond after the press, less the one period a flag-started use is not charged.
        assertEquals(32, endedBeforeTheStart(FOOD, true, 32, complete).debt(), 1e-9);
        assertEquals(30.98, endedBeforeTheStart(FOOD, false, 32, complete).debt(), 1e-9);
        assertEquals(24, endedBeforeTheStart(CROSSBOW, true, 25, select).debt(), 1e-9);
        assertEquals(23.98, endedBeforeTheStart(CROSSBOW, false, 25, select).debt(), 1e-9);
        assertEquals(40, endedBeforeTheStart(SHIELD, true, 40, swap).debt(), 1e-9);
        assertEquals(38.98, endedBeforeTheStart(SHIELD, false, 40, swap).debt(), 1e-9);
        assertEquals(40, endedBeforeTheStart(SHIELD, true, 40, clear).debt(), 1e-9);
        assertEquals(38.98, endedBeforeTheStart(SHIELD, false, 40, clear).debt(), 1e-9);
    }

    @Test
    void aPressThatCannotStartLeavesAStaleClearPauseBoundedByTheSendGap() {
        // Item#use of a stack without a use does not restart the client's use.
        var h = pausedThreeTicksAfterTheClear(CROSSBOW);
        h.view.use(false, 3, h.now, List.of(), false);
        h.ticks(20, UNSLOWED, true);
        h.view.selectSlot(1, 0, h.now);
        assertEquals(18, h.last().expected(), 1e-9);
        assertEquals(17, h.last().debt(), 1e-9);
    }

    @Test
    void aClickOutOfTheHandAfterTheClientStartedEndsTheUseAtItsLastHeldTick() {
        var h = unstartedPress(SHIELD);
        h.holding(3, true, UNSLOWED);
        h.view.acknowledge(7, h.now);
        h.holding(20, true, SLOWED);
        h.holding(1, false, UNSLOWED);
        h.view.serverFlags(false, false, 11, h.now + 1_000_000L);
        h.view.acknowledge(11, h.now + 30_000_000L);
        assertEquals(20, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
    }
}
