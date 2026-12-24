package ac.cult.cultac.cloud.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.manager.FlagServer;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.TestConfigFiles;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import com.sun.net.httpserver.HttpServer;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What a server on a cloud service that answers asks it for, by {@code cloud.remote-config} in its own config.yml. */
@Timeout(120)
class RemoteConfigTest {
    /** Longer than the first poll of a config takes to come. */
    private static final long QUIET_MILLIS = TimeUnit.SECONDS.toMillis(CloudConfig.POLL_SECONDS) + 1500;

    @TempDir
    Path folder;

    private final List<String> asked = new CopyOnWriteArrayList<>();
    private HttpServer service;
    private FlagServer server;

    @BeforeEach
    void start() throws Exception {
        // A test that hands this process over to a newer generation ends its polls for good.
        Field superseded = CloudConfig.class.getDeclaredField("superseded");
        superseded.setAccessible(true);
        superseded.setBoolean(null, false);
        service = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        service.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                asked.add(exchange.getRequestURI().toString());
                String path = exchange.getRequestURI().getPath();
                byte[] answer = (path.endsWith("/cloud-flags/pending")
                                ? "{\"pollSeconds\":5,\"flags\":[]}"
                                : path.endsWith("/config/pending")
                                        ? "{\"pollSeconds\":5,\"enabled\":true,\"report\":true,\"config\":null}"
                                        : "{}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, answer.length);
                exchange.getResponseBody().write(answer);
            }
        });
        service.start();
        TestConfigFiles.read(folder, "en");
        Path config = folder.resolve("config.yml");
        TestRevisions.write(
                config, "cloud.url", "http://127.0.0.1:" + service.getAddress().getPort());
        TestRevisions.write(config, "cloud.api-key", "test");
        TestRevisions.write(config, "cloud.proxy-id", "smp");
        server = new FlagServer(TestConfigFiles.read(folder, "en"));
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
        CloudModule.configReloaded();
        service.stop(0);
    }

    private void reload(boolean on) throws Exception {
        TestRevisions.write(folder.resolve("config.yml"), "cloud.remote-config", on);
        reload();
    }

    private void reload() throws Exception {
        ((BaseConfigManager) CultAPI.INSTANCE.getConfigManager()).load(TestConfigFiles.read(folder, "en"));
        CloudModule.configReloaded();
    }

    private void await(String start) throws InterruptedException {
        while (asked.stream().noneMatch(path -> path.startsWith(start))) Thread.sleep(5);
    }

    private boolean config() {
        return asked.stream().anyMatch(path -> path.startsWith("/api/v1/config/"));
    }

    @Test
    void explicitOptOutNeverPollsOrReports() throws Exception {
        reload(false);
        await("/api/v1/cloud-flags/pending?server=smp&exact=1");
        Thread.sleep(QUIET_MILLIS);
        assertFalse(config(), asked.toString());
        assertTrue(asked.stream().noneMatch(path -> path.contains("config=1")), asked.toString());
    }

    @Test
    void defaultAllowsThePanelAndOneServerCanStillOptOut() throws Exception {
        CloudModule.configReloaded();
        await("/api/v1/config/pending?server=smp&");
        await("/api/v1/config/files");
        await("/api/v1/cloud-flags/pending?server=smp&exact=1&config=1");

        reload(false);
        Thread.sleep(500);
        asked.clear();
        await("/api/v1/cloud-flags/pending?server=smp&exact=1");
        Thread.sleep(QUIET_MILLIS);
        assertFalse(config(), asked.toString());
        assertTrue(asked.stream().noneMatch(path -> path.contains("config=1")), asked.toString());
        assertFalse(folder.resolve(RevisionStore.FILE).toFile().exists());

        reload(true);
        await("/api/v1/config/pending?server=smp&");
        await("/api/v1/config/files");
        assertEquals(
                1,
                asked.stream()
                        .filter(path -> path.equals("/api/v1/config/files"))
                        .count());
    }
}
