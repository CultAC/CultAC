package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.CheckPermissions;
import ac.cult.cultac.command.CloudCommandService;
import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.manager.init.Initable;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.command.CommandService;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.player.PlatformPlayerFactory;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.lazy.LazyHolder;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.host.SharedPlugin;
import ac.grim.grimac.api.plugin.GrimPlugin;
import io.netty.channel.Channel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

/**
 * The platform of a server that runs the game's own server classes (Fabric, Sponge): everything but permissions,
 * plugin presence and host-specific start-up work, which subclasses supply.
 */
public abstract class VanillaLoader implements PlatformLoader {
    private final GrimPlugin plugin;
    private final VanillaPermissions permissions;
    private final VanillaSenderFactory senders;
    private final VanillaPlayerFactory players;
    private final VanillaPlatformServer platformServer;
    private final VanillaCommands commandArguments;
    private volatile VanillaScheduler scheduler;
    private final LazyHolder<CommandService> commandService = LazyHolder.simple(this::createCommandService);
    private VanillaInjector injector;

    protected VanillaLoader(HostContext host, MinecraftServer server, VanillaPermissions.Lookup lookup) {
        VanillaServer.set(server);
        plugin = SharedPlugin.create(host.directory(), host.logger(), host.build());
        permissions = new VanillaPermissions(lookup);
        senders = new VanillaSenderFactory(permissions);
        players = new VanillaPlayerFactory(permissions);
        platformServer = new VanillaPlatformServer(senders);
        commandArguments = new VanillaCommands(senders);
    }

    @Override
    public boolean failOnInitializationError() {
        return true;
    }

    public void load() {
        injector = VanillaProtocolTransport.initialize(CultAPI.INSTANCE.getNetworkManager());
        CultAPI.INSTANCE.load(this, initables().toArray(Initable[]::new));
    }

    /** Start-up work in Paper's order; a subclass appends its own. */
    protected List<Initable> initables() {
        var list = new ArrayList<Initable>();
        list.add(new VanillaTickEnd());
        list.add(new VanillaGeyserBridgeInit());
        list.add(new VanillaCompanionBridge());
        list.add((StartableInitable) () -> NetworkModule.platform(new VanillaNetwork(senders)));
        list.add((StartableInitable) this::registerCheckPermissions);
        return list;
    }

    private void registerCheckPermissions() {
        CheckPermissions.register(permissions);
        // A generation swapped in while players are online refreshes their exemptions.
        for (CultPlayer online : CultAPI.INSTANCE.getPlayerDataManager().getEntries()) {
            try {
                online.runSafely(online::updatePermissions);
            } catch (RejectedExecutionException closing) {
                // A connection whose owner is shutting down has no session left to exempt.
            }
        }
    }

    public void start() {
        CultAPI.INSTANCE.start();
    }

    public void stop() {
        try {
            if (CultAPI.INSTANCE.isInitialized()) CultAPI.INSTANCE.stop();
            else CultAPI.INSTANCE.getNetworkManager().stop().toCompletableFuture().join();
        } finally {
            var created = scheduler;
            if (created != null) created.close();
        }
    }

    public void attach(Channel channel) {
        injector.inject(channel);
    }

    public CompletionStage<Void> disconnect(Channel channel) {
        return injector.disconnect(channel);
    }

    /** A native command sender as CultAC's sender: a command source, or a player who runs as their own source. */
    public Sender sender(Object source) {
        if (source instanceof CommandSourceStack stack) return senders.wrap(stack);
        if (source instanceof ServerPlayer player) return senders.player(player);
        return senders.console();
    }

    @Override
    public synchronized PlatformScheduler getScheduler() {
        if (scheduler == null) scheduler = new VanillaScheduler();
        return scheduler;
    }

    @Override
    public PlatformPlayerFactory getPlatformPlayerFactory() {
        return players;
    }

    @Override
    public CommandService getCommandService() {
        return commandService.get();
    }

    @Override
    public SenderFactory<CommandSourceStack> getSenderFactory() {
        return senders;
    }

    @Override
    public GrimPlugin getPlugin() {
        return plugin;
    }

    @Override
    public PlatformServer getPlatformServer() {
        return platformServer;
    }

    @Override
    public void registerAPIService() {
        // The bootstrap registers the stable GrimAPI provider exactly once.
    }

    @Override
    public @NotNull MessagePlaceHolderManager getMessagePlaceHolderManager() {
        return (player, string) -> string;
    }

    @Override
    public VanillaPermissions getPermissionManager() {
        return permissions;
    }

    private CommandService createCommandService() {
        if (RuntimeEnvironment.host() == null) throw new IllegalStateException("Vanilla hosts run hosted generations");
        return new CloudCommandService(IsolatedCommandManager::new, commandArguments);
    }
}
