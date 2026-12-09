package ac.cult.cultac.checks.impl.elytra;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;

@CheckData(
        name = "ElytraA",
        stableKey = "cult.elytra.already_gliding",
        description = "Started gliding while already gliding")
public class ElytraA extends Check implements PostPredictionListener {
    private boolean setback;

    public ElytraA(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        setback = false;
    }

    public void onStartGliding(PacketReceiveEvent event) {
        if (player.isGliding && flag()) {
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
            setbackIfAboveSetbackVL();
            setback = false;
        }
    }
}
