package ac.cult.cultac.manager;

import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.scheduler.TaskHandle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Function;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;

/** One cleanup registration per runtime, retaining only bars that are still visible. */
final class AlertBossBars {
    private final Map<BossBar, PlatformPlayer> visible = new IdentityHashMap<>();
    private boolean retired;

    void show(PlatformPlayer recipient, Audience audience, BossBar bar, Function<Runnable, TaskHandle> schedule) {
        audience.showBossBar(bar);
        synchronized (this) {
            if (retired) {
                audience.hideBossBar(bar);
                return;
            }
            visible.put(bar, recipient);
        }
        Runnable hide = () -> {
            synchronized (this) {
                if (visible.remove(bar) == null) return;
            }
            audience.hideBossBar(bar);
        };
        try {
            if (schedule.apply(hide) == null) hide.run();
        } catch (RuntimeException failure) {
            hide.run();
            throw failure;
        }
    }

    void retire() {
        Map<BossBar, PlatformPlayer> remaining;
        synchronized (this) {
            retired = true;
            remaining = new IdentityHashMap<>(visible);
            visible.clear();
        }
        remaining.forEach((bar, recipient) -> {
            try {
                recipient.hideBossBarOnRetirement(bar);
            } catch (RuntimeException failure) {
                LogUtil.warn("Could not hide a retiring alert boss bar", failure);
            }
        });
    }
}
