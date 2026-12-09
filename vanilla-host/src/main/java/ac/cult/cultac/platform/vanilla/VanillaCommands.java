package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ParserDescriptor;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

/** Players are named by their exact name, as on Velocity; vanilla selectors are not parsed. */
public final class VanillaCommands implements CloudPlatformCommandArguments {
    private final VanillaSenderFactory senders;

    public VanillaCommands(VanillaSenderFactory senders) {
        this.senders = senders;
    }

    @Override
    public ParserDescriptor<Sender, PlayerSelector> singlePlayerSelectorParser() {
        return ParserDescriptor.of(
                StringParser.<Sender>stringParser().parser().flatMapSuccess((context, name) -> {
                    var players = VanillaServer.get().getPlayerList();
                    var player = players == null ? null : players.getPlayerByName(name);
                    // An offline name is a normal parse failure, not an exceptional future.
                    if (player == null)
                        return ArgumentParseResult.failureFuture(
                                new IllegalArgumentException("Player is not online: " + name));
                    Sender sender = senders.player(player);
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
        return (context, input) -> {
            var players = VanillaServer.get().getPlayerList();
            return CompletableFuture.completedFuture(players == null
                    ? List.<Suggestion>of()
                    : players.getPlayers().stream()
                            .map(player -> Suggestion.suggestion(player.getGameProfile().name()))
                            .toList());
        };
    }
}
