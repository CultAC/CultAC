package ac.cult.cultac.checks.impl.prediction;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMoveCollision;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.event.events.CompletePredictionEvent;
import ac.grim.grimac.api.storage.verbose.Verbose;

public class OffsetHandler extends Check implements PostPredictionListener {
    private static final Verbose V = Verbose.of("{offset}");
    private static final CompletePredictionEvent.Channel COMPLETE_PREDICTION_CHANNEL =
            CultAPI.INSTANCE.getEventBus().get(CompletePredictionEvent.class);
    // Config
    double setbackDecayMultiplier;
    double threshold;
    double immediateSetbackThreshold;
    double maxAdvantage;
    double maxCeiling;

    // Current advantage gained
    double advantageGained = 0;
    // A handler refused the last flag: what it left carried is not charged either.
    private boolean flagRefused;

    public static final CheckInfo INFO = CheckInfo.builder()
            .name("Simulation")
            .stableKey("cult.prediction.simulation")
            .description("Moved differently than predicted movement simulation")
            .decay(0.02)
            .build();

    public OffsetHandler(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    @Override
    protected void onResume() {
        advantageGained = 0;
        flagRefused = false;
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        PredictionResult predictionResult = predictionComplete.getPredictionResult();
        if (!MovementProfiles.forPlayer(player).usesSharedOffsetSetbacks(player)) return;
        if (!player.shouldEnforceMovementSetbacks()) return;

        // Teleport
        if (predictionResult.isTeleport) return;
        double unexplained = predictionResult.isExempt() ? 0 : unexplainedOffset(predictionResult);
        double charged = 0;
        boolean omniSprint = false;
        if (predictionResult.flagSeverity != 0.0) {
            double offset = setbackOffset(predictionResult);

            // fire() returns true when a handler cancelled the event.
            if (COMPLETE_PREDICTION_CHANNEL.fire(
                    RuntimeEnvironment.outwardUser(getPlayer()), RuntimeEnvironment.outwardCheck(this), offset)) {
                flagRefused = true;
                return;
            }

            // Short circuit out flag call
            if (offset >= threshold || offset >= immediateSetbackThreshold) {
                flagRefused = !flag(
                        V.write(verbose()).f64(offset),
                        () -> formatOffset(offset) + " " + predictionResult.shownIdentifier(),
                        predictionResult::recordedVerbose);
                if (!flagRefused) {
                    charged = offset;
                    omniSprint = predictionResult.hasFlag(OmniSprint.class);
                }
            }
        }
        // The next tick goes on from a flagged move, so only that move flags. The velocity it left is charged on every
        // tick it still moves the player, as if the prediction had gone on without it.
        if ((unexplained >= threshold || unexplained >= immediateSetbackThreshold) && !flagRefused && flagsCount())
            charged = Math.max(charged, unexplained);

        if (charged != 0) {
            advantageGained += charged;

            boolean isSetback =
                    advantageGained >= maxAdvantage || charged >= immediateSetbackThreshold || omniSprint;

            if (isSetback) {
                player.getSetbackTeleportUtil().executeViolationSetback(predictionResult, this);
            }

            advantageGained = Math.min(advantageGained, maxCeiling);
        } else {
            advantageGained *= setbackDecayMultiplier;
        }
    }

    /**
     * How far the move is from the travel without the velocity only earlier flagged moves explain; zero when it carried
     * none.
     */
    private double unexplainedOffset(PredictionResult result) {
        Vec3 difference = player.checkManager.getSimulationProcessor().carriedDifference(result);
        if (difference.equals(Vec3.ZERO)) return 0;
        Vec3 predicted = result.getLegacyLikePredictionVector();
        JavaMoveCollision move = result.getCollideAxisData() instanceof JavaMoveCollision forward ? forward : null;
        boolean x = move != null && move.collidedX();
        boolean z = move != null && move.collidedZ();
        Vec3 without = new Vec3(
                x ? shorterStop(move.attempted().x, difference.x, predicted.x) : predicted.x - difference.x,
                predicted.y,
                z ? shorterStop(move.attempted().z, difference.z, predicted.z) : predicted.z - difference.z);
        return without.distanceTo(result.getTarget());
    }

    /** Where an axis stopped at {@code stop} ends when it is attempted {@code difference} shorter. */
    private static double shorterStop(double attempted, double difference, double stop) {
        double without = attempted - difference;
        return stop < 0 || stop == 0 && attempted < 0 ? Math.max(without, stop) : Math.min(without, stop);
    }

    /** Whether this move is explained within the flag threshold, so that onPredictionComplete neither flags it. */
    public boolean accepts(PredictionResult predictionResult) {
        if (predictionResult.flagSeverity == 0.0) return true;
        double offset = setbackOffset(predictionResult);
        return offset < threshold && offset < immediateSetbackThreshold;
    }

    private double setbackOffset(PredictionResult predictionResult) {
        double offset = predictionResult.getOffset();
        for (PredictionResult.Flag flag : predictionResult.getFlags()) {
            Check check = flag.getCheck();
            if (check instanceof Speed
                    || check instanceof Strafe
                    || check instanceof VehicleOffset
                    || check instanceof InputKeys
                    || check instanceof OmniSprint) {
                offset = Math.max(offset, flag.getSeverity());
            }
        }
        return offset;
    }

    @Override
    public void reload() {
        super.reload();
        setbackDecayMultiplier = getConfig().getDoubleElse("Simulation.setback-decay-multiplier", 0.999);
        threshold = getConfig().getDoubleElse("Simulation.threshold", 0.001);
        immediateSetbackThreshold = getConfig().getDoubleElse("Simulation.immediate-setback-threshold", 0.1);
        maxAdvantage = getConfig().getDoubleElse("Simulation.max-advantage", 1);
        maxCeiling = getConfig().getDoubleElse("Simulation.max-ceiling", 4);

        if (maxAdvantage == -1) maxAdvantage = Double.MAX_VALUE;
        if (immediateSetbackThreshold == -1) immediateSetbackThreshold = Double.MAX_VALUE;
    }
}
