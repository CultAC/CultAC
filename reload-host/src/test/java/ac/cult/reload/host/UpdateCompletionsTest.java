package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateCompletionsTest {
    private static final List<BuildUpdates.Listed> LISTED = List.of(
            new BuildUpdates.Listed(428, "experimental", "38fd655dc0000000000000000000000000000000", ""),
            new BuildUpdates.Listed(427, "dev", "294fe94df0000000000000000000000000000000", ""),
            new BuildUpdates.Listed(426, "staging", "c1170e08c0000000000000000000000000000000", ""));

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
    void updateJoinsTheRootSuggestionsOnce() {
        assertEquals(List.of("alerts", "update"), UpdateCompletions.withUpdate(List.of("alerts"), ""));
        assertEquals(List.of("update"), UpdateCompletions.withUpdate(List.of("update"), "up"));
        assertEquals(List.of("alerts"), UpdateCompletions.withUpdate(List.of("alerts"), "al"));
    }

    private static String[] args(String... args) {
        return args;
    }
}
