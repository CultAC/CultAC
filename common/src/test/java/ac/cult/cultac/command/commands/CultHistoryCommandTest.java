package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import java.util.List;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.suggestion.Suggestion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class CultHistoryCommandTest {
    private final CommandManager<Sender> manager = new IsolatedCommandManager();
    private final Sender sender = mock(Sender.class);

    @BeforeEach
    void register() {
        Mockito.when(sender.hasPermission(Mockito.anyString())).thenReturn(true);
        new CultHistory().register(manager, mock(CloudPlatformCommandArguments.class));
    }

    @Test
    void tabCompleteStillOffersTheFlagsBeforeAPage() {
        assertEquals(List.of("page", "session", "--name", "--match", "--grep"), suggest("cult history fraq "));
        assertEquals(List.of("--name", "--match", "--grep"), suggest("cult history fraq -"));
        assertEquals(List.of("--name", "--match", "--grep"), suggest("cult history fraq 2 "));
        assertEquals(
                List.of("page", "--detailed", "--verbose", "--name", "--match", "--grep", "-d", "-v"),
                suggest("cult history fraq session 1 "));
        assertEquals(
                List.of("--detailed", "--verbose", "--name", "--match", "--grep", "-d", "-v"),
                suggest("cult history fraq session 1 -"));
    }

    private List<String> suggest(String input) {
        return manager.suggestionFactory().suggestImmediately(sender, input).list().stream()
                .map(Suggestion::suggestion)
                .toList();
    }
}
