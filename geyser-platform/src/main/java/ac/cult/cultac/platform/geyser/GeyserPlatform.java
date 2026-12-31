package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.bridge.GeyserBedrockBridgeRuntime;
import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.proxy.BackendNames;
import ac.cult.cultac.bridge.proxy.BridgeMessageListener;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.BridgeSessions;
import ac.cult.cultac.bridge.proxy.ProxyBridge;
import ac.cult.cultac.bridge.proxy.api.BridgeApiService;
import ac.cult.cultac.checks.CheckPermissions;
import ac.cult.cultac.command.CloudCommandService;
import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.PacketOwner;
import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformPlugin;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.command.CommandService;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.platform.api.player.PlatformPlayerFactory;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.netty.CultDecoder;
import ac.cult.cultac.protocol.netty.CultEncoder;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.host.SharedPlugin;
import ac.grim.grimac.api.plugin.GrimPlugin;
import io.netty.channel.Channel;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.command.CommandSource;
import org.geysermc.geyser.session.GeyserSession;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * CultAC inside Geyser: Bedrock players only. Each session's Java connection arrives as a server-side view of
 * Geyser's downstream channel, owned by the session's tick loop like every Bedrock session elsewhere.
 */
final class GeyserPlatform implements PlatformLoader {
    private final GrimPlugin plugin;
    private final GeyserPermissions permissions = new GeyserPermissions();
    private final GeyserSenders senders = new GeyserSenders(permissions);
    private final GeyserPlayers players = new GeyserPlayers(permissions);
    private final GeyserServer server;
    private final GeyserCommands commandArguments = new GeyserCommands(senders);
    private final GeyserScheduler scheduler =
            new GeyserScheduler(world -> ((GeyserWorld) world).player().connection());
    private CommandService commandService;
    private volatile boolean accepting;
    private volatile @Nullable GeyserBridge companions;

    GeyserPlatform(HostContext host) {
        plugin = SharedPlugin.create(host.directory(), host.logger(), host.build());
        server = new GeyserServer(senders, player -> {
            var bridge = companions;
            return bridge == null ? Double.NaN : bridge.tps(player);
        });
    }

    void load() {
        CultNetworkManager manager = CultAPI.INSTANCE.getNetworkManager();
        ProtocolCodecs.decoder();
        manager.setPacketOwnerResolver(channel -> {
            var connection = manager.connection(channel);
            if (connection == null || !(connection.platform() instanceof GeyserConnectionAdapter adapter)) return null;
            return new PacketOwner(adapter.session().getTickEventLoop(), adapter.session());
        });
        // Vanilla's command packet uses FriendlyByteBuf.readUtf() (32767 characters).
        var runtime = ProtocolRuntime.create(
                ProtocolData.load(ProtocolVersion.MODEL), ClientPacketCodecs.connectionCatalog(), 32767);
        manager.configureTransport(runtime, () -> accepting = true, () -> {}, this::detachAll);
        var bridge = new GeyserBridge(runtime, plugin.getLogger());
        companions = bridge;
        ProxyBridge.install(bridge);
        CultAPI.INSTANCE.load(
                this,
                (StartableInitable) this::startBridge,
                (StartableInitable) () -> CheckPermissions.register(permissions),
                (StartableInitable) () -> NetworkModule.platform(new GeyserNetwork()));
    }

    private void startBridge() {
        try {
            GeyserBedrockBridgeRuntime.start();
        } catch (LinkageError error) {
            LogUtil.warn("Unable to start the Geyser Bedrock movement bridge: " + error);
        }
    }

    void start() {
        CultAPI.INSTANCE.start();
        // Inside a server or proxy, its permissions answer only once it has placed the player: bind then, and read
        // them again on each later placement (a proxy's server switch).
        var manager = CultAPI.INSTANCE.getNetworkManager();
        manager.dispatcher()
                .registerOwn(routes -> routes.sendConnection(
                        ClientboundPackets.LOGIN, PacketListenerPriority.MONITOR, (event, packet) -> {
                            var user = event.getUser();
                            if (user == null) return;
                            var connection = user.getCultConnection();
                            if (connection.platform() instanceof GeyserConnectionAdapter adapter && adapter.placed()) {
                                manager.playerJoined(connection.channel());
                                return;
                            }
                            var player = user.getCultPlayer();
                            if (player != null) player.updatePermissions();
                        }));
        var bridge = companions;
        if (bridge == null
                || !bridge.start(
                        CultAPI.INSTANCE.getNetworkManager().dispatcher(),
                        CultAPI.INSTANCE.getConfigManager().getConfig())) return;
        plugin.getLogger()
                .info("A CultAC companion on the server behind Geyser gets punishment commands, active-item clears,"
                        + " teleports, spectating and real validation blocks for Bedrock players.");
        bridge.addListener(new BridgeMessageListener() {
            @Override
            public void onReady(BridgeSession session) {
                var player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(session.playerId());
                if (player != null) player.runSafely(player.punishmentManager::deliverWaiting);
            }

            @Override
            public void onMessage(BridgeSession session, BridgeMessage message) {}
        });
        bridge.addListener(new BackendNames(
                bridge, id -> CultAPI.INSTANCE.getPlayerDataManager().getPlayer(id)));
        BridgeApiService.start();
    }

    void stop() {
        BridgeApiService.stop();
        var bridge = companions;
        companions = null;
        if (bridge != null) bridge.close();
        ProxyBridge.install(BridgeSessions.NONE);
        try {
            if (CultAPI.INSTANCE.isInitialized()) CultAPI.INSTANCE.stop();
            else
                CultAPI.INSTANCE
                        .getNetworkManager()
                        .stop()
                        .toCompletableFuture()
                        .join();
        } finally {
            scheduler.close();
        }
    }

    /** A session's server-side view, on the downstream event loop before its handshake. */
    synchronized void attach(Channel view, Object nativeSession) {
        if (!accepting) return;
        if (!(nativeSession instanceof GeyserSession session))
            throw new IllegalArgumentException("Not a Geyser session");
        var manager = CultAPI.INSTANCE.getNetworkManager();
        if (manager.connection(view) != null) return;
        if (GeyserProtocol.javaProtocol() < 768 || GeyserProtocol.javaProtocol() > ProtocolVersion.NEWEST.protocol())
            throw new IllegalStateException("This Geyser speaks Java protocol " + GeyserProtocol.javaProtocol()
                    + ", which CultAC does not support");
        var adapter = new GeyserConnectionAdapter(session, players, view);
        var connection = manager.createConnection(adapter, view);
        adapter.attach(connection);
        connection.resolveOwner();
        CultDecoder.install(connection);
        CultEncoder.install(connection);
        view.closeFuture().addListener(ignored -> {
            adapter.close();
            players.forget(session);
        });
    }

    CompletionStage<Void> disconnect(Channel view) {
        var manager = CultAPI.INSTANCE.getNetworkManager();
        var connection = manager.connection(view);
        if (connection == null) return CompletableFuture.completedFuture(null);
        var completion = new CompletableFuture<Void>();
        view.eventLoop()
                .execute(() -> connection
                        .removeHandlers(() -> {
                            CultDecoder.uninstall(view);
                            CultEncoder.uninstall(view);
                        })
                        .thenCompose(ignored -> manager.disconnect(view))
                        .whenComplete((ignored, failure) -> {
                            if (failure == null) completion.complete(null);
                            else completion.completeExceptionally(failure);
                        }));
        return completion;
    }

    private CompletionStage<Void> detachAll() {
        accepting = false;
        var manager = CultAPI.INSTANCE.getNetworkManager();
        return CompletableFuture.allOf(manager.connections().stream()
                .map(connection -> disconnect(connection.channel()).toCompletableFuture())
                .toArray(CompletableFuture[]::new));
    }

    Sender sender(Object source) {
        return source instanceof CommandSource command ? senders.wrap(command) : senders.console();
    }

    @Override
    public boolean failOnInitializationError() {
        return true;
    }

    @Override
    public PlatformScheduler getScheduler() {
        return scheduler;
    }

    @Override
    public PlatformPlayerFactory getPlatformPlayerFactory() {
        return players;
    }

    @Override
    public synchronized CommandService getCommandService() {
        if (commandService == null)
            commandService = new CloudCommandService(IsolatedCommandManager::new, commandArguments);
        return commandService;
    }

    @Override
    public SenderFactory<CommandSource> getSenderFactory() {
        return senders;
    }

    @Override
    public GrimPlugin getPlugin() {
        return plugin;
    }

    @Override
    public PlatformPluginManager getPluginManager() {
        return new PlatformPluginManager() {
            @Override
            public PlatformPlugin[] getPlugins() {
                return GeyserApi.api().extensionManager().extensions().stream()
                        .map(Extension::new)
                        .toArray(PlatformPlugin[]::new);
            }

            @Override
            public PlatformPlugin getPlugin(String name) {
                var extension = GeyserApi.api().extensionManager().extension(name.toLowerCase(Locale.ROOT));
                return extension == null ? null : new Extension(extension);
            }
        };
    }

    private record Extension(org.geysermc.geyser.api.extension.Extension extension) implements PlatformPlugin {
        @Override
        public boolean isEnabled() {
            return extension.isEnabled();
        }

        @Override
        public String getName() {
            return extension.description().id();
        }

        @Override
        public String getVersion() {
            return extension.description().version();
        }
    }

    @Override
    public PlatformServer getPlatformServer() {
        return server;
    }

    @Override
    public void registerAPIService() {}

    @Override
    public @NotNull MessagePlaceHolderManager getMessagePlaceHolderManager() {
        return (player, string) -> string;
    }

    @Override
    public GeyserPermissions getPermissionManager() {
        return permissions;
    }
}
