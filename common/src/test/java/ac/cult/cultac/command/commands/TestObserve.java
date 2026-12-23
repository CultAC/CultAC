package ac.cult.cultac.command.commands;

import ac.cult.cultac.command.commands.CultObserve.Outcome;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** {@code /cult observe} for tests outside this package. */
public final class TestObserve {
    private TestObserve() {}

    /** Switches the server whose config.yml is {@code config}; whether that succeeded. */
    public static boolean switchTo(boolean observeOnly, Path config, Supplier<CompletableFuture<Boolean>> reload) {
        return CultObserve.switchTo(observeOnly, config.toFile(), reload).join() == Outcome.APPLIED;
    }
}
