package ac.cult.loader.fabric;

import ac.cult.reload.host.GenerationManager;
import ac.cult.reload.host.HostBootstrap;
import ac.cult.reload.host.HostEvents;
import ac.cult.reload.host.HostLogs;
import ac.cult.reload.host.LoaderVersions;
import ac.cult.reload.host.VanillaChannelHook;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CultAC on a Fabric dedicated server. The mod stays loaded while each engine generation runs in its own class loader;
 * it hooks the server's listening channels once and relays the server's tick, join and quit events to generations.
 */
public final class CultFabricBootstrap implements DedicatedServerModInitializer {
    private static final String MOD_ID = "cultac";
    private static final Logger LOGGER = LoggerFactory.getLogger("CultAC");
    private static final List<String> FALLBACK_ROOTS = List.of("cult", "cultac", "grim", "grimac");

    private volatile HostBootstrap bootstrap;
    private VanillaChannelHook channels;
    private CommandDispatcher<CommandSourceStack> dispatcher;
    private final List<String> registeredRoots = new ArrayList<>();
    private MinecraftServer server;

    @Override
    public void onInitializeServer() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            this.dispatcher = dispatcher;
            registeredRoots.clear();
            registerRoots(
                    bootstrap == null ? FALLBACK_ROOTS : bootstrap.runtimes().commandRoots());
        });
        ServerLifecycleEvents.SERVER_STARTING.register(this::starting);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::stopping);
        ServerTickEvents.END_SERVER_TICK.register(current -> {
            var running = bootstrap;
            if (running != null) running.runtimes().tick();
            HostEvents.publish(HostEvents.TICK, current);
        });
        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, current) -> HostEvents.publish(HostEvents.JOIN, handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, current) -> HostEvents.publish(HostEvents.QUIT, handler.player));
    }

    /** Before the server binds its port: the first connection already finds a running engine. */
    private void starting(MinecraftServer server) {
        this.server = server;
        try {
            Path directory = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
            var logs = HostLogs.prefixed(LOGGER, "[CultAC] ");
            // The JDK's default console would print CultAC's own JDK loggers to standard error, outside the server log.
            HostLogs.adopt(logs);
            var runtimes = new GenerationManager(
                    directory,
                    "fabric",
                    FabricLoader.getInstance().getModContainer(MOD_ID).orElseThrow(),
                    server,
                    logs,
                    getClass().getClassLoader(),
                    line -> LOGGER.info("[CultAC] " + line),
                    null,
                    LoaderVersions.read(getClass().getResourceAsStream("/cult-host.json"), "fabric"));
            runtimes.connectionResolver(ac.cult.reload.integrations.GeyserConnections::upstream);
            var running =
                    new HostBootstrap(runtimes, new FabricNatives(server), line -> LOGGER.info("[CultAC] " + line));
            running.start(getClass().getResourceAsStream("/cult-runtime/default.jar"));
            channels = VanillaChannelHook.install(
                    server,
                    channel -> VanillaChannelHook.admit(
                            runtimes,
                            channel,
                            () -> FabricLoader.getInstance().isModLoaded("geyser-fabric"),
                            failure -> LOGGER.error("CultAC session attachment failed", failure)));
            bootstrap = running;
            runtimes.onActivated(() -> server.execute(() -> {
                if (registerRoots(runtimes.commandRoots())) {
                    for (ServerPlayer player : server.getPlayerList().getPlayers())
                        server.getCommands().sendCommands(player);
                }
            }));
            server.execute(() -> registerRoots(runtimes.commandRoots()));
        } catch (Throwable failure) {
            LOGGER.error("CultAC is disabled and players join uninspected: it failed to initialize.", failure);
        }
    }

    private void stopping(MinecraftServer server) {
        var running = bootstrap;
        bootstrap = null;
        try {
            if (channels != null) channels.close();
        } catch (Exception failure) {
            LOGGER.warn("CultAC could not unhook the server's listening channels", failure);
        }
        if (running == null) return;
        Path installed = FabricLoader.getInstance()
                .getModContainer(MOD_ID)
                .flatMap(container -> container.getOrigin().getPaths().stream().findFirst())
                .orElse(null);
        try {
            running.stop(installed).toCompletableFuture().get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            LOGGER.warn("CultAC did not stop cleanly", failure);
        }
    }

    private static final boolean GAME_SUGGESTION_TYPES = gameSuggestionTypes();

    private static boolean gameSuggestionTypes() {
        try {
            Class.forName("net.minecraft.commands.suggestions.CustomSuggestion");
            return true;
        } catch (ClassNotFoundException older) {
            return false;
        }
    }

    /** The game's own greedy string argument from 26.4, whose command tree rejects Brigadier's; Brigadier's before. */
    @SuppressWarnings("unchecked")
    private static com.mojang.brigadier.arguments.ArgumentType<String> greedyString() {
        try {
            return (com.mojang.brigadier.arguments.ArgumentType<String>)
                    Class.forName("net.minecraft.commands.arguments.StringArgument")
                            .getMethod("greedyString")
                            .invoke(null);
        } catch (ClassNotFoundException older) {
            return StringArgumentType.greedyString();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /**
     * The completion of a root's arguments. 26.4's command tree only takes the game's own suggestion types: a
     * ServerOnlyCustomSuggestion sends the client to ask the server, which answers through {@link #suggest}.
     */
    @SuppressWarnings("unchecked")
    private SuggestionProvider<CommandSourceStack> suggestions() {
        if (!GAME_SUGGESTION_TYPES) return this::suggest;
        try {
            Class<?> type = Class.forName("net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion");
            Object custom =
                    Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
                        if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                        // generate(MinecraftServer, CommandContext, SuggestionsBuilder), the interface's one abstract
                        // method.
                        if (method.getName().equals("generate"))
                            return suggest((CommandContext<CommandSourceStack>) args[1], (SuggestionsBuilder) args[2]);
                        return switch (method.getName()) {
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> "CultAC command suggestions";
                        };
                    });
            return (SuggestionProvider<CommandSourceStack>)
                    type.getMethod("toBrigadier").invoke(custom);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Registers the roots not registered yet; whether any was. */
    private synchronized boolean registerRoots(List<String> roots) {
        if (dispatcher == null) return false;
        boolean added = false;
        for (String root : roots) {
            if (registeredRoots.contains(root)) continue;
            var arguments = Commands.argument("arguments", greedyString()).suggests(suggestions());
            dispatcher.register(Commands.literal(root)
                    .executes(context -> run(context, ""))
                    .then(arguments.executes(
                            context -> run(context, StringArgumentType.getString(context, "arguments")))));
            registeredRoots.add(root);
            added = true;
        }
        return added;
    }

    private int run(CommandContext<CommandSourceStack> context, String input) {
        var running = bootstrap;
        if (running == null) {
            context.getSource().sendFailure(Component.literal("CultAC is not running."));
            return 0;
        }
        running.command(context.getSource(), HostBootstrap.arguments(input));
        return 1;
    }

    private CompletableFuture<Suggestions> suggest(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        var running = bootstrap;
        if (running == null) return builder.buildFuture();
        String input = builder.getRemaining();
        int lastSpace = input.lastIndexOf(' ');
        var offset = builder.createOffset(builder.getStart() + lastSpace + 1);
        return running.suggest(context.getSource(), HostBootstrap.arguments(input))
                .toCompletableFuture()
                .thenApply(suggestions -> {
                    suggestions.forEach(offset::suggest);
                    return offset.build();
                });
    }

    /** The server's own players and command sources. */
    private record FabricNatives(MinecraftServer server) implements HostBootstrap.Natives {
        @Override
        public void tell(Object sender, String line) {
            if (sender instanceof CommandSourceStack source) source.sendSystemMessage(Component.literal(line));
            else LOGGER.info(line);
        }

        @Override
        public boolean hasPermission(Object sender, String node) {
            if (!(sender instanceof CommandSourceStack source)) return true;
            if (source.getEntity() == null) return true;
            return FabricPermissionLookup.has(source, node);
        }

        @Override
        public Object player(String name) {
            return server.getPlayerList().getPlayerByName(name);
        }

        @Override
        public List<String> names(List<UUID> players) {
            var names = new ArrayList<String>();
            for (UUID id : players) {
                var player = server.getPlayerList().getPlayer(id);
                if (player != null) names.add(player.getGameProfile().name());
            }
            return names;
        }

        @Override
        public void dispatch(Object sender, String command) {
            server.execute(() -> server.getCommands().performPrefixedCommand((CommandSourceStack) sender, command));
        }
    }
}
