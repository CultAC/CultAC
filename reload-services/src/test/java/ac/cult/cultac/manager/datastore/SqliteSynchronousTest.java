package ac.cult.cultac.manager.datastore;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.grim.grimac.api.storage.backend.BackendConfig;
import ac.grim.grimac.api.storage.backend.BackendContext;
import ac.grim.grimac.internal.storage.backend.sqlite.SqliteBackendConfig;
import ac.grim.grimac.internal.storage.backend.sqlite.v2.SqliteBackendV2;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteSynchronousTest {
    private static final Logger LOGGER = Logger.getAnonymousLogger();

    @TempDir
    Path tmp;

    @Test
    void appliesAKnownSynchronousModeAndIgnoresAnyOther() throws Exception {
        SqliteBackendConfig config = SqliteBackendConfig.defaults("history.db");
        SqliteBackendV2 backend = new SqliteBackendV2(config);
        backend.init(new Context(config, LOGGER, tmp));
        try {
            SharedDataStoreLifecycle.applySqliteSynchronous(backend, "NORMAL; DROP TABLE x", LOGGER);
            assertEquals(2, synchronous(backend));
            SharedDataStoreLifecycle.applySqliteSynchronous(backend, " normal ", LOGGER);
            assertEquals(1, synchronous(backend));
        } finally {
            backend.close();
        }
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

    private record Context(BackendConfig config, Logger logger, Path dataDirectory) implements BackendContext {}
}
