package ac.cult.cultac.manager.init.start;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.dialog.DialogClickListener;
import ac.cult.cultac.events.packets.PacketModelRegistryNames;
import ac.cult.cultac.events.packets.PacketPluginMessage;
import ac.cult.cultac.events.packets.PacketServerPlayerRotation;
import ac.cult.cultac.events.packets.PacketServerRegistries;
import ac.cult.cultac.events.packets.PlayerLoginHooks;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.LobbyListener;
import ac.cult.cultac.events.packets.listeners.PacketBlockAction;
import ac.cult.cultac.events.packets.listeners.PacketConfigurationListener;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.events.packets.listeners.PacketPlayerCooldown;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketPlayerSteer;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.events.packets.listeners.PacketServerChannels;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.listeners.PlayerInfoListener;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.CultNetworkManager;
import ac.cult.cultac.network.PacketRouteBuilder;
import ac.cult.cultac.network.PacketRouteBuilder.Scope;
import ac.cult.cultac.network.UpstreamInspection;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.platform.api.Platform;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.utils.anticheat.LogUtil;

public class PacketManager implements StartableInitable {

    @Override
    public void start() {
        LogUtil.info("Registering packets...");

        CultNetworkManager networkManager = CultAPI.INSTANCE.getNetworkManager();

        networkManager.lifecycleHooks(new PlayerLoginHooks());

        networkManager.dispatcher().registerOwn(PacketManager::registerListeners);
        if (CultAPI.INSTANCE.getPlatform() == Platform.VELOCITY) {
            networkManager.dispatcher().registerOwn(PacketServerChannels::register);
        }
    }

    /** Every packet listener, in the order a priority shares between them. */
    public static void registerListeners(PacketRouteBuilder registrar) {
        registrar.scope(Scope.CHECKED);
        CheckManagerListener checkManagerListener = new CheckManagerListener();
        checkManagerListener.registerForwardingEarlyReceivePackets(registrar, PacketListenerPriority.LOW);

        PacketConfigurationListener configurationListener = new PacketConfigurationListener();
        registrar.registerReceiveListener(PacketListenerPriority.NORMAL, configurationListener);

        registrar.scope(Scope.EVERYWHERE);
        PacketPingListener pingListener = new PacketPingListener();
        registrar.registerListener(PacketListenerPriority.LOWEST, pingListener);
        registrar.receiveConnection(
                ServerboundPackets.PONG, PacketListenerPriority.LOWEST, pingListener::onRetiredPong);

        registrar.registerReceiveListener(PacketListenerPriority.NORMAL, new DialogClickListener());
        registrar.receiveConnection(
                ServerboundPackets.CUSTOM_CLICK_ACTION,
                PacketListenerPriority.NORMAL,
                DialogClickListener::onUncheckedClick);
        registrar.scope(Scope.CHECKED);

        PacketPlayerWindow windowListener = new PacketPlayerWindow();
        registrar.registerListener(PacketListenerPriority.LOW, windowListener);

        PacketPlayerDigging diggingListener = new PacketPlayerDigging();
        registrar.registerReceiveListener(PacketListenerPriority.LOW, diggingListener);

        PacketPlayerAttack attackListener = new PacketPlayerAttack();
        registrar.registerReceiveListener(PacketListenerPriority.LOW, attackListener);

        PacketEntityAction entityActionListener = new PacketEntityAction();
        registrar.registerReceiveListener(PacketListenerPriority.LOW, entityActionListener);

        PacketServerTeleport teleportListener = new PacketServerTeleport();
        registrar.registerListener(PacketListenerPriority.LOW, teleportListener);

        registrar.registerReceiveListener(PacketListenerPriority.LOW, checkManagerListener);
        checkManagerListener.registerForwardingSendPackets(registrar, PacketListenerPriority.LOW);

        PacketPlayerSteer steerListener = new PacketPlayerSteer();
        registrar.registerReceiveListener(PacketListenerPriority.LOW, steerListener);
        // Without a tick end the backend protocol has no packet that always follows the tick's input.
        if (registrar.scanner().supports(ServerboundPackets.CLIENT_TICK_END)) {
            registrar.earlyReceive(
                    ServerboundPackets.PLAYER_INPUT,
                    PacketListenerPriority.LOWEST,
                    steerListener::onPlayerInputArrival);
        }

        PacketBlockAction blockActionListener = new PacketBlockAction();
        registrar.registerSendListener(PacketListenerPriority.HIGH, blockActionListener);

        PacketSelfMetadataListener selfMetadataListener = new PacketSelfMetadataListener();
        registrar.registerSendListener(PacketListenerPriority.HIGH, selfMetadataListener);

        PacketPlayerCooldown cooldownListener = new PacketPlayerCooldown();
        registrar.registerSendListener(PacketListenerPriority.HIGH, cooldownListener);

        PacketPlayerRespawn respawnListener = new PacketPlayerRespawn();
        registrar.registerSendListener(PacketListenerPriority.HIGH, respawnListener);

        PacketWorldReaderTwentySix worldReader = new PacketWorldReaderTwentySix();
        registrar.registerSendListener(PacketListenerPriority.HIGH, worldReader);

        registrar.scope(Scope.EVERYWHERE);
        PlayerInfoListener playerInfoListener = new PlayerInfoListener();
        // HIGHEST keeps this listener last, so compensation observes the real packet before spectate
        // visibility rewrites it.
        registrar.registerSendListener(PacketListenerPriority.HIGHEST, playerInfoListener);

        // Proxy details may arrive before a CultPlayer exists.
        registrar.receiveConnection(
                ServerboundPackets.CUSTOM_PAYLOAD,
                PacketListenerPriority.NORMAL,
                new PacketPluginMessage()::handle);
        // A Geyser extension in front marks the Bedrock sessions it inspects, also through a proxy.
        registrar.receiveConnection(
                ServerboundPackets.CUSTOM_PAYLOAD, PacketListenerPriority.LOWEST, UpstreamInspection::received);
        registrar.scope(Scope.CHECKED);
        registrar.registerSendListener(PacketListenerPriority.LOW, new PacketServerPlayerRotation());
        registrar.registerSendListener(PacketListenerPriority.NORMAL, new PacketServerRegistries());
        registrar.registerSendListener(PacketListenerPriority.LOWEST, new PacketModelRegistryNames());

        registrar.scope(Scope.LOBBY);
        registrar.registerListener(PacketListenerPriority.NORMAL, new LobbyListener());
        registrar.scope(Scope.EVERYWHERE);
        // A client older than 1.20.2 changes servers without a reconfiguration.
        registrar.send(
                ClientboundPackets.LOGIN,
                PacketListenerPriority.MONITOR,
                (event, player, packet) ->
                        event.getUser().getCultConnection().lobby().leave());
    }
}
