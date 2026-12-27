package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class ElytraPseudo extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("Elytra")
            .stableKey("grim.legacy.elytra")
            .description("Impossible elytra movement")
            .build();

    public ElytraPseudo(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
