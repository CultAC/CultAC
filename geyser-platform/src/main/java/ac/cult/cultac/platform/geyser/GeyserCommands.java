package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.command.CommandSource;
import org.geysermc.geyser.session.GeyserSession;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ParserDescriptor;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

/** Players are named by their Java name, as on Velocity. */
final class GeyserCommands implements CloudPlatformCommandArguments {
    private final GeyserSenders senders;

    GeyserCommands(GeyserSenders senders) {
        this.senders = senders;
    }

    @Override
    public ParserDescriptor<Sender, PlayerSelector> singlePlayerSelectorParser() {
        return ParserDescriptor.of(
                StringParser.<Sender>stringParser().parser().flatMapSuccess((context, name) -> {
                    GeyserSession found = null;
                    for (var connection : GeyserApi.api().onlineConnections()) {
                        if (connection instanceof GeyserSession session
                                && name.equalsIgnoreCase(session.javaUsername())) found = session;
                    }
                    if (found == null)
                        return ArgumentParseResult.failureFuture(
                                new IllegalArgumentException("Player is not online: " + name));
                    Sender sender = senders.wrap((CommandSource) found);
                    return ArgumentParseResult.successFuture(new PlayerSelector() {
                        @Override
                        public boolean isSingle() {
                            return true;
                        }

                        @Override
                        public Sender getSinglePlayer() {
                            return sender;
                        }

                        @Override
                        public Collection<Sender> getPlayers() {
                            return List.of(sender);
                        }

                        @Override
                        public String inputString() {
                            return name;
                        }
                    });
                }),
                PlayerSelector.class);
    }

    @Override
    public SuggestionProvider<Sender> onlinePlayerSuggestions() {
        return (context, input) -> CompletableFuture.completedFuture(GeyserApi.api().onlineConnections().stream()
                .map(connection -> connection.javaUsername())
                .filter(Objects::nonNull)
                .map(Suggestion::suggestion)
                .toList());
    }
}
