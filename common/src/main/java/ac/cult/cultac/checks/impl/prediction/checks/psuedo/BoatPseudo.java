package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class BoatPseudo extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("BoatOffset")
            .stableKey("grim.legacy.boatoffset")
            .description("Impossible boat movement")
            .build();

    public BoatPseudo(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
