package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BackendCommands;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.AbstractCheck;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.ToDoubleFunction;
import org.geysermc.geyser.api.GeyserApi;
import org.jetbrains.annotations.Nullable;

/**
 * Geyser's process: its console and command registry; it has no world, ticks or proxy forwarding. Commands Geyser does
 * not have, validation blocks and the tick rate come from the CultAC companion on the server behind Geyser.
 */
final class GeyserServer implements PlatformServer {
    private final GeyserSenders senders;
    private final ToDoubleFunction<UUID> backendTps;
    private final BackendCommands commands;

    /** @param backendTps the tick rate the companion reports for a player's server, or NaN */
    GeyserServer(GeyserSenders senders, ToDoubleFunction<UUID> backendTps) {
        this.senders = senders;
        this.backendTps = backendTps;
        this.commands = new BackendCommands(new BackendCommands.Host() {
            @Override
            public boolean hasCommand(String root) {
                return GeyserCommandRunner.known(root);
            }

            @Override
            public CompletableFuture<Boolean> execute(Sender sender, String command) {
                boolean known = GeyserCommandRunner.known(command);
                if (known) GeyserCommandRunner.run(senders.unwrap(sender), command);
                else LogUtil.warn("Geyser has no command for: " + command);
                return CompletableFuture.completedFuture(known);
            }

            @Override
            public @Nullable BridgeSession session(@Nullable PlatformPlayer subject, ServerCapability capability) {
                return subject instanceof GeyserPlayer player ? player.bridge(capability) : null;
            }

            @Override
            public boolean connected(UUID player) {
                return GeyserApi.api().isBedrockPlayer(player);
            }

            @Override
            public String serverOf(UUID player) {
                return GeyserBridge.serverName();
            }
        });
    }

    @Override
    public String getPlatformImplementationString() {
        return "Geyser-" + GeyserApi.api().platformType().platformName();
    }

    @Override
    public void dispatchCommand(Sender sender, String command) {
        if (!GeyserCommandRunner.known(command)) {
            LogUtil.warn("Geyser has no command for: " + command);
            return;
        }
        GeyserCommandRunner.run(senders.unwrap(sender), command);
    }

    /** Commands Geyser does not have run on the subject's server console through its companion. */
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
    public boolean dispatchesVerbose(String command, @Nullable PlatformPlayer subject) {
        return commands.dispatchesVerbose(command, subject);
    }

    @Override
    public Sender getConsoleSender() {
        return senders.console();
    }

    @Override
    public void forwardAlert(String message) {}

    @Override
    public boolean isProxyForwardingEnabled() {
        return false;
    }

    @Override
    public void applyValidationBlock(PlatformPlayer player, int x, int y, int z, String state, Runnable applied) {
        try {
            commands.applyValidationBlock(player, x, y, z, state, applied);
        } catch (UnsupportedOperationException noCompanion) {
            LogUtil.warn(
                    "No CultAC companion on the server behind Geyser places validation blocks for " + player.getName());
        }
    }

    @Override
    public double getTPS() {
        return Double.NaN;
    }

    @Override
    public double getTPS(@Nullable UUID player) {
        return player == null ? Double.NaN : backendTps.applyAsDouble(player);
    }
}
