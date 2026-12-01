package ac.cult.loader.sponge;

import ac.cult.reload.host.GenerationManager;
import ac.cult.reload.host.HostBootstrap;
import ac.cult.reload.host.HostEvents;
import ac.cult.reload.host.HostLogs;
import ac.cult.reload.host.LoaderVersions;
import ac.cult.reload.host.VanillaChannelHook;
import com.google.inject.Inject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.command.CommandCompletion;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.parameter.ArgumentReader;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.Order;
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent;
import org.spongepowered.api.event.lifecycle.StartingEngineEvent;
import org.spongepowered.api.event.lifecycle.StoppingEngineEvent;
import org.spongepowered.api.event.network.ServerSideConnectionEvent;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.plugin.builtin.jvm.Plugin;

/**
 * CultAC on a Sponge server. The plugin stays loaded while each engine generation runs in its own class loader; it
 * hooks the server's listening channels once and relays the server's tick, join and quit events to generations.
 */
@Plugin("cultac")
public final class CultSpongePlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("CultAC");
    private final PluginContainer container;
    private final Path directory;
    private volatile HostBootstrap bootstrap;
    private VanillaChannelHook channels;

    @Inject
    public CultSpongePlugin(PluginContainer container, @ConfigDir(sharedRoot = false) Path directory) {
        this.container = container;
        this.directory = directory;
    }

    @Listener(order = Order.FIRST)
    public void starting(StartingEngineEvent<Server> event) {
        MinecraftServer server = (MinecraftServer) event.engine();
        try {
            var logs = HostLogs.prefixed(LOGGER, "[CultAC] ");
            // The JDK's default console would print CultAC's own JDK loggers to standard error, outside the server log.
            HostLogs.adopt(logs);
            var runtimes = new GenerationManager(
                    directory,
                    "sponge",
                    container,
                    server,
                    logs,
                    getClass().getClassLoader(),
                    line -> LOGGER.info("[CultAC] " + line),
                    null,
                    LoaderVersions.read(getClass().getResourceAsStream("/cult-host.json"), "sponge"));
            var running =
                    new HostBootstrap(runtimes, new SpongeNatives(server), line -> LOGGER.info("[CultAC] " + line));
            running.start(getClass().getResourceAsStream("/cult-runtime/default.jar"));
            channels = VanillaChannelHook.install(
                    server,
                    channel -> VanillaChannelHook.admit(
                            runtimes,
                            channel,
                            () -> false,
                            failure -> LOGGER.error("CultAC session attachment failed", failure)));
            bootstrap = running;
            Sponge.server()
                    .scheduler()
                    .submit(Task.builder()
                            .plugin(container)
                            .interval(Ticks.of(1))
                            .execute(() -> {
                                var current = bootstrap;
                                if (current != null) current.runtimes().tick();
                                HostEvents.publish(HostEvents.TICK, server);
                            })
                            .build());
        } catch (Throwable failure) {
            LOGGER.error("CultAC is disabled and players join uninspected: it failed to initialize.", failure);
        }
    }

    @Listener(order = Order.LAST)
    public void stopping(StoppingEngineEvent<Server> event) {
        var running = bootstrap;
        bootstrap = null;
        try {
            if (channels != null) channels.close();
        } catch (Exception failure) {
            LOGGER.warn("CultAC could not unhook the server's listening channels", failure);
        }
        try {
            if (running != null) running.stop(jar()).toCompletableFuture().get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            LOGGER.warn("CultAC did not stop cleanly", failure);
        }
    }

    /** The plugin's jar as Sponge found it; its classes are served from a module file system, not from the jar. */
    private Path jar() {
        try {
            var paths = container.resource().paths();
            Path path = paths.isEmpty() ? null : paths.getFirst();
            return path != null && java.nio.file.Files.isRegularFile(path) ? path : null;
        } catch (RuntimeException unknown) {
            return null;
        }
    }

    @Listener(order = Order.EARLY)
    public void joined(ServerSideConnectionEvent.Join event) {
        HostEvents.publish(HostEvents.JOIN, event.player());
    }

    @Listener(order = Order.LAST)
    public void left(ServerSideConnectionEvent.Leave event) {
        HostEvents.publish(HostEvents.QUIT, event.player());
    }

    @Listener
    public void commands(RegisterCommandEvent<Command.Raw> event) {
        event.register(
                container,
                new Command.Raw() {
                    @Override
                    public CommandResult process(CommandCause cause, ArgumentReader.Mutable arguments) {
                        var running = bootstrap;
                        if (running == null) return CommandResult.error(Component.text("CultAC is not running."));
                        running.command(source(cause), HostBootstrap.arguments(arguments.remaining()));
                        return CommandResult.success();
                    }

                    @Override
                    public List<CommandCompletion> complete(CommandCause cause, ArgumentReader.Mutable arguments) {
                        var running = bootstrap;
                        if (running == null) return List.of();
                        try {
                            return running
                                    .suggest(source(cause), HostBootstrap.arguments(arguments.remaining()))
                                    .toCompletableFuture()
                                    .get(2, TimeUnit.SECONDS)
                                    .stream()
                                    .map(CommandCompletion::of)
                                    .toList();
                        } catch (Exception unavailable) {
                            return List.of();
                        }
                    }

                    @Override
                    public boolean canExecute(CommandCause cause) {
                        return true;
                    }

                    @Override
                    public java.util.Optional<Component> shortDescription(CommandCause cause) {
                        return java.util.Optional.of(Component.text("CultAC administration"));
                    }

                    @Override
                    public java.util.Optional<Component> extendedDescription(CommandCause cause) {
                        return shortDescription(cause);
                    }

                    @Override
                    public Component usage(CommandCause cause) {
                        return Component.text("/cult <command>");
                    }
                },
                "cult",
                "cultac",
                "grim",
                "grimac");
    }

    /** The game's command source for a Sponge cause: the source itself, the player behind it, or the console. */
    private static Object source(CommandCause cause) {
        if ((Object) cause instanceof CommandSourceStack stack) return stack;
        if (cause.root() instanceof net.minecraft.server.level.ServerPlayer player)
            return player.createCommandSourceStack();
        return ((MinecraftServer) Sponge.server()).createCommandSourceStack();
    }

    /** The server's own players and command sources. */
    private record SpongeNatives(MinecraftServer server) implements HostBootstrap.Natives {
        @Override
        public void tell(Object sender, String line) {
            if (sender instanceof CommandSourceStack source)
                source.sendSystemMessage(net.minecraft.network.chat.Component.literal(line));
            else LOGGER.info(line);
        }

        @Override
        public boolean hasPermission(Object sender, String node) {
            if (!(sender instanceof CommandSourceStack source) || source.getEntity() == null) return true;
            return source.getPlayer() instanceof org.spongepowered.api.service.permission.Subject subject
                    ? subject.hasPermission(node)
                    : false;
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
