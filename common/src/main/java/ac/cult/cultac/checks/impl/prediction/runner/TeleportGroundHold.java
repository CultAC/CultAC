package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.TeleportData;

/**
 * A client that holds its level on terrain it already has after a teleport.
 *
 * <p>After accepting a teleport, a client can stand at the destination on terrain it kept from an earlier visit while
 * the destination column is still on its way. Until the column's proof transaction is answered the engine's world
 * holds air there, where LivingEntity#travel falls. A ground claim that keeps the player's level while the player's
 * column is not in the world is accepted as standing on that terrain: it raises no ground or vertical flag, and the
 * server still receives onGround=false, as for any ground claim the engine finds no floor for. Horizontal movement is
 * judged as on any other tick.
 *
 * <p>On the first tick after a teleport whose packets leave the client's onGround alone, a client can make the zero
 * move the engine predicts while keeping the onGround it held before the teleport. When that ground claim is the
 * tick's only flag, it is accepted the same way. A correction's bundle sets the client's onGround itself, so the first
 * tick after one is judged as any other.
 *
 * <p>The window opens when a teleport is accepted and closes at the first move that changes the level, at the first
 * move after the column is in the world, or after {@link #MAX_TICKS} client ticks.
 */
public final class TeleportGroundHold {
    public static final int MAX_TICKS = 5;

    private final CultPlayer player;
    private int ticksLeft;
    private boolean acceptTick;
    private boolean groundFromBefore;

    TeleportGroundHold(CultPlayer player) {
        this.player = player;
    }

    void teleportAccepted(TeleportData teleport) {
        this.ticksLeft = MAX_TICKS;
        this.acceptTick = true;
        this.groundFromBefore = teleport.getSentOnGround() == null;
    }

    void reset() {
        this.ticksLeft = 0;
        this.acceptTick = false;
    }

    /**
     * Judges one client tick's result. When the tick holds the level on ground, drops the flags of the missing floor,
     * asks for onGround=false to reach the server and marks it held.
     */
    boolean apply(PredictionResult result) {
        if (this.ticksLeft <= 0) return false;
        boolean earlierGround = this.acceptTick && this.groundFromBefore;
        this.acceptTick = false;
        this.ticksLeft--;
        boolean columnInFlight = this.player.getSetbackTeleportUtil().insideUnloadedChunk();
        if (!columnInFlight && !earlierGround || !keepsLevel(result)) {
            this.reset();
            return false;
        }
        if (!claimsGroundOnly(result, columnInFlight)) return false;
        result.removeFlags(NoFallPseudo.class);
        if (columnInFlight) result.removeFlags(VerticalOffset.class);
        result.setDesiredOnGround(false);
        result.setGroundHeld(true);
        return true;
    }

    /** A move that stays at the level it started from, which a client standing on terrain makes. */
    private static boolean keepsLevel(PredictionResult result) {
        return result != null
                && !result.isExempt()
                && !result.isTeleport()
                && result.getSimulationContext() != null
                && result.getSimulationContext().getVehicle() == null
                && result.getTarget().y == 0.0D;
    }

    /**
     * A ground claim whose only flags are the missing floor's: the ground claim, and while the column is in flight the
     * fall the engine predicts in its place.
     */
    private static boolean claimsGroundOnly(PredictionResult result, boolean columnInFlight) {
        if (!result.getSimulationContext().isOnGround()) return false;
        boolean floorFlag = false;
        for (PredictionResult.Flag flag : result.getFlags()) {
            boolean fall = columnInFlight && flag.getCheck() instanceof VerticalOffset;
            if (!(flag.getCheck() instanceof NoFallPseudo) && !fall) return false;
            floorFlag = true;
        }
        return floorFlag;
    }
}
