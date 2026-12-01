package ac.cult.reload.host;

import ac.grim.grimac.api.GrimAPIProvider;
import ac.grim.grimac.api.GrimAbstractAPI;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * The part of a bootstrap that is the same on every host without Paper's or Velocity's own plugin: the generation
 * manager's lifecycle and the loader's own commands ({@code update <file.jar>} and {@code runtimes}). The host supplies
 * its native senders and players through {@link Natives}.
 */
public final class HostBootstrap {
    /** What the host's own API answers about senders and players. */
    public interface Natives {
        void tell(Object sender, String line);

        boolean hasPermission(Object sender, String node);

        /** The online native player of that exact name; null when offline. */
        Object player(String name);

        /** The names of the online players among {@code players}. */
        List<String> names(List<UUID> players);

        /** Runs {@code command} as {@code sender} through the host's command system. */
        void dispatch(Object sender, String command);
    }

    private final GenerationManager runtimes;
    private final Natives natives;
    private final Consumer<String> log;

    public HostBootstrap(GenerationManager runtimes, Natives natives, Consumer<String> log) {
        this.runtimes = runtimes;
        this.natives = natives;
        this.log = log;
    }

    public GenerationManager runtimes() {
        return runtimes;
    }

    /** Loads the bundled runtime, publishes the stable API and starts it. */
    public void start(InputStream bundledRuntime) throws Exception {
        runtimes.loadInitial(bundledRuntime);
        GrimAPIProvider.init((GrimAbstractAPI) runtimes.publicApi());
        runtimes.startInitial();
        log.accept("CultAC " + runtimes.currentBuild() + " is running");
    }

    public CompletionStage<Void> stop(Path installed) {
        return runtimes.shutdown(installed);
    }

    public String primaryRoot() {
        return runtimes.commandRoots().getFirst();
    }

    /** {@code /<root> <args>}: the loader's own subcommands, else the current engine's command. */
    public void command(Object sender, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("update")) {
            if (!natives.hasPermission(sender, "cult.update")) {
                natives.tell(sender, "You do not have permission.");
                return;
            }
            if (args.length != 2) {
                natives.tell(sender, "Usage: /" + primaryRoot() + " update <filename.jar>");
                return;
            }
            runtimes.update(args[1])
                    .whenComplete((message, error) ->
                            natives.tell(sender, error == null ? message : "Update failed: " + error.getMessage()));
        } else if (args.length > 0 && args[0].equalsIgnoreCase("runtimes")) {
            if (!natives.hasPermission(sender, "cult.runtimes")) {
                natives.tell(sender, "You do not have permission.");
                return;
            }
            runtimes(sender, args);
        } else {
            String targetName = CommandRouting.target(args);
            Object target = targetName == null ? sender : natives.player(targetName);
            runtimes.execute(
                    sender, primaryRoot() + " " + String.join(" ", args), target, CommandRouting.aggregate(args));
        }
    }

    public CompletionStage<List<String>> suggest(Object sender, String[] args) {
        return runtimes.suggest(sender, primaryRoot() + " " + String.join(" ", args));
    }

    /** {@code /cult runtimes [id [command]]}; commands run as the sender, once per player of that runtime. */
    private void runtimes(Object sender, String[] args) {
        if (args.length == 1) {
            runtimes.status().forEach(line -> natives.tell(sender, line));
            return;
        }
        try {
            List<String> names = new ArrayList<>(natives.names(runtimes.players(args[1])));
            if (args.length == 2) {
                natives.tell(sender, runtimes.status(args[1]));
                natives.tell(sender, "Players: " + String.join(", ", names));
                return;
            }
            for (String line : CommandRouting.perPlayer(args, names)) natives.dispatch(sender, line);
            natives.tell(sender, "Ran the command for " + names.size() + " player(s) on runtime " + args[1]);
        } catch (IllegalArgumentException unknown) {
            natives.tell(sender, unknown.getMessage());
        }
    }

    /** Splits a greedy command argument the way a plugin command receives its arguments. */
    public static String[] arguments(String input) {
        if (input == null || input.isEmpty()) return new String[0];
        return input.split(" ", -1);
    }

    /** Logs {@code failure} through {@code report}, as every bootstrap reports a refused or failed connection. */
    public static Consumer<Throwable> reporting(Consumer<String> report, String what) {
        return failure -> report.accept(what + ": " + failure);
    }
}
