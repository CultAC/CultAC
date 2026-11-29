package ac.cult.cultac.manager.datastore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.grim.grimac.api.storage.backend.BackendConfig;
import ac.grim.grimac.api.storage.backend.BackendContext;
import ac.grim.grimac.api.storage.category.Categories;
import ac.grim.grimac.api.storage.config.WritePathConfig;
import ac.grim.grimac.api.storage.model.VerboseFormat;
import ac.grim.grimac.api.storage.registry.MigrationContext;
import ac.grim.grimac.api.storage.registry.StoreId;
import ac.grim.grimac.internal.storage.backend.sqlite.SqliteBackendConfig;
import ac.grim.grimac.internal.storage.backend.sqlite.v2.SqliteBackendV2;
import ac.grim.grimac.internal.storage.category.V2BuiltinKinds;
import ac.grim.grimac.internal.storage.core.CategoryRouter;
import ac.grim.grimac.internal.storage.core.DataStoreImpl;
import ac.grim.grimac.internal.storage.core.V2BackendBootstrap;
import ac.grim.grimac.internal.storage.core.V2Routes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteSynchronousTest {
    private static final int VIOLATIONS = 2_000;
    private static final Logger LOGGER = Logger.getAnonymousLogger();

    @TempDir
    Path tmp;

    @Test
    void synchronousModeChangesNoStoredViolationRow() throws Exception {
        List<String> full = writeViolations(tmp.resolve("full"), null, 2);
        List<String> normal = writeViolations(tmp.resolve("normal"), "NORMAL", 1);

        assertEquals(VIOLATIONS, normal.size());
        assertEquals(full, normal);
    }

    @Test
    void unknownSynchronousModeKeepsTheDriverDefault() throws Exception {
        SqliteBackendV2 backend = open(tmp.resolve("unknown"));
        try {
            SharedDataStoreLifecycle.applySqliteSynchronous(backend, "NORMAL; DROP TABLE x", LOGGER);
            assertEquals(2, synchronous(backend));
            SharedDataStoreLifecycle.applySqliteSynchronous(backend, " normal ", LOGGER);
            assertEquals(1, synchronous(backend));
        } finally {
            backend.close();
        }
    }

    private List<String> writeViolations(Path dir, String mode, int expectedSynchronous) throws Exception {
        SqliteBackendV2 backend = open(dir);
        Set<UUID> ids = new HashSet<>();
        try {
            if (mode != null) SharedDataStoreLifecycle.applySqliteSynchronous(backend, mode, LOGGER);
            assertEquals(expectedSynchronous, synchronous(backend));

            V2Routes.Builder routes = V2Routes.builder();
            V2BackendBootstrap.Result installed = V2BackendBootstrap.install(
                    Map.of(
                            Categories.VIOLATION,
                            new V2BackendBootstrap.Binding<>(
                                    StoreId.grim("grim_violations"), V2BuiltinKinds.violations())),
                    backend,
                    new MigrationContext() {},
                    routes,
                    LOGGER);
            assertTrue(installed.ok(), installed.failures().toString());

            DataStoreImpl store = new DataStoreImpl(new CategoryRouter(Map.of()), WritePathConfig.defaults(), LOGGER);
            store.withV2Routes(routes.build());
            store.start();
            UUID session = new UUID(7L, 11L);
            for (int i = 0; i < VIOLATIONS; i++) {
                UUID id = new UUID(1L, i);
                ids.add(id);
                int n = i;
                store.submit(
                        Categories.VIOLATION,
                        e -> e.id(id)
                                .sessionId(session)
                                .playerUuid(new UUID(3L, n % 250))
                                .checkId(n % 37)
                                .vl(n * 0.25)
                                .occurredEpochMs(1_700_000_000_000L + n)
                                .verbose("offset " + n)
                                .verboseData(("data" + n).getBytes(StandardCharsets.UTF_8))
                                .verboseFormat(n % 2 == 0 ? VerboseFormat.TEXT : VerboseFormat.STRUCTURED_V1));
            }
            store.flushAndClose(10_000);
        } finally {
            backend.close();
        }
        List<String> rows = rows(dir.resolve("history.db"));
        assertEquals(ids.size(), rows.size());
        return rows;
    }

    private static SqliteBackendV2 open(Path dir) throws Exception {
        SqliteBackendConfig config = SqliteBackendConfig.defaults("history.db");
        SqliteBackendV2 backend = new SqliteBackendV2(config);
        backend.init(new Context(config, LOGGER, dir));
        return backend;
    }

    private static int synchronous(SqliteBackendV2 backend) throws SQLException {
        DataSource ds = backend.unwrap(DataSource.class).orElseThrow();
        try (Connection c = ds.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("PRAGMA synchronous")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static List<String> rows(Path db) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT * FROM grim_violations")) {
            ResultSetMetaData meta = rs.getMetaData();
            while (rs.next()) {
                StringBuilder row = new StringBuilder();
                for (int col = 1; col <= meta.getColumnCount(); col++) {
                    Object value = rs.getObject(col);
                    row.append(meta.getColumnName(col))
                            .append('=')
                            .append(value instanceof byte[] bytes ? Arrays.toString(bytes) : String.valueOf(value))
                            .append(';');
                }
                out.add(row.toString());
            }
        }
        out.sort(null);
        return out;
    }

    private record Context(BackendConfig config, Logger logger, Path dataDirectory) implements BackendContext {}
}
