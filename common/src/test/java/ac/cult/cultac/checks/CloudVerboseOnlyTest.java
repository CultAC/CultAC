package ac.cult.cultac.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.event.events.FlagEvent;
import ac.grim.grimac.api.storage.verbose.Verbose;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CloudVerboseOnlyTest {
    private static final Vec3 SAFE = new Vec3(4, 64, 2);

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    void aFlagReachesOnlyTheObserverWithItsVerbose() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            AtomicInteger verdictsAsked = new AtomicInteger();
            player.setFlagArbiter((check, verbose, violations, outcome) -> {
                verdictsAsked.incrementAndGet();
                return false;
            });
            AtomicInteger events = new AtomicInteger();
            FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
            FlagEvent.SupplierHandler count = (user, flagged, verbose, cancelled) -> {
                events.incrementAndGet();
                return cancelled;
            };
            flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), count, 0, false);
            try {
                Trial trial = new Trial(player);
                assertTrue(trial.isCloudVerboseOnly());
                assertFalse(trial.flag("first"));
                assertFalse(trial.flag(() -> "second", () -> "shown to staff"));
                assertFalse(trial.recorded("third"));

                assertEquals(0, events.get());
                assertEquals(0, verdictsAsked.get());
                assertEquals(0, trial.getViolations());
                assertEquals(0, trial.getLastViolationTime());
                assertEquals(
                        List.of(
                                new Observed("TrialProbe", 1, "first"),
                                new Observed("TrialProbe", 2, "second"),
                                new Observed("TrialProbe", 3, "third")),
                        observed);

                // The same listeners see a flag of a check that is not on trial.
                Check plain = plain(player);
                assertFalse(plain.isCloudVerboseOnly());
                assertTrue(plain.flag("plain"));
                assertEquals(1, events.get());
                assertEquals(1, verdictsAsked.get());
                assertEquals(1, plain.getViolations());
            } finally {
                flags.unsubscribe(count);
            }
        });
    }

    @Test
    void aBinaryVerboseIsObservedAsItsTextAndStoresNoFlag() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            Trial trial = new Trial(player);

            assertFalse(trial.binary("typed"));
            assertFalse(trial.isLastFlagStoredBinaryVerbose());
            assertEquals(0, trial.getLastViolationTime());
            assertEquals(List.of(new Observed("TrialProbe", 1, "detail=typed")), observed);
        });
    }

    @Test
    void itNeitherSetsBackNorModifiesPacketsWhateverHoldsIt() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            Trial trial = new Trial(player);
            // As a punishments.yml group whose selector matches the check's name holds it.
            trial.setEnabled(true);

            assertFalse(trial.flagWithSetback("a"));
            assertFalse(trial.flagWithSetback("b"));
            assertFalse(trial.flagWithSetback("c"));
            assertFalse(trial.shouldSetback());
            assertFalse(trial.setbackIfAboveSetbackVL());
            assertFalse(trial.setbackIfAboveSetbackVLNonSimulating());
            assertFalse(trial.executeViolationSetback());
            assertNull(player.getSetbackTeleportUtil().getRequiredSetBack());
            assertFalse(trial.shouldModifyPackets());
            assertFalse(trial.mayModifyPackets());
            assertFalse(trial.canRecordFlags());
            assertFalse(trial.alert(() -> "alert"));

            // A check that is not on trial sets this player back on the same calls.
            Check plain = plain(player);
            plain.setEnabled(true);
            assertTrue(plain.mayModifyPackets());
            assertTrue(plain.canRecordFlags());
            assertTrue(plain.flagWithSetback("a"));
            assertTrue(plain.flagWithSetback("b"));
            assertNotNull(player.getSetbackTeleportUtil().getRequiredSetBack());
        });
    }

    @Test
    void itRunsAndIsObservedWhileNoGroupHoldsItAndUnheldChecksAreSkipped() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            Trial trial = new Trial(player);
            Check plain = plain(player);
            trial.hold(false, true);
            plain.hold(false, true);

            assertFalse(plain.runs() || plain.isEnabled());
            assertTrue(trial.runs());
            assertTrue(trial.runsUnheld());
            assertTrue(trial.isEnabled());
            assertFalse(trial.flag("unheld"));
            assertEquals(0, trial.getViolations());
            assertEquals(List.of(new Observed("TrialProbe", 1, "unheld")), observed);
        });
    }

    @Test
    void anExperimentalCheckOnTrialIsObservedWhileExperimentalChecksAreOff() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            player.setExperimentalChecks(false);
            Check trial = new ExperimentalTrial(player);

            assertTrue(trial.isExperimental());
            assertFalse(trial.flag("experimental"));
            assertEquals(List.of(new Observed("ExperimentalTrialProbe", 1, "experimental")), observed);
        });
    }

    @Test
    void aNetworkSwitchSilencesIt() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            Trial trial = new Trial(player);

            trial.setSwitchedOff(true);
            assertFalse(trial.isEnabled());
            assertFalse(trial.flag("off"));
            assertTrue(observed.isEmpty());

            trial.setSwitchedOff(false);
            assertFalse(trial.flag("on"));
            assertEquals(List.of(new Observed("TrialProbe", 1, "on")), observed);
        });
    }

    @Test
    void aRewardDecaysTheLevelTheObserverIsGiven() {
        OfflinePlayers.withSafePlayer(SAFE, player -> {
            List<Observed> observed = observe(player);
            Trial trial = new Trial(player);

            trial.flag("a");
            trial.reward();
            trial.flag("b");
            for (int i = 0; i < 16; i++) trial.reward();
            trial.flag("c");

            assertEquals(0, trial.getViolations());
            assertEquals(
                    List.of(
                            new Observed("TrialProbe", 1, "a"),
                            new Observed("TrialProbe", 1.75, "b"),
                            new Observed("TrialProbe", 1, "c")),
                    observed);
        });
    }

    @Test
    void aSubclassOfACheckOnTrialIsOnTrial() {
        OfflinePlayers.withSafePlayer(
                SAFE, player -> assertTrue(new ExperimentalTrial(player) {}.isCloudVerboseOnly()));
    }

    /** One flag as the player's observer was given it. */
    private record Observed(String check, double violations, String verbose) {}

    private static List<Observed> observe(CultPlayer player) {
        List<Observed> observed = new ArrayList<>();
        player.observer = new PlayerObserver() {
            @Override
            public void flagged(Check check, double violations, Supplier<String> verbose) {
                observed.add(new Observed(check.getCheckName(), violations, verbose.get()));
            }
        };
        return observed;
    }

    private static Check plain(CultPlayer player) {
        return new Check(
                player,
                CheckInfo.builder()
                        .name("PlainProbe")
                        .stableKey("cult.test.plain_probe")
                        .setback(1)
                        .build());
    }

    @CloudVerboseOnly
    private static final class Trial extends Check {
        private static final Verbose DETAIL = Verbose.of("detail={str}");

        private Trial(CultPlayer player) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("TrialProbe")
                            .stableKey("cult.test.trial_probe")
                            .setback(1)
                            .decay(0.25)
                            .build());
        }

        private boolean recorded(String verbose) {
            return flagRecorded(() -> verbose);
        }

        private boolean binary(String detail) {
            return flag(DETAIL.write(verbose()).str(detail));
        }
    }

    @CloudVerboseOnly
    private static class ExperimentalTrial extends Check {
        private ExperimentalTrial(CultPlayer player) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("ExperimentalTrialProbe")
                            .stableKey("cult.test.experimental_trial_probe")
                            .experimental(true)
                            .build());
        }
    }
}
