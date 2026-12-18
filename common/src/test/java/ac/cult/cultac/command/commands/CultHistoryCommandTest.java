package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.exception.InvalidSyntaxException;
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
    void aBareNumberAfterThePlayerIsTheListPage() {
        CommandContext<Sender> bare = parse("cult history fraq 2");
        assertEquals("fraq", bare.get("target"));
        assertEquals(2, bare.<Integer>get("page_number"));
        assertNull(bare.getOrDefault("session", null));

        assertEquals(2, parse("cult history fraq page 2").<Integer>get("page_number"));
        assertNull(parse("cult history fraq").getOrDefault("page_number", null));
    }

    @Test
    void aBareListPageKeepsTheFilterFlags() {
        CommandContext<Sender> paged = parse("cult history fraq 3 --grep reach");
        assertEquals(3, paged.<Integer>get("page_number"));
        assertEquals("reach", paged.flags().getValue("grep").orElseThrow());

        CommandContext<Sender> unpaged = parse("cult history fraq --grep reach");
        assertEquals(0, unpaged.<Integer>get("page_number"));
        assertEquals("reach", unpaged.flags().getValue("grep").orElseThrow());
    }

    @Test
    void aBareNumberAfterTheSessionIsTheViolationPage() {
        CommandContext<Sender> bare = parse("cult history fraq session 3 2 -d");
        assertEquals("3", bare.get("session"));
        assertEquals(2, bare.<Integer>get("page_number"));
        assertTrue(bare.flags().hasFlag("detailed"));

        CommandContext<Sender> unpaged = parse("cult history fraq session latest -v");
        assertEquals("latest", unpaged.get("session"));
        assertEquals(0, unpaged.<Integer>get("page_number"));
        assertTrue(unpaged.flags().hasFlag("verbose"));

        assertEquals(4, parse("cult history fraq session 1 page 4").<Integer>get("page_number"));
    }

    @Test
    void aNumericNameInThePlayerSlotStaysThePlayer() {
        CommandContext<Sender> context = parse("cult history player 123 2");
        assertEquals("123", context.get("target"));
        assertEquals(2, context.<Integer>get("page_number"));
        assertEquals("123", parse("cult history 123").get("target"));
    }

    @Test
    void pageZeroAndWordsAfterThePlayerAreRejected() {
        assertFalse(parses("cult history fraq 0"));
        assertFalse(parses("cult history fraq two"));
    }

    @Test
    void aMistypedWordAfterThePlayerStillGetsTheUsageHelp() {
        assertInstanceOf(InvalidSyntaxException.class, failure("cult history fraq sessoin 1"));
        assertInstanceOf(InvalidSyntaxException.class, failure("cult history fraq two"));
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

    private CommandContext<Sender> parse(String input) {
        CommandContext<Sender> context = new CommandContext<>(sender, manager);
        manager.commandTree()
                .parse(context, CommandInput.of(input), Runnable::run)
                .join();
        return context;
    }

    private Throwable failure(String input) {
        try {
            parse(input);
            return null;
        } catch (CompletionException e) {
            return e.getCause();
        }
    }

    private boolean parses(String input) {
        try {
            parse(input);
            return true;
        } catch (CompletionException e) {
            return false;
        }
    }
}
