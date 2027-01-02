package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.utils.latency.CompensatedWorld;

public class PacketEntityCamel extends PacketEntityHorse {

    public boolean dashing = false;
    public int dashCooldown;
    private final DashClock dashClock;
    public boolean lastPredictedInLiquid;
    // Camel LAST_POSE_CHANGE_TICK: negative while sitting; its magnitude is the game time of the last pose change.
    public long lastPoseChangeTick;
    // Entity#firstTick: true until the camel's first client tick.
    private boolean firstTick = true;

    public PacketEntityCamel(CultPlayer player, int entityId, int type, double x, double y, double z, float xRot) {
        super(player, entityId, type, x, y, z, xRot);
        dashClock = new DashClock(player);
        applyCamelAttributeDefaults();
    }

    private void applyCamelAttributeDefaults() {
        // Vanilla camel attribute defaults.
        this.jumpStrength = 0.42F;
        this.movementSpeedAttribute = 0.09f;
        this.stepHeightAttribute = 1.5D;
    }

    /** Camel#isTamed, which CamelHusk inherits: a camel never carries FLAG_TAME and is always tamed. */
    @Override
    public boolean isTamed() {
        return true;
    }

    /** {@code rejected}: the timer rejects the tick's end. */
    public void tickDashCooldown(boolean rejected) {
        if (dashing && dashCooldown < 50 && (onGround || lastPredictedInLiquid || getRiding() != null)) {
            dashing = false;
            // Camel#setDashing changes the DASH entry, and Camel#onSyncedDataUpdated sets a spent cooldown to 55.
            if (dashCooldown == 0) startDashCooldown();
        }
        if (dashCooldown > 0 && (!rejected || dashClock.hasTimeForTick())) {
            dashCooldown--;
            dashClock.count();
        }
        firstTick = false;
    }

    private void startDashCooldown() {
        dashCooldown = 55;
        dashClock.start();
    }

    /** Camel#executeRidersJump starts the dash. */
    @Override
    public void takeRidingJump() {
        super.takeRidingJump();
        startDashCooldown();
        dashing = true;
    }

    /**
     * Camel#onPlayerJump: a saddled camel takes the riding jump only on the ground with no dash cooldown left. The
     * rider's LocalPlayer#aiStep releases it after Camel#tick, so read this after the camel's move and
     * tickDashCooldown.
     */
    public boolean takesRidingJump(boolean onGround) {
        return hasSaddle && dashCooldown <= 0 && onGround;
    }

    public boolean isCamelSitting() {
        return lastPoseChangeTick < 0L;
    }

    /** Camel#getPoseTime at the client game time {@code gameTime}. */
    public long poseTime(long gameTime) {
        return gameTime - Math.abs(lastPoseChangeTick);
    }

    /** Camel#isInPoseTransition at the client game time {@code gameTime}. */
    public boolean isInPoseTransition(long gameTime) {
        return poseTime(gameTime) < (isCamelSitting() ? 40 : 52);
    }

    /** Camel#refuseToMove at the client game time {@code gameTime}. */
    public boolean refuseToMove(long gameTime) {
        return isCamelSitting() || isInPoseTransition(gameTime);
    }

    /** Camel#refuseToMove at the client game time, which a set_time on its way leaves open. */
    public DesyncStatus refusesToMove(CompensatedWorld world) {
        boolean refuses = refuseToMove(world.latestClientGameTime());
        return refuses == refuseToMove(world.earliestClientGameTime())
                ? DesyncStatus.fromBoolean(refuses)
                : DesyncStatus.UNKNOWN;
    }

    /** Camel#tickRidden: a controller with positive zza stands a fully seated camel up at {@code gameTime}. */
    public void tickRidden(boolean forward, long gameTime) {
        if (forward && isCamelSitting() && !isInPoseTransition(gameTime)) {
            actionPose = EntityPose.STANDING;
            lastPoseChangeTick = gameTime;
        }
    }

    /** Camel#standUpInstantly, which Camel#tick runs on the client for a sitting camel in water. */
    public void standUpInstantly(long gameTime) {
        actionPose = EntityPose.STANDING;
        lastPoseChangeTick = Math.max(0L, gameTime - 52L - 1L);
    }

    /** Camel#onSyncedDataUpdated: every DASH entry after the first tick sets a spent dash cooldown to 55. */
    public void setDashingFromMetadata(boolean dashing) {
        if (!firstTick && dashCooldown == 0) startDashCooldown();
        this.dashing = dashing;
    }
}
