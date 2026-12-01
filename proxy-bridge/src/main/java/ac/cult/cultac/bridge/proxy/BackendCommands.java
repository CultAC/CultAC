package ac.cult.cultac.bridge.proxy;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CommandExecute;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ConsoleExec;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ValidationBlock;
import ac.cult.cultac.bridge.protocol.ListenerKind;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.api.BridgeApiService;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.AbstractCheck;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import org.jetbrains.annotations.Nullable;

/**
 * Commands and validation blocks of a host in front of a backend: commands the host has run there, the others run on
 * the subject's backend console through its companion. Backs the matching {@code PlatformServer} methods.
 */
public final class BackendCommands {
    public static final long REQUEST_TIMEOUT_MILLIS = 2000;

    /** What the host itself offers. */
    public interface Host {
        /** Whether the host has a command with this lowercase root. */
        boolean hasCommand(String root);

        /** Runs {@code command} on the host; completes with whether it ran. */
        CompletableFuture<Boolean> execute(Sender sender, String command);

        /** The subject's READY bridge session when it serves {@code capability}. */
        @Nullable
        BridgeSession session(@Nullable PlatformPlayer subject, ServerCapability capability);
    }

    private final Host host;

    public BackendCommands(Host host) {
        this.host = host;
    }

    /**
     * Commands the host does not know run on the subject's backend console when its companion allows it; without such
     * a companion every command dispatches on the host, silently.
     */
    public void dispatch(Sender sender, String command, @Nullable PlatformPlayer subject) {
        if (!dispatchRouted(sender, command, subject)) host.execute(sender, command);
    }

    /**
     * Runs {@code command} on the host when it has the command, else on the subject's backend console through a READY
     * companion; false when neither is reachable now, so nothing was dispatched.
     */
    private boolean dispatchRouted(Sender sender, String command, @Nullable PlatformPlayer subject) {
        String root = root(command);
        if (host.hasCommand(root)) {
            host.execute(sender, command);
            return true;
        }
        var session = host.session(subject, ServerCapability.CONSOLE_EXEC);
        if (session == null) return false;
        if (BridgeFrames.fits(new ConsoleExec(BridgeFrames.WORST_CASE_REQUEST_ID, command))) {
            reportBackend(
                    command,
                    session.serverName(),
                    session.exchange(requestId -> new ConsoleExec(requestId, command), REQUEST_TIMEOUT_MILLIS),
                    () -> LogUtil.warn("Command did not run on " + session.serverName() + ": " + command));
            return true;
        }
        LogUtil.error("Punishment command did not run: it is too long to forward to " + session.serverName()
                + " and this server has no /" + root + " command: " + command);
        return true;
    }

    /**
     * Routes like {@link #dispatch(Sender, String, PlatformPlayer)}. On the host, its own answer; on a backend, the
     * companion's answer, and no answer in time means the command was sent.
     */
    public CompletableFuture<CommandOutcome> run(Sender sender, String command, @Nullable PlatformPlayer subject) {
        var session = host.session(subject, ServerCapability.CONSOLE_EXEC);
        if (session == null || host.hasCommand(root(command))) {
            return host.execute(sender, command).thenApply(CommandOutcome::of);
        }
        String server = session.serverName();
        if (!BridgeFrames.fits(new ConsoleExec(BridgeFrames.WORST_CASE_REQUEST_ID, command))) {
            return CompletableFuture.completedFuture(new CommandOutcome(false, "too long to forward to " + server));
        }
        return session.exchange(requestId -> new ConsoleExec(requestId, command), REQUEST_TIMEOUT_MILLIS)
                .thenApply(answer -> {
                    if (answer == null) return CommandOutcome.SENT_TO_BACKEND;
                    return answer instanceof Result result && result.success()
                            ? new CommandOutcome(true, "ran on " + server)
                            : new CommandOutcome(false, "did not run on " + server);
                });
    }

    /**
     * Punishment commands bound for a backend that has CommandExecuteEvent listeners fire that event there first, so a
     * backend plugin can cancel them; otherwise they take the {@link ConsoleExec} path. A command the host does not
     * have is not dispatched while the subject has no READY companion.
     */
    public boolean dispatch(
            Sender sender,
            String command,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        var session = commandExecuteSession(command, subject);
        if (session != null) {
            int checkIdx = BridgeApiService.checkIndex(session, check);
            String text = BridgeFrames.capVerbose(verbose);
            if (checkIdx >= 0
                    && BridgeFrames.fits(new CommandExecute(
                            BridgeFrames.WORST_CASE_REQUEST_ID, checkIdx, violations, text, command))) {
                reportBackend(
                        command,
                        session.serverName(),
                        session.exchange(
                                requestId -> new CommandExecute(requestId, checkIdx, violations, text, command),
                                REQUEST_TIMEOUT_MILLIS),
                        () -> LogUtil.info("Command was cancelled by a plugin on " + session.serverName()
                                + " or did not run there: " + command));
                return true;
            }
            if (checkIdx >= 0) {
                LogUtil.warn("Command is too long for CommandExecuteEvent on " + session.serverName()
                        + "; dispatching it without the event");
            }
        }
        return dispatchRouted(sender, command, subject);
    }

    /** Only a backend plugin listening for CommandExecuteEvent gets a punishment command's verbose. */
    public boolean dispatchesVerbose(String command, @Nullable PlatformPlayer subject) {
        return commandExecuteSession(command, subject) != null;
    }

    /** The bridge to {@code subject}'s backend when a plugin there listens for {@code command}'s CommandExecuteEvent. */
    private @Nullable BridgeSession commandExecuteSession(String command, @Nullable PlatformPlayer subject) {
        var session = host.session(subject, ServerCapability.CONSOLE_EXEC);
        return session != null
                        && session.has(ServerCapability.FLAG_VERDICT)
                        && ListenerKind.has(session.listeners(), ListenerKind.COMMAND_EXECUTE)
                        && !host.hasCommand(root(command))
                ? session
                : null;
    }

    /**
     * Places a validation block through the companion on the player's backend.
     *
     * @throws UnsupportedOperationException when the player's backend has no companion that serves it
     */
    public void applyValidationBlock(PlatformPlayer player, int x, int y, int z, String state, Runnable applied) {
        var session = host.session(player, ServerCapability.VALIDATION_BLOCK);
        if (session == null) throw new UnsupportedOperationException("This server cannot mutate backend blocks");
        session.request(requestId -> new ValidationBlock(requestId, x, y, z, state, false), REQUEST_TIMEOUT_MILLIS)
                .whenComplete((success, failure) -> {
                    if (Boolean.TRUE.equals(success)) {
                        applied.run();
                    } else {
                        LogUtil.warn("Validation block " + state + " at " + x + "," + y + "," + z
                                + " was not applied on " + session.serverName());
                    }
                });
    }

    private static String root(String command) {
        String line = command.startsWith("/") ? command.substring(1) : command;
        int space = line.indexOf(' ');
        return (space < 0 ? line : line.substring(0, space)).toLowerCase(Locale.ROOT);
    }

    /** A null reply is a timeout, after which the backend may still run the command. */
    private static void reportBackend(
            String command, String server, CompletableFuture<@Nullable BridgeMessage> reply, Runnable refused) {
        reply.whenComplete((answer, failure) -> {
            if (failure != null) {
                LogUtil.warn("Command failed on " + server + ": " + command, failure);
            } else if (answer == null) {
                LogUtil.warn("No answer from " + server + " within " + REQUEST_TIMEOUT_MILLIS / 1000
                        + " s (the command may still run): " + command);
            } else if (!(answer instanceof Result result && result.success())) {
                refused.run();
            }
        });
    }
}
