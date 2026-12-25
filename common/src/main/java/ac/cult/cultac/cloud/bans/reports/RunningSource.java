package ac.cult.cultac.cloud.bans.reports;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.Nullable;

/** A ban plugin that tells only which bans run, not who lifted one or the bans before. */
public abstract class RunningSource implements BanSource {
    private static final long STORE_NANOS = TimeUnit.HOURS.toNanos(1);

    private final @Nullable Path kept;
    private @Nullable String store;
    private long storeAt;

    /** {@code kept} remembers the reported bans over a restart; null for no file. */
    protected RunningSource(@Nullable Path kept) {
        this.kept = kept;
    }

    /** The bans of players that run now. */
    protected abstract List<ReportedBan> running() throws Exception;

    private synchronized List<ReportedBan> read() throws Exception {
        List<ReportedBan> bans = running();
        store = bans.stream()
                .filter(ban -> ban.end() == null)
                .min(Comparator.comparingLong(ReportedBan::start).thenComparing(ReportedBan::id))
                .map(ban -> hash(ban.id() + "/" + ban.player()))
                .orElse(null);
        storeAt = System.nanoTime();
        return bans;
    }

    /** What names the database: its oldest permanent ban, which every server on it reads alike. */
    @Override
    public synchronized @Nullable String store() throws Exception {
        if (storeAt == 0 || System.nanoTime() - storeAt > STORE_NANOS) read();
        return store;
    }

    @Override
    public final Reader open() {
        return new RunningBans(this::read, kept);
    }

    static String hash(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
