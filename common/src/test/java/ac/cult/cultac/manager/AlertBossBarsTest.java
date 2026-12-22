package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import ac.cult.cultac.platform.api.player.PlatformPlayer;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

class AlertBossBarsTest {
    private final AlertBossBars bars = new AlertBossBars();
    private final PlatformPlayer player = mock(PlatformPlayer.class);
    private final Audience audience = mock(Audience.class);

    private BossBar bar() {
        return BossBar.bossBar(Component.text("alert"), 1, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
    }

    @Test
    void retirementHidesOnlyBarsStillVisibleAndLateTimersDoNothing() {
        BossBar expired = bar();
        BossBar active = bar();
        List<Runnable> timers = new ArrayList<>();
        for (var bar : List.of(expired, active)) {
            bars.show(player, audience, bar, task -> {
                timers.add(task);
                return () -> {};
            });
        }
        timers.getFirst().run();
        bars.retire();
        timers.getLast().run();
        bars.retire();
        verify(audience).hideBossBar(same(expired));
        verify(audience, never()).hideBossBar(same(active));
        verify(player).hideBossBarOnRetirement(same(active));
        verifyNoMoreInteractions(player);
    }

    @Test
    void refusedSchedulingCannotLeaveABarVisible() {
        BossBar refused = bar();
        BossBar failed = bar();
        bars.show(player, audience, refused, task -> null);
        assertThrows(
                IllegalStateException.class,
                () -> bars.show(player, audience, failed, task -> {
                    throw new IllegalStateException();
                }));
        bars.retire();
        verify(audience).hideBossBar(same(refused));
        verify(audience).hideBossBar(same(failed));
        verifyNoInteractions(player);
    }
}
