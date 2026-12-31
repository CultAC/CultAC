package ac.cult.cultac.checks.impl.elytra;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;

@CheckData(name = "ElytraF", stableKey = "cult.elytra.grounded", description = "Started gliding while on ground")
public class ElytraF extends Check implements PostPredictionListener {
    private boolean setback;

    public ElytraF(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        setback = false;
    }

    @CultPacketHandler
    public void onPlayerCommand(
            PacketReceiveEvent<ServerboundPlayerCommand> event, CultPlayer player, ServerboundPlayerCommand packet) {
        if (packet.action() == PlayerCommandAction.START_FLYING_WITH_ELYTRA
                // LivingEntity#canGlide reads current ground state; a later piston move can clear
                // the ground bit that a pre-26.3 client's preceding position packet reported.
                && player.checkManager.getSimulationProcessor().glideStartOnGround()
                // TridentItem#releaseUsing's grounded lift in Minecraft#handleKeybinds leaves onGround false.
                && !RiptideUtil.releasedOnTheGround(player)
                && flag()) {
            setback = true;
            if (shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
                player.resyncPose();
            }
        }
    }

    @Override
    public void onPredictionComplete(PredictionComplete predictionComplete) {
        if (setback) {
            setback = false;
            setbackIfAboveSetbackVL();
        }
    }
}
