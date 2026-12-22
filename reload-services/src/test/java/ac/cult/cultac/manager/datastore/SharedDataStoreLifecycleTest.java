package ac.cult.cultac.manager.datastore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.config.WritePathConfig;
import ac.grim.grimac.internal.storage.backend.BackendRegistryImpl;
import ac.grim.grimac.internal.storage.backend.sqlite.SqliteBackendProvider;
import ac.grim.grimac.internal.storage.core.CategoryRouter;
import ac.grim.grimac.internal.storage.core.DataStoreImpl;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SharedDataStoreLifecycleTest {
    @TempDir
    Path folder;

    @Test
    void lazyReadersDoNotInheritCallingRuntimeClassloaders() throws Exception {
        var store = new DataStoreImpl(
                new CategoryRouter(Map.of()), WritePathConfig.defaults(), Logger.getAnonymousLogger());
        var caller = Thread.currentThread();
        var previous = caller.getContextClassLoader();
        try (var first = new URLClassLoader(new URL[0], previous);
                var second = new URLClassLoader(new URL[0], previous)) {
            SharedDataStoreLifecycle.hostReaderThreads(store);
            caller.setContextClassLoader(first);
            Thread firstReader =
                    store.readerExecutor().submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            caller.setContextClassLoader(second);
            Thread secondReader =
                    store.readerExecutor().submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            assertNotSame(firstReader, secondReader);
            assertSame(SharedDataStoreLifecycle.class.getClassLoader(), firstReader.getContextClassLoader());
            assertSame(SharedDataStoreLifecycle.class.getClassLoader(), secondReader.getContextClassLoader());
        } finally {
            caller.setContextClassLoader(previous);
            store.flushAndClose(1000);
        }
    }

    @Test
    void closeFinishesWhenItsFinalHeartbeatFindsTheLeaseLost() throws Exception {
        var lifecycle = lifecycle();
        lifecycle.initialize(config("closing", 60_000L), "test", "test", () -> {}, name -> null, false);
        awaitState(heartbeatThread("closing"), Thread.State.TIMED_WAITING);
        loseLease();
        assertTimeoutPreemptively(Duration.ofSeconds(4), lifecycle::close);
    }

    @Test
    void aLateLostLeaseLeavesTheReloadedStorageRunning() throws Exception {
        var lifecycle = lifecycle();
        ConfigManager config = config("reloading", 50L);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
                Thread old;
                synchronized (lifecycle) {
                    lifecycle.initialize(config, "test", "test", () -> {}, name -> null, false);
                    old = heartbeatThread("reloading");
                    loseLease();
                    awaitState(old, Thread.State.BLOCKED);
                    lifecycle.initialize(config, "test", "test", () -> {}, name -> null, true);
                }
                old.join();
            });
            assertNotNull(lifecycle.violationSink());
            assertNotSame(SessionTracker.NOOP, lifecycle.sessionTracker());
        } finally {
            lifecycle.close();
        }
    }

    private SharedDataStoreLifecycle lifecycle() {
        var registry = new BackendRegistryImpl();
        registry.register(new SqliteBackendProvider());
        return new SharedDataStoreLifecycle(folder, registry);
    }

    /** The defaults with every category on SQLite, renewing ownership every {@code renewMillis}. */
    private static ConfigManager config(String serverName, long renewMillis) {
        return mock(ConfigManager.class, call -> {
            if (call.getArguments().length < 2) return null;
            return switch (call.<String>getArgument(0)) {
                case "database.routing" ->
                    Map.of(
                            "violation", "sqlite",
                            "session", "sqlite",
                            "player-identity", "sqlite",
                            "setting", "sqlite");
                case "database.server-name" -> serverName;
                case "database.ownership.renew-interval-ms" -> renewMillis;
                case "database.ownership.lease-ttl-ms" -> 180_000L;
                default -> call.getArgument(1);
            };
        });
    }

    private void loseLease() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("data/history.v1.db"));
                var statement = connection.createStatement()) {
            String table;
            try (var tables = statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE '%server_ownership'")) {
                tables.next();
                table = tables.getString(1);
            }
            assertEquals(1, statement.executeUpdate("DELETE FROM " + table));
        }
    }

    private static Thread heartbeatThread(String serverName) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("cult-storage-ownership-" + serverName))
                .findFirst()
                .orElseThrow();
    }

    private static void awaitState(Thread thread, Thread.State state) {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (thread.getState() != state) Thread.sleep(5);
        });
    }
}
