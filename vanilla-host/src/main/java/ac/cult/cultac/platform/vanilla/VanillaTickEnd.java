package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.host.EndOfTickHook;
import ac.cult.reload.host.VanillaChannelHook;

/**
 * Ends each player's tick where the server ticks its connections, before it flushes them: one shared wrapper of the
 * connection listener's connection list, which every generation subscribes to.
 */
final class VanillaTickEnd implements StartableInitable {
    @Override
    public void start() {
        var host = RuntimeEnvironment.host();
        if (host == null) throw new IllegalStateException("A vanilla host always runs a hosted generation");
        var server = VanillaServer.get();
        var hook = (EndOfTickHook) host.shared("vanilla-tick-end", () -> {
            try {
                return new EndOfTickHook(
                        VanillaChannelHook.connectionListener(server), VanillaChannelHook.connectionsField(server));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        });
        var subscription = hook.subscribe(RuntimeEnvironment.guard(VanillaTickEnd::fireEndOfTick));
        host.resources().track(subscription, () -> {
            try {
                subscription.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private static void fireEndOfTick() {
        int serverTick = VanillaServer.get().getTickCount();
        for (CultPlayer player : CultAPI.INSTANCE.getPlayerDataManager().getEntries()) {
            if (player.isDisabled()) continue; // An inactive player gets no extra transactions.
            player.runSafely(() -> player.onEndOfTickEvent(serverTick));
        }
    }
}
