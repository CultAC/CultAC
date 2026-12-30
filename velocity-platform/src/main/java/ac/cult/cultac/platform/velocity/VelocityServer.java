package ac.cult.cultac.platform.velocity;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BackendCommands;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.AbstractCheck;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.ToDoubleFunction;
import org.jetbrains.annotations.Nullable;

final class VelocityServer implements PlatformServer {
    private final ProxyServer proxy;
    private final VelocitySenders senders;
    private final ToDoubleFunction<UUID> backendTps;
    private final BackendCommands commands;

    /** @param backendTps the tick rate of a player's backend, or NaN when it is not bridged */
    VelocityServer(ProxyServer proxy, VelocitySenders senders, ToDoubleFunction<UUID> backendTps) {
        this.proxy = proxy;
        this.senders = senders;
        this.backendTps = backendTps;
        this.commands = new BackendCommands(new BackendCommands.Host() {
            @Override
            public boolean hasCommand(String root) {
                return proxy.getCommandManager().hasCommand(root);
            }

            @Override
            public CompletableFuture<Boolean> execute(Sender sender, String command) {
                return proxy.getCommandManager().executeAsync(senders.unwrap(sender), command);
            }

            @Override
            public @Nullable BridgeSession session(@Nullable PlatformPlayer subject, ServerCapability capability) {
                return subject instanceof VelocityPlayer player ? player.bridge(capability) : null;
            }

            @Override
            public boolean connected(UUID player) {
                return proxy.getPlayer(player).isPresent();
            }

            @Override
            public String serverOf(UUID player) {
                return proxy.getPlayer(player)
                        .flatMap(Player::getCurrentServer)
                        .map(server -> server.getServerInfo().getName())
                        .orElse("");
            }
        });
    }

    @Override
    public String getPlatformImplementationString() {
        return proxy.getVersion().getName() + " " + proxy.getVersion().getVersion();
    }

    @Override
    public void dispatchCommand(Sender sender, String command) {
        proxy.getCommandManager().executeAsync(senders.unwrap(sender), command);
    }

    /**
     * Commands the proxy does not know run on the subject's backend console when its companion allows it; without such
     * a companion every command dispatches on the proxy as on an unbridged proxy, silently.
     */
    @Override
    public void dispatchCommand(Sender sender, String command, @Nullable PlatformPlayer subject) {
        commands.dispatch(sender, command, subject);
    }

    @Override
    public boolean routes(String command) {
        return commands.routes(command);
    }

    @Override
    public boolean reaches(String command, UUID player) {
        return commands.reaches(command, player);
    }

    @Override
    public CompletableFuture<CommandOutcome> runCommand(Sender sender, String command, UUID player) {
        return commands.run(sender, command, player);
    }

    /**
     * Punishment commands bound for a backend that has CommandExecuteEvent listeners fire that event there first, so a
     * backend plugin can cancel them; otherwise they take the console path. A command the proxy does not have is not
     * dispatched while the subject has no READY companion.
     */
    @Override
    public boolean dispatchCommand(
            Sender sender,
            String command,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        return commands.dispatch(sender, command, subject, check, violations, verbose);
    }

    @Override
    public CompletableFuture<CommandOutcome> runCommand(
            Sender sender,
            String command,
            UUID player,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        return commands.run(sender, command, player, subject, check, violations, verbose);
    }

    /** Only a backend plugin listening for CommandExecuteEvent gets a punishment command's verbose. */
    @Override
    public boolean dispatchesVerbose(String command, @Nullable PlatformPlayer subject) {
        return commands.dispatchesVerbose(command, subject);
    }

    @Override
    public Sender getConsoleSender() {
        return senders.wrap(proxy.getConsoleCommandSource());
    }

    @Override
    public boolean isProxyForwardingEnabled() {
        return true;
    }

    @Override
    public boolean isOnlineMode() {
        return proxy.getConfiguration().isOnlineMode();
    }

    /** The mean tick rate measured on connected backends' streams; NaN before any measurement. */
    @Override
    public double getTPS() {
        double total = 0;
        int measured = 0;
        for (var connection :
                ac.cult.cultac.CultAPI.INSTANCE.getNetworkManager().connections()) {
            var ticks = connection.platform().backendTicks();
            double rate = ticks == null ? Double.NaN : ticks.ticksPerSecond();
            if (!Double.isNaN(rate)) {
                total += rate;
                measured++;
            }
        }
        return measured == 0 ? Double.NaN : total / measured;
    }

    /**
     * The tick rate the companion reports for the player's backend, else the estimate from that player's
     * backend stream, else {@link #getTPS()}.
     */
    @Override
    public double getTPS(@Nullable UUID player) {
        if (player != null) {
            double reported = backendTps.applyAsDouble(player);
            if (!Double.isNaN(reported)) return reported;
            CultPlayer cultPlayer = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player);
            var ticks = cultPlayer == null ? null : cultPlayer.backendTicks();
            double estimated = ticks == null ? Double.NaN : ticks.ticksPerSecond();
            if (!Double.isNaN(estimated)) return estimated;
        }
        return getTPS();
    }

    @Override
    public void forwardAlert(String message) {
        /* AlertManager already reaches every subscribed proxy player. */
    }

    @Override
    public void applyValidationBlock(PlatformPlayer player, int x, int y, int z, String state, Runnable applied) {
        commands.applyValidationBlock(player, x, y, z, state, applied);
    }
}
