package ac.cult.cultac.checks.impl.combat;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.EngineCheck;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;

/**
 * Player#attack's causeExtraKnockback multiplies X/Z movement by 0.6 before the client's travel. Simulation accepts
 * candidates without that damping, like it accepts ignored velocity; this check compares the best candidate carrying
 * every damping PacketPlayerAttack proved the client applied with the best one of each smaller number of dampings. A
 * client that skipped all or part of the damping started between the first and one of the others, so its move misses
 * those two by no more together than they lie apart.
 */
@RunsUnheld
public class KeepSprint extends Check implements EngineCheck, PostPredictionListener {
    private double offsetToFlag;
    private double damped = Double.MAX_VALUE;
    private Vec3 dampedMove;
    private final List<Undamped> undamped = new ArrayList<>();

    public static final CheckInfo INFO = CheckInfo.builder()
            .name("KeepSprint")
            .stableKey("cult.combat.keep_sprint")
            .description("Did not take the attack slowdown")
            .setback(0)
            .decay(0.025)
            .build();

    public KeepSprint(CultPlayer player) {
        super(player, INFO);
    }

    @Override
    public void reload() {
        super.reload();
        offsetToFlag = getConfig().getDoubleElse(getConfigName() + ".threshold", 0.001);
    }

    @Override
    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        int required = result.getSimulationContext().getMinAttackSlow();
        if (required == 0 || result.getSimulationContext().isTestingPointThree()) return;
        int slows = result.getInitialStartingVel().getAttackSlows();
        double miss = result.horizontalMiss();
        if (slows >= required) {
            if (miss >= damped) return;
            damped = miss;
            dampedMove = result.getAcceptedClosestToTarget();
            return;
        }
        for (int i = 0; i < undamped.size(); i++) {
            Undamped other = undamped.get(i);
            if (other.slows != slows) continue;
            if (miss < other.miss) undamped.set(i, new Undamped(slows, miss, result.getAcceptedClosestToTarget()));
            return;
        }
        undamped.add(new Undamped(slows, miss, result.getAcceptedClosestToTarget()));
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        double offset = damped;
        boolean skipped = skippedDamping();
        damped = Double.MAX_VALUE;
        dampedMove = null;
        undamped.clear();
        if (skipped
                && !predictionComplete.isTeleport()
                && !player.compensatedEntities.getSelf().isDead
                && player.gamemode != GameMode.SPECTATOR) {
            flagWithSetback("offset=" + NumFormatter.formatNumberStandard(offset));
        }
    }

    private boolean skippedDamping() {
        // Without a damped candidate (no travel path applies the damping) there is nothing to compare.
        if (dampedMove == null || damped <= offsetToFlag) return false;
        for (Undamped other : undamped) {
            double apart = Math.hypot(dampedMove.x - other.move.x, dampedMove.z - other.move.z);
            if (damped + other.miss <= apart + offsetToFlag) return true;
        }
        return false;
    }

    /** The best candidate of the tick that carries {@code slows} dampings, fewer than the client applied. */
    private record Undamped(int slows, double miss, Vec3 move) {}
}
