package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;

/** Client-visible state used by AbstractNautilus#travelRidden. */
public final class PacketEntityNautilus extends PacketEntityTrackXRot {
    public boolean hasSaddle;
    public boolean isTame;
    public boolean dashing;
    public int dashCooldown;
    private final DashClock dashClock;
    /** movementSpeed's value, rounded to a float as AbstractNautilus#getRiddenSpeed reads it. */
    public double movementSpeedAttribute = 1.0D;

    public final ClientMovementSpeed movementSpeed = new ClientMovementSpeed(1.0D);
    // AbstractNautilus#playerJumpPendingScale, a float.
    public float pendingJumpScale;
    public float nextPendingJumpScale;
    // Entity#firstTick: true until the nautilus's first client tick.
    private boolean firstTick = true;

    public PacketEntityNautilus(CultPlayer player, int entityId, int type, double x, double y, double z, float xRot) {
        super(player, entityId, type, x, y, z, xRot);
        dashClock = new DashClock(player);
        this.stepHeightAttribute = 1.0D;
        // ZombieNautilus#createAttributes overrides AbstractNautilus's 1.0 base with (double) 1.1F.
        if (EntityTypeUtil.isType(type, "zombie_nautilus")) {
            movementSpeed.defaultBase(1.1F);
            movementSpeedAttribute = 1.1F;
        }
    }

    @Override
    protected boolean isPushedByFluid() {
        return false;
    }

    @Override
    public ClientMovementSpeed riddenMovementSpeed() {
        return movementSpeed;
    }

    @Override
    public void refreshRiddenMovementSpeed() {
        movementSpeedAttribute = (float) movementSpeed.value();
    }

    /**
     * ClientLevel#tickEntities runs AbstractNautilus#tick, ridden or not, only for a nautilus in a ticking section that
     * a tick freeze does not hold. The traversal skips the mount this client moves; VehiclePredictionRunner ticks it.
     */
    @Override
    public void onMovement(CultPlayer player) {
        super.onMovement(player);
        tickDashCooldown(false);
    }

    /** AbstractNautilus#tick's dash tail, after Entity#baseTick has cleared firstTick. */
    public void tickDashCooldown(boolean rejected) {
        firstTick = false;
        if (dashing && dashCooldown < 35) {
            setDashing(false);
        }
        if (dashCooldown > 0 && (!rejected || dashClock.hasTimeForTick())) {
            dashCooldown--;
            dashClock.count();
        }
    }

    /**
     * A START_RIDING_JUMP the client sent after this nautilus's tick arms its next one. LocalPlayer#aiStep releases the
     * jump in ClientLevel#tickPassenger, after the root's whole tick, so AbstractNautilus#onPlayerJump reads the
     * cooldown tickDashCooldown left this tick.
     */
    public void tickPendingJump() {
        if (nextPendingJumpScale > 0.0F) {
            if (hasSaddle && dashCooldown <= 0) pendingJumpScale = nextPendingJumpScale;
            nextPendingJumpScale = 0.0F;
        }
    }

    /** AbstractNautilus#tickRidden consumes the pending jump before the rider reports this move. */
    public void takeRidingJump() {
        if (pendingJumpScale <= 0.0F) return;
        pendingJumpScale = 0.0F;
        executeRidersJump();
    }

    /** AbstractNautilus#executeRidersJump's cooldown and DASH. */
    public void executeRidersJump() {
        startDashCooldown();
        setDashing(true);
    }

    /** AbstractNautilus#setDashing: SynchedEntityData#set calls onSyncedDataUpdated only when DASH changes. */
    public void setDashing(boolean dashing) {
        if (this.dashing == dashing) return;
        this.dashing = dashing;
        onDashUpdated();
    }

    /** SynchedEntityData#assignValues calls onSyncedDataUpdated for every DASH entry it receives, changed or not. */
    public float getRiddenTickYaw(float controllerYaw) {
        float rootYaw = clientPhysicalYaw;
        return (rootYaw + CultMath.wrapDegrees(controllerYaw - rootYaw) * 0.5F) % 360.0F;
    }

    public void setDashingFromMetadata(boolean dashing) {
        this.dashing = dashing;
        onDashUpdated();
    }

    private void startDashCooldown() {
        dashCooldown = 40;
        dashClock.start();
    }

    /** AbstractNautilus#onSyncedDataUpdated resets a spent cooldown after the first tick. */
    private void onDashUpdated() {
        if (!firstTick && dashCooldown == 0) {
            startDashCooldown();
        }
    }
}
