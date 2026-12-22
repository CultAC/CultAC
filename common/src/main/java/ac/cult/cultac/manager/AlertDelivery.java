package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.manager.AlertModules.Step;
import ac.cult.cultac.manager.AlertModules.Target;
import ac.cult.cultac.manager.AlertModules.Type;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;

/** Render on the subject's packet thread, then schedule UI operations on the recipient's owner. */
final class AlertDelivery {
    private AlertDelivery() {}

    static boolean send(CultPlayer player, Step step, boolean testMode, BiFunction<String, Boolean, String> render) {
        var api = CultAPI.INSTANCE;
        if (step.type() == Type.CONSOLE) {
            LogUtil.info(render.apply(step.message(), false).replaceAll("\\p{Cc}", " "));
            return false;
        }
        Component message = MessageUtil.miniMessage(render.apply(step.message(), true));
        if (step.type() == Type.PROXY) {
            api.getAlertManager().forwardAlert(MessageUtil.relayed(message));
            return false;
        }
        Target target = testMode ? Target.PLAYER : step.target();
        if (target == Target.STAFF && step.type() == Type.CHAT) {
            api.getAlertManager().sendAlert(player, message, null);
            return true;
        }
        Component subtitle = MessageUtil.miniMessage(render.apply(step.subtitle(), true));
        Consumer<PlatformPlayer> send = recipient -> {
            if (recipient == null) return;
            if (step.type() == Type.CHAT && target != Target.PERMISSION) {
                recipient.sendMessage(message);
                return;
            }
            var scheduler = api.getScheduler().getEntityScheduler();
            scheduler.run(
                    recipient,
                    api.getGrimPlugin(),
                    () -> {
                        if (target == Target.PERMISSION && !recipient.hasPermission(step.permission())) return;
                        if (step.type() == Type.CHAT) {
                            recipient.sendMessage(message);
                            return;
                        }
                        if (!(recipient.getNative() instanceof Audience audience)) return;
                        switch (step.type()) {
                            case ACTIONBAR -> audience.sendActionBar(message);
                            case SOUND -> audience.playSound(step.sound());
                            case TITLE ->
                                audience.showTitle(Title.title(
                                        message,
                                        subtitle,
                                        Title.Times.times(
                                                Duration.ZERO, Duration.ofMillis(50L * step.ticks()), Duration.ZERO)));
                            case BOSSBAR -> {
                                BossBar bar = BossBar.bossBar(message, 1, step.color(), BossBar.Overlay.PROGRESS);
                                audience.showBossBar(bar);
                                scheduler.runDelayed(
                                        recipient,
                                        api.getGrimPlugin(),
                                        () -> audience.hideBossBar(bar),
                                        null,
                                        step.ticks());
                            }
                            default -> throw new IllegalStateException("Unexpected alert audience");
                        }
                    },
                    null);
        };
        switch (target) {
            case STAFF -> api.getAlertManager().forEachLocalStaff(player, send);
            case PLAYER -> send.accept(player.platformPlayer);
            case ALL, PERMISSION ->
                api.getPlatformPlayerFactory().getOnlinePlayers().forEach(send);
        }
        return step.type() == Type.CHAT;
    }
}
