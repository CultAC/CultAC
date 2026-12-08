package ac.cult.cultac.platform.bukkit.manager;

import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.bukkit.command.BukkitPlayerSelectorAdapter;
import com.mojang.brigadier.arguments.ArgumentType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.incendo.cloud.bukkit.BukkitCommandContextKeys;
import org.incendo.cloud.bukkit.data.SinglePlayerSelector;
import org.incendo.cloud.bukkit.internal.MinecraftArgumentTypes;
import org.incendo.cloud.bukkit.parser.selector.SinglePlayerSelectorParser;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ParserDescriptor;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

public class BukkitCloudPlatformCommandArguments implements CloudPlatformCommandArguments {

    @Override
    public ParserDescriptor<Sender, PlayerSelector> singlePlayerSelectorParser() {
        if (!Selectors.NATIVE) return exactNameParser();
        ParserDescriptor<Sender, ?> descriptor = SinglePlayerSelectorParser.singlePlayerSelectorParser();
        return ParserDescriptor.of(
                descriptor
                        .parser()
                        .mapSuccess((context, selector) -> CompletableFuture.completedFuture(
                                new BukkitPlayerSelectorAdapter((SinglePlayerSelector) selector))),
                PlayerSelector.class);
    }

    /** Players by their exact name, as on Velocity; the host's selectors are not parsed. */
    private static ParserDescriptor<Sender, PlayerSelector> exactNameParser() {
        return ParserDescriptor.of(
                StringParser.<Sender>stringParser()
                        .parser()
                        .flatMapSuccess((context, name) -> CompletableFuture.supplyAsync(
                                () -> {
                                    Player player = Bukkit.getPlayerExact(name);
                                    // An offline name is a normal parse failure, not an exceptional future.
                                    if (player == null)
                                        return ArgumentParseResult.<PlayerSelector>failure(
                                                new IllegalArgumentException("Player is not online: " + name));
                                    return ArgumentParseResult.<PlayerSelector>success(
                                            new BukkitPlayerSelectorAdapter(named(name, player)));
                                },
                                context.get(BukkitCommandContextKeys.SENDER_SCHEDULER_EXECUTOR))),
                PlayerSelector.class);
    }

    private static SinglePlayerSelector named(String name, Player player) {
        return new SinglePlayerSelector() {
            @Override
            public String inputString() {
                return name;
            }

            @Override
            public Player single() {
                return player;
            }
        };
    }

    /** Read when the commands register, after the host's registries exist. */
    private static final class Selectors {
        /**
         * Whether the command library can wrap the host's entity argument, which its selector parser parses with.
         * From 26.4 that argument is no Brigadier type and its registry class has moved, which the library does not
         * know yet.
         */
        static final boolean NATIVE = wrapsEntityArgument();

        private static boolean wrapsEntityArgument() {
            try {
                return ArgumentType.class.isAssignableFrom(
                        MinecraftArgumentTypes.getClassByKey(NamespacedKey.minecraft("entity")));
            } catch (Throwable unreadable) {
                return false;
            }
        }
    }

    @Override
    public SuggestionProvider<Sender> onlinePlayerSuggestions() {
        return (context, input) -> {
            Collection<? extends Player> players = Bukkit.getOnlinePlayers();
            List<Suggestion> suggestions = new ArrayList<>(players.size());

            Player sender = context.get(BukkitCommandContextKeys.BUKKIT_COMMAND_SENDER) instanceof Player player
                    ? player
                    : null;

            for (Player player : players) {
                if (sender == null || sender.canSee(player)) {
                    suggestions.add(Suggestion.suggestion(player.getName()));
                }
            }

            return CompletableFuture.completedFuture(suggestions);
        };
    }
}
