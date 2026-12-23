package ac.cult.cultac.cloud.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.cloud.config.FakeCloud.Answer;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.grim.grimac.api.config.ConfigManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** A server that takes its config from the website, where nobody set anything for it. */
public final class UnmanagedServer {
    private static final String EMPTY = TestRevisions.config("e".repeat(64), 1, true, Map.of());

    private UnmanagedServer() {}

    /**
     * What the server in {@code folder} runs, whose files {@code load} reads and name the service, once it asked what
     * they say and gave the server a config without a value.
     */
    public static <C extends ConfigManagerFileImpl> C visited(Path folder, Supplier<C> load) throws IOException {
        Files.deleteIfExists(folder.resolve(RevisionStore.FILE));
        Path config = folder.resolve("config.yml");
        String text = Files.readString(config).replace("\r\n", "\n");
        String on = text.replace("\n  remote-config: false\n", "\n")
                .replace("\ncloud:\n", "\ncloud:\n  remote-config: true\n");
        assertTrue(on.contains("\n  remote-config: true\n"));
        Files.writeString(config, on);
        List<String> told = new ArrayList<>();
        Generation generation = new Generation();
        CloudConfig.Memory memory = new CloudConfig.Memory(System::nanoTime);
        Host<C> host = new Host<>(load);
        for (String answer : List.of(
                "{\"pollSeconds\":5,\"report\":false,\"config\":null}",
                "{\"pollSeconds\":5,\"report\":true,\"config\":null}",
                "{\"pollSeconds\":5,\"report\":false,\"config\":" + EMPTY + "}",
                "{\"pollSeconds\":5,\"report\":false,\"config\":" + EMPTY + "}")) {
            new CloudConfig(
                            "https://cloud.example",
                            "key",
                            "arena-1",
                            "backend",
                            new FakeCloud(call -> {
                                if (call.method().equals("POST")) told.add(call.path());
                                return CompletableFuture.completedFuture(new Answer(200, answer));
                            }),
                            Runnable::run,
                            seconds -> task -> {},
                            host,
                            RevisionStore.at(folder),
                            generation,
                            memory)
                    .pollOnce()
                    .join();
        }
        assertEquals(List.of("/api/v1/config/files", "/api/v1/config/" + "e".repeat(64) + "/result"), told);
        assertEquals(0, host.reloads);
        assertNull(host.running.managed());
        assertFalse(Files.exists(folder.resolve(RevisionStore.FILE)));
        TestRevisions.stop(folder);
        return host.running;
    }

    private static final class Host<C extends ConfigManagerFileImpl> implements CloudConfig.Host {
        private final Supplier<C> load;
        private C running;
        private int reloads;

        private Host(Supplier<C> load) {
            this.load = load;
            running = load.get();
        }

        @Override
        public ConfigManager running() {
            return running;
        }

        @Override
        public CompletableFuture<Boolean> reload() {
            running = load.get();
            reloads++;
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> putBack() {
            return reload();
        }

        @Override
        public boolean current() {
            return true;
        }

        @Override
        public String build() {
            return "0.1.0-b631-stable-abc1234@0123456789ab";
        }
    }
}
