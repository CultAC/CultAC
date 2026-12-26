package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.utils.inventory.ItemUtil;
import com.google.gson.JsonParser;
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

    @Test
    void legitimateConsumptionPaysTheServerUseAndOnlyItsTailIsCredit() {
        var h = new Harness();
        h.start(1);
        h.ticks(32, SLOWED, true);
        h.view.serverComplete(2, h.now);
        // LocalPlayer stays slowed until it processes entity event 9 and its proof.
        h.ticks(2, SLOWED, true);
        assertTrue(h.finished.isEmpty());
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().expected(), 1e-9);
        assertEquals(34, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(-2, h.last().debt(), 1e-9);
        assertFalse(h.view.tracking());
    }

    @Test
    void stallingThroughConsumptionLeavesTheWholeServerUseUnpaid() {
        var h = new Harness();
        h.start(1);
        h.now += 32 * TICK;
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().expected(), 1e-9);
        assertEquals(0, h.last().ticks());
        assertEquals(32, h.last().debt(), 1e-9);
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

    @Test
    void aStallIsChargedByTheTicksSentForItNotItsWallTime() {
        // Minecraft#runTick drops the due ticks past 10 per frame: 48 periods frozen, 5 ticks sent.
        var h = stalledUse(48, 5, SLOWED);
        assertEquals(15, h.last().expected(), 1e-9);
        assertEquals(15, h.last().ticks());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void ticksWithheldThroughAStallPayForTheirTimeAsOnTheirOwnSchedule() {
        // A lag switch flushing every tick it held: the stall is fully charged again.
        var h = stalledUse(48, 48, UNSLOWED);
        assertEquals(58, h.last().expected(), 1e-9);
        assertEquals(48, h.last().unslowed());
        assertEquals(48, h.last().debt(), 1e-9);
    }

    @Test
    void aStallGainsNoMoreThanTheUnslowedTicksSentAfterIt() {
        var h = stalledUse(48, 5, UNSLOWED);
        assertEquals(15, h.last().expected(), 1e-9);
        assertEquals(5, h.last().debt(), 1e-9);
    }

    @Test
    void aGapTheClientCatchesUpWithinOneFrameIsNoStall() {
        var h = stalledUse(10, 1, SLOWED);
        assertEquals(20, h.last().expected(), 1e-9);
        assertEquals(9, h.last().debt(), 1e-9);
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
    void aStallInAUseTheServerConfirmsAfterItsReleaseIsChargedByTheTicksSentForIt() {
        var h = stalledUseConfirmedLate(STALL, BURST, SLOWED, CONFIRMATION_DELAY, 0);
        assertTrue(h.traced("use already stopped"));
        assertSameOutcome(stalledUse(STALL, BURST, SLOWED).last(), h.last());
    }

    @Test
    void aStallInAUseConfirmedPastTheEvidenceHistoryIsChargedByTheTicksSentForIt() {
        var h = stalledUseConfirmedLate(STALL, BURST, SLOWED, 0, LONG_CONFIRMATION);
        assertSameOutcome(stalledUse(STALL, BURST, SLOWED).last(), h.last());
    }

    @Test
    void ticksWithheldThroughAStallInALateConfirmedUseStillPayForTheirTime() {
        var h = stalledUseConfirmedLate(STALL, STALL, UNSLOWED, CONFIRMATION_DELAY, 0);
        assertSameOutcome(stalledUse(STALL, STALL, UNSLOWED).last(), h.last());
    }

    @Test
    void aStallInALateConfirmedUseGainsNoMoreThanTheUnslowedTicksSentAfterIt() {
        var h = stalledUseConfirmedLate(STALL, BURST, UNSLOWED, CONFIRMATION_DELAY, 0);
        assertSameOutcome(stalledUse(STALL, BURST, UNSLOWED).last(), h.last());
    }

    @Test
    void aGapCaughtUpWithinOneFrameInALateConfirmedUseIsNoStall() {
        var h = stalledUseConfirmedLate(SHORT_STALL, 1, SLOWED, CONFIRMATION_DELAY, 0);
        assertSameOutcome(stalledUse(SHORT_STALL, 1, SLOWED).last(), h.last());
    }

    /** A use with 10 slowed ticks, then no tick end for {@code stall} periods, then a release and its tick end. */
    private static Harness releasedAfterAStall(int stall) {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.now += stall * TICK;
        h.view.release(h.now);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.ticks(1, UNSLOWED, false);
        return h;
    }

    @Test
    void aReleaseSentBeforeItsLateTickEndOpensTheStall() {
        // Minecraft#tick releases in handleKeybinds, then sends the tick end.
        var h = releasedAfterAStall(48);
        assertEquals(11, h.last().expected(), 1e-9);
        assertEquals(10, h.last().ticks());
        assertEquals(1, h.last().debt(), 1e-9);
    }

    @Test
    void aLateReleaseExcludesNoMoreThanALateTickEndBeforeIt() {
        assertEquals(
                stalledUse(48, 1, SLOWED).last().expected(),
                releasedAfterAStall(48).last().expected(),
                1e-9);
    }

    @Test
    void aReleaseWithinOneFrameOfTheLastTickEndOpensNoStall() {
        var h = releasedAfterAStall(10);
        assertEquals(20, h.last().expected(), 1e-9);
        assertEquals(10, h.last().debt(), 1e-9);
    }

    @Test
    void aLateReleaseAfterAnEndInItsStallEndsTheUseAsOneBeforeTheEnd() {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + 22 * TICK);
        h.now = stallFrom + 48 * TICK;
        h.view.release(h.now);
        assertEquals(11, h.last().expected(), 1e-9);
        assertEquals(10, h.last().ticks());
        assertEquals(1, h.last().debt(), 1e-9);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(1, h.finished.size());
        assertEquals(releasedAfterAStall(48).last().expected(), h.last().expected(), 1e-9);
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

    /** The same held ticks with no stop: the debt a swap or slot change in the burst leaves unchanged. */
    private static ServerItemUseView.Outcome heldWithoutAStop(int usingTicks, int unslowedAfter) {
        return stoppedInTheBurstAfterAnEndInTheStall(usingTicks, SLOWED, h -> {}, unslowedAfter).last();
    }

    private static void assertSameOutcome(ServerItemUseView.Outcome expected, Harness h) {
        assertEquals(1, h.finished.size());
        assertEquals(expected.expected(), h.last().expected(), 1e-9);
        assertEquals(expected.ticks(), h.last().ticks());
        assertEquals(expected.unslowed(), h.last().unslowed());
        assertEquals(expected.debt(), h.last().debt(), 1e-9);
    }

    @Test
    void aSwapOpeningTheBurstAfterAnEndInTheStallLeavesTheUnslowedTicksOwed() {
        // Minecraft#handleKeybinds only sends the swap: the client keeps using until it processes the server's end.
        var h = stoppedInTheBurstAfterAnEndInTheStall(0, SLOWED, s -> s.view.swapHands(s.now), 32);
        assertSameOutcome(heldWithoutAStop(0, 32), h);
        assertEquals(32, h.last().unslowed());
        assertEquals(30, h.last().debt(), 1e-9);
    }

    @Test
    void aSwapAmongTheHeldTicksAfterAnEndInTheStallLeavesTheUnslowedTicksOwed() {
        var h = stoppedInTheBurstAfterAnEndInTheStall(3, SLOWED, s -> s.view.swapHands(s.now), 28);
        assertSameOutcome(heldWithoutAStop(3, 28), h);
        assertEquals(28, h.last().unslowed());
        assertTrue(h.last().debt() > 0);
    }

    @Test
    void aSlotChangeToASameItemStackAfterAnEndInTheStallLeavesTheUnslowedTicksOwed() {
        // LivingEntity#updatingUsingItem continues the use while the selected stack is the same item.
        var h = stoppedInTheBurstAfterAnEndInTheStall(3, SLOWED, s -> s.view.selectSlot(3, 0, s.now), 28);
        assertSameOutcome(heldWithoutAStop(3, 28), h);
        assertEquals(28, h.last().unslowed());
        assertTrue(h.last().debt() > 0);
    }

    @Test
    void aSlotChangeOpeningTheBurstAfterAnEndInTheStallLeavesTheUnslowedTicksOwed() {
        var h = stoppedInTheBurstAfterAnEndInTheStall(0, SLOWED, s -> s.view.selectSlot(3, 0, s.now), 32);
        assertSameOutcome(heldWithoutAStop(0, 32), h);
        assertEquals(30, h.last().debt(), 1e-9);
    }

    @Test
    void aReleaseOpeningTheBurstAfterAnEndInTheStallEndsItsUseThere() {
        var h = stoppedInTheBurstAfterAnEndInTheStall(0, SLOWED, s -> s.view.release(s.now), 32);
        assertEquals(1, h.finished.size());
        assertEquals(3, h.last().expected(), 1e-9);
        assertEquals(2, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(1, h.last().debt(), 1e-9);
    }

    @Test
    void aReleaseBeforeTheClientProcessedAnEndInAStallEndsItsUseThere() {
        // Minecraft#handleKeybinds releases only while the client uses; the ticks after it are not the use's.
        var h = releasedInTheBurstAfterAnEndInTheStall(3, SLOWED);
        assertEquals(1, h.finished.size());
        assertEquals(5, h.last().expected(), 1e-9);
        assertEquals(5, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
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
    void aReleaseAfterAnEndOutsideAStallLeavesTheUseOpenUntilItsProof() {
        var h = new Harness();
        h.start(1);
        h.ticks(30, SLOWED, false);
        h.view.serverComplete(2, h.now + TICK);
        h.ticks(2, UNSLOWED, false);
        h.view.release(h.now);
        assertTrue(h.finished.isEmpty());
        h.ticks(1, UNSLOWED, false);
        h.view.acknowledge(2, h.now);
        assertEquals(33, h.last().ticks());
        assertEquals(3, h.last().unslowed());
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

    @Test
    void aStallIsChargedOnlyWithinTheServersUse() {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + 22 * TICK);
        h.now = stallFrom + 48 * TICK;
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.acknowledge(2, h.now);
        // 22 stalled periods of use, two of them charged back by the tick ends sent for the stall.
        assertEquals(12, h.last().expected(), 1e-9);
        assertEquals(12, h.last().ticks());
        assertEquals(2, h.last().debt(), 1e-9);
    }

    @Test
    void heldTicksReleasedOnTheirOwnSpacingAfterTheServersEndPayForTheStall() {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + 22 * TICK);
        h.now = stallFrom + 48 * TICK;
        for (int i = 0; i < 30; i++) {
            h.view.tickEnd(UNSLOWED, 0, h.now);
            h.now += TICK;
        }
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().expected(), 1e-9);
        assertEquals(40, h.last().ticks());
        assertEquals(22, h.last().debt(), 1e-9);
    }

    @Test
    void aUseEatenThroughAHeldReleaseOnItsOwnSpacingStillOwesItsTime() {
        var h = new Harness();
        h.start(1);
        h.ticks(1, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(2, stallFrom + 31 * TICK);
        h.now = stallFrom + 48 * TICK;
        for (int i = 0; i < 32; i++) {
            h.view.tickEnd(UNSLOWED, 0, h.now);
            h.now += TICK;
        }
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().expected(), 1e-9);
        assertEquals(31, h.last().debt(), 1e-9);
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
    void aLateFrameReleasesInItsFirstTick() {
        // Minecraft#runTick: 8 ticks are due after 8.5 periods. The first releases, all 8 travel unslowed.
        var h = releasedInALateFrame(8.5, 8, SLOWED);
        assertEquals(USING_TICKS, h.last().ticks());
        assertEquals(0.5, h.last().debt(), 1e-9);
        assertEquals(1, h.finished.size());
    }

    @Test
    void aSwapOrSlotChangeOrTheServersEndInALateFrameLeavesTheSame() {
        for (int stop = 0; stop < 3; stop++) {
            var h = pressed(SLOWED);
            h.now += 17 * TICK / 2;
            if (stop == 0) h.view.swapHands(h.now);
            else if (stop == 1) h.view.selectSlot(3, 0, h.now);
            else {
                h.view.serverFlags(false, false, 9, h.now - 1);
                h.view.acknowledge(9, h.now);
            }
            for (int i = 0; i < 8; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
            h.ticks(2, UNSLOWED, false);
            assertEquals(0.5, h.last().debt(), 1e-6);
        }
    }

    @Test
    void dueTicksThatNeverArriveStayOwed() {
        assertEquals(7.5, releasedInALateFrame(8.5, 1, SLOWED).last().debt(), 1e-9);
        assertEquals(7.5, releasedInALateFrame(8.5, 0, SLOWED).last().debt(), 1e-9);
    }

    @Test
    void ticksOnTimeBehindTheReleaseAreNoLateFrames() {
        var h = releasedInALateFrame(8.5, 0, SLOWED);
        h.ticks(20, UNSLOWED, false);
        assertEquals(7.5, h.last().debt(), 1e-9);
        assertEquals(1, h.finished.size());
    }

    @Test
    void unslowedTicksBeforeALateFrameStayOwed() {
        var h = pressed(UNSLOWED);
        h.now += 7 * TICK / 2;
        h.view.release(h.now);
        for (int i = 0; i < 40; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        assertEquals(USING_TICKS, h.last().debt(), 1e-9);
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

    @Test
    void anAnswerProvesAFrame() {
        var h = pressed(SLOWED);
        for (int i = 0; i < 17; i++) {
            h.now += TICK / 2;
            h.view.acknowledge(100 + i, h.now);
        }
        h.view.release(h.now);
        for (int i = 0; i < 8; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        h.ticks(2, UNSLOWED, false);
        assertEquals(7.5, h.last().debt(), 1e-9);
    }

    @Test
    void anAnswerInTheLateFrameProvesNoEarlierOne() {
        var h = pressed(SLOWED);
        h.view.acknowledge(100, h.now);
        h.now += 17 * TICK / 2;
        for (int i = 0; i < 5; i++) h.view.acknowledge(101 + i, h.now);
        h.view.release(h.now);
        for (int i = 0; i < 8; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        assertEquals(0.5, h.ticksThen(2).debt(), 1e-9);
    }

    @Test
    void theNextUsesOwnTicksDoNotPayForTheLastTwice() {
        var h = pressed(SLOWED);
        h.now += 17 * TICK / 2;
        h.view.release(h.now);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.use(false, 2, h.now, List.of());
        for (int i = 0; i < 6; i++) h.view.tickEnd(SLOWED, 0, h.now);
        assertEquals(6.5, h.last().debt(), 1e-9);
    }

    @Test
    void aLateFrameInAUseConfirmedAfterItsReleaseCountsTheSame() {
        var h = new Harness();
        h.view.use(false, 1, h.now, List.of());
        h.view.tickEnd(SLOWED, 0, h.now);
        h.ticks(USING_TICKS - 1, SLOWED, false);
        h.now += 17 * TICK / 2;
        h.view.release(h.now);
        for (int i = 0; i < 8; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        h.ticks(3, UNSLOWED, false);
        h.view.serverFlags(true, false, 1, h.now);
        assertEquals(0.5, h.last().debt(), 1e-9);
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
    void anEndProcessedAheadOfTheLateTickEndCountsItsStall() {
        // Minecraft#runTick handles the queued packets, then runs at most 10 due ticks and drops the rest.
        for (boolean pressesAgain : new boolean[] {false, true}) {
            var h = endedByTheFirstPacketBehindAStall(48, 22, pressesAgain, 10);
            assertEquals(1, h.finished.size());
            assertEquals(11, h.last().expected(), 1e-9);
            assertEquals(10, h.last().ticks());
            assertEquals(1, totalDebt(h), 1e-9);
        }
    }

    @Test
    void ticksWithheldUntilTheEndIsProcessedStillPayForTheStall() {
        for (boolean pressesAgain : new boolean[] {false, true}) {
            assertEquals(1 + 21, totalDebt(endedByTheFirstPacketBehindAStall(48, 22, pressesAgain, 48)), 1e-9);
            assertEquals(1 + 5, totalDebt(endedByTheFirstPacketBehindAStall(48, 22, pressesAgain, 15)), 1e-9);
        }
    }

    @Test
    void withheldTicksSentABitFasterThanTheClockPayForTheStall() {
        var h = endedByTheFirstPacketBehindAStall(48, 22, false, 0);
        for (int i = 0; i < 40; i++) {
            h.view.tickEnd(UNSLOWED, 0, h.now);
            h.now += TICK / 2;
        }
        assertEquals(1 + 10.5, totalDebt(h), 1e-9);
    }

    @Test
    void ordinaryTicksBehindAStall() {
        var h = endedByTheFirstPacketBehindAStall(48, 22, false, 10);
        h.ticks(100, UNSLOWED, false);
        assertEquals(1, totalDebt(h), 1e-9);
    }

    @Test
    void aSecondStallKeepsTheFirstOnesWithheldTicksOwed() {
        var h = endedByTheFirstPacketBehindAStall(48, 22, false, 0);
        h.start(3);
        h.ticks(1, SLOWED, false);
        long stallFrom = h.now;
        h.view.serverComplete(4, stallFrom + 16 * TICK);
        h.now = stallFrom + 17 * TICK;
        h.view.acknowledge(4, h.now);
        double before = totalDebt(h);
        for (int i = 0; i < 48; i++) h.view.tickEnd(UNSLOWED, 0, h.now);
        assertEquals(21 + 15, totalDebt(h) - before, 1e-9);
    }

    @Test
    void anEndProcessedWithinOneFramesTicksCountsNoStall() {
        var h = endedByTheFirstPacketBehindAStall(10, 10, false, 1);
        h.ticks(1, UNSLOWED, false);
        assertEquals(20, h.last().expected(), 1e-9);
        assertEquals(10, h.last().debt(), 1e-9);
    }

    @Test
    void anUnfinishedUseExcludesOnlyTheStallItsProvenClockReached() {
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, true);
        long stallFrom = h.now;
        h.now += 48 * TICK;
        h.view.tickEnd(SLOWED, stallFrom + 20 * TICK, h.now);
        // The clock reached 20 periods into the stall; one of them is charged back by the late tick end.
        assertEquals(11, h.progress.getLast().expected(), 1e-9);
    }

    @Test
    void theConfiguredChargeScalesTheExpectedTicks() {
        var h = new Harness();
        h.view.charge(0.95);
        h.start(1);
        h.now += 40 * TICK;
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(38, h.last().expected(), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> h.view.charge(-0.1));
    }

    @Test
    void halfRateTickingPaysHalfTheUse() {
        var h = new Harness();
        h.start(1);
        for (int i = 0; i < 16; i++) {
            h.now += 2 * TICK;
            h.view.tickEnd(SLOWED, 0, h.now);
        }
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        h.ticks(1, UNSLOWED, false);
        assertEquals(16, h.last().debt(), 1e-9);
    }

    @Test
    void unslowedTicksDuringAServerUseAreNotPayment() {
        // The client model can believe it is not using (a desynchronized item); the server still is.
        var h = new Harness();
        h.start(1);
        h.ticks(32, UNSLOWED, true);
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().unslowed());
        assertEquals(32, h.last().debt(), 1e-9);
    }

    @Test
    void crossbowChargeIsMeasuredUntilTheReleaseArrives() {
        var cheat = new Harness();
        cheat.profile = CROSSBOW;
        cheat.start(1);
        cheat.now += 25 * TICK;
        cheat.view.release(cheat.now);
        assertEquals(25, cheat.last().debt(), 1e-9);

        var legit = new Harness();
        legit.profile = CROSSBOW;
        legit.start(1);
        legit.ticks(25, SLOWED, true);
        legit.view.release(legit.now);
        assertEquals(0, legit.last().debt(), 1e-9);
    }

    @Test
    void anAcknowledgementWithoutTheFlagRejectsTheUse() {
        var h = new Harness();
        h.view.use(false, 5, h.now, List.of());
        h.ticks(3, UNSLOWED, true);
        h.view.serverAck(5);
        assertFalse(h.view.tracking());
        h.view.release(h.now);
        // A later plugin start is bounded by its own observation, not the rejected packet.
        h.now += 10 * TICK;
        h.view.serverFlags(true, false, 1, h.now);
        h.view.acknowledge(1, h.now);
        h.view.serverFlags(false, false, ServerItemUseView.NO_PROOF, h.now + 4 * TICK);
        // Four periods, less the one a server-started use is not charged.
        assertEquals(3, h.last().expected(), 1e-9);
        assertEquals(0, h.last().ticks());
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

    /** {@code count} client tick ends a period apart from {@code first}. */
    private static void clientTicks(Harness h, ServerItemUseView.Evidence evidence, double first, int count) {
        for (int tick = 0; tick < count; tick++) tickEnds(h, evidence, first + 50.0 * tick);
    }

    /**
     * A golden apple eaten while the server sends the use's acknowledgement before its flag in one flush, and the
     * client answers the flag's proof 1.4 s late. Times in milliseconds.
     */
    private static Harness acknowledgedBeforeItsFlag(ServerItemUseView.Evidence evidence) {
        var h = new Harness();
        h.view.charge(0.95);
        h.view.use(false, 81, ms(10), List.of());
        clientTicks(h, evidence, 10, 1);
        h.view.serverAck(81);
        h.view.serverFlags(true, false, 1, ms(40));
        clientTicks(h, evidence, 60, 28);
        h.view.acknowledge(1, ms(1440));
        clientTicks(h, evidence, 1460, 3);
        h.view.serverComplete(2, ms(1590));
        clientTicks(h, evidence, 1610, 1);
        h.view.serverFlags(false, false, 3, ms(1640));
        clientTicks(h, evidence, 1660, 4);
        h.view.acknowledge(2, ms(1840));
        return h;
    }

    @Test
    void anAcknowledgementBeforeTheFlagLeavesTheClientUsingFromItsPress() {
        var h = acknowledgedBeforeItsFlag(SLOWED);
        assertEquals(1, h.finished.size());
        assertEquals((1590.0 - 40.0) * 0.95 / 50, h.last().expected(), 1e-6);
        assertEquals(36, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertTrue(h.last().debt() < 0);
    }

    @Test
    void anUnslowedClientStillPaysForAUseAcknowledgedBeforeItsFlag() {
        var h = acknowledgedBeforeItsFlag(UNSLOWED);
        assertEquals(36, h.last().ticks());
        assertEquals(36, h.last().unslowed());
        assertEquals((1590.0 - 40.0) * 0.95 / 50, h.last().debt(), 1e-6);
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

    @Test
    void unslowedTapsAcknowledgedBeforeTheirFlagsAreOwed() {
        assertEquals(30 * 0.4, debt(taps(30, true, UNSLOWED)), 1e-6);
        // A tick without movement evidence pays for nothing.
        assertEquals(30 * 0.4, debt(taps(30, true, null)), 1e-6);
    }

    @Test
    void aSlowedPressPaysForNoTickOfTheUseItPrecedes() {
        var h = new Harness();
        h.view.use(false, 1, h.now, List.of());
        h.view.tickEnd(SLOWED, 0, h.now);
        h.view.serverAck(1);
        h.view.serverFlags(true, false, 1, h.now + 6 * TICK / 10);
        h.ticks(20, UNSLOWED, false);
        h.view.release(h.now);
        assertEquals(20, h.last().unslowed());
        // 19.4 periods from the flag. The press's tick pays for the 0.4 before the next tick end.
        assertEquals(19, h.last().debt(), 1e-6);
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

    @Test
    void anAcknowledgedPressOfAnUnreadClientVersionDoesNotCarryIntoALaterFlag() {
        var h = new Harness();
        h.view.use(false, 5, h.now, List.of());
        h.ticks(1, SLOWED, true);
        h.view.serverAck(5, false);
        assertClientRestartsAtProof(h, false);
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

    @Test
    void aPressAfterTheClientProcessedTheClearStillCarriesIntoItsFlag() {
        var h = pressedBeforeAnEarlierClear(true);
        assertTrue(h.traced("still using its acknowledged press"));
        assertEquals(2, h.last().ticks());
        assertEquals(1, h.last().unslowed());
        // The slowed tick of the press pays until the first tick end after the flag.
        assertEquals((390.0 - 290.0) * 0.95 / 50 - 1, h.last().debt(), 1e-6);
    }

    @Test
    void aClearSentBetweenThePressAndItsFlagStopsTheClientsUse() {
        var h = acknowledgedPress(false);
        h.view.serverFlags(false, false, 9, h.now);
        assertClientRestartsAtProof(h, false);
        var beforeAck = new Harness();
        beforeAck.view.use(false, 5, beforeAck.now, List.of(ItemUtil.modelItems().stack("minecraft:apple", 1)));
        beforeAck.view.serverFlags(false, false, 9, beforeAck.now);
        beforeAck.view.serverAck(5);
        assertClientRestartsAtProof(beforeAck, false);
    }

    @Test
    void aPressTheClientsStackCannotStartDoesNotCarryIntoALaterFlag() {
        var h = new Harness();
        h.view.use(false, 5, h.now, List.of(), false);
        h.ticks(1, SLOWED, true);
        h.view.serverAck(5);
        h.view.serverFlags(true, false, 1, h.now);
        assertTrue(h.traced("the client starts at proof 1"));
    }

    /**
     * A use the server started in the offhand that the player is not holding, in microseconds: the clear and
     * the flag at their sends, the two tick ends the client sent before it handled them, their pongs, and the
     * release Minecraft#handleKeybinds sends at the next tick, before that tick travels.
     */
    private static ServerItemUseView.Outcome serverStartedTap(
            long clear, long flag, long end1, long end2, long clearPong, long flagPong, long release) {
        var h = new Harness();
        h.view.charge(0.95);
        h.view.serverFlags(false, true, 1, clear * 1000);
        h.view.serverFlags(true, true, 2, flag * 1000);
        // Every ping acknowledged by these tick ends was sent before the flag.
        h.view.tickEnd(SLOWED, clear * 1000, end1 * 1000);
        h.view.tickEnd(SLOWED, clear * 1000, end2 * 1000);
        h.view.acknowledge(1, clearPong * 1000);
        h.view.acknowledge(2, flagPong * 1000);
        h.view.release(release * 1000);
        assertEquals(1, h.finished.size());
        assertTrue(h.traced("without a use packet"));
        return h.last();
    }

    @Test
    void aServerStartedUseTheClientReleasesAtItsNextTickOwesNothing() {
        // An Interaction click makes the server start a golden carrot in the offhand; each release arrives 2.8 to
        // 2.9 periods after its flag, at the client's next tick, with two tick ends between.
        // Microseconds from the flag to the release.
        for (long wait : new long[] {138_000, 142_000, 146_000}) {
            long clear = wait * 20;
            long flag = clear + 1000;
            long release = flag + wait;
            var outcome = serverStartedTap(
                    clear, flag, flag + wait / 3, flag + wait * 2 / 3, release - 20_000, release - 19_900, release);
            // Both tick ends precede the client's processing of the flag, so it was not using in either.
            assertEquals(0, outcome.ticks());
            assertEquals(0, outcome.debt(), 1e-9);
        }
    }

    @Test
    void aServerStartedUseIsStillChargedPastItsOneUnalignedPeriod() {
        // Stalled through the whole consumption: only the period between two ticks is not charged.
        var stalled = new Harness();
        stalled.view.serverFlags(true, false, 1, stalled.now);
        stalled.view.acknowledge(1, stalled.now);
        stalled.now += 32 * TICK;
        stalled.view.serverComplete(2, stalled.now);
        stalled.view.acknowledge(2, stalled.now);
        assertEquals(31, stalled.last().debt(), 1e-9);

        // Moving unslowed through it pays nothing either.
        var unslowed = new Harness();
        unslowed.view.serverFlags(true, false, 1, unslowed.now);
        unslowed.view.acknowledge(1, unslowed.now);
        unslowed.ticks(32, UNSLOWED, true);
        unslowed.view.serverComplete(2, unslowed.now);
        unslowed.view.acknowledge(2, unslowed.now);
        assertEquals(32, unslowed.last().unslowed());
        assertEquals(31, unslowed.last().debt(), 1e-9);
    }

    @Test
    void theUnalignedPeriodOfAServerStartedUseIsNeverCredit() {
        // 2.3 periods against two slowed ticks: the 0.3 is not charged, and nothing is left over.
        var partial = new Harness();
        partial.view.serverFlags(true, false, 1, partial.now);
        partial.ticks(2, SLOWED, true);
        partial.view.release(partial.now + 3 * TICK / 10);
        assertEquals(0, partial.last().debt(), 1e-9);

        // Three slowed ticks in 2.5 periods were already half a tick of credit, and stay that.
        var paid = new Harness();
        paid.view.serverFlags(true, false, 1, paid.now);
        paid.now -= TICK / 2;
        paid.ticks(3, SLOWED, true);
        paid.view.release(paid.now);
        assertEquals(2.5, paid.last().expected(), 1e-9);
        assertEquals(-0.5, paid.last().debt(), 1e-9);
    }

    @Test
    void aUseTheClientStartedIsChargedToItsReleaseInFull() {
        var h = new Harness();
        h.start(1);
        h.ticks(2, SLOWED, true);
        h.view.release(h.now + 9 * TICK / 10);
        assertEquals(2.9, h.last().expected(), 1e-9);
        assertEquals(0.9, h.last().debt(), 1e-9);
    }

    @Test
    void aCompletionEndsTheUseHoweverSoonItComes() {
        // A server behind on its ticks runs them back to back. ServerPlayer#completeUsingItem sends event 9 for the use
        // it completes, and this server sends no flag clear behind it.
        var h = new Harness();
        h.start(1);
        h.ticks(10, SLOWED, true);
        h.view.serverComplete(9, h.now);
        h.ticks(2, SLOWED, true);
        h.view.acknowledge(9, h.now);
        h.ticks(60, UNSLOWED, true);
        assertEquals(1, h.finished.size());
        assertTrue(h.progress.stream().allMatch(outcome -> outcome.debt() <= 0));
        assertEquals(10, h.last().expected(), 1e-6);
        assertEquals(0, h.last().unslowed());
        assertEquals(-2, h.last().debt(), 1e-6);
    }

    @Test
    void aSoonCompletionLeavesTheNextUseItsOwnTime() {
        var h = new Harness();
        h.start(1);
        h.ticks(5, SLOWED, true);
        h.view.serverComplete(9, h.now);
        h.view.acknowledge(9, h.now);
        h.start(2);
        h.ticks(10, SLOWED, true);
        assertNotNull(h.view.activeItem(false));
        h.view.release(h.now);
        assertEquals(2, h.finished.size());
        assertEquals(10, h.last().expected(), 1e-6);
        assertEquals(10, h.last().ticks());
    }

    @Test
    void theClearFollowingAStopNeverEndsTheNextUse() {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(25, SLOWED, true);
        h.view.release(h.now);
        assertEquals(1, h.finished.size());
        // The release's own flag clear, observed after the next use packet arrived.
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(false, false, 3, h.now + 1);
        assertEquals(1, h.finished.size());
        h.view.serverFlags(true, false, 4, h.now + 2);
        h.ticks(10, SLOWED, true);
        assertNotNull(h.view.activeItem(false));
        h.view.release(h.now);
        assertEquals(2, h.finished.size());
        assertEquals(10, h.last().ticks());
    }

    @Test
    void aStartMergedWithThePreviousStopConsumesNoLaterClear() {
        var h = new Harness();
        h.start(1);
        h.ticks(32, SLOWED, true);
        h.view.serverComplete(2, h.now);
        // ServerPlayer#completeUsingItem and the next use ran before one level tick: only the
        // flag set is sent, so the next clear belongs to the new use.
        h.view.use(false, 2, h.now, List.of());
        assertEquals(1, h.finished.size());
        h.view.serverFlags(true, false, 3, h.now + 1);
        h.ticks(4, SLOWED, true);
        h.view.serverFlags(false, false, 4, h.now);
        h.view.acknowledge(4, h.now);
        assertEquals(2, h.finished.size());
        assertEquals(4, h.last().ticks());
    }

    @Test
    void anUnfinishedUseIsSettledAgainstTheProvenClientClock() {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 72000, "minecraft:shield");
        h.start(1);
        // Transactions keep being acknowledged while no client tick is claimed.
        h.clock = h.now + 20 * TICK;
        h.settle = true;
        h.view.tickEnd(SLOWED, h.clock, h.now);
        assertEquals(1, h.progress.size());
        assertEquals(20, h.progress.getLast().expected(), 1e-9);
        assertEquals(1, h.progress.getLast().ticks());
        // Settled debt is not charged again at the end.
        h.view.release(h.clock);
        assertEquals(0, h.last().expected(), 1e-9);
        assertEquals(0, h.last().ticks());
    }

    @Test
    void aSlotSwitchEndsMainHandUseAndItsLastLocalTickIsNotDebt() {
        var h = new Harness();
        h.view.selectSlot(0, 0, h.now);
        h.start(1);
        h.ticks(10, SLOWED, true);
        h.ticks(1, UNSLOWED, true);
        h.view.selectSlot(0, 0, h.now);
        assertTrue(h.finished.isEmpty());
        h.view.selectSlot(4, 0, h.now);
        assertEquals(11, h.last().ticks());
        assertEquals(0, h.last().unslowed());
    }

    @Test
    void offhandUseSurvivesSlotSwitchesButNotHandSwaps() {
        var h = new Harness();
        h.view.use(true, 1, h.now, List.of());
        h.view.serverFlags(true, true, 1, h.now);
        h.ticks(3, SLOWED, true);
        h.view.selectSlot(3, 0, h.now);
        assertTrue(h.finished.isEmpty());
        h.view.swapHands(h.now);
        assertEquals(3, h.last().ticks());
    }

    @Test
    void aStopBeforeTheConfirmingFlagClosesTheUseAtThatPacket() {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.view.use(false, 1, h.now, List.of());
        h.ticks(5, SLOWED, true);
        h.view.release(h.now);
        h.ticks(3, UNSLOWED, true);
        h.view.serverFlags(true, false, 1, h.now);
        assertEquals(5, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(5, h.last().expected(), 1e-9);
        // Its clear was owed and is consumed.
        h.view.serverFlags(false, false, 2, h.now);
        assertEquals(1, h.finished.size());
    }

    /** Ticks where the client view holds (or lost) the used item before each tick. */
    private static void ticks(Harness h, int count, boolean holds, ServerItemUseView.Evidence evidence) {
        for (int i = 0; i < count; i++) {
            h.view.clientHolds(holds);
            h.ticks(1, evidence, true);
        }
    }

    @Test
    void aLocalStopConfirmedByTheServerEndsTheUseAfterTheLastHeldTick() {
        var h = new Harness();
        h.start(1);
        ticks(h, 6, true, SLOWED);
        // A click moved the apple out: the client is unslowed until the server's clear.
        ticks(h, 3, false, UNSLOWED);
        assertTrue(h.finished.isEmpty());
        h.view.serverFlags(false, false, 5, h.now);
        assertEquals(6, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(6, h.last().expected(), 1e-9);
        assertFalse(h.view.tracking());
    }

    @Test
    void theServerSendingTheItemBackRefutesALocalStop() {
        var h = new Harness();
        h.start(1);
        ticks(h, 6, true, SLOWED);
        ticks(h, 2, false, UNSLOWED);
        // handleContainerClick corrected the rejected claim; the client does not resume using.
        h.view.serverKeepsItem("server sent slot");
        ticks(h, 24, false, UNSLOWED);
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().ticks());
        assertEquals(26, h.last().unslowed());
        assertEquals(26, h.last().debt(), 1e-9);
        assertTrue(h.traced("t=6 client view lost minecraft:golden_apple: tentative local stop at +300.0ms"));
        assertTrue(h.traced("server sent slot: server keeps minecraft:golden_apple, local stop refuted"));
        assertTrue(h.traced("proof 2 acknowledged"));
    }

    @Test
    void theItemReturnedToAHandTheServerEmptiedAsksForTheUseFlagsOnce() {
        var h = new Harness();
        h.start(1);
        ticks(h, 2, true, SLOWED);
        // A kit reload: the hand is emptied and refilled between two server entity ticks.
        h.view.serverTookItem("server sent slot");
        assertTrue(h.view.serverReturnedItem("server sent slot"));
        assertFalse(h.view.serverReturnedItem("server sent slot"));
        h.view.serverTookItem("server sent slot");
        assertTrue(h.view.serverReturnedItem("server sent slot"));
        assertTrue(h.traced("server sent slot: the used hand no longer holds minecraft:golden_apple"));
    }

    @Test
    void theItemReturnedAfterALocalStopAsksForTheUseFlags() {
        var h = new Harness();
        h.start(1);
        ticks(h, 2, true, SLOWED);
        ticks(h, 1, false, UNSLOWED);
        assertTrue(h.view.serverReturnedItem("server sent slot"));
        assertTrue(h.traced("server sent slot: server keeps minecraft:golden_apple, local stop refuted"));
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
    void aUseTheServerKeptThroughAnEmptiedHandStaysCharged() {
        var h = new Harness();
        h.start(1);
        ticks(h, 2, true, SLOWED);
        h.view.serverTookItem("server sent slot");
        assertTrue(h.view.serverReturnedItem("server sent slot"));
        // The client stopped on the emptied hand and ignores the resent flags.
        ticks(h, 30, false, UNSLOWED);
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().ticks());
        assertEquals(30, h.last().unslowed());
        assertEquals(30, h.last().debt(), 1e-9);
    }

    @Test
    void aRefutedLocalStopCannotBeConfirmedByALaterStop() {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(0.2F, 72000, "minecraft:shield");
        h.start(1);
        ticks(h, 4, true, SLOWED);
        ticks(h, 1, false, UNSLOWED);
        h.view.serverKeepsItem("server sent slot");
        ticks(h, 40, false, UNSLOWED);
        h.view.serverFlags(false, false, 7, h.now);
        h.view.acknowledge(7, h.now);
        assertEquals(45, h.last().ticks());
        assertEquals(41, h.last().unslowed());
    }

    @Test
    void completionRefutesALocalStop() {
        var h = new Harness();
        h.start(1);
        ticks(h, 2, true, SLOWED);
        ticks(h, 30, false, UNSLOWED);
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(30, h.last().unslowed());
    }

    @Test
    void aClientThatNeverHeldTheUsedItemCannotStopLocally() {
        // A client-view inventory desynchronized before the use: the server uses the item regardless.
        var h = new Harness();
        h.start(1);
        ticks(h, 32, false, UNSLOWED);
        h.view.serverFlags(false, false, 3, h.now);
        h.view.acknowledge(3, h.now);
        assertEquals(32, h.last().unslowed());
        assertEquals(32, h.last().debt(), 1e-9);
    }

    @Test
    void regainingTheItemClientSideRefutesALocalStop() {
        var h = new Harness();
        h.start(1);
        ticks(h, 3, true, SLOWED);
        ticks(h, 1, false, UNSLOWED);
        ticks(h, 5, true, UNSLOWED);
        h.view.serverFlags(false, false, 4, h.now);
        h.view.acknowledge(4, h.now);
        assertEquals(9, h.last().ticks());
        assertEquals(6, h.last().unslowed());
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

    @Test
    void aSlowerTickRateLowersTheExpectation() {
        var h = new Harness();
        h.start(1);
        h.view.period(2 * TICK);
        h.now += 64 * TICK;
        h.view.serverComplete(2, h.now);
        h.view.acknowledge(2, h.now);
        assertEquals(32, h.last().expected(), 1e-9);
    }

    @Test
    void aUseWithoutSlowdownIsNeverCharged() {
        var h = new Harness();
        h.profile = new ServerItemUseView.Profile(1F, 72000, "minecraft:iron_spear");
        h.start(1);
        h.now += 40 * TICK;
        h.view.release(h.now);
        assertTrue(h.finished.isEmpty());
    }

    @Test
    void usePacketsWhileTheServerIsUsingAreIgnored() {
        var h = new Harness();
        h.start(1);
        h.ticks(4, SLOWED, true);
        h.view.use(true, 2, h.now, List.of());
        h.view.serverAck(2);
        h.ticks(28, SLOWED, true);
        h.view.serverComplete(3, h.now);
        h.view.acknowledge(3, h.now);
        assertEquals(32, h.last().ticks());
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
    void aPauseWithoutTicksLeavesNoDueTicksBehindTheUsesEnd() {
        // The pause took its 8 periods out of the use: the ticks due in them pay for no other time of it.
        var h = restartedBehindAGap(9, UNSLOWED, 8, 8);
        frame(h, 1, SLOWED);
        var outcome = releasedIntoTheFrame(h, 8);
        assertEquals(9, outcome.expected(), 1e-9);
        assertEquals(8, outcome.debt(), 1e-9);
    }

    @Test
    void aPauseWithoutTicksIsNotAlsoAStall() {
        var h = restartedBehindAGap(20, UNSLOWED, 15, 15);
        h.now += TICK;
        frame(h, 1, SLOWED);
        var outcome = releasedIntoTheFrame(h, 0);
        assertEquals(21, outcome.expected(), 1e-9);
        assertEquals(20, outcome.debt(), 1e-9);
    }

    @Test
    void aLateFrameLongerThanThePause() {
        // 3 of 8 periods are the pause. The frame then releases in its first tick and runs the other due ticks.
        var outcome = releasedIntoTheFrame(restartedBehindAGap(9, SLOWED, 3, 8), 8);
        assertEquals(9, outcome.ticks());
        assertEquals(1, outcome.debt(), 1e-9);
    }

    /** A stall of 20 periods that began in the pause, a full frame behind it and a tick the frame's leftover made due. */
    private static Harness fullFrameBehindAStallInThePause() {
        var h = restartedBehindAGap(9, SLOWED, 3, 20);
        frame(h, 10, SLOWED);
        h.now += 3 * TICK / 10;
        frame(h, 1, SLOWED);
        h.now += 7 * TICK / 10;
        frame(h, 1, SLOWED);
        return h;
    }

    @Test
    void aFullFrameBehindAStallInThePause() {
        var h = fullFrameBehindAStallInThePause();
        h.ticks(3, SLOWED, false);
        assertEquals(0, releasedIntoTheFrame(h, 0).debt(), 1e-9);
    }

    @Test
    void twoLateFramesBehindAPauseCountTheirTicksOnce() {
        for (var evidence : List.of(SLOWED, UNSLOWED)) {
            var h = restartedBehindAGap(9, SLOWED, 3, 3);
            h.ticks(1, evidence, false);
            for (int due : new int[] {4, 5}) {
                h.now += due * TICK;
                frame(h, due, evidence);
            }
            var outcome = releasedIntoTheFrame(h, 5);
            assertEquals(19, outcome.expected(), 1e-6);
            assertEquals(evidence == SLOWED ? 0 : 10, outcome.debt(), 1e-6);
        }
    }

    @Test
    void aSecondLateFrameBehindAStall() {
        var h = fullFrameBehindAStallInThePause();
        h.now += 6 * TICK;
        frame(h, 6, SLOWED);
        h.ticks(3, SLOWED, false);
        // The third late frame releases in its first tick, half a period past the last due one.
        h.now += 13 * TICK / 2;
        var outcome = releasedIntoTheFrame(h, 6);
        assertEquals(0, outcome.unslowed());
        assertEquals(1.5, outcome.debt(), 1e-6);
    }

    @Test
    void ticksWithheldThroughAStallPayForItBehindALaterLateFrameToo() {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.now += 48 * TICK;
        frame(h, 1, SLOWED);
        h.now += 6 * TICK;
        // 6 of the 40 ticks were due since the late tick end; the other 34 were withheld through the stall.
        frame(h, 40, UNSLOWED);
        var outcome = releasedIntoTheFrame(h, 0);
        assertEquals(10 + 1 + 6 + 34, outcome.expected(), 1e-6);
        assertEquals(40, outcome.debt(), 1e-6);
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
    void aStallTheClientTicksBehindInThePauseIsChargedByTheTicksSentForIt() {
        var outcome = tickedInThePauseBehindAGap(22, 1, 0, SLOWED).last();
        // The use's two periods. The late tick is the pause's own.
        assertEquals(2, outcome.expected(), 1e-9);
        assertEquals(2, outcome.ticks());
        assertEquals(0, outcome.debt(), 1e-9);
    }

    @Test
    void ticksWithheldUntilThePausePayForTheStall() {
        // 22 periods less the one between the clear and the flag, whichever side of the flag's answer they arrive on.
        for (int inPause : new int[] {1, 5, 21, 22, 40}) {
            var outcome = tickedInThePauseBehindAGap(22, inPause, 40 - inPause, UNSLOWED)
                    .last();
            assertEquals(2 + 21, outcome.expected(), 1e-9);
            assertEquals(outcome.expected(), outcome.debt(), 1e-9);
        }
    }

    /**
     * A running use whose packets the network holds and delivers at once: {@code before} slowed ticks, the answer to an
     * earlier use's clear, {@code pause} ticks out of the use, the answer to its flag, {@code after} slowed ticks.
     */
    private static double heldAcrossAPause(int before, int pause, int after) {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, false);
        h.view.release(h.now);
        h.view.serverFlags(false, false, 5, h.now);
        h.now += pause * TICK;
        h.view.tickEnd(UNSLOWED, 0, h.now);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 6, h.now);
        h.ticks(2, SLOWED, false);
        h.now += (before + pause + after) * TICK;
        frame(h, before, SLOWED);
        h.view.acknowledge(5, h.now);
        frame(h, pause, UNSLOWED);
        h.view.acknowledge(6, h.now);
        frame(h, after, SLOWED);
        h.view.release(h.now);
        h.ticks(3, UNSLOWED, false);
        return h.last().debt();
    }

    @Test
    void ticksOfAPauseBehindAStallAreNotOwed() {
        for (int before : new int[] {0, 1, 2, 5, 10})
            for (int pause : new int[] {1, 2, 3, 4, 6, 8})
                for (int after : new int[] {5, 15}) {
                    // A hold of one frame's ticks opens no stall.
                    if (before + pause + after <= 10) continue;
                    String held = before + ", " + pause + ", " + after;
                    assertEquals(0, Math.max(0, heldAcrossAPause(before, pause, after)), 1e-9, held);
                }
    }

    @Test
    void aStallInThePauseExcludesNoTimeTwice() {
        for (double gap : new double[] {9, 11, 12, 22, 60}) {
            var paused = tickedInThePauseBehindAGap(gap, 1, 0, SLOWED).last();
            assertEquals(gap <= 10 ? 2 + gap - 1 : 2, paused.expected(), 1e-9);
        }
    }

    /**
     * As {@link #tickedInThePauseBehindAGap}, but the first late tick selects another slot or swaps hands, which it
     * sends ahead of its tick end.
     */
    private static Harness stoppedInThePauseBehindAGap(
            double gap, boolean swap, int behind, ServerItemUseView.Evidence evidence) {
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
        if (swap) h.view.swapHands(h.now);
        else h.view.selectSlot(1, 0, h.now);
        frame(h, behind, UNSLOWED);
        h.view.acknowledge(6, h.now);
        h.ticks(3, UNSLOWED, false);
        return h;
    }

    @Test
    void aStopSentBeforeItsLateTickEndInThePauseOpensTheStall() {
        for (boolean swap : new boolean[] {false, true}) {
            var outcome = stoppedInThePauseBehindAGap(22, swap, 1, SLOWED).last();
            // As for a late tick end: the use's two periods.
            assertEquals(2, outcome.expected(), 1e-9);
            assertEquals(0, outcome.debt(), 1e-9);
        }
    }

    @Test
    void anUnslowedUseStoppedInThePauseBehindAStallIsOwed() {
        for (boolean swap : new boolean[] {false, true}) {
            var outcome = stoppedInThePauseBehindAGap(22, swap, 1, UNSLOWED).last();
            assertEquals(2, outcome.unslowed());
            assertEquals(2, outcome.debt(), 1e-9);
        }
    }

    @Test
    void aStopInThePauseBehindAGapOfOneFrameOpensNoStall() {
        var outcome = stoppedInThePauseBehindAGap(9, false, 9, SLOWED).last();
        assertEquals(2 + 9 - 1, outcome.expected(), 1e-9);
    }

    @Test
    void theConfirmingFlagRestartsAUsePausedByAStaleClear() {
        var h = pausedThreeTicksAfterTheClear(CROSSBOW);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(6, h.now);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        assertEquals(2, h.finished.size());
        assertEquals(11, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void aPauseHeldPastTheSendGapIsCharged() {
        var h = pausedThreeTicksAfterTheClear(CROSSBOW);
        // No confirming flag is acknowledged while the client moves unslowed.
        h.ticks(20, UNSLOWED, true);
        h.view.selectSlot(1, 0, h.now);
        // Only the three-tick send gap between the clear and the flag is excluded.
        assertEquals(18, h.last().expected(), 1e-9);
        assertEquals(1, h.last().ticks());
        assertEquals(17, h.last().debt(), 1e-9);
    }

    @Test
    void aCompletionDuringThePauseChargesTimePastTheSendGap() {
        var h = pausedThreeTicksAfterTheClear(FOOD);
        h.ticks(40, UNSLOWED, true);
        h.view.serverComplete(7, h.now);
        h.view.acknowledge(7, h.now);
        assertEquals(38, h.last().expected(), 1e-9);
        assertEquals(1, h.last().ticks());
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

    @Test
    void aReleaseDuringThePauseRefutesIt() {
        var h = pausedThreeTicksAfterTheClear(CROSSBOW);
        h.ticks(3, UNSLOWED, true);
        // A vanilla client only releases while using, and its restart precedes any release.
        h.view.release(h.now);
        assertEquals(4, h.last().ticks());
        assertEquals(3, h.last().unslowed());
        assertEquals(3, h.last().debt(), 1e-9);
    }

    @Test
    void aClearAcknowledgedBeforeTheNextUseStopsNothing() {
        var h = new Harness();
        h.profile = CROSSBOW;
        h.start(1);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        h.view.serverFlags(false, false, 5, h.now);
        h.view.acknowledge(5, h.now);
        h.view.use(false, 2, h.now, List.of());
        h.view.serverFlags(true, false, 6, h.now + 1);
        h.ticks(3, UNSLOWED, true);
        h.view.release(h.now);
        assertEquals(3, h.last().unslowed());
        assertEquals(3, h.last().debt(), 1e-9);
    }

    @Test
    void staleFlagClearsAcknowledgedAfterTheNextUseDoNotChargeTheClientsPause() {
        // Bow shots at ~200 ms: each release's flag clear reaches the client after
        // it sent the next use, stopping it until its use key restarts it four ticks later. Frames
        // per shot: use, stale clear acknowledged, restart use, confirming flag acknowledged, release.
        int[][] shots = {
            {2979, -1, -1, 2984, 2994},
            {2998, 2999, 3002, 3003, 3022},
            {3026, 3027, 3030, 3031, 3041},
            {3044, 3046, 3048, 3049, 3059},
            {3062, 3064, 3066, 3067, 3078},
            {3081, 3083, 3085, 3086, 3096},
            {3099, 3101, 3103, 3104, 3113},
            {3117, 3118, 3121, 3122, 3130},
            {3134, 3135, 3138, 3139, 3147},
        };
        var balance = new ItemUseBurstBalance();
        var flagged = new ArrayList<Integer>();
        int[] frame = {0};
        var view = new ServerItemUseView(
                (offhand, captured) -> new ServerItemUseView.Profile(0.2F, 72000, "minecraft:bow"),
                outcome -> {
                    if (balance.add(outcome.debt())) flagged.add(frame[0]);
                },
                outcome -> false,
                message -> {});
        view.threshold(1.0E-3);
        view.period(TICK);
        view.charge(0.95);
        int sequence = 204;
        for (frame[0] = shots[0][0]; frame[0] <= shots[shots.length - 1][4]; frame[0]++) {
            int f = frame[0];
            long now = f * TICK;
            boolean paused = false;
            for (int i = 0; i < shots.length; i++) {
                int[] shot = shots[i];
                // Proofs: 2i + 1 confirms shot i's use, 2i + 2 clears it.
                if (f == shot[1]) view.acknowledge(2 * i, now);
                if (f == shot[3]) view.acknowledge(2 * i + 1, now);
                if (f == shot[0] || f == shot[2]) view.use(false, sequence++, now, List.of());
                if (f == shot[4]) view.release(now);
                if (f == shot[0] + 1) view.serverFlags(true, false, 2 * i + 1, now);
                if (f == shot[4] + 1) view.serverFlags(false, false, 2 * i + 2, now);
                paused |= f >= shot[1] && f < shot[2];
            }
            view.tickEnd(paused ? UNSLOWED : SLOWED, 0, now + TICK / 2);
        }
        assertEquals(List.of(), flagged);
        assertTrue(balance.balance() <= 0, "balance " + balance.balance());
    }

    /** A press the client's own stack starts no use at, confirmed by the server's flag at proof 7. */
    private static Harness unstartedPress(ServerItemUseView.Profile profile) {
        var h = new Harness();
        h.profile = profile;
        h.view.use(false, 1, h.now, List.of(), false);
        h.view.serverFlags(true, false, 7, h.now + 1_000_000L);
        return h;
    }

    @Test
    void aPressTheClientsStackCannotStartIsChargedFromTheConfirmingFlagsProof() {
        var h = unstartedPress(FOOD);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        assertEquals(10, h.last().expected(), 1e-9);
        assertEquals(10, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void aTapTheClientsStackCannotStartOwesNothing() {
        var h = unstartedPress(FOOD);
        h.ticks(4, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.view.release(h.now + TICK / 3);
        assertEquals(0, h.last().ticks());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void theNextPressOfAStackThatStartsRestartsTheUnstartedUse() {
        // A crossbow the client still sees charged shoots at the press; the server starts charging.
        var h = unstartedPress(CROSSBOW);
        h.ticks(4, UNSLOWED, true);
        // The next press, ignored by the server, starts the now uncharged crossbow on the client.
        h.view.use(false, 2, h.now, List.of(), true);
        h.ticks(20, SLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(5, SLOWED, true);
        h.view.release(h.now);
        assertEquals(25, h.last().expected(), 1e-9);
        assertEquals(25, h.last().ticks());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void aPressThatStillCannotStartLeavesTheUseUnstarted() {
        var h = unstartedPress(CROSSBOW);
        h.ticks(4, UNSLOWED, true);
        h.view.use(false, 2, h.now, List.of(), false);
        h.ticks(2, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        assertEquals(10, h.last().ticks());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void aStackThatStartsAtThePressIsChargedFromThePress() {
        var h = new Harness();
        h.view.use(false, 1, h.now, List.of(), true);
        h.view.serverFlags(true, false, 7, h.now + 1_000_000L);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(10, SLOWED, true);
        h.view.release(h.now);
        assertEquals(13, h.last().ticks());
        assertEquals(3, h.last().unslowed());
        assertEquals(3, h.last().debt(), 1e-9);
    }

    @Test
    void aClientThatProcessesTheFlagAndMovesUnslowedOwesTheUse() {
        var h = unstartedPress(FOOD);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(10, UNSLOWED, true);
        h.view.release(h.now);
        assertEquals(10, h.last().ticks());
        assertEquals(10, h.last().unslowed());
        // Less the one period a flag-started use is not charged.
        assertEquals(9, h.last().debt(), 1e-9);
    }

    @Test
    void aReleaseBeforeTheProofRefutesTheUnstartedPress() {
        // A vanilla client that has not started sends no release, so the use is charged from the press.
        var h = unstartedPress(FOOD);
        h.ticks(3, UNSLOWED, true);
        h.view.release(h.now);
        assertEquals(3, h.last().ticks());
        assertEquals(3, h.last().unslowed());
        assertEquals(3, h.last().debt(), 1e-9);
    }

    @Test
    void aPluginStartIsChargedFromItsProof() {
        var h = new Harness();
        h.view.serverFlags(true, false, 7, h.now);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.ticks(10, UNSLOWED, true);
        h.view.release(h.now);
        assertEquals(10, h.last().ticks());
        assertEquals(9, h.last().debt(), 1e-9);
    }

    @Test
    void theClientsOwnUseStartFollowsItsStack() {
        var models = ItemUtil.modelItems();
        var sword = models.stack("minecraft:stone_sword", 1);
        assertFalse(ServerItemUseView.clientCanStart(sword));
        assertFalse(ServerItemUseView.clientCanStart(null));
        var consumableSword = sword.copy();
        consumableSword.components(consumableSword
                .components()
                .with("minecraft:consumable", JsonParser.parseString("{\"consume_seconds\":1.6}")));
        assertTrue(ServerItemUseView.clientCanStart(consumableSword));
        assertTrue(ServerItemUseView.clientCanStart(models.stack("minecraft:golden_apple", 1)));
        var crossbow = models.stack("minecraft:crossbow", 1);
        assertTrue(ServerItemUseView.clientCanStart(crossbow));
        var charged = crossbow.copy();
        charged.components(charged.components()
                .with(
                        "minecraft:charged_projectiles",
                        JsonParser.parseString("[{\"id\":\"minecraft:arrow\",\"count\":1}]")));
        assertFalse(ServerItemUseView.clientCanStart(charged));
    }

    @Test
    void everyStackWhoseOwnUseStartsStartsAtThePress() {
        var models = ItemUtil.modelItems();
        for (String item : List.of(
                "minecraft:golden_apple",
                "minecraft:potion",
                "minecraft:milk_bucket",
                "minecraft:shield",
                "minecraft:bow",
                "minecraft:crossbow",
                "minecraft:trident",
                "minecraft:spyglass",
                "minecraft:goat_horn",
                "minecraft:brush",
                "minecraft:bundle",
                "minecraft:ender_eye")) {
            assertTrue(ServerItemUseView.clientCanStart(models.stack(item, 1)), item);
        }
        // EnderEyeItem#use starts a use whose duration is 0.
        assertEquals(0, ClientItemUseState.duration(models.stack("minecraft:ender_eye", 1)));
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
    void aClientThatStartsAfterTheServerEndedPaysBetweenTheTwoProofs() {
        // The client processes the flag two ticks after the server's clear was sent, then the clear.
        var h = unstartedPress(SHIELD);
        h.ticks(6, UNSLOWED, true);
        h.view.serverFlags(false, false, 11, h.now);
        h.ticks(2, UNSLOWED, true);
        assertTrue(h.finished.isEmpty());
        h.view.acknowledge(7, h.now);
        h.ticks(6, SLOWED, true);
        h.view.acknowledge(11, h.now);
        assertEquals(6, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertTrue(h.last().debt() <= 0, "debt " + h.last().debt());
    }

    @Test
    void aStartAcknowledgedLateIsChargedFromTheFlagWhenTheServerEndsTheUse() {
        var late = unstartedPress(FOOD);
        late.ticks(28, UNSLOWED, true);
        late.view.acknowledge(7, late.now);
        late.ticks(4, SLOWED, true);
        late.view.serverComplete(11, late.now);
        late.view.acknowledge(11, late.now);
        assertEquals(4, late.last().ticks());
        assertEquals(26.98, late.last().debt(), 1e-9);
        // Acknowledged one round trip after the press, and slowed until the completion is processed.
        var prompt = unstartedPress(FOOD);
        prompt.ticks(3, UNSLOWED, true);
        prompt.view.acknowledge(7, prompt.now);
        prompt.ticks(29, SLOWED, true);
        prompt.view.serverComplete(11, prompt.now);
        prompt.ticks(3, SLOWED, true);
        prompt.view.acknowledge(11, prompt.now);
        assertEquals(0, prompt.last().unslowed());
        assertTrue(prompt.last().debt() <= 0, "debt " + prompt.last().debt());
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

    /**
     * A press confirmed by the flag at proof 7 and {@code ticks} unslowed ticks with the used item in the
     * client-view hand, then a tick after a click or drop takes it out of that hand.
     */
    private static Harness takenOutOfTheHand(ServerItemUseView.Profile profile, boolean clientCanStart, int ticks) {
        var h = new Harness();
        h.profile = profile;
        h.view.use(false, 1, h.now, List.of(), clientCanStart);
        h.view.serverFlags(true, false, 7, h.now + 1_000_000L);
        h.holding(ticks, true, UNSLOWED);
        h.holding(1, false, UNSLOWED);
        return h;
    }

    @Test
    void aClickOutOfTheHandBeforeTheClientStartedStopsNothingItStarted() {
        // The start's proof is acknowledged, then the server's flag clear follows the click.
        Consumer<Harness> ackThenClear = h -> {
            h.view.acknowledge(7, h.now);
            h.view.serverFlags(false, false, 11, h.now + 1_000_000L);
            h.view.acknowledge(11, h.now + 2_000_000L);
        };
        // The server's flag clear is sent before the start's proof is acknowledged.
        Consumer<Harness> clearThenAck = h -> {
            h.view.serverFlags(false, false, 11, h.now + 1_000_000L);
            h.view.acknowledge(7, h.now + 2_000_000L);
            h.view.acknowledge(11, h.now + 2_000_000L);
        };
        for (var order : List.of(ackThenClear, clearThenAck)) {
            for (var profile : List.of(SHIELD, CROSSBOW, FOOD)) {
                int ticks = profile == SHIELD ? 40 : profile == CROSSBOW ? 25 : 20;
                var pressStart = takenOutOfTheHand(profile, true, ticks);
                order.accept(pressStart);
                assertEquals(1, pressStart.finished.size());
                assertEquals(ticks, pressStart.last().debt(), 1e-9);
                var flagStart = takenOutOfTheHand(profile, false, ticks);
                order.accept(flagStart);
                assertEquals(1, flagStart.finished.size());
                assertFalse(flagStart.view.tracking());
                // From the flag's send to the clear, less the one period a flag-started use is not charged.
                assertEquals(ticks, flagStart.last().debt(), 1e-9, profile.itemKey());
            }
        }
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

    @Test
    void aSlotSelectBeforeTheFirstTickOfAFlagStartedUseExcusesNoTick() {
        // The client starts at the flag, then a scroll is sent before its next tick end.
        var h = unstartedPress(CROSSBOW);
        h.ticks(3, UNSLOWED, true);
        h.view.acknowledge(7, h.now);
        h.view.selectSlot(3, 0, h.now + 1_000_000L);
        h.view.serverFlags(false, false, 11, h.now + 2_000_000L);
        h.view.acknowledge(11, h.now + 3_000_000L);
        assertEquals(1, h.finished.size());
        assertEquals(0, h.last().ticks());
        assertEquals(0, h.last().unslowed());
        assertEquals(0, h.last().debt(), 1e-9);
    }

    @Test
    void anEmptyHandViewAtAUseItemIsNotTheStackTheClientPressed() {
        // Minecraft#startUseItem sends ServerboundUseItem only for a non-empty hand, ServerboundUseItemOn for any.
        var models = ItemUtil.modelItems();
        assertTrue(ServerItemUseView.clientCanStart(SimItemStack.EMPTY, true));
        assertTrue(ServerItemUseView.clientCanStart(null, true));
        assertFalse(ServerItemUseView.clientCanStart(SimItemStack.EMPTY, false));
        assertFalse(ServerItemUseView.clientCanStart(models.stack("minecraft:stick", 1), true));
        assertFalse(ServerItemUseView.clientCanStart(models.stack("minecraft:stone_sword", 1), true));
        assertTrue(ServerItemUseView.clientCanStart(models.stack("minecraft:golden_apple", 1), false));
    }
}
