package ac.cult.cultac.network;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.datastore.DataStoreLifecycle;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;

/** Actual consumer fixtures need loaded messages and platform services without a running plugin. */
final class RecordConsumerServices implements AutoCloseable {
    private final Field network = CultAPI.class.getDeclaredField("networkManager");
    private final CultNetworkManager originalNetwork;
    private final Field loader = CultAPI.class.getDeclaredField("loader");
    private final Field dataStore = CultAPI.class.getDeclaredField("dataStoreLifecycle");
    private final Field config = CultAPI.class.getDeclaredField("configManager");
    private final Object originalLoader;
    private final Object originalStore;
    private final BaseConfigManager originalConfig;

    RecordConsumerServices() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        network.setAccessible(true);
        originalNetwork = CultAPI.INSTANCE.getNetworkManager();
        loader.setAccessible(true);
        dataStore.setAccessible(true);
        config.setAccessible(true);
        originalLoader = loader.get(CultAPI.INSTANCE);
        originalStore = dataStore.get(CultAPI.INSTANCE);
        originalConfig = CultAPI.INSTANCE.getConfigManager();
        var loadedConfig = new BaseConfigManager();
        loadedConfig.load(originalConfig.getConfig());
        config.set(CultAPI.INSTANCE, loadedConfig);
        MessagePlaceHolderManager placeholders = (player, text) -> text;
        loader.set(
                CultAPI.INSTANCE,
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {PlatformLoader.class},
                        (proxy, method, args) -> method.getName().equals("getMessagePlaceHolderManager")
                                ? placeholders
                                : method.invoke(originalLoader, args)));
        dataStore.set(
                CultAPI.INSTANCE,
                new DataStoreLifecycle(CultAPI.INSTANCE.getGrimPlugin(), CultAPI.INSTANCE.getBackendRegistry()));
    }

    RecordConsumerServices(ProtocolVersion version) throws Exception {
        this();
        var manager = new CultNetworkManager();
        manager.configureTransport(
                TestProtocolRuntime.create(ProtocolData.load(version)),
                () -> {},
                () -> CompletableFuture.completedFuture(null));
        network.set(CultAPI.INSTANCE, manager);
    }

    /** Checks and transport must bind the same platform codec instances, as they do in production. */
    void useNetwork(CultNetworkManager manager) throws IllegalAccessException {
        network.set(CultAPI.INSTANCE, manager);
    }

    @Override
    public void close() throws Exception {
        network.set(CultAPI.INSTANCE, originalNetwork);
        loader.set(CultAPI.INSTANCE, originalLoader);
        dataStore.set(CultAPI.INSTANCE, originalStore);
        config.set(CultAPI.INSTANCE, originalConfig);
    }
}
