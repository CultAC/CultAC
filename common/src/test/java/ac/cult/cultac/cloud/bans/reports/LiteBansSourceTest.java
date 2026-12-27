package ac.cult.cultac.cloud.bans.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class LiteBansSourceTest {
    private static final long NOW = 1_766_685_600_000L;
    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
    private static final long DAY = TimeUnit.DAYS.toMillis(1);

    /** The table's rows by id; the statements below answer from it as the database would. */
    private final List<Map<String, Object>> table = new ArrayList<>();
    private boolean dated = true;
    private int statements;

    private final LiteBansSource source = new LiteBansSource(this::prepare);
    private final BanSource.Reader reader = source.open();

    private Map<String, Object> ban(long id, long start, long until) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("uuid", new UUID(0, id).toString());
        row.put("time", start);
        row.put("until", until);
        row.put("reason", "Cheating");
        row.put("banned_by_name", "Mod");
        row.put("server_scope", "*");
        table.add(row);
        return row;
    }

    private PreparedStatement prepare(String sql) {
        statements++;
        Map<Integer, Object> values = new HashMap<>();
        return (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeQuery")) return results(select(sql, values));
                    if (method.getName().startsWith("set") && args.length == 2) values.put((Integer) args[0], args[1]);
                    return null;
                });
    }

    private List<Map<String, Object>> select(String sql, Map<Integer, Object> values) throws SQLException {
        if (sql.equals(LiteBansSource.FIRST)) return table;
        if (sql.equals(LiteBansSource.FROM_ID)) {
            return table.stream()
                    .filter(row -> (long) row.get("id") > (long) values.get(1))
                    .filter(row -> (long) row.get("until") <= 0
                            || (long) row.get("until") > (long) values.get(2)
                            || (long) row.get("time") > (long) values.get(3))
                    .toList();
        }
        if (!dated) throw new SQLException("Unknown column removed_by_date");
        return table.stream()
                .filter(row -> (long) row.get("id") > (long) values.get(1))
                .filter(row -> row.get("removed_by_date") instanceof Timestamp at && at.after((Timestamp) values.get(2)))
                .toList();
    }

    private ResultSet results(List<Map<String, Object>> rows) {
        int[] at = {-1};
        return (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {ResultSet.class}, (proxy, method, args) ->
                        switch (method.getName()) {
                            case "next" -> ++at[0] < rows.size();
                            case "getLong", "getString", "getTimestamp" -> rows.get(at[0]).get((String) args[0]);
                            case "getBoolean" -> !Boolean.FALSE.equals(rows.get(at[0]).get((String) args[0]));
                            case "getMetaData" -> columns();
                            default -> null;
                        });
    }

    private ResultSetMetaData columns() {
        List<String> names = dated ? List.of("ID", "ACTIVE", "REMOVED_BY_DATE") : List.of("id");
        return (ResultSetMetaData) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {ResultSetMetaData.class}, (proxy, method, args) ->
                        method.getName().equals("getColumnCount") ? names.size() : names.get((Integer) args[0] - 1));
    }

    private BanSource.Changes take(long now) throws Exception {
        BanSource.Changes changes = reader.next(now);
        reader.delivered();
        return changes;
    }

    private static void lift(Map<String, Object> row, String by, String why, Long at) {
        row.put("removed_by_name", by);
        row.put("removed_by_reason", why);
        row.put("removed_by_date", at == null ? null : new Timestamp(at));
    }

    @Test
    void readsTheRunningBansAndTheLastYears() throws Exception {
        ban(1, NOW - 800 * DAY, NOW - 700 * DAY);
        ban(2, NOW - 800 * DAY, -1);
        ban(3, NOW - 30 * DAY, NOW - 20 * DAY);
        Map<String, Object> address = ban(4, NOW - DAY, 0);
        address.put("uuid", "#offline#");
        ban(5, NOW - DAY, NOW + DAY).put("server_scope", "sky wars");
        List<ReportedBan> bans = take(NOW).bans();
        assertEquals(List.of(2L, 3L, 5L), bans.stream().map(ban -> ban.player().getLeastSignificantBits()).toList());
        assertNull(bans.get(0).end());
        assertNull(bans.get(0).server());
        assertEquals("litebans-2-" + (NOW - 800 * DAY), bans.get(0).id());
        assertEquals("Mod", bans.get(0).staff());
        assertEquals(NOW + DAY, bans.get(2).end());
        assertEquals("sky-wars", bans.get(2).server());
    }

    @Test
    void tellsANewBanAndALiftedOneOnce() throws Exception {
        Map<String, Object> first = ban(1, NOW - DAY, 0);
        for (long id = 2; id <= 200; id++) ban(id, NOW - DAY, 0);
        assertEquals(200, take(NOW).bans().size());
        assertTrue(take(NOW + MINUTE).isEmpty());
        ban(201, NOW + MINUTE, 0);
        assertEquals(1, take(NOW + 2 * MINUTE).bans().size());
        lift(first, "Admin", "Appealed", NOW + 2 * MINUTE);
        BanSource.Changes lifted = take(NOW + 3 * MINUTE);
        assertEquals(
                List.of(new ReportedUnban(
                        "litebans-1-" + (NOW - DAY), new UUID(0, 1), NOW + 2 * MINUTE, "Admin", "Appealed")),
                lifted.unbans());
        assertTrue(take(NOW + 4 * MINUTE).isEmpty());
    }

    @Test
    void anEndLiteBansSignedItselfIsNoUnban() throws Exception {
        lift(ban(1, NOW - DAY, NOW - DAY / 2), "#expired", null, NOW - DAY / 2);
        assertTrue(take(NOW).unbans().isEmpty());
    }

    @Test
    void withoutDatesTheWholeTableIsReadAgainEachHour() throws Exception {
        dated = false;
        Map<String, Object> first = ban(1, NOW - DAY, 0);
        for (long id = 2; id <= 200; id++) ban(id, NOW - DAY, 0);
        take(NOW);
        lift(first, "Admin", null, null);
        assertTrue(take(NOW + MINUTE).isEmpty());
        BanSource.Changes again = take(NOW + 61 * MINUTE);
        assertEquals(1, again.unbans().size());
        assertEquals(NOW + 61 * MINUTE, again.unbans().getFirst().at());
    }

    @Test
    void looksOnceAMinuteAtMost() throws Exception {
        ban(1, NOW - DAY, 0);
        take(NOW);
        take(NOW + 1);
        int before = statements;
        assertTrue(take(NOW + 1_000).isEmpty());
        assertEquals(before, statements);
    }

    @Test
    void namesItsDatabaseByTheOldestBan() throws Exception {
        assertNull(source.store());
        ban(1, NOW, 0);
        String store = source.store();
        assertTrue(store.matches("[0-9a-f]{32}"));
        table.clear();
        ban(1, NOW + 1, 0);
        assertNotEquals(store, new LiteBansSource(this::prepare).store());
    }

    @Test
    void aWholeReadAgainSendsOnlyWhatChanged() throws Exception {
        for (long id = 1; id <= 700; id++) ban(id, NOW - DAY, 0);
        assertEquals(500, take(NOW).bans().size());
        assertEquals(200, take(NOW).bans().size());
        take(NOW);
        table.get(300).put("reason", "Appeal denied");
        long later = NOW + DAY + MINUTE;
        assertEquals(List.of("Appeal denied"), take(later).bans().stream().map(ReportedBan::reason).toList());
        assertTrue(take(later + MINUTE).isEmpty());
    }

    @Test
    void aRunningBanWhoseRowIsGoneTwiceWasLifted() throws Exception {
        ban(1, NOW - DAY, 0);
        ban(2, NOW - DAY, NOW + MINUTE);
        ban(3, NOW - DAY, 0);
        take(NOW);
        take(NOW);
        table.removeIf(row -> (long) row.get("id") < 3);
        long later = NOW + DAY + MINUTE;
        assertTrue(take(later).isEmpty());
        BanSource.Changes gone = take(later + LiteBansSource.AGAIN_WHEN_GONE + MINUTE);
        assertEquals(
                List.of(new ReportedUnban("litebans-1-" + (NOW - DAY), new UUID(0, 1), later, null, null)),
                gone.unbans());
        assertTrue(take(later + 2 * LiteBansSource.AGAIN_WHEN_GONE + 2 * MINUTE).isEmpty());
    }

    @Test
    void aBanLiteBansNoLongerCountsIsLifted() throws Exception {
        ban(1, NOW - DAY, 0).put("active", false);
        assertEquals(1, take(NOW).unbans().size());
    }
}
