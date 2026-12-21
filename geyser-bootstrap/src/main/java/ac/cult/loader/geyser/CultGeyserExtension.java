package ac.cult.loader.geyser;

import ac.cult.reload.api.RuntimeInstance;
import ac.cult.reload.host.GenerationManager;
import ac.cult.reload.host.HostBootstrap;
import ac.cult.reload.host.HostEvents;
import ac.cult.reload.host.HostLogs;
import ac.cult.reload.host.LoaderVersions;
import io.netty.channel.Channel;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.geysermc.event.subscribe.Subscribe;
import org.geysermc.geyser.api.command.Command;
import org.geysermc.geyser.api.command.CommandSource;
import org.geysermc.geyser.api.event.bedrock.SessionDisconnectEvent;
import org.geysermc.geyser.api.event.bedrock.SessionLoginEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineCommandsEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserPreInitializeEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserShutdownEvent;
import org.geysermc.geyser.api.extension.Extension;
import org.geysermc.geyser.api.util.PlatformType;
import org.geysermc.geyser.session.GeyserSession;

/**
 * CultAC as a Geyser extension: it inspects the Bedrock players of the Geyser it runs in, and only those, on every
 * Geyser host. Each session's Java connection is seen from the server's side through a {@link ServerSideChannel}.
 * When the server or proxy Geyser runs in also has the CultAC plugin or mod, that one inspects Bedrock players and this
 * extension does nothing.
 */
public final class CultGeyserExtension implements Extension {
    private static final List<String> FALLBACK_COMMANDS = List.of(
            "alerts", "verbose", "profile", "debug", "reload", "help", "history", "spectate", "findings", "log");

    private volatile HostBootstrap bootstrap;
    private DownstreamHook downstream;
    private ScheduledExecutorService ticker;

    @Override
    public String rootCommand() {
        return "cult";
    }

    @Subscribe
    public void onPreInitialize(GeyserPreInitializeEvent event) {
        PlatformType platform = geyserApi().platformType();
        ClassLoader geyser = GeyserSession.class.getClassLoader();
        try {
            if (NativeCult.installed(platform, geyser)) {
                logger().info("CultAC is installed on this " + platform.platformName()
                        + " server too and inspects Bedrock players there; the extension stays inactive.");
                return;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unreadable) {
            logger().error(
                            "CultAC is inactive and Bedrock players join uninspected: it cannot tell whether the CultAC"
                                    + " plugin is installed on this " + platform.platformName() + " server.",
                            unreadable);
            return;
        }
        try {
            Logger log = julLogger();
            var runtimes = new GenerationManager(
                    dataFolder(),
                    "geyser",
                    this,
                    geyserApi(),
                    log,
                    getClass().getClassLoader() instanceof URLClassLoader own
                            ? new ExtensionParent(own)
                            : getClass().getClassLoader(),
                    line -> logger().info(line),
                    null,
                    LoaderVersions.read(getClass().getResourceAsStream("/cult-host.json"), "geyser"));
            runtimes.connectionResolver(
                    connection -> connection instanceof ServerSideChannel view ? view.session() : null);
            if (platform == PlatformType.FABRIC) runtimes.classTransformer(new GeyserFabricRelocation());
            var running = new HostBootstrap(runtimes, new GeyserNatives(), line -> logger().info(line));
            downstream = new DownstreamHook(this::opened);
            downstream.install(geyser);
            running.start(getClass().getResourceAsStream("/cult-runtime/default.jar"));
            bootstrap = running;
            ticker = Executors.newSingleThreadScheduledExecutor(task -> {
                var thread = new Thread(task, "CultAC-tick");
                thread.setDaemon(true);
                return thread;
            });
            ticker.scheduleAtFixedRate(
                    () -> {
                        try {
                            runtimes.tick();
                            HostEvents.publish(HostEvents.TICK, geyserApi());
                        } catch (Throwable failure) {
                            logger().error("CultAC tick failed", failure);
                        }
                    },
                    50,
                    50,
                    TimeUnit.MILLISECONDS);
        } catch (Throwable failure) {
            bootstrap = null;
            logger().error(
                            "CultAC is disabled and Bedrock players join uninspected: it failed to initialize.",
                            failure);
        }
    }

    @Subscribe
    public void onLogin(SessionLoginEvent event) {
        if (bootstrap != null && downstream != null && event.connection() instanceof GeyserSession session)
            downstream.expect(session);
    }

    @Subscribe
    public void onDisconnect(SessionDisconnectEvent event) {
        if (downstream != null && event.connection() instanceof GeyserSession session) downstream.forget(session);
    }

    /** On the downstream channel's event loop, before Geyser sends its handshake. */
    private void opened(Channel channel, GeyserSession session) {
        var running = bootstrap;
        if (running == null) return;
        var tap = new DownstreamTap();
        channel.pipeline().addBefore("codec", DownstreamTap.NAME, tap);
        var view = new ServerSideChannel(channel, channel.pipeline().context(DownstreamTap.NAME), session);
        channel.eventLoop().register(view);
        tap.view(view);
        view.closeFuture().addListener(ignored -> running.runtimes().disconnect(view));
        try {
            running.runtimes().attach(view, session, true);
        } catch (Throwable failure) {
            logger().error("CultAC could not inspect " + session.bedrockUsername() + "; disconnecting", failure);
            session.disconnect(RuntimeInstance.CONNECTION_REFUSED);
        }
    }

    @Subscribe
    public void onDefineCommands(GeyserDefineCommandsEvent event) {
        var running = bootstrap;
        if (running == null) return;
        List<String> names = new ArrayList<>();
        try {
            names.addAll(running.suggest(geyserApi().consoleCommandSource(), new String[] {""})
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS));
        } catch (Exception unavailable) {
            names.addAll(FALLBACK_COMMANDS);
        }
        for (String loaderCommand : List.of("update", "runtimes"))
            if (!names.contains(loaderCommand)) names.add(loaderCommand);
        for (String name : names) {
            String lower = name.toLowerCase(Locale.ROOT);
            // Geyser gives every extension root its own help.
            if (lower.isBlank() || lower.equals("help") || !lower.matches("[a-z0-9_-]+")) continue;
            event.register(Command.builder(this)
                    .source(CommandSource.class)
                    .name(lower)
                    .description("CultAC " + lower)
                    .playerOnly(false)
                    .executor((source, command, args) -> {
                        var current = bootstrap;
                        if (current == null) {
                            source.sendMessage("CultAC is not running.");
                            return;
                        }
                        String[] full = new String[args.length + 1];
                        full[0] = command.name();
                        System.arraycopy(args, 0, full, 1, args.length);
                        int used = full.length;
                        while (used > 1 && full[used - 1].isEmpty()) used--;
                        current.command(source, Arrays.copyOf(full, used));
                    })
                    .build());
        }
    }

    @Subscribe
    public void onShutdown(GeyserShutdownEvent event) {
        var running = bootstrap;
        bootstrap = null;
        if (ticker != null) ticker.shutdownNow();
        try {
            if (downstream != null) downstream.close();
        } catch (Exception failure) {
            logger().warning("CultAC could not unhook Geyser's downstream connections: " + failure);
        }
        try {
            if (running != null)
                running.stop(description() == null ? null : extensionJar())
                        .toCompletableFuture()
                        .get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            logger().warning("CultAC did not stop cleanly: " + failure);
        }
        HostLogs.release();
    }

    private Path extensionJar() {
        try {
            return Path.of(getClass()
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
        } catch (Exception unknown) {
            return null;
        }
    }

    /**
     * The JDK logger the runtime logs through. Hosts that route JDK logging into their own log (Velocity) get a plain
     * one; elsewhere the JDK's console would print to standard error, so its records and those of CultAC's other JDK
     * loggers go to Geyser's extension logger.
     */
    private Logger julLogger() {
        if (!HostLogs.plainJdkLogging()) return Logger.getLogger("CultAC");
        Logger log = new Logger("CultAC", null) {};
        log.setUseParentHandlers(false);
        log.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                String message = record.getMessage();
                Throwable thrown = record.getThrown();
                int level = record.getLevel().intValue();
                if (level >= Level.SEVERE.intValue()) {
                    if (thrown == null) logger().severe(message);
                    else logger().severe(message, thrown);
                } else if (level >= Level.WARNING.intValue())
                    logger().warning(thrown == null ? message : message + ": " + thrown);
                else if (level >= Level.INFO.intValue()) logger().info(message);
                else logger().debug(message);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        HostLogs.adopt(log);
        return log;
    }

    /** Geyser command sources and sessions. */
    private final class GeyserNatives implements HostBootstrap.Natives {
        @Override
        public void tell(Object sender, String line) {
            if (sender instanceof CommandSource source) source.sendMessage(line);
            else logger().info(line);
        }

        @Override
        public boolean hasPermission(Object sender, String node) {
            return !(sender instanceof CommandSource source) || source.isConsole() || source.hasPermission(node);
        }

        @Override
        public Object player(String name) {
            for (var connection : geyserApi().onlineConnections()) {
                if (name.equalsIgnoreCase(connection.javaUsername())
                        || name.equalsIgnoreCase(connection.bedrockUsername())) return connection;
            }
            return null;
        }

        @Override
        public List<String> names(List<UUID> players) {
            var names = new ArrayList<String>();
            for (UUID id : players) {
                var connection = geyserApi().connectionByUuid(id);
                if (connection != null) names.add(connection.javaUsername());
            }
            return names;
        }

        @Override
        public void dispatch(Object sender, String command) {
            logger().info("Run it on the server: " + command);
        }
    }
}
