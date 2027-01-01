package ac.cult.cultac.cloud.bans.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunningBansTest {
    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);

    private final List<ReportedBan> running = new ArrayList<>();
    private final RunningBans bans = new RunningBans(() -> List.copyOf(running), null);

    static ReportedBan ban(String id, Long end, String reason) {
        return new ReportedBan(id, new UUID(0, id.hashCode()), null, 1_000, end, reason, null, null);
    }

    private static BanSource.Changes take(RunningBans bans, long now) throws Exception {
        BanSource.Changes changes = bans.next(now);
        bans.delivered();
        return changes;
    }

    @Test
    void reportsEachBanOnceAndAgainWhenItChanges() throws Exception {
        running.add(ban("a", null, "Cheating"));
        running.add(ban("over", 5_000L, null));
        assertEquals(List.of(running.getFirst()), take(bans, 10_000).bans());
        assertTrue(take(bans, 10_000 + MINUTE).isEmpty());
        running.set(0, ban("a", null, "Chargeback"));
        assertEquals(List.of(running.getFirst()), take(bans, 10_000 + 2 * MINUTE).bans());
    }

    @Test
    void answersTheSameUntilItArrived() throws Exception {
        running.add(ban("a", null, null));
        BanSource.Changes first = bans.next(10_000);
        running.clear();
        assertEquals(first, bans.next(10_000 + MINUTE));
    }

    @Test
    void liftedOnceTwoReadsMissIt() throws Exception {
        running.add(ban("a", null, null));
        take(bans, 10_000);
        List<ReportedBan> before = List.copyOf(running);
        running.clear();
        long missed = 10_000 + MINUTE;
        assertTrue(take(bans, missed).isEmpty());
        running.addAll(before);
        assertTrue(take(bans, missed + MINUTE).isEmpty());
        running.clear();
        assertTrue(take(bans, missed + 2 * MINUTE).isEmpty());
        var unbans = take(bans, missed + 3 * MINUTE).unbans();
        assertEquals("a", unbans.getFirst().id());
        assertEquals(missed + 2 * MINUTE, unbans.getFirst().at());
        assertTrue(take(bans, missed + 4 * MINUTE).isEmpty());
    }

    @Test
    void aPlayerTheServerForgetsIsNotUnbanned() throws Exception {
        running.add(ban("a", null, null));
        running.add(new ReportedBan("b", null, null, 1_000, null, null, null, null));
        assertEquals(1, take(bans, 10_000).bans().size());
        running.set(0, new ReportedBan("a", null, null, 1_000, null, null, null, null));
        assertTrue(take(bans, 10_000 + MINUTE).isEmpty());
        assertTrue(take(bans, 10_000 + 2 * MINUTE).isEmpty());
    }

    @Test
    void aBanThatEndedWasNotLifted() throws Exception {
        running.add(ban("a", 20_000L, null));
        take(bans, 10_000);
        running.clear();
        assertTrue(take(bans, 10_000 + MINUTE).isEmpty());
        assertTrue(take(bans, 10_000 + 2 * MINUTE).isEmpty());
    }

    @Test
    void aFullAnswerIsCutAndGoesOn() throws Exception {
        for (int i = 0; i < BanSource.MOST + 20; i++) running.add(ban("ban-" + i, null, null));
        BanSource.Changes first = take(bans, 10_000);
        assertEquals(BanSource.MOST, first.size());
        assertEquals(20, take(bans, 10_001).bans().size());
        assertTrue(take(bans, 10_002).isEmpty());
    }

    @Test
    void anUnbanWhileTheServerWasDownIsSeen(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("kept.json");
        running.add(ban("a", null, null));
        running.add(ban("b", null, null));
        take(new RunningBans(() -> List.copyOf(running), file), 10_000);
        running.removeFirst();
        RunningBans restarted = new RunningBans(() -> List.copyOf(running), file);
        assertEquals(List.of("b"), take(restarted, 10_000 + MINUTE).bans().stream().map(ReportedBan::id).toList());
        assertEquals(List.of("a"), take(restarted, 10_000 + 2 * MINUTE).unbans().stream().map(ReportedUnban::id).toList());
    }

    @Test
    void aFailedSaveIsRetriedEvenIfTheListDoesNotChange(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("later/kept.json");
        running.add(ban("a", null, null));
        RunningBans reporting = new RunningBans(() -> List.copyOf(running), file);
        assertEquals(1, take(reporting, 10_000).size());
        Files.createDirectory(file.getParent());
        assertTrue(take(reporting, 10_000 + MINUTE).isEmpty());

        running.clear();
        RunningBans restarted = new RunningBans(() -> List.copyOf(running), file);
        assertTrue(take(restarted, 10_000 + 2 * MINUTE).isEmpty());
        assertEquals(List.of("a"), take(restarted, 10_000 + 3 * MINUTE).unbans().stream()
                .map(ReportedUnban::id).toList());
    }

    @Test
    void takeoverReportsARestoredBanAfterAnEditWhileFollowing() throws Exception {
        ReportedBan original = ban("a", null, "One");
        running.add(original);
        assertEquals(List.of(original), take(bans, 10_000).bans());
        running.set(0, ban("a", 10 * MINUTE, "Two"));
        bans.follow(10_000 + MINUTE);
        running.set(0, original);
        assertEquals(List.of(original), take(bans, 10_000 + 2 * MINUTE).bans());
        assertTrue(take(bans, 10_000 + 3 * MINUTE).isEmpty());
    }

    @Test
    void takingOverTellsWhatWasLiftedMeanwhile() throws Exception {
        running.add(ban("a", null, null));
        running.add(ban("b", null, null));
        bans.follow(10_000);
        running.removeFirst();
        long step = RunningBans.FOLLOW_MILLIS;
        bans.follow(10_000 + step);
        bans.follow(10_000 + 2 * step);
        BanSource.Changes taken = take(bans, 10_000 + 2 * step + MINUTE);
        assertEquals(List.of("b"), taken.bans().stream().map(ReportedBan::id).toList());
        assertEquals(List.of("a"), taken.unbans().stream().map(ReportedUnban::id).toList());
        assertEquals(10_000 + step, taken.unbans().getFirst().at());
    }

    @Test
    void aBanOfTheServersListIsTheSameOnceItsFileIsReadAgain() {
        UUID player = new UUID(0, 1);
        ReportedBan before = ReportedBan.listed(player, "Steve", 1_798_242_571_466L, 1_798_250_000_900L, null, null, "smp");
        ReportedBan after = ReportedBan.listed(player, "Steve", 1_798_242_571_000L, 1_798_250_000_000L, null, null, "smp");
        assertEquals(after, before);
        assertEquals("smp", before.server());
        ReportedBan copied = ReportedBan.listed(player, "Steve", 1_798_242_571_000L, null, null, null, "hub");
        assertNotEquals(after.id(), copied.id());
        assertTrue(after.id().length() <= 64);
    }

    @Test
    void whatWasLiftedIsStillToldAfterARefusedPostAndAnotherReader() throws Exception {
        running.add(ban("a", null, null));
        bans.follow(10_000);
        running.clear();
        long step = RunningBans.FOLLOW_MILLIS;
        bans.follow(10_000 + step);
        bans.follow(10_000 + 2 * step);
        assertEquals(1, bans.next(10_000 + 2 * step + MINUTE).unbans().size());
        bans.follow(10_000 + 3 * step);
        assertEquals("a", take(bans, 10_000 + 3 * step + MINUTE).unbans().getFirst().id());
        assertTrue(take(bans, 10_000 + 3 * step + 3 * MINUTE).isEmpty());
    }
}
