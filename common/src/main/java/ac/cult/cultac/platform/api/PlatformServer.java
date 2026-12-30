package ac.cult.cultac.platform.api;

import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.grim.grimac.api.AbstractCheck;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jetbrains.annotations.Nullable;

public interface PlatformServer {

    String getPlatformImplementationString();

    void dispatchCommand(Sender sender, String command);

    /** Dispatches {@code command} for {@code subject}; a proxy may run it on the subject's backend console. */
    default void dispatchCommand(Sender sender, String command, @Nullable PlatformPlayer subject) {
        dispatchCommand(sender, command);
    }

    /**
     * Whether {@link #runCommand} picks a server for {@code command}, as a proxy does that lacks the command; a command
     * that bans then goes there with its player online or not.
     */
    default boolean routes(String command) {
        return false;
    }

    /**
     * Whether {@link #runCommand} can hand {@code command} to a console now. A proxy without the command says false while
     * {@code player} is on it and their server takes no commands, or while no server it can reach takes any.
     */
    default boolean reaches(String command, UUID player) {
        return true;
    }

    /**
     * Runs a command that bans {@code player}, who may be offline, on the thread {@link #dispatchCommand(Sender, String)}
     * needs; completes once the platform reports what became of it, exceptionally when it threw. A proxy without the
     * command runs it on the server the player is on and no other; with the player gone, on the last one they were on
     * when that has it, else on another.
     */
    default CompletableFuture<CommandOutcome> runCommand(Sender sender, String command, UUID player) {
        dispatchCommand(sender, command);
        return CompletableFuture.completedFuture(CommandOutcome.SENT);
    }

    /**
     * {@link #runCommand(Sender, String, UUID)} for a ban {@code check} triggered. While the player is here as
     * {@code subject}, CommandExecuteEvent listeners of their backend can cancel it first, which ends it.
     */
    default CompletableFuture<CommandOutcome> runCommand(
            Sender sender,
            String command,
            UUID player,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        return runCommand(sender, command, player);
    }

    /**
     * Dispatches a punishment command {@code check} triggered for {@code subject}. A proxy may run it on the subject's
     * backend console, where backend CommandExecuteEvent listeners can still cancel it.
     *
     * @return false when nothing that can run {@code command} is reachable now, so it was not dispatched
     */
    default boolean dispatchCommand(
            Sender sender,
            String command,
            @Nullable PlatformPlayer subject,
            AbstractCheck check,
            double violations,
            String verbose) {
        dispatchCommand(sender, command);
        return true;
    }

    /**
     * Whether {@link #dispatchCommand(Sender, String, PlatformPlayer, AbstractCheck, double, String)} hands the verbose
     * of {@code command} to anything, so it has to be rendered. On the player's packet thread.
     */
    default boolean dispatchesVerbose(String command, @Nullable PlatformPlayer subject) {
        return false;
    }

    Sender getConsoleSender();

    void forwardAlert(String message);

    /** Whether this server shows the alerts other servers forward to it through the proxy's plugin messaging. */
    default boolean receivesForwardedAlerts() {
        return false;
    }

    boolean isProxyForwardingEnabled();

    /**
     * Whether players are authenticated with Mojang, by this server or by an online-mode proxy in front of it; false
     * when it cannot tell.
     */
    default boolean isOnlineMode() {
        return false;
    }

    /**
     * Places a real server block as an explicit validation stimulus, then reports through the
     * callback. Only platforms with server authority support this.
     */
    void applyValidationBlock(
            ac.cult.cultac.platform.api.player.PlatformPlayer player,
            int x,
            int y,
            int z,
            String state,
            Runnable applied);

    double getTPS();

    /** The tick rate of the server {@code player} is on, falling back to {@link #getTPS()}. */
    default double getTPS(@Nullable UUID player) {
        return getTPS();
    }

    /** What this server contributes to every capture's JOIN; any thread. */
    default ServerFacts cloudFacts() {
        return ServerFacts.NONE;
    }
}
