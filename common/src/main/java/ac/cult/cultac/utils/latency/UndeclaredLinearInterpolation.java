package ac.cult.cultac.utils.latency;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;

/**
 * Whether a 26.3 or later Java client that declared no linear interpolation may still run one. Some mods give living entities
 * LinearInterpolationHandler on every server and tell none. From the client's first attack on a player, remote players
 * are followed both ways; two attacks that hit only where the stepped handler shows their target prove that handler for
 * the rest of the connection.
 */
public final class UndeclaredLinearInterpolation {
    private static final int STEPPED_PROOF = 2;

    private boolean attacked;
    private int steppedOnlyHits;

    public void onPlayerAttacked() {
        attacked = true;
    }

    public void onSteppedOnlyHit() {
        steppedOnlyHits++;
    }

    /** Whether remote players are to be followed as LinearInterpolationHandler would move them too. */
    public boolean mayRun(CultPlayer player) {
        return attacked
                && steppedOnlyHits < STEPPED_PROOF
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
    }
}
