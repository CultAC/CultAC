package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class RiptideOffset extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("RiptideOffset")
            .stableKey("grim.legacy.riptideoffset")
            .description("Impossible Riptide trident launch")
            .build();

    public RiptideOffset(CultPlayer playerData) {
        super(playerData, INFO);
    }
}
