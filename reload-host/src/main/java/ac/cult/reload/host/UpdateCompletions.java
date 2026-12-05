package ac.cult.reload.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Tab completion for {@code /cult update}. Build numbers and channels come from a cached release list, refreshed in the
 * background at most once per {@link #REFRESH_NANOS}, so a keystroke never waits on the network.
 */
public final class UpdateCompletions {
    static final long REFRESH_NANOS = 5L * 60 * 1_000_000_000;
    static final List<String> KNOWN_CHANNELS = List.of("experimental", "dev");
    private static final int LISTED_JARS = 50;

    private final Supplier<BuildUpdates> source;
    private final Path updates;
    private final String runningBranch;
    private final Executor executor;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile List<BuildUpdates.Listed> listed = List.of();
    private volatile long refreshedAt;
    private volatile boolean refreshed;

    /**
     * @param source the build source to list releases from; null or a throwing supplier completes no builds
     * @param updates the directory {@code /cult update <filename.jar>} takes jars from
     * @param runningBranch the channel the running build follows, offered with the known ones
     * @param executor where the release list is fetched
     */
    public UpdateCompletions(Supplier<BuildUpdates> source, Path updates, String runningBranch, Executor executor) {
        this.source = source;
        this.updates = updates;
        this.runningBranch = runningBranch == null ? "" : runningBranch;
        this.executor = executor;
    }

    /**
     * Suggestions for the last of {@code args}, the arguments after the command root starting at {@code update}.
     *
     * @param builds whether this loader installs builds ({@code latest}, {@code builds}, build numbers and channels)
     */
    public List<String> suggest(String[] args, boolean builds) {
        if (args.length < 2 || !args[0].equalsIgnoreCase("update")) return List.of();
        if (builds) refreshIfStale();
        return complete(args, builds, listed, jars(args[args.length - 1]), runningBranch);
    }

    /** {@code roots} with {@code update} added when it completes {@code typed}, the first argument. */
    public static List<String> withUpdate(List<String> roots, String typed) {
        if (!matches("update", typed) || roots.stream().anyMatch("update"::equalsIgnoreCase)) return roots;
        var merged = new ArrayList<String>(roots.size() + 1);
        merged.addAll(roots);
        merged.add("update");
        return List.copyOf(merged);
    }

    static List<String> complete(
            String[] args, boolean builds, List<BuildUpdates.Listed> listed, List<String> jars, String runningBranch) {
        String typed = args[args.length - 1];
        var candidates = new LinkedHashSet<String>();
        if (args.length == 2) {
            if (builds) {
                candidates.add("latest");
                candidates.add("builds");
                listed.stream().limit(BuildUpdates.LISTED_LINES).forEach(build -> candidates.add(Long.toString(build.number())));
            }
            candidates.addAll(jars);
        } else if (args.length == 3
                && builds
                && (args[1].equalsIgnoreCase("latest") || args[1].equalsIgnoreCase("builds"))) {
            candidates.addAll(KNOWN_CHANNELS);
            if (!runningBranch.isEmpty()) candidates.add(runningBranch);
            listed.forEach(build -> candidates.add(build.branch()));
        }
        return candidates.stream().filter(candidate -> matches(candidate, typed)).toList();
    }

    private static boolean matches(String candidate, String typed) {
        return candidate.toLowerCase(Locale.ROOT).startsWith(typed.toLowerCase(Locale.ROOT));
    }

    private List<String> jars(String typed) {
        try (Stream<Path> files = Files.list(updates)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .filter(name -> BuildUpdates.JAR.matcher(name).matches() && matches(name, typed))
                    .sorted()
                    .limit(LISTED_JARS)
                    .toList();
        } catch (IOException | RuntimeException unreadable) {
            return List.of();
        }
    }

    private void refreshIfStale() {
        if (refreshed && System.nanoTime() - refreshedAt < REFRESH_NANOS) return;
        if (!refreshing.compareAndSet(false, true)) return;
        try {
            executor.execute(() -> {
                try {
                    listed = List.copyOf(source.get().list(null));
                } catch (BuildUpdates.Refused | RuntimeException unavailable) {
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    refreshedAt = System.nanoTime();
                    refreshed = true;
                    refreshing.set(false);
                }
            });
        } catch (RuntimeException rejected) {
            refreshing.set(false);
        }
    }
}
