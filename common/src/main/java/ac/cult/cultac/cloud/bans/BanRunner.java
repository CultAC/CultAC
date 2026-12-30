package ac.cult.cultac.cloud.bans;

import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.platform.api.CommandOutcome;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;

/** Runs the commands of the bans the cloud service sends. */
public final class BanRunner {
    /**
     * How a ban ended: whether its command ran, what the platform says of it, and the command; null for a ban no command
     * here can carry out, whose {@code message} says why; {@code again} when nothing took it, so a later try is safe.
     */
    public record Ran(boolean ok, String message, @Nullable String command, boolean again) {
        Ran(boolean ok, String message, @Nullable String command) {
            this(ok, message, command, false);
        }

        public static Ran not(String why) {
            return new Ran(false, why, null);
        }
    }

    private final StaffBans.Host host;
    private final LongFunction<Executor> after;

    public BanRunner(StaffBans.Host host, LongFunction<Executor> after) {
        this.host = host;
        this.after = after;
    }

    /** One on the running platform. */
    public static BanRunner platform() {
        return new BanRunner(
                new StaffBans.PlatformHost(),
                seconds -> CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS, CloudHttp.CALLS));
    }

    /** Whether a console takes {@code command}, a ban of {@code player}, now. */
    public boolean reaches(String command, UUID player) {
        return (host.online(player) || !host.elsewhere(player)) && host.reaches(command, player);
    }

    /**
     * Whether {@code command}, a ban of {@code player} that nothing ran, waits here for them to leave a server that
     * can't run it. The service hears nothing then: a report starts the hour after which it ends the ban as failed.
     */
    public boolean waits(@Nullable String command, UUID player) {
        return command != null && host.online(player) && !host.reaches(command, player);
    }

    /**
     * Dispatches {@code command}, the ban of {@code player}, as console within {@code wait}, or gives it up unrun. Null
     * when {@code whileLatest}, which runs what it is given while the caller's configure is the latest, no longer does,
     * or when no console can take the command any more.
     */
    public CompletableFuture<@Nullable Ran> run(
            String command, UUID player, Duration wait, Predicate<BooleanSupplier> whileLatest) {
        StaffBans.Dispatch dispatch = new StaffBans.Dispatch();
        after.apply(wait.toSeconds()).execute(() -> dispatch.abandon(StaffBans.BUSY));
        if (!whileLatest.test(() -> true)) {
            dispatch.abandon(null);
        } else {
            try {
                host.schedule(() -> {
                    if (!reaches(command, player)) {
                        dispatch.abandon(null);
                    } else if (whileLatest.test(dispatch::start)) {
                        dispatch.finish(command, player, host);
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
        return new Ran(outcome.ok(), outcome.message(), command, outcome.again());
    }
}
