package ac.cult.cultac.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.checks.verdict.FlagArbiter;
import ac.cult.cultac.checks.verdict.FlagOutcome;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

public class DeferredFlagVerdictTest {
    private static final Vec3 SAFE = new Vec3(4, 64, 2);

    @Test
    public void flagWithoutArbiterAppliesAtOnce() {
        withPlayer((player, check) -> {
            assertTrue(check.flagWithSetback("offset"));

            assertEquals(1, check.getViolations());
            assertTrue(check.getLastViolationTime() > 0);
            assertSetbackTo(player, SAFE);
        });
    }

    @Test
    public void committedVerdictAppliesTheViolation() {
        withPlayer((player, check) -> {
            RecordingArbiter arbiter = install(player);
            check.flagWithSetback("offset");

            arbiter.outcomes.getFirst().commit();

            assertEquals(1, check.getViolations());
            assertTrue(check.getLastViolationTime() > 0);
        });
    }

    @Test
    public void aVerdictCommittedWhileAGroupHoldsTheCheckAppliesTheViolation() {
        withPlayer((player, check) -> {
            RecordingArbiter arbiter = install(player);
            check.hold(true, true);
            check.flagWithSetback("offset");

            arbiter.outcomes.getFirst().commit();

            assertEquals(1, check.getViolations());
        });
    }

    private static void assertSetbackTo(CultPlayer player, Vec3 position) {
        var required = player.getSetbackTeleportUtil().getRequiredSetBack();
        assertNotNull(required);
        assertFalse(required.isPlugin());
        assertTrue(player.getSetbackTeleportUtil().isPendingSetback());
        Vec3 location = required.getTeleportData().getLocation();
        assertEquals(position.x, location.x, 1.0E-9);
        assertEquals(position.z, location.z, 1.0E-9);
    }

    private static RecordingArbiter install(CultPlayer player) {
        RecordingArbiter arbiter = new RecordingArbiter();
        player.setFlagArbiter(arbiter);
        return arbiter;
    }

    private interface Body {
        void run(CultPlayer player, Check check);
    }

    private static void withPlayer(Body body) {
        withPlayer(0, body);
    }

    private static void withPlayer(double setbackVl, Body body) {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            Check check = new Check(
                    player,
                    CheckInfo.builder()
                            .name("VerdictProbe")
                            .stableKey("verdict_probe")
                            .setback(setbackVl)
                            .build());
            body.run(player, check);
        });
    }

    private static final class RecordingArbiter implements FlagArbiter {
        final List<FlagOutcome> outcomes = new ArrayList<>();
        final List<Double> prospective = new ArrayList<>();
        final List<String> verbose = new ArrayList<>();
        boolean accept = true;

        @Override
        public boolean defer(
                @NotNull Check check,
                @NotNull Supplier<String> verbose,
                double prospectiveViolations,
                @NotNull FlagOutcome outcome) {
            if (!accept) return false;
            this.outcomes.add(outcome);
            this.prospective.add(prospectiveViolations);
            this.verbose.add(verbose.get());
            return true;
        }
    }
}
