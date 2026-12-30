package ac.cult.cultac.platform.velocity;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CommandExecute;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ConsoleExec;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ValidationBlock;
import ac.cult.cultac.bridge.protocol.ListenerKind;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.velocity.bridge.BridgeFrames;
import ac.cult.cultac.platform.velocity.bridge.BridgeSession;
import ac.cult.cultac.platform.velocity.bridge.BridgeSessions;
import ac.cult.cultac.platform.velocity.bridge.VelocityBridge;
import ac.cult.cultac.platform.velocity.bridge.api.BridgeApiService;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.AbstractCheck;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import org.jetbrains.annotations.Nullable;

final class VelocityServer implements PlatformServer {
    private static final long REQUEST_TIMEOUT_MILLIS = 2000;
    /** The most refusing backends a failed command names. */
    private static final int SHOWN_REFUSALS = 3;

    private final ProxyServer proxy;
    private final VelocitySenders senders;
    private final ToDoubleFunction<UUID> backendTps;
    /** The backend that last ran a command, by the command's first word. */
    private final Map<String, String> lastRan = new ConcurrentHashMap<>();

    /** @param backendTps the tick rate of a player's backend, or NaN when it is not bridged */
    VelocityServer(ProxyServer proxy, VelocitySenders senders, ToDoubleFunction<UUID> backendTps) {
        this.proxy = proxy;
        this.senders = senders;
        this.backendTps = backendTps;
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
        if (!dispatchRouted(sender, command, subject)) dispatchCommand(sender, command);
    }

    /**
     * Runs {@code command} on the proxy when it has the command, else on the subject's backend console through a READY
     * companion; false when neither is reachable now, so nothing was dispatched.
     */
    private boolean dispatchRouted(Sender sender, String command, @Nullable PlatformPlayer subject) {
        String root = root(command);
        if (proxy.getCommandManager().hasCommand(root)) {
            dispatchCommand(sender, command);
            return true;
        }
        var session = subject instanceof VelocityPlayer player ? player.bridge(ServerCapability.CONSOLE_EXEC) : null;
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
                + " and the proxy has no /" + root + " command: " + command);
        return true;
    }

    @Override
    public boolean routes(String command) {
        return !proxy.getCommandManager().hasCommand(root(command))
                && !VelocityBridge.sessions().absent();
    }

    @Override
    public boolean reaches(String command, UUID player) {
        if (!routes(command)) return true;
        var session = VelocityBridge.sessions().current(player);
        return (session == null || session.isReady())
                && !backends(root(command), player).isEmpty();
    }

    /**
     * On the proxy, {@code false} from Velocity is an unknown command; on a backend, the companion's answer. A refusal
     * asks the next backend, while no answer in time means that the command was sent and goes nowhere else.
     */
    @Override
    public CompletableFuture<CommandOutcome> runCommand(Sender sender, String command, UUID player) {
        String root = root(command);
        List<BridgeSession> backends = proxy.getCommandManager().hasCommand(root) ? List.of() : backends(root, player);
        if (backends.isEmpty()) {
            return proxy.getCommandManager()
                    .executeAsync(senders.unwrap(sender), command)
                    .thenApply(CommandOutcome::of);
        }
        return runOnFirst(backends.iterator(), root, command, new ArrayList<>());
    }

    /**
     * A session to each backend that takes console commands: the one {@code player} is on, the last one they were on,
     * the one that last ran a {@code /root}, then the others, the one with the most players first. Frames travel on a
     * player's connection, so a backend without players here has no session.
     */
    private List<BridgeSession> backends(String root, UUID player) {
        BridgeSessions sessions = VelocityBridge.sessions();
        Map<String, List<BridgeSession>> byServer = new HashMap<>();
        for (BridgeSession session : sessions.ready()) {
            if (session.has(ServerCapability.CONSOLE_EXEC)) {
                byServer.computeIfAbsent(session.serverName(), name -> new ArrayList<>())
                        .add(session);
            }
        }
        List<BridgeSession> ordered = new ArrayList<>();
        BridgeSession own = sessions.current(player);
        if (own != null && own.isReady() && own.has(ServerCapability.CONSOLE_EXEC)) {
            ordered.add(own);
            byServer.remove(own.serverName());
        }
        for (String server : new String[] {sessions.lastServer(player), lastRan.get(root)}) {
            List<BridgeSession> known = server == null ? null : byServer.remove(server);
            if (known != null) ordered.add(known.getFirst());
        }
        byServer.values().stream()
                .sorted(Comparator.comparingInt((List<BridgeSession> there) -> -there.size())
                        .thenComparing(there -> there.getFirst().serverName()))
                .forEach(there -> ordered.add(there.getFirst()));
        return ordered;
    }

    /** Asks one backend after the other until one ran {@code command} or may have. */
    private CompletableFuture<CommandOutcome> runOnFirst(
            Iterator<BridgeSession> backends, String root, String command, List<String> refusals) {
        BridgeSession session = backends.next();
        return runOn(session, command).thenCompose(outcome -> {
            if (outcome.ok()) lastRan.put(root, session.serverName());
            if (outcome.ok() || !outcome.again()) return CompletableFuture.completedFuture(outcome);
            refusals.add(outcome.message());
            return backends.hasNext()
                    ? runOnFirst(backends, root, command, refusals)
                    : CompletableFuture.completedFuture(new CommandOutcome(false, refused(refusals), true));
        });
    }

    private static String refused(List<String> refusals) {
        int more = refusals.size() - SHOWN_REFUSALS;
        return String.join(", ", refusals.subList(0, Math.min(refusals.size(), SHOWN_REFUSALS)))
                + (more > 0 ? " and " + more + " more" : "");
    }

    private static CompletableFuture<CommandOutcome> runOn(BridgeSession session, String command) {
        String server = session.serverName();
        if (!BridgeFrames.fits(new ConsoleExec(BridgeFrames.WORST_CASE_REQUEST_ID, command))) {
            return CompletableFuture.completedFuture(new CommandOutcome(false, "too long to forward to " + server));
        }
        return session.exchangeNow(requestId -> new ConsoleExec(requestId, command), REQUEST_TIMEOUT_MILLIS)
                .handle((answer, notSent) -> notSent != null
                        ? new CommandOutcome(false, "could not reach " + server, true)
                        : answered(answer, server));
    }

    private static CommandOutcome answered(@Nullable BridgeMessage answer, String server) {
        if (answer == null) return new CommandOutcome(true, "sent to " + server + ", no answer");
        return answer instanceof Result result && result.success()
                ? new CommandOutcome(true, "ran on " + server)
                : new CommandOutcome(false, "did not run on " + server, true);
    }

    /**
     * Punishment commands bound for a backend that has CommandExecuteEvent listeners fire that event there first, so a
     * backend plugin can cancel them; otherwise they take the {@link ConsoleExec} path. A command the proxy does not
     * have is not dispatched while the subject has no READY companion.
     */
    @Override
    public boolean dispatchCommand(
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

    @Override
    public CompletableFuture<CommandOutcome> runCommand(
            Sender sender,
            String command,
            UUID player,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        var session = commandExecuteSession(command, subject);
        int checkIdx = session == null ? -1 : BridgeApiService.checkIndex(session, check);
        String text = BridgeFrames.capVerbose(verbose);
        if (checkIdx < 0
                || !BridgeFrames.fits(
                        new CommandExecute(BridgeFrames.WORST_CASE_REQUEST_ID, checkIdx, violations, text, command)))
            return runCommand(sender, command, player);
        String server = session.serverName();
        return session.exchangeNow(
                        requestId -> new CommandExecute(requestId, checkIdx, violations, text, command),
                        REQUEST_TIMEOUT_MILLIS)
                .handle((answer, notSent) -> {
                    if (notSent != null) return runCommand(sender, command, player);
                    return CompletableFuture.completedFuture(
                            answer instanceof Result result && !result.success()
                                    ? new CommandOutcome(
                                            false, "a plugin on " + server + " cancelled it, or it did not run there")
                                    : answered(answer, server));
                })
                .thenCompose(Function.identity());
    }

    /** Only a backend plugin listening for CommandExecuteEvent gets a punishment command's verbose. */
    @Override
    public boolean dispatchesVerbose(String command, @Nullable PlatformPlayer subject) {
        return commandExecuteSession(command, subject) != null;
    }

    /** The bridge to {@code subject}'s backend when a plugin there listens for {@code command}'s CommandExecuteEvent. */
    private @Nullable BridgeSession commandExecuteSession(String command, @Nullable PlatformPlayer subject) {
        var session = subject instanceof VelocityPlayer player ? player.bridge(ServerCapability.CONSOLE_EXEC) : null;
        return session != null
                        && session.has(ServerCapability.FLAG_VERDICT)
                        && ListenerKind.has(session.listeners(), ListenerKind.COMMAND_EXECUTE)
                        && !proxy.getCommandManager().hasCommand(root(command))
                ? session
                : null;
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
        var session =
                player instanceof VelocityPlayer velocity ? velocity.bridge(ServerCapability.VALIDATION_BLOCK) : null;
        if (session == null) throw new UnsupportedOperationException("A proxy cannot mutate server blocks");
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
}
