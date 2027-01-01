package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

/**
 * The revision this server runs, kept in {@value #FILE} so a start without the cloud service runs it too, and the one an
 * apply is trying. Every live generation of the plugin shares both, since a reload covers them all.
 */
public final class RevisionStore {
    public static final String FILE = "cloud-config.json";

    private static final String TEMPORARY = ".cloud-config-";
    private static final String SHARED = "cultac.cloud.config";
    private static final String RUNS = "runs";
    private static final String TRIES = "tries";
    private static final String TOLD = "told";
    /** Stands for no revision: the server's own files decide. */
    private static final String NONE = "";
    /** Stands for a revision nobody can read. */
    private static final String UNREADABLE = "unreadable";

    /** By data folder, for a process without a runtime host. */
    static final Map<Path, Map<String, String>> LOCAL = new ConcurrentHashMap<>();

    /** A saved text and the revision in it. */
    private record Read(String text, @Nullable Revision revision) {}

    private final Path file;
    private final Map<String, String> state;
    private volatile Read read = new Read(NONE, null);

    private RevisionStore(Path file, Map<String, String> state) {
        this.file = file;
        this.state = state;
    }

    /** The store of the plugin whose data folder is {@code folder}. */
    @SuppressWarnings("unchecked")
    public static RevisionStore at(Path folder) {
        var host = RuntimeEnvironment.host();
        Map<String, String> state = host == null
                ? LOCAL.computeIfAbsent(folder.toAbsolutePath(), path -> new ConcurrentHashMap<>())
                : (Map<String, String>) host.shared(SHARED, ConcurrentHashMap::new);
        return new RevisionStore(folder.resolve(FILE), state);
    }

    /** The revision this server runs; null while its own files decide, or when nobody can read what it ran. */
    public @Nullable Revision runs() {
        String saved = state.computeIfAbsent(RUNS, key -> saved());
        Read last = read;
        if (!last.text.equals(saved)) read = last = new Read(saved, parse(saved));
        return last.revision;
    }

    /** Whether the revision this server runs sets {@code key}. */
    public boolean sets(String key) {
        Revision runs = state.containsKey(RUNS) ? runs() : null;
        return runs != null && runs.values().containsKey(key);
    }

    /**
     * What a reload puts over {@code files}: the revision being tried, else the one this server runs; null for nothing.
     *
     * @throws ManagedConfig.Refused when the revision being tried does not fit these files
     */
    public @Nullable ManagedConfig over(ServerFiles files) throws ManagedConfig.Refused {
        String tried = state.get(TRIES);
        if (tried != null) return tried.equals(NONE) ? null : ManagedConfig.of(Revision.read(tried), files);
        Revision revision = runs();
        if (revision == null) return state.get(RUNS).equals(UNREADABLE) ? ManagedConfig.withheld(files) : null;
        try {
            ManagedConfig config = ManagedConfig.saved(revision, files);
            if (state.putIfAbsent(TOLD, NONE) == null) tell(revision, config);
            return config;
        } catch (RuntimeException unusable) {
            LogUtil.error(
                    "Cloud config: cannot run version " + revision.number() + " of " + FILE + ". This server runs"
                            + " its own files without the commands of punishments.yml",
                    unusable);
            return ManagedConfig.withheld(files);
        }
    }

    /** Says once in a process what it starts with. */
    private static void tell(Revision revision, ManagedConfig config) {
        String started = "Cloud config: running version " + revision.number() + " from " + FILE;
        if (config.skipped().isEmpty()) {
            LogUtil.info(started);
            return;
        }
        LogUtil.warn(started + "; not for this build: "
                + LogThrottle.oneLine(String.join(", ", config.skipped()), LogThrottle.MAX_CLIPPED));
    }

    /**
     * Lets reloads run {@code revision}, null for the files alone, until {@link #keep} or {@link #withdraw}. {@code now}
     * gives the time from which a switch it sets anew counts.
     */
    public void attempt(@Nullable Revision revision, ToLongFunction<String> now) {
        synchronized (state) {
            Revision runs = runs();
            state.put(TRIES, revision == null ? NONE : revision.taken(runs, now).saved());
        }
    }

    /**
     * Ends an attempt; the revision that ran before it is the one that runs. False when it had ended before: a load of
     * files that let the service set nothing here ends it too.
     */
    public boolean withdraw() {
        synchronized (state) {
            return state.remove(TRIES) != null;
        }
    }

    /**
     * Ends an attempt with {@code revision}, null for the files alone, as the one this server runs from here on. False,
     * and nothing changes, when it had ended before, as {@link #withdraw} says.
     */
    public boolean keep(@Nullable Revision revision) throws IOException {
        synchronized (state) {
            String tried = state.remove(TRIES);
            if (tried == null) return false;
            String text = revision == null ? NONE : revision.saved();
            // What staff set during the attempt stands only in what was tried.
            if (revision != null && !tried.equals(NONE)) {
                Revision attempted = Revision.read(tried);
                if (attempted.id().equals(revision.id())) text = tried;
            }
            state.put(TOLD, NONE);
            state.put(RUNS, text);
            if (revision == null) Files.deleteIfExists(file);
            else write(text);
            return true;
        }
    }

    /** Drops every revision, the saved one too: the server's own files decide, as if there had never been one. */
    public void forget() {
        synchronized (state) {
            boolean ran = !NONE.equals(state.getOrDefault(RUNS, NONE));
            state.remove(TRIES);
            state.put(RUNS, NONE);
            dropLeftovers();
            try {
                if (Files.deleteIfExists(file) || ran)
                    LogUtil.info("Cloud config: off in config.yml, so this server runs its own files");
            } catch (IOException kept) {
                LogUtil.warn("Cloud config: cannot delete " + FILE + ", which nothing uses: " + kept);
            }
        }
    }

    /** Gives the revision this server runs another number; false when it runs none, or has that number. */
    public boolean number(int number) throws IOException {
        return change(RUNS, revision -> revision.numbered(number));
    }

    /**
     * Takes note of {@code files}, over which this server runs its revision: a switch they have otherwise than when the
     * server took the revision is staff's from here on, until the website sets it to something else.
     */
    public void heard(ServerFiles files) {
        tryChange(RUNS, revision -> revision.heard(files));
    }

    /**
     * Makes what config.yml says of the switch {@code key} the newest word on it from the next reload on, unless the
     * website set it after {@code at}, when staff did; run the answer to take that back.
     */
    public Runnable staffSet(String key, long at) {
        Map<String, String> before = new HashMap<>();
        synchronized (state) {
            for (String which : List.of(RUNS, TRIES)) {
                String saved = state.get(which);
                if (tryChange(which, revision -> revision.staffSet(key, at))) before.put(which, saved);
            }
        }
        return () -> before.forEach((which, saved) -> {
            Revision was = Revision.read(saved);
            tryChange(which, revision -> revision.equals(was.staffSet(key, at)) ? was : revision);
        });
    }

    private boolean tryChange(String which, UnaryOperator<Revision> change) {
        try {
            return change(which, change);
        } catch (IOException unsaved) {
            LogUtil.warn("Cloud config: cannot save " + FILE + ", so a restart may not know what staff switched: "
                    + unsaved);
            return true;
        }
    }

    /** Whether {@code change} made the revision {@code which} stands for another. */
    private boolean change(String which, UnaryOperator<Revision> change) throws IOException {
        synchronized (state) {
            String saved = state.get(which);
            Revision revision = saved == null ? null : parse(saved);
            if (revision == null) return false;
            String changed = change.apply(revision).saved();
            if (changed.equals(saved)) return false;
            state.put(which, changed);
            if (which.equals(RUNS)) write(changed);
            return true;
        }
    }

    private String saved() {
        dropLeftovers();
        try {
            String saved = Files.readString(file);
            Revision revision = Revision.read(saved);
            // Dropping a malformed switch as an unsupported setting could restore the file's ban commands.
            for (String key : ServerFiles.SWITCHES) {
                Object value = revision.values().get(key);
                if (value != null && !(value instanceof Boolean))
                    throw new IllegalArgumentException(key + " is not a switch");
            }
            return saved;
        } catch (IOException | RuntimeException unreadable) {
            if (unreadable instanceof NoSuchFileException && Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
                return NONE;
            LogUtil.warn(
                    "Cloud config: cannot read " + FILE + " (" + unreadable.getMessage() + "). This server runs its"
                            + " own files without the commands of punishments.yml until the cloud service answers");
            return UNREADABLE;
        }
    }

    /** Deletes what a write that a stop cut off left behind. */
    private void dropLeftovers() {
        Path folder = file.toAbsolutePath().getParent();
        try (var leftovers = Files.newDirectoryStream(folder, TEMPORARY + "*.tmp")) {
            for (Path leftover : leftovers) Files.deleteIfExists(leftover);
        } catch (IOException | DirectoryIteratorException ignored) {
            // They take a little space and nothing reads them.
        }
    }

    private void write(String text) throws IOException {
        Path target = file.toAbsolutePath();
        Path temporary = Files.createTempFile(target.getParent(), TEMPORARY, ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static @Nullable Revision parse(String saved) {
        return saved.equals(NONE) || saved.equals(UNREADABLE) ? null : Revision.read(saved);
    }
}
