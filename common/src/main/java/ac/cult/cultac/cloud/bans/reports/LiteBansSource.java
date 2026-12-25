package ac.cult.cultac.cloud.bans.reports;

import java.lang.reflect.Method;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.Nullable;

/** LiteBans, through the statements its API ({@code litebans.api.Database}) prepares on its own database. */
public final class LiteBansSource implements BanSource {
    /** How far back a ban that no longer runs is still reported. */
    static final long PAST = TimeUnit.DAYS.toMillis(365);
    /** How long until everything is read again, for what the smaller reads can't see, such as an edit of an old ban. */
    static final long AGAIN = TimeUnit.DAYS.toMillis(1);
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
        /** The latest bans and removals this run reported. */
        private final Map<Long, Object> sent = new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Object> eldest) {
                return size() > 20_000;
            }
        };

        private long opened = -1;
        private long lastId;
        private boolean caughtUp;
        private boolean dates = true;
        /** Where a look for removals goes on; 0 when none is under way. */
        private long removedAfter;

        private Changes last = Changes.NONE;
        private Runnable then = () -> {};

        @Override
        public Changes next(long now) throws Exception {
            if (!last.isEmpty()) return last;
            if (opened < 0 || now - opened > (dates ? AGAIN : AGAIN_WITHOUT_DATES) && caughtUp) {
                opened = now;
                lastId = 0;
                caughtUp = false;
                dates = true;
                removedAfter = 0;
                sent.clear();
            }
            while (true) {
                if (caughtUp && removedAfter == 0 && !pace.due(now)) return Changes.NONE;
                long start = System.nanoTime();
                Page page = caughtUp && dates && removedAfter > 0 ? removed(now) : bans(now);
                if (page == null) continue;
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
            return new Page(changes(rows, latest), !dates && end, () -> {
                lastId = newest;
                if (end) {
                    caughtUp = true;
                    removedAfter = dates ? 1 : 0;
                }
            });
        }

        /** The bans lifted lately; null when this database has no date for them. */
        private @Nullable Page removed(long now) throws Exception {
            List<Row> rows;
            try (PreparedStatement statement = database.prepare(REMOVED)) {
                statement.setLong(1, removedAfter - 1);
                statement.setTimestamp(2, new Timestamp(now - OVERLAP));
                rows = read(statement, now);
            } catch (SQLException undated) {
                dates = false;
                removedAfter = 0;
                return null;
            }
            boolean end = rows.size() < MOST;
            long after = end ? 0 : rows.getLast().id() + 1;
            return new Page(changes(rows, true), end, () -> removedAfter = after);
        }

        /** The rows' reports, without those already made; {@code known} when only new ones may be told. */
        private Changes changes(List<Row> rows, boolean known) {
            List<ReportedBan> bans = new ArrayList<>();
            List<ReportedUnban> unbans = new ArrayList<>();
            for (Row row : rows) {
                if (row.ban() == null || known && row.report().equals(sent.get(row.id()))) continue;
                bans.add(row.ban());
                if (row.unban() != null) unbans.add(row.unban());
                pending.put(row.id(), row.report());
            }
            return new Changes(bans, unbans);
        }

        private final Map<Long, Object> pending = new LinkedHashMap<>();

        @Override
        public void delivered() {
            sent.putAll(pending);
            pending.clear();
            then.run();
            then = () -> {};
            last = Changes.NONE;
        }
    }

    private record Page(Changes changes, boolean lastOfRound, Runnable then) {}

    /** One row: a null {@code ban} bans no player this server can name, as a ban of an address alone. */
    private record Row(long id, @Nullable ReportedBan ban, @Nullable ReportedUnban unban) {
        /** What tells whether the row says anything new: when it was lifted is not, as one without a date moves. */
        List<Object> report() {
            return List.of(ban, unban != null);
        }
    }

    private static List<Row> read(PreparedStatement statement, long now) throws SQLException {
        statement.setMaxRows(MOST);
        List<Row> rows = new ArrayList<>();
        try (ResultSet results = statement.executeQuery()) {
            while (rows.size() < MOST && results.next()) rows.add(row(results, now));
        }
        return rows;
    }

    private static Row row(ResultSet row, long now) throws SQLException {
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
        if (by == null || by.isBlank() || itself && ban.over(now)) return new Row(id, ban, null);
        long at = removedAt(row, now);
        if (ban.end() != null && at >= ban.end()) return new Row(id, ban, null);
        return new Row(
                id,
                ban,
                new ReportedUnban(
                        name, player, Math.max(start, at), itself ? null : by, row.getString("removed_by_reason")));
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
