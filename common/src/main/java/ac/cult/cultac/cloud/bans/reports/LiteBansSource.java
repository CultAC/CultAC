package ac.cult.cultac.cloud.bans.reports;

import java.lang.reflect.Method;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.Nullable;

/** LiteBans, through the statements its API ({@code litebans.api.Database}) prepares on its own database. */
public final class LiteBansSource implements BanSource {
    /** How far back a ban that no longer runs is still reported. */
    static final long PAST = TimeUnit.DAYS.toMillis(365);
    /** How long until everything is read again, for what the smaller reads can't see, such as an edit of an old ban. */
    static final long AGAIN = TimeUnit.DAYS.toMillis(1);
    /** As {@link #AGAIN}, once a running ban's row was gone: it was lifted when it still is. */
    static final long AGAIN_WHEN_GONE = TimeUnit.MINUTES.toMillis(10);
    /** How many bans are remembered as reported. The ones that no longer run are forgotten first. */
    static final int REMEMBERED = 200_000;
    /** As {@link #AGAIN}, where the removals can't be asked for by their date. */
    static final long AGAIN_WITHOUT_DATES = TimeUnit.HOURS.toMillis(1);
    /** Further back than any two time zones differ: a removal's date may be in the database's own. */
    static final long OVERLAP = TimeUnit.HOURS.toMillis(27);
    /** How many of the latest ids each look reads again: one may be stored after a higher one. */
    static final long LATE_IDS = 50;

    static final String FROM_ID = "SELECT * FROM {bans} WHERE id > ? AND (until <= 0 OR until > ? OR time > ?) ORDER BY id";
    static final String REMOVED = "SELECT * FROM {bans} WHERE id > ? AND removed_by_date > ? ORDER BY id";
    static final String FIRST = "SELECT * FROM {bans} ORDER BY id";

    /** Prepares a statement on the ban database, {@code {bans}} standing for its table. */
    interface Statements {
        PreparedStatement prepare(String sql) throws Exception;
    }

    private final Statements database;
    /** Whether the table says when a ban was lifted, and whether it still counts, as its last read had it. */
    private volatile boolean dates = true;

    private volatile boolean marked;
    private @Nullable String store;

    LiteBansSource(Statements database) {
        this.database = database;
    }

    /** LiteBans as {@code plugin}, its class loader, has it. */
    public static LiteBansSource of(ClassLoader plugin) throws Exception {
        Class<?> type = Class.forName("litebans.api.Database", true, plugin);
        Method prepare = type.getMethod("prepareStatement", String.class);
        return new LiteBansSource(sql -> (PreparedStatement) Reflect.invoke(prepare, Reflect.call(type, "get"), sql));
    }

    @Override
    public String plugin() {
        return "LiteBans";
    }

    /** What names the database: its oldest ban, which every server on it reads alike. */
    @Override
    public synchronized @Nullable String store() throws Exception {
        if (store != null) return store;
        try (PreparedStatement statement = database.prepare(FIRST)) {
            statement.setMaxRows(1);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String oldest = rows.getLong("id") + "/" + rows.getString("uuid") + "/" + rows.getLong("time");
                store = RunningSource.hash(oldest);
            }
        }
        return store;
    }

    @Override
    public Reader open() {
        return new LiteBansReader();
    }

    private final class LiteBansReader implements Reader {
        private final ReadPace pace = new ReadPace();
        /** What this run reported, by id. */
        private final Map<Long, Told> sent = new HashMap<>();
        /** The rows the whole read under way has met, and when an earlier one first missed the others. */
        private final Set<Long> met = new HashSet<>();

        private final Map<Long, Long> gone = new HashMap<>();

        private long opened = -1;
        private long lastId;
        private boolean caughtUp;
        private long looked;
        /** Where a look for removals goes on; 0 when none is under way. */
        private long removedAfter;

        private Changes last = Changes.NONE;
        private Runnable then = () -> {};

        @Override
        public Changes next(long now) throws Exception {
            if (!last.isEmpty()) return last;
            looked = now;
            long again = !gone.isEmpty() ? AGAIN_WHEN_GONE : dates ? AGAIN : AGAIN_WITHOUT_DATES;
            if (opened < 0 || now - opened > again && caughtUp) {
                opened = now;
                lastId = 0;
                caughtUp = false;
                removedAfter = 0;
                met.clear();
            }
            while (true) {
                if (caughtUp && removedAfter == 0 && !pace.due(now)) return Changes.NONE;
                long start = System.nanoTime();
                Page page = caughtUp && dates && removedAfter > 0 ? removed(now) : bans(now);
                pace.read(now, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                last = page.changes();
                then = page.then();
                if (!last.isEmpty()) return last;
                // Nothing in this page to report: go on to the next, or stop once a round is over.
                delivered();
                if (page.lastOfRound()) return Changes.NONE;
            }
        }

        private Page bans(long now) throws Exception {
            boolean latest = caughtUp;
            long from = latest ? Math.max(0, lastId - LATE_IDS) : lastId;
            List<Row> rows;
            try (PreparedStatement statement = database.prepare(FROM_ID)) {
                statement.setLong(1, from);
                statement.setLong(2, now);
                statement.setLong(3, now - PAST);
                rows = read(statement, now);
            }
            boolean end = rows.size() < MOST;
            long newest = rows.isEmpty() ? lastId : Math.max(lastId, rows.getLast().id());
            if (!latest) rows.forEach(row -> met.add(row.id()));
            Changes found = changes(rows);
            if (!latest && end) found = withGone(found, now);
            return new Page(found, !dates && end, () -> {
                lastId = newest;
                if (end) {
                    caughtUp = true;
                    removedAfter = dates ? 1 : 0;
                }
            });
        }

        /** The bans lifted lately. */
        private Page removed(long now) throws Exception {
            List<Row> rows;
            try (PreparedStatement statement = database.prepare(REMOVED)) {
                statement.setLong(1, removedAfter - 1);
                statement.setTimestamp(2, new Timestamp(now - OVERLAP));
                rows = read(statement, now);
            }
            boolean end = rows.size() < MOST;
            long after = end ? 0 : rows.getLast().id() + 1;
            return new Page(changes(rows), end, () -> removedAfter = after);
        }

        /**
         * {@code found} and, while there is room, the unbans of the running bans whose rows two whole reads missed.
         */
        private Changes withGone(Changes found, long now) {
            List<ReportedUnban> unbans = new ArrayList<>(found.unbans());
            Map<Long, Long> missing = new HashMap<>();
            for (Map.Entry<Long, Told> entry : sent.entrySet()) {
                Told told = entry.getValue();
                if (!told.runs(now) || met.contains(entry.getKey())) continue;
                Long before = gone.get(entry.getKey());
                missing.put(entry.getKey(), before == null ? now : before);
                if (before == null || unbans.size() >= MOST) continue;
                String id = "litebans-" + entry.getKey() + "-" + told.start();
                unbans.add(new ReportedUnban(id, told.player(), before, null, null));
                pending.put(entry.getKey(), told.lift());
            }
            missing.keySet().removeAll(pending.keySet());
            gone.clear();
            gone.putAll(missing);
            return new Changes(found.bans(), unbans);
        }

        /** The rows' reports, without those already made. */
        private Changes changes(List<Row> rows) {
            List<ReportedBan> bans = new ArrayList<>();
            List<ReportedUnban> unbans = new ArrayList<>();
            for (Row row : rows) {
                if (row.ban() == null) continue;
                Told told = Told.of(row);
                if (told.equals(sent.get(row.id()))) continue;
                bans.add(row.ban());
                if (row.unban() != null) unbans.add(row.unban());
                pending.put(row.id(), told);
            }
            return new Changes(bans, unbans);
        }

        private final Map<Long, Told> pending = new HashMap<>();

        /** On taking over, a whole read finds what the other server could not tell. */
        @Override
        public void follow(long now) {
            opened = -1;
        }

        @Override
        public void delivered() {
            if (sent.size() + pending.size() > REMEMBERED) sent.values().removeIf(told -> !told.runs(looked));
            pending.forEach((id, told) -> {
                if (sent.size() < REMEMBERED || sent.containsKey(id)) sent.put(id, told);
            });
            pending.clear();
            then.run();
            then = () -> {};
            last = Changes.NONE;
        }
    }

    private record Page(Changes changes, boolean lastOfRound, Runnable then) {}

    /** One row: a null {@code ban} bans no player this server can name, as a ban of an address alone. */
    private record Row(long id, @Nullable ReportedBan ban, @Nullable ReportedUnban unban) {
    }

    /**
     * What was reported of a row, enough to tell whether it says anything new: when it was lifted is not, as one
     * without a date moves.
     */
    private record Told(UUID player, long start, long end, boolean lifted, int text) {
        static Told of(Row row) {
            ReportedBan ban = row.ban();
            return new Told(
                    ban.player(),
                    ban.start(),
                    ban.end() == null ? Long.MAX_VALUE : ban.end(),
                    row.unban() != null,
                    Objects.hash(ban.reason(), ban.staff(), ban.server()));
        }

        boolean runs(long now) {
            return !lifted && end > now;
        }

        Told lift() {
            return new Told(player, start, end, true, text);
        }
    }

    private List<Row> read(PreparedStatement statement, long now) throws SQLException {
        statement.setMaxRows(MOST);
        List<Row> rows = new ArrayList<>();
        try (ResultSet results = statement.executeQuery()) {
            Set<String> columns = columns(results.getMetaData());
            dates = columns.contains("removed_by_date");
            marked = columns.contains("active");
            while (rows.size() < MOST && results.next()) rows.add(row(results, now));
        }
        return rows;
    }

    private static Set<String> columns(ResultSetMetaData table) throws SQLException {
        Set<String> names = new HashSet<>();
        for (int i = 1; i <= table.getColumnCount(); i++) names.add(table.getColumnName(i).toLowerCase(Locale.ROOT));
        return names;
    }

    private Row row(ResultSet row, long now) throws SQLException {
        long id = row.getLong("id");
        UUID player = uuid(row.getString("uuid"));
        long start = row.getLong("time");
        if (player == null || start <= 0) return new Row(id, null, null);
        long until = row.getLong("until");
        String scope = row.getString("server_scope");
        String name = "litebans-" + id + "-" + start;
        ReportedBan ban = new ReportedBan(
                name,
                player,
                null,
                start,
                until > 0 ? until : null,
                row.getString("reason"),
                row.getString("banned_by_name"),
                scope == null || scope.isBlank() || scope.equals("*") ? null : scope);
        String by = row.getString("removed_by_name");
        // LiteBans itself signs with names such as #expired.
        boolean itself = by != null && by.startsWith("#");
        boolean nobody = by == null || by.isBlank();
        // A ban LiteBans itself no longer counts as active is not in force, whoever ended it.
        if (nobody && (ban.over(now) || !marked || row.getBoolean("active"))) return new Row(id, ban, null);
        if (itself && ban.over(now)) return new Row(id, ban, null);
        long at = removedAt(row, now);
        if (ban.end() != null && at >= ban.end()) return new Row(id, ban, null);
        return new Row(
                id,
                ban,
                new ReportedUnban(
                        name, player, Math.max(start, at), itself || nobody ? null : by, row.getString("removed_by_reason")));
    }

    private static long removedAt(ResultSet row, long now) {
        try {
            Timestamp at = row.getTimestamp("removed_by_date");
            return at == null || at.getTime() > now || at.getTime() <= 0 ? now : at.getTime();
        } catch (SQLException undated) {
            return now;
        }
    }

    private static @Nullable UUID uuid(@Nullable String text) {
        if (text == null || text.length() != 36) return null;
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException named) {
            return null;
        }
    }
}
