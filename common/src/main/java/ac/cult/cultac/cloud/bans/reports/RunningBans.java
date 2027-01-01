package ac.cult.cultac.cloud.bans.reports;

import ac.cult.cultac.utils.anticheat.LogThrottle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.Nullable;

/**
 * Reads a plugin that only answers which bans run: one that two reads in a row miss before its end was lifted. One
 * read alone may be cut short, as by a lost database connection the plugin keeps to itself. The bans reported as
 * running are kept in {@code file}, so an unban while the server was down is still seen.
 */
final class RunningBans implements BanSource.Reader {
    private static final LogThrottle LOG = new LogThrottle();

    /** A plugin's running player bans. */
    interface Running {
        List<ReportedBan> read() throws Exception;
    }

    private record Kept(UUID player, @Nullable Long end) {}

    private final Running plugin;
    /** How often a server that doesn't report looks, and how long it remembers what it saw lifted. */
    static final long FOLLOW_MILLIS = TimeUnit.MINUTES.toMillis(10);

    static final long REMEMBER_MILLIS = TimeUnit.HOURS.toMillis(1);

    private final @Nullable Path file;
    private final ReadPace pace = new ReadPace();
    /** The bans the service has as running, by id. */
    private final Map<String, Kept> reported;
    /** What this run reported of each, so an edit goes out again. */
    private final Map<String, ReportedBan> sent = new LinkedHashMap<>();

    /** The bans the last read missed, with when it did. */
    private Map<String, Long> missed = Map.of();

    /** The bans found lifted while another server reported them, by id: told on taking over, in case it could not. */
    private final Map<String, ReportedUnban> lifted = new LinkedHashMap<>();

    private long followed = Long.MIN_VALUE;
    private boolean unsaved;

    private List<ReportedBan> bans = List.of();
    private List<ReportedUnban> unbans = List.of();
    private BanSource.Changes last = BanSource.Changes.NONE;

    RunningBans(Running plugin, @Nullable Path file) {
        this.plugin = plugin;
        this.file = file;
        this.reported = load(file);
    }

    @Override
    public BanSource.Changes next(long now) throws Exception {
        if (!last.isEmpty()) return last;
        if (bans.isEmpty() && unbans.isEmpty()) {
            if (!pace.due(now)) return BanSource.Changes.NONE;
            long start = System.nanoTime();
            List<ReportedBan> running = plugin.read();
            pace.read(now, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            compare(running, now);
            unbans.addAll(lifted.values());
            if (unsaved && bans.isEmpty() && unbans.isEmpty()) save();
        }
        last = new BanSource.Changes(
                List.copyOf(bans.subList(0, Math.min(BanSource.MOST, bans.size()))),
                List.copyOf(unbans.subList(0, Math.min(BanSource.MOST, unbans.size()))));
        return last;
    }

    @Override
    public void follow(long now) throws Exception {
        if (followed != Long.MIN_VALUE && now - followed < FOLLOW_MILLIS) return;
        followed = now;
        compare(plugin.read(), now);
        lifted.values().removeIf(unban -> unban.at() < now - REMEMBER_MILLIS);
        for (ReportedUnban unban : unbans) {
            lifted.put(unban.id(), unban);
            reported.remove(unban.id());
        }
        for (ReportedBan ban : bans) {
            // Another reporter may have sent the edit, even if the ban changes back before we take over.
            sent.remove(ban.id());
            reported.put(ban.id(), new Kept(ban.player(), ban.end()));
        }
        bans = List.of();
        unbans = List.of();
        last = BanSource.Changes.NONE;
        save();
    }

    private void compare(List<ReportedBan> running, long now) {
        Set<String> ids = new HashSet<>();
        List<ReportedBan> changed = new ArrayList<>();
        for (ReportedBan ban : running) {
            if (ban.over(now) || !ids.add(ban.id())) continue;
            // Still running, so not lifted, though there is nobody to report.
            if (ban.player() == null) continue;
            if (!ban.equals(sent.get(ban.id()))) changed.add(ban);
        }
        lifted.keySet().removeAll(ids);
        List<ReportedUnban> gone = new ArrayList<>();
        Map<String, Long> missing = new HashMap<>();
        reported.entrySet().removeIf(entry -> {
            if (ids.contains(entry.getKey())) return false;
            Kept kept = entry.getValue();
            boolean ended = kept.end() != null && kept.end() <= now;
            Long before = missed.get(entry.getKey());
            if (ended || before != null) sent.remove(entry.getKey());
            if (ended) return true;
            missing.put(entry.getKey(), before == null ? now : before);
            if (before != null) gone.add(new ReportedUnban(entry.getKey(), kept.player(), before, null, null));
            return false;
        });
        missed = missing;
        bans = changed;
        unbans = gone;
    }

    @Override
    public void delivered() {
        if (last.isEmpty()) return;
        for (ReportedBan ban : last.bans()) {
            sent.put(ban.id(), ban);
            reported.put(ban.id(), new Kept(ban.player(), ban.end()));
        }
        for (ReportedUnban unban : last.unbans()) {
            reported.remove(unban.id());
            lifted.remove(unban.id());
        }
        bans = bans.subList(last.bans().size(), bans.size());
        unbans = unbans.subList(last.unbans().size(), unbans.size());
        last = BanSource.Changes.NONE;
        if (bans.isEmpty() && unbans.isEmpty()) save();
    }

    private static Map<String, Kept> load(@Nullable Path file) {
        Map<String, Kept> kept = new LinkedHashMap<>();
        if (file == null || !Files.isRegularFile(file)) return kept;
        try {
            for (JsonElement row : JsonParser.parseString(Files.readString(file)).getAsJsonArray()) {
                JsonObject ban = row.getAsJsonObject();
                kept.put(
                        ban.get("id").getAsString(),
                        new Kept(
                                UUID.fromString(ban.get("player").getAsString()),
                                ban.has("end") ? ban.get("end").getAsLong() : null));
            }
        } catch (IOException | RuntimeException unreadable) {
            kept.clear();
        }
        return kept;
    }

    private void save() {
        if (file == null) return;
        JsonArray rows = new JsonArray();
        reported.forEach((id, kept) -> {
            JsonObject row = new JsonObject();
            row.addProperty("id", id);
            row.addProperty("player", kept.player().toString());
            if (kept.end() != null) row.addProperty("end", kept.end());
            rows.add(row);
        });
        try {
            Path next = file.resolveSibling(file.getFileName() + ".new");
            Files.write(next, rows.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
            unsaved = false;
        } catch (IOException unwritable) {
            unsaved = true;
            LOG.warn("save", "Cannot save reported bans to " + file + ". Retrying on the next read", unwritable);
        }
    }
}
