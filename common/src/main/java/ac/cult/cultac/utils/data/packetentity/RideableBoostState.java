package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.math.VanillaMath;

/**
 * Client ItemBasedSteering state, advanced on each client tick that runs tickRidden: the local controller's tick
 * produces a vehicle packet, and a remote controller's runs in the mount's own entity tick.
 */
public final class RideableBoostState {
    private boolean boosting;
    private int elapsed;
    private int duration;
    private boolean hasTicked;
    private int lastClientTick;

    /**
     * ItemBasedSteering#onSynced with the synced boost time {@code duration}. Through 26.3 every value starts a boost;
     * from 26.4 ({@code zeroStops}) a zero, which the server writes when its boost ends, stops the one running.
     */
    public void onSynced(int duration, boolean zeroStops) {
        this.duration = duration;
        if (zeroStops && duration <= 0) {
            boosting = false;
            return;
        }
        elapsed = 0;
        boosting = true;
    }

    public void tick(int clientTick) {
        if (hasTicked && lastClientTick == clientTick) return;
        hasTicked = true;
        lastClientTick = clientTick;
        // Vanilla compares the OLD time, then increments even on the expiry tick.
        if (boosting && elapsed++ > duration) boosting = false;
    }

    /** The next client tick advances the boost with the client tick count still at this one's. */
    void onRejectedTickEnd() {
        hasTicked = false;
    }

    public float factor(ClientVersion version) {
        // Pig/Strider#tickRidden has already advanced before getRiddenSpeed.
        return boosting ? 1.0F + 1.15F * VanillaMath.sin(version, (float) elapsed / duration * (float) Math.PI) : 1.0F;
    }
}
