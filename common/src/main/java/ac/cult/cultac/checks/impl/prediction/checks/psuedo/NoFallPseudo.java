package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;
import java.util.function.Supplier;
import org.jetbrains.annotations.NotNull;

@ReadsRide
public class NoFallPseudo extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("GroundSpoof")
            .stableKey("cult.groundspoof.fake")
            .description("Claimed to be on ground when predicted otherwise")
            .setback(10)
            .decay(0.01)
            .build();

    public NoFallPseudo(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    /** VehiclePredictionRunner reports a ridden root's claim, once VehicleGround has judged it. */
    @Override
    public boolean flag(
            @NotNull Supplier<String> verbose,
            @NotNull Supplier<String> alertText,
            @NotNull Supplier<String> recorded) {
        return !player.inVehicle() && super.flag(verbose, alertText, recorded);
    }
}
