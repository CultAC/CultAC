package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class NoSneakSlow extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("NoSneakSlow")
            .stableKey("grim.legacy.nosneakslow")
            .description("Moved too fast while sneaking")
            .build();

    public NoSneakSlow(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
