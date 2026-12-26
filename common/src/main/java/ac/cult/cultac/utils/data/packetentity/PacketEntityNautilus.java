package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;

/** Client-visible state used by AbstractNautilus#travelRidden. */
public final class PacketEntityNautilus extends PacketEntityTrackXRot {
    public boolean hasSaddle;
    public boolean isTame;
    public boolean dashing;
    public int dashCooldown;
    private final DashClock dashClock;
    public double movementSpeedAttribute = 1.0D;
    public double pendingJumpScale;
    public double nextPendingJumpScale;

    public PacketEntityNautilus(CultPlayer player, int entityId, int type, double x, double y, double z, float xRot) {
        super(player, entityId, type, x, y, z, xRot);
        this.stepHeightAttribute = 1.0D;
        dashClock = new DashClock(player);
    }

    /** AbstractNautilus#tickRidden's turn toward the controller. */
    public float getRiddenTickYaw(float controllerYaw) {
        return (clientPhysicalYaw + CultMath.wrapDegrees(controllerYaw - clientPhysicalYaw) * 0.5F) % 360.0F;
    }

    /**
     * The tail of AbstractNautilus#tick, then the rider's release. ClientLevel#tickPassenger runs LocalPlayer#aiStep
     * after the root's whole tick, so AbstractNautilus#onPlayerJump reads the cooldown this tick left: a dash this tick
     * set it to 40 before the rider could release again.
     *
     * <p>{@code rejected}: the timer rejects the tick's end.
     */
    public void tickClientState(boolean rejected) {
        if (dashing && dashCooldown < 35) {
            dashing = false;
        }
        if (dashCooldown > 0 && (!rejected || dashClock.hasTimeForTick())) {
            dashCooldown--;
            dashClock.count();
        }
        if (nextPendingJumpScale > 0.0D) {
            if (hasSaddle && dashCooldown <= 0) pendingJumpScale = nextPendingJumpScale;
            nextPendingJumpScale = 0.0D;
        }
    }

    /** AbstractNautilus#tickRidden takes the pending jump in the rider's next tick, wherever the nautilus is. */
    public void takeRidingJump() {
        if (pendingJumpScale <= 0.0D) return;
        pendingJumpScale = 0.0D;
        startDash();
    }

    /** AbstractNautilus#executeRidersJump. */
    public void startDash() {
        startDashCooldown();
        dashing = true;
    }

    private void startDashCooldown() {
        dashCooldown = 40;
        dashClock.start();
    }

    public void setDashingFromMetadata(boolean dashing) {
        if (this.dashing != dashing && dashCooldown == 0) startDashCooldown();
        this.dashing = dashing;
    }
}
