package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SuperDebug;
import ac.cult.cultac.checks.verdict.FlagOutcome;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A flagged tick's Cult Log is built only when an alert, verbose line or punishment command shows its ID. */
class SuperDebugIdentifierTest {
    private static final Vec3 START = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final Vec3 RESTING = new Vec3(0.0, -0.0784000015258789, 0.0);
    private static final Vec3 TOO_FAR = new Vec3(0.9, JavaTickFixture.FLOOR_Y, 0.5);

    @Test
    void aFlagStaffSeeIsLoggedUnderTheIdentifierTheyAreShown() throws Exception {
        try (JavaTickFixture f = new JavaTickFixture();
                AutoCloseable staff = CultLogViewers.watch(f.player)) {
            f.place(START, RESTING);
            PredictionResult result = f.tick(TOO_FAR, true);

            assertNotEquals(0, result.getIdentifier(), JavaTickFixture.describe(result));
            String log = SuperDebug.getFlag(result.getIdentifier());
            assertNotNull(log);
            assertTrue(log.startsWith("Cult Version: "), log);
            assertTrue(log.contains("==================== flags =================="), log);
        }
    }

    @Test
    void aFlagLeftToAVerdictIsLoggedWhileItsAlertCanStillShowTheIdentifier() throws Exception {
        try (JavaTickFixture f = new JavaTickFixture();
                AutoCloseable staff = CultLogViewers.watch(f.player)) {
            List<FlagOutcome> verdicts = new ArrayList<>();
            f.player.setFlagArbiter((check, verbose, violations, outcome) -> verdicts.add(outcome));
            f.place(START, RESTING);
            PredictionResult result = f.tick(TOO_FAR, true);

            assertFalse(verdicts.isEmpty(), "the flags wait for a verdict");
            assertNotEquals(0, result.getIdentifier(), JavaTickFixture.describe(result));
            assertNotNull(SuperDebug.getFlag(result.getIdentifier()));
            for (FlagOutcome verdict : verdicts) verdict.commit();
        }
    }

}
