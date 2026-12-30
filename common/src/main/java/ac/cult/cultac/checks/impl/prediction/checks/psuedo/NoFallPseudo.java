package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;
import java.util.function.Supplier;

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

    @Override
    public boolean flag(Supplier<String> verbose) {
        if (player.inVehicle()) return false;
        return super.flag(verbose);
    }
}
