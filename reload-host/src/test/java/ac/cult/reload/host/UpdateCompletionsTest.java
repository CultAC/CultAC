package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateCompletionsTest {
    private static final List<BuildUpdates.Listed> LISTED = List.of(
            new BuildUpdates.Listed(428, "experimental", "38fd655dc0000000000000000000000000000000", ""),
            new BuildUpdates.Listed(427, "dev", "294fe94df0000000000000000000000000000000", ""),
            new BuildUpdates.Listed(426, "staging", "c1170e08c0000000000000000000000000000000", ""));

    @Test
    void theFirstArgumentOffersEveryTarget() {
        assertEquals(
                List.of("latest", "builds", "428", "427", "426", "own.jar"),
                UpdateCompletions.complete(args("update", ""), true, LISTED, List.of("own.jar"), "experimental"));
        assertEquals(
                List.of("builds"),
                UpdateCompletions.complete(args("update", "BU"), true, LISTED, List.of(), "experimental"));
        assertEquals(
                List.of("427", "426"),
                UpdateCompletions.complete(args("update", "42"), true, LISTED.subList(1, 3), List.of(), ""));
    }

    @Test
    void latestAndBuildsOfferTheChannels() {
        for (String target : List.of("latest", "builds"))
            assertEquals(
                    List.of("experimental", "dev", "main", "staging"),
                    UpdateCompletions.complete(args("update", target, ""), true, LISTED, List.of(), "main"));
        assertEquals(
                List.of("experimental"),
                UpdateCompletions.complete(args("update", "builds", "ex"), true, LISTED, List.of(), "experimental"));
        assertEquals(List.of(), UpdateCompletions.complete(args("update", "428", ""), true, LISTED, List.of(), ""));
        assertEquals(
                List.of(), UpdateCompletions.complete(args("update", "builds", "dev", ""), true, LISTED, List.of(), ""));
    }

    @Test
    void aLoaderWithoutBuildsOffersOnlyJars() {
        assertEquals(
                List.of("own.jar"),
                UpdateCompletions.complete(args("update", ""), false, LISTED, List.of("own.jar"), "experimental"));
        assertEquals(
                List.of(), UpdateCompletions.complete(args("update", "latest", ""), false, LISTED, List.of(), "dev"));
    }

    @Test
    void jarsComeFromTheUpdatesDirectory(@TempDir Path updates) throws IOException {
        Files.writeString(updates.resolve("b.jar"), "");
        Files.writeString(updates.resolve("a.jar"), "");
        Files.writeString(updates.resolve("notes.txt"), "");
        Files.writeString(updates.resolve("my build.jar"), "");
        Files.createDirectory(updates.resolve("dir.jar"));
        var completions = new UpdateCompletions(null, updates, "", Runnable::run);
        assertEquals(List.of("a.jar", "b.jar"), completions.suggest(args("update", ""), false));
        assertEquals(List.of(), completions.suggest(args("update", "a.jar", ""), false));
    }

    @Test
    void keystrokesShareOneReleaseListing(@TempDir Path updates) {
        var fetches = new AtomicInteger();
        var completions = new UpdateCompletions(
                () -> {
                    fetches.incrementAndGet();
                    throw new IllegalStateException("offline");
                },
                updates,
                "experimental",
                Runnable::run);
        for (String typed : List.of("", "l", "la", "lat"))
            assertDoesNotThrow(() -> completions.suggest(args("update", typed), true));
        assertEquals(List.of("experimental"), completions.suggest(args("update", "latest", "e"), true));
        assertEquals(1, fetches.get());
    }

    @Test
    void updateJoinsTheRootSuggestionsOnce() {
        assertEquals(List.of("alerts", "update"), UpdateCompletions.withUpdate(List.of("alerts"), ""));
        assertEquals(List.of("update"), UpdateCompletions.withUpdate(List.of("update"), "up"));
        assertEquals(List.of("alerts"), UpdateCompletions.withUpdate(List.of("alerts"), "al"));
    }

    private static String[] args(String... args) {
        return args;
    }
}
