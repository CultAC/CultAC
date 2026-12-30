package ac.cult.cultac;

import ac.cult.cultac.manager.AlertManagerImpl;
import ac.cult.cultac.manager.DiscordManager;
import ac.cult.cultac.manager.InitManager;
import ac.cult.cultac.manager.SpectateManager;
import ac.cult.cultac.manager.TickManager;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.datastore.DataStoreLifecycle;
import ac.cult.cultac.manager.init.Initable;
import ac.cult.cultac.manager.portal.PortalSyncService;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.platform.api.Platform;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.command.CommandService;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.manager.PermissionRegistrationManager;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.platform.api.player.PlatformPlayerFactory;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.PlayerDataManager;
import ac.cult.cultac.utils.common.arguments.CommonCultArguments;
import ac.cult.cultac.utils.reflection.ReflectionUtils;
import ac.cult.reload.host.SharedExtensions;
import ac.grim.grimac.api.event.EventBus;
import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.api.storage.backend.BackendRegistry;
import ac.grim.grimac.internal.event.OptimizedEventBus;
import ac.grim.grimac.internal.plugin.resolver.GrimExtensionManager;
import ac.grim.grimac.internal.storage.backend.BackendRegistryImpl;
import ac.grim.grimac.internal.storage.backend.memory.InMemoryBackendProvider;
import ac.grim.grimac.internal.storage.backend.mongo.MongoBackendProvider;
import ac.grim.grimac.internal.storage.backend.mysql.MysqlBackendProvider;
import ac.grim.grimac.internal.storage.backend.postgres.PostgresBackendProvider;
import ac.grim.grimac.internal.storage.backend.redis.RedisBackendProvider;
import ac.grim.grimac.internal.storage.backend.sqlite.SqliteBackendProvider;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;

@Getter
public final class CultAPI {
    public static final CultAPI INSTANCE = new CultAPI();

    private final Platform platform = detectPlatform();
    private final BaseConfigManager configManager;
    private final AlertManagerImpl alertManager;
    private final SpectateManager spectateManager;
    private final DiscordManager discordManager;
    private final PlayerDataManager playerDataManager;
    private final TickManager tickManager;
    private final CultNetworkManager networkManager;
    private final GrimExtensionManager extensionManager;
    private final EventBus eventBus;
    private final CultExternalAPI externalAPI;
    private final PortalSyncService portalSync = new PortalSyncService();
    private DataStoreLifecycle dataStoreLifecycle;
    private final BackendRegistry backendRegistry = RuntimeEnvironment.host() == null
            ? buildBackendRegistry()
            : (BackendRegistry) RuntimeEnvironment.host().shared("backend-registry", CultAPI::buildBackendRegistry);
    private PlatformLoader loader;
    private InitManager initManager;
    private boolean initialized = false;

    private CultAPI() {
        this.configManager = new BaseConfigManager();
        this.alertManager = new AlertManagerImpl();
        this.spectateManager = new SpectateManager();
        this.discordManager = new DiscordManager();
        this.playerDataManager = new PlayerDataManager();
        this.tickManager = new TickManager();
        this.networkManager = new CultNetworkManager();
        this.extensionManager = RuntimeEnvironment.host() == null
                ? new GrimExtensionManager()
                : (GrimExtensionManager) RuntimeEnvironment.host()
                        .shared("extension-manager", () -> SharedExtensions.create(RuntimeEnvironment.host()));
        this.eventBus = RuntimeEnvironment.host() == null
                ? new OptimizedEventBus(extensionManager)
                : (EventBus)
                        RuntimeEnvironment.host().shared("event-bus", () -> new OptimizedEventBus(extensionManager));
        this.externalAPI = new CultExternalAPI(this);
    }

    // the order matters
    private static Platform detectPlatform() {
        Platform override = CommonCultArguments.PLATFORM_OVERRIDE;
        if (override != null) return override;
        // A hosted generation knows its host; probing classes would mistake a Geyser extension for Geyser's own host.
        var host = RuntimeEnvironment.host();
        if (host != null) {
            switch (host.platform()) {
                case "velocity":
                    return Platform.VELOCITY;
                case "fabric":
                    return Platform.FABRIC;
                case "sponge":
                    return Platform.SPONGE;
                case "geyser":
                    return Platform.GEYSER;
                default:
                    break;
            }
        }
        if (ReflectionUtils.hasClass("com.velocitypowered.api.proxy.ProxyServer")) return Platform.VELOCITY;
        if (ReflectionUtils.hasClass("io.papermc.paper.threadedregions.RegionizedServer")) return Platform.FOLIA;
        if (ReflectionUtils.hasClass("org.bukkit.Bukkit")) return Platform.BUKKIT;
        if (ReflectionUtils.hasClass("net.fabricmc.loader.api.FabricLoader")) return Platform.FABRIC;
        throw new IllegalStateException("Unknown platform!");
    }

    public void load(PlatformLoader platformLoader, Initable... platformSpecificInitables) {
        this.loader = platformLoader;
        this.dataStoreLifecycle = new DataStoreLifecycle(getGrimPlugin(), backendRegistry);
        this.initManager = new InitManager(platformSpecificInitables);
        this.initManager.load();
        this.initialized = true;
    }

    private static BackendRegistry buildBackendRegistry() {
        BackendRegistryImpl registry = new BackendRegistryImpl();
        registry.register(new SqliteBackendProvider());
        registry.register(new InMemoryBackendProvider());
        registry.register(new MysqlBackendProvider());
        registry.register(new PostgresBackendProvider());
        registry.register(new MongoBackendProvider());
        registry.register(new RedisBackendProvider());
        return registry;
    }

    public void start() {
        checkInitialized();
        initManager.start();
    }

    public void stop() {
        checkInitialized();
        initManager.stop();
    }

    public PlatformScheduler getScheduler() {
        return loader.getScheduler();
    }

    public PlatformPlayerFactory getPlatformPlayerFactory() {
        return loader.getPlatformPlayerFactory();
    }

    public GrimPlugin getGrimPlugin() {
        return loader.getPlugin();
    }

    public SenderFactory<?> getSenderFactory() {
        return loader.getSenderFactory();
    }

    public PlatformPluginManager getPluginManager() {
        return loader.getPluginManager();
    }

    public PlatformServer getPlatformServer() {
        return loader.getPlatformServer();
    }

    public @NotNull MessagePlaceHolderManager getMessagePlaceHolderManager() {
        return loader.getMessagePlaceHolderManager();
    }

    public CommandService getCommandService() {
        return loader.getCommandService();
    }

    private void checkInitialized() {
        if (!initialized) {
            throw new IllegalStateException("CultAPI has not been initialized!");
        }
    }

    public PermissionRegistrationManager getPermissionManager() {
        return loader.getPermissionManager();
    }
}
