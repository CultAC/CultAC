package ac.cult.cultac.events.packets;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;

public class PacketChangeGameState extends CultProcessor implements CheckListener {
    public PacketChangeGameState(CultPlayer playerData) {
        super(playerData);
    }

    @CultPacketHandler
    public void onGameEvent(
            PacketSendEvent<ClientboundGameEvent> event, CultPlayer player, ClientboundGameEvent packet) {
        if (packet.event() == GameEventType.WIN_GAME) player.blockActionReconciler.wonGameSent();
        boolean setsScreen = packet.event() == GameEventType.WIN_GAME
                || packet.event() == GameEventType.DEMO_EVENT && packet.param() == 0;
        if (setsScreen) {
            player.openWindow.onServerScreen();
            // ClientPacketListener#handleGameEvent replaces the container with the credits or demo intro.
            // AbstractContainerScreen#removed sends no container_close, and dismissing either returns to play.
            if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
                player.openWindow.onServerWindow(event, 0, null);
            }
        }
        if (packet.event() == GameEventType.LEVEL_CHUNKS_LOAD_START)
            player.runAtTrailingProof(event, player::levelChunksLoadStarted);
        if (packet.event() != GameEventType.CHANGE_GAME_MODE) {
            return;
        }

        GameMode next = switch ((int) packet.param()) {
            case 1 -> GameMode.CREATIVE;
            case 2 -> GameMode.ADVENTURE;
            case 3 -> GameMode.SPECTATOR;
            default -> GameMode.SURVIVAL;
        };
        GameMode sentBefore = player.serverGamemode;
        player.serverGamemode = next;
        PlayerObserver observer = player.observer;
        if (observer != null) observer.gameModeSent(next);
        // MultiPlayerGameMode#setLocalMode -> GameType#updatePlayerAbilities. An explicit
        // abilities packet can subsequently overwrite instabuild independently of game mode.
        boolean instabuild = next == GameMode.CREATIVE;
        boolean invulnerable = next == GameMode.CREATIVE || next == GameMode.SPECTATOR;

        player.sendTransaction();
        int preceding = player.lastTransactionSent.get();
        // Leaving spectator revokes unsimulated movement at this ping.
        if (sentBefore == GameMode.SPECTATOR && next != GameMode.SPECTATOR)
            PacketPlayerAbilities.limitRevocation(player, preceding);
        Runnable mode = () -> {
            GameMode previous = player.gamemode;
            player.gamemode = next;
            applyGameModeAbilities(player, next, false);
            player.compensatedEntities.getSelf().onGameModeChange(player.gamemode == GameMode.CREATIVE);

            if (previous == GameMode.SPECTATOR && player.gamemode != GameMode.SPECTATOR) {
                CultAPI.INSTANCE.getSpectateManager().handlePlayerStopSpectating(player.playerUUID);
            }
        };
        Runnable handled = () -> player.abilitiesHandled(instabuild, invulnerable);
        // ClientPacketListener#handleGameEvent applies the mode and its abilities together, and LocalPlayer#aiStep
        // reads them from the next tick: a proof in the packet's bundle applies them exactly.
        if (!player.runAtTrailingProof(
                event,
                () -> {
                    mode.run();
                    handled.run();
                },
                handled)) {
            // Unbundled, the mode follows the ping ahead of the packet.
            player.latencyUtils.addRealTimeTask(preceding, mode);
            player.latencyUtils.addRealTimeTask(preceding, () -> player.abilitiesSent(instabuild, invulnerable));
        }
    }

    /**
     * GameType#updatePlayerAbilities, which MultiPlayerGameMode#setLocalMode runs on the local player. Creative keeps
     * the flying state, which a new LocalPlayer starts without.
     */
    public static void applyGameModeAbilities(CultPlayer player, GameMode mode, boolean newLocalPlayer) {
        if (mode == GameMode.SPECTATOR) player.isFlying = true;
        else if (mode != GameMode.CREATIVE || newLocalPlayer) player.isFlying = false;
        player.canFly = mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR;
    }
}
