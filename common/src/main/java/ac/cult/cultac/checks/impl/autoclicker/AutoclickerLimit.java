package ac.cult.cultac.checks.impl.autoclicker;

import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.type.AutoClickCheck;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import org.jetbrains.annotations.NotNull;

public class AutoclickerLimit extends AutoClickCheck {
    double maxCps = 25;

    public static final CheckInfo INFO = CheckInfo.builder()
            .name("AutoClickerLimit")
            .description("Clicked too fast")
            .configName("AutoclickerLimit")
            .stableKey("cult.autoclicker.limit")
            .build();

    public AutoclickerLimit(CultPlayer playerData) {
        super(playerData, INFO, 50, 0.2, 3);
    }

    @Override
    protected double maxClicksPerSecond() {
        return maxCps;
    }

    @Override
    public void handle(double cps) {
        // Not going to make this cloud-based - too stupid to do that
        if (cps > maxCps) {
            increaseBuffer(() -> "cps " + (int) Math.round(cps));
        } else {
            decreaseBuffer();
        }
    }

    @Override
    public void onReload(@NotNull ConfigManager config) {
        maxCps = config.getDoubleElse("cult.checks.autoclicker-limit.max-cps", 25);
    }
}
