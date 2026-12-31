package ac.cult.cultac.checks.impl.prediction.checks.psuedo;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.player.CultPlayer;

@ReadsRide
public class InputKeys extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("InputKeys")
            .stableKey("grim.legacy.inputkeys")
            .description("Sent impossible movement keys")
            .build();

    public InputKeys(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }
}
