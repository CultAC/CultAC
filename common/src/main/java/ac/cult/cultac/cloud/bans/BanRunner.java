package ac.cult.cultac.cloud.bans;

import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.platform.api.CommandOutcome;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;

/** Runs a ban of the cloud service with this server's own {@code cloud.staff-ban} commands. */
public final class BanRunner {
    /**
     * How a ban ended: whether its command ran, what the platform says of it, and the command; null for a ban no command
     * here can carry out, whose {@code message} says why.
     */
    public record Ran(boolean ok, String message, @Nullable String command) {}

    private final StaffBans.Commands commands;
    private final StaffBans.Host host;
    private final LongFunction<Executor> after;

    public BanRunner(StaffBans.Commands commands, StaffBans.Host host, LongFunction<Executor> after) {
        this.commands = commands;
        this.host = host;
        this.after = after;
    }

    /** One that runs {@code commands} on the running platform. */
    public static BanRunner platform(StaffBans.Commands commands) {
        return new BanRunner(
                commands,
                new StaffBans.PlatformHost(),
                seconds -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS, CloudHttp.CALLS));
    }

    /** The terms the commands can run, comma separated; empty for none. */
    public String terms() {
        return commands.terms();
    }

    /**
     * Fills the ban's command and dispatches it as console within {@code wait}, or gives it up unrun. Null when
     * {@code whileLatest}, which runs what it is given while the caller's configure is the latest, no longer does.
     */
    public CompletableFuture<@Nullable Ran> run(
            StaffBans.Ban ban, Duration wait, Predicate<BooleanSupplier> whileLatest) {
        String command;
        try {
            command = command(ban);
        } catch (BanCommand.Refused refused) {
            return CompletableFuture.completedFuture(
                    whileLatest.test(() -> true) ? new Ran(false, refused.getMessage(), null) : null);
        }
        StaffBans.Dispatch dispatch = new StaffBans.Dispatch();
        after.apply(wait.toSeconds()).execute(() -> dispatch.abandon(StaffBans.BUSY));
        if (!whileLatest.test(() -> true)) {
            dispatch.abandon(null);
        } else {
            try {
                host.schedule(() -> {
                    if (whileLatest.test(dispatch::start)) {
                        dispatch.finish(command, ban.player(), host);
                    } else {
                        dispatch.abandon(null);
                    }
                });
            } catch (RejectedExecutionException stopped) {
                dispatch.abandon(null);
            } catch (RuntimeException failure) {
                dispatch.fail(failure);
            }
        }
        return dispatch.outcome.handle((outcome, error) -> {
            if (error != null) return new Ran(false, StaffBans.why(error, command), command);
            return outcome == null ? null : ran(outcome, command);
        });
    }

    private static Ran ran(CommandOutcome outcome, String command) {
        return new Ran(outcome.ok(), outcome.message(), command);
    }

    private String command(StaffBans.Ban ban) {
        String template = commands.of(ban.term());
        if (template.isEmpty()) throw new BanCommand.Refused(StaffBans.Commands.unrunnable(ban.term()));
        if (ban.term() == StaffBans.Term.PERMANENT
                && commands.command().isEmpty()
                && BanCommand.duration(ban).isEmpty()) {
            throw new BanCommand.Refused(StaffBans.PERMANENT_WITHOUT_LENGTH);
        }
        return BanCommand.fill(template, ban);
    }
}
