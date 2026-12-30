package ac.cult.cultac.platform.velocity;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.bridge.GeyserBedrockBridgeRuntime;
import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ClientMods;
import ac.cult.cultac.bridge.protocol.BridgeMessage.World;
import ac.cult.cultac.bridge.proxy.BackendNames;
import ac.cult.cultac.bridge.proxy.BridgeMessageListener;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.BridgeSessions;
import ac.cult.cultac.bridge.proxy.ProxyBridge;
import ac.cult.cultac.bridge.proxy.api.BridgeApiService;
import ac.cult.cultac.checks.CheckPermissions;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.cloud.bans.reports.BanPlugins;
import ac.cult.cultac.cloud.bans.reports.BanReporter;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.network.ConnectionContinuation;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.DormancyController;
import ac.cult.cultac.network.DormantWatch;
import ac.cult.cultac.network.PacketOwner;
import ac.cult.cultac.network.UpstreamInspection;
import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.command.CommandService;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.manager.PermissionRegistrationManager;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.platform.api.player.PlatformPlayerFactory;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import ac.cult.cultac.platform.velocity.bridge.BackendLobby;
import ac.cult.cultac.platform.velocity.bridge.BridgeService;
import ac.cult.cultac.platform.velocity.bridge.VelocityBackend;
import ac.cult.cultac.platform.velocity.bridge.command.BridgeCommandService;
import ac.cult.cultac.platform.velocity.cloud.CloudBackends;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.GrimAPIProvider;
import ac.grim.grimac.api.plugin.GrimPlugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import io.netty.channel.Channel;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/** Proxy platform backed by bundled model tables and each connection's received packets. */
public final class VelocityPlatform implements PlatformLoader, AutoCloseable {
    /** The handler velocity-bootstrap's BridgeChannelGuard installs on every client connection. */
    private static final String BRIDGE_GUARD = "cultac-bridge-guard";

    private final ProxyServer proxy;
    private final Object nativePlugin;
    private final WireValueDecoder codecs;
    private final GrimPlugin plugin;
    private final VelocityPermissions permissions = new VelocityPermissions();
    private final VelocitySenders senders;
    private final VelocityPlayers players;
    private final VelocityScheduler scheduler;
    private final VelocityPlugins plugins;
    private final CommandService commands;
    private final VelocityTransport transport;
    private final VelocityServer server;
    private final BridgeService bridge;
    private final VelocityNetwork network;
    private final VelocityDormancy dormancy;
    private final @Nullable VelocityCompressedForward compressedForward;
    /** Set while the cloud upload is on and the bridge has started. */
    private volatile @Nullable CloudBackends cloudBackends;
    /** The bridge sessions the cloud's backends listen to; null until the bridge has started. */
    private @Nullable BridgeSessions cloudBridge;
    /** Whether the cloud upload is on, as its hooks last said. */
    private boolean cloudOn;

    private volatile boolean bedrockBridge;
    private boolean loaded;
    private boolean closed;

    public VelocityPlatform(ProxyServer proxy, Object nativePlugin, Path directory, Logger logger) throws Exception {
        this.proxy = proxy;
        this.nativePlugin = nativePlugin;
        var cleanup = new ArrayDeque<AutoCloseable>();
        try {
            this.codecs = ProtocolCodecs.decoder();
            cleanup.push(ProtocolCodecs::close);
            this.plugin = ac.cult.cultac.runtime.RuntimeEnvironment.host() == null
                    ? new VelocityPlugin(directory, logger)
                    : ac.cult.reload.host.SharedPlugin.create(
                            directory,
                            logger,
                            ac.cult.cultac.runtime.RuntimeEnvironment.host().build());
            this.senders = new VelocitySenders(proxy, permissions);
            this.players = new VelocityPlayers(proxy, senders);
            this.scheduler = new VelocityScheduler(world -> ((VelocityWorld) world).connection());
            cleanup.push(scheduler);
            this.plugins = new VelocityPlugins(proxy);
            this.commands = new VelocityCommands(proxy, senders).service(nativePlugin);
            var manager = CultAPI.INSTANCE.getNetworkManager();
            var transports = new AtomicReference<VelocityTransport>();
            this.compressedForward = VelocityCompressedForward.fromSystemProperties(
                    proxy, nativePlugin, player -> transports.get().channel(player));
            this.transport = new VelocityTransport(
                    proxy,
                    nativePlugin,
                    manager,
                    (player, channel, bedrock) -> new VelocityConnectionAdapter(
                            proxy,
                            player,
                            (VelocityPlayer) players.getFromNativePlayerType(player),
                            channel.eventLoop(),
                            codecs,
                            bedrock),
                    this::bedrockOwner,
                    compressedForward);
            transports.set(transport);
            this.bridge =
                    new BridgeService(proxy, nativePlugin, transport::channel, manager::connection, plugin.getLogger());
            this.dormancy = new VelocityDormancy(proxy, transport, bridge, this::cloudAdopted);
            transport.dormancy(dormancy);
            this.server = new VelocityServer(proxy, senders, bridge::tps);
            this.network = new VelocityNetwork(proxy, nativePlugin, transport::channel);
            manager.setPacketOwnerResolver(channel -> {
                var connection = manager.connection(channel);
                if (connection == null) return null;
                var adapter = (VelocityConnectionAdapter) connection.platform();
                return adapter.bedrockBridge() == null
                        ? null
                        : new PacketOwner(adapter.owner(), adapter.bedrockBridge());
            });
            // Vanilla's command packet uses FriendlyByteBuf.readUtf() (32767 characters).
            var runtime = ProtocolRuntime.create(
                    ProtocolData.load(ProtocolVersion.MODEL), ClientPacketCodecs.connectionCatalog(), 32767);
            manager.configureTransport(runtime, transport::install, () -> {}, transport::remove);
            if (ac.cult.cultac.runtime.RuntimeEnvironment.host() == null)
                CultAPI.INSTANCE
                        .getExtensionManager()
                        .registerResolver(context -> context == nativePlugin ? plugin : null);
        } catch (Exception | Error failure) {
            for (var resource : cleanup) {
                try {
                    resource.close();
                } catch (Exception cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    public void load() {
        if (loaded) return;
        CultAPI.INSTANCE.load(
                this,
                (StartableInitable) this::startBedrockBridge,
                (StartableInitable) () -> CheckPermissions.register(permissions),
                new VelocityLuckPermsInitable(proxy));
        loaded = true;
        ProxyBridge.install(bridge);
    }

    /** The class loader of the plugin of that name; null while it does not run. */
    private @Nullable ClassLoader pluginLoader(String name) {
        return proxy.getPluginManager()
                .getPlugin(name.toLowerCase(Locale.ROOT))
                .flatMap(PluginContainer::getInstance)
                .map(instance -> instance.getClass().getClassLoader())
                .orElse(null);
    }

    /**
     * A Geyser extension in front inspects {@code connection}'s Bedrock session and talks to the server's companion
     * itself: the bootstrap's guard, which drops every client frame on the bridge channel, leaves the connection.
     */
    private static void leftToExtension(CultConnection connection) {
        var pipeline = connection.channel().pipeline();
        if (pipeline.get(BRIDGE_GUARD) != null) pipeline.remove(BRIDGE_GUARD);
    }

    public void start() {
        load();
        CloudModule.platformHooks(this::cloudTurnedOn, this::cloudTurnedOff);
        NetworkModule.platform(network);
        DormancyController.platform(dormancy);
        UpstreamInspection.onInspected(VelocityPlatform::leftToExtension);
        network.listen();
        if (compressedForward != null) {
            compressedForward.listen();
            plugin.getLogger().info(compressedForward.describe());
        }
        CultAPI.INSTANCE.start();
        boolean bridged = bridge.start(
                CultAPI.INSTANCE.getNetworkManager().dispatcher(),
                CultAPI.INSTANCE.getConfigManager().getConfig());
        synchronized (this) {
            cloudBridge = bridged ? bridge : BridgeSessions.NONE;
            startCloudBackends();
        }
        plugin.getLogger()
                .info("CultAC is inspecting Velocity client connections using the bundled "
                        + ProtocolVersion.MODEL.minecraftVersion() + " model");
        plugin.getLogger()
                .info("Proxy mode: resyncs use the server state each backend sent; server tick ends are estimated "
                        + "from the backend stream.");
        if (bridged) {
            plugin.getLogger()
                    .info("Backends running the CultAC companion get active-item clears, administrative teleports, "
                            + "spectating and real validation blocks; other backends run proxy-only.");
            bridge.addListener(new BridgeMessageListener() {
                @Override
                public void onReady(BridgeSession session) {
                    mirrorWorld(session.playerId(), session.worldUid());
                    var player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(session.playerId());
                    if (player != null) player.runSafely(player.punishmentManager::deliverWaiting);
                }

                @Override
                public void onMessage(BridgeSession session, BridgeMessage message) {
                    if (message instanceof World world) mirrorWorld(session.playerId(), world.uid());
                    if (message instanceof ClientMods mods) {
                        var player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(session.playerId());
                        if (player != null) player.clientMods = mods;
                    }
                }
            });
            bridge.addListener(new BackendLobby(bridge, id -> {
                var player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(id);
                return player == null ? null : player.user.getCultConnection();
            }));
            bridge.addListener(new BackendNames(bridge, id -> CultAPI.INSTANCE.getPlayerDataManager().getPlayer(id)));
            BridgeApiService.start();
            BridgeCommandService.start(proxy, nativePlugin, plugin.getLogger());
        } else {
            plugin.getLogger()
                    .info("Proxy-only mode: administrative teleports, spectating and real validation blocks require "
                            + "Paper or a backend running the CultAC companion.");
        }
    }

    private void mirrorWorld(UUID playerId, @Nullable UUID worldUid) {
        if (worldUid != null && players.getFromUUID(playerId) instanceof VelocityPlayer player) {
            player.getWorld().mirror(worldUid);
        }
    }

    private synchronized void cloudTurnedOn() {
        cloudOn = true;
        BanReporter.plugins(new BanPlugins(
                this::pluginLoader,
                name -> null,
                () -> CultAPI.INSTANCE.getGrimPlugin().getDataFolder().toPath(),
                () -> null));
        startCloudBackends();
    }

    private synchronized void cloudTurnedOff() {
        cloudOn = false;
        if (cloudBackends != null) cloudBackends.close();
        cloudBackends = null;
    }

    /** Binds capture segments to backends and collects the companions' facts while the upload is on. */
    private void startCloudBackends() {
        if (!cloudOn || cloudBackends != null || cloudBridge == null || closed) return;
        cloudBackends = new CloudBackends(proxy, nativePlugin, transport::channel, backendPlayProbe());
        cloudBackends.start(cloudBridge);
    }

    private Predicate<ServerConnection> backendPlayProbe() {
        try {
            return VelocityBackend.playStateProbe(proxy.getClass().getClassLoader());
        } catch (ReflectiveOperationException | LinkageError failure) {
            plugin.getLogger()
                    .warning("Unsupported Velocity backend connection internals: captures that span a backend's own "
                            + "reconfiguration are not uploaded");
            return server -> false;
        }
    }

    // Geyser loads first (a declared dependency); the bridge taps the Bedrock sessions it hosts here.
    private void startBedrockBridge() {
        if (proxy.getPluginManager().getPlugin("geyser").isEmpty()) return;
        try {
            GeyserBedrockBridgeRuntime.start();
            bedrockBridge = GeyserBedrockBridgeRuntime.isRunning();
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.error("Unable to start the Geyser Bedrock bridge; Bedrock players cannot join", failure);
        }
    }

    private PacketOwner bedrockOwner(Channel channel) {
        return bedrockBridge ? GeyserBedrockBridgeRuntime.packetOwner(channel) : null;
    }

    @Override
    public PlatformScheduler getScheduler() {
        return scheduler;
    }

    @Override
    public boolean failOnInitializationError() {
        return true;
    }

    @Override
    public PlatformPlayerFactory getPlatformPlayerFactory() {
        return players;
    }

    @Override
    public CommandService getCommandService() {
        return commands;
    }

    @Override
    public SenderFactory<?> getSenderFactory() {
        return senders;
    }

    @Override
    public GrimPlugin getPlugin() {
        return plugin;
    }

    @Override
    public PlatformPluginManager getPluginManager() {
        return plugins;
    }

    @Override
    public PlatformServer getPlatformServer() {
        return server;
    }

    @Override
    public PermissionRegistrationManager getPermissionManager() {
        return permissions;
    }

    @Override
    public MessagePlaceHolderManager getMessagePlaceHolderManager() {
        return (player, message) -> message;
    }

    @Override
    public void registerAPIService() {
        if (ac.cult.cultac.runtime.RuntimeEnvironment.host() == null)
            GrimAPIProvider.init(CultAPI.INSTANCE.getExternalAPI());
    }

    VelocitySenders senders() {
        return senders;
    }

    void attach(com.velocitypowered.api.proxy.Player player, Channel channel) {
        var owner = bedrockOwner(channel);
        if (owner == null && new VelocityClientSupport(proxy).isBedrock(player.getUniqueId())) {
            VelocityTransport.refuseUnbridged(player);
            return;
        }
        transport.join(player, channel, owner);
    }

    java.util.Map<String, Object> release(Channel channel) {
        var dormant = dormancy.release(channel);
        return dormant != null ? dormant : transport.release(channel);
    }

    /**
     * Adopts both halves of a translated session before forwarding its reconfiguration acknowledgement; a Java player
     * switching to a dormant server gets a watch.
     */
    void adopt(com.velocitypowered.api.proxy.Player player, Channel channel, java.util.Map<String, Object> state) {
        if (Boolean.TRUE.equals(state.get(DormantWatch.DORMANT))) {
            dormancy.adopt(player, channel, state);
            return;
        }
        if (state.get("bedrock") instanceof java.util.Map<?, ?> continued) {
            var session = state.get("bedrock-session");
            if (session == null || !ac.cult.cultac.runtime.RuntimeEnvironment.owns(session))
                throw new IllegalStateException("Missing transferred Bedrock session");
            GeyserBedrockBridgeRuntime.adoptSession(session, continued);
        } else if (dormancy.adoptDormant(player, channel, state)) {
            return;
        }
        transport.attach(
                player, channel, bedrockOwner(channel), ac.cult.cultac.network.ConnectionContinuation.from(state));
        bridge.adopted(player);
        CloudBackends backends = cloudBackends;
        if (backends != null) backends.adopted(player);
    }

    /** Tells the cloud upload's backends, while it runs, that {@code player}'s connection is attached again. */
    private void cloudAdopted(Player player) {
        CloudBackends backends = cloudBackends;
        if (backends != null) backends.adopted(player);
    }

    java.util.concurrent.CompletionStage<Void> disconnect(Channel channel) {
        var connection = CultAPI.INSTANCE.getNetworkManager().connection(channel);
        if (connection == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        return transport
                .detach(connection)
                .thenCompose(ignored -> CultAPI.INSTANCE.getNetworkManager().disconnect(channel));
    }

    @Override
    public synchronized void close() {
        BridgeCommandService.stop();
        BridgeApiService.stop();
        if (closed) {
            return;
        }
        closed = true;
        try {
            network.close();
            if (compressedForward != null) compressedForward.close();
            if (cloudBackends != null) cloudBackends.close();
            bridge.close();
            ProxyBridge.install(BridgeSessions.NONE);
            scheduler.cancel(plugin);
            if (loaded) {
                CultAPI.INSTANCE.stop();
            } else {
                CultAPI.INSTANCE
                        .getNetworkManager()
                        .stop()
                        .toCompletableFuture()
                        .join();
            }
        } finally {
            if (ac.cult.cultac.runtime.RuntimeEnvironment.host() == null)
                proxy.getEventManager().unregisterListeners(nativePlugin);
            scheduler.close();
            ProtocolCodecs.close();
        }
    }
}
