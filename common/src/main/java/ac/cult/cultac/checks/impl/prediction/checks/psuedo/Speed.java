package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class Speed extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("Speed")
            .stableKey("grim.legacy.speed")
            .description("Moved too fast on the ground")
            .build();

    public Speed(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
