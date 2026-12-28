package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class Angle extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("Angle")
            .stableKey("grim.legacy.angle")
            .description("Moved in an impossible direction")
            .build();

    public Angle(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
