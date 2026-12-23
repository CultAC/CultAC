package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import org.jetbrains.annotations.Nullable;

/**
 * The 1.21.11 and 26.2 InterpolationHandler of a remote player that rides a vehicle. ClientLevel#tickPassenger runs its
 * Entity#rideTick, whose RemotePlayer#aiStep takes InterpolationHandler#interpolate before LivingEntity#pushEntities,
 * and only then does Entity#positionRider reseat it. ClientPacketListener#handleMoveEntity turns a
 * ClientboundMoveEntityPacket.Rot, all a ServerEntity sends for a passenger, into
 * InterpolationHandler#interpolateTo(InterpolationHandler#position, yRot, xRot): a running handler keeps its target and
 * takes the rider's seat as its previous position, so the target stays put while the vehicle carries the seat on, and
 * the rider pushes from a lerp between its seat and that target. A server that seats players on a vehicle only its
 * clients know moves them with position packets, whose positions become the target.
 */
public final class UntrackedRiderInterpolation {
    // InterpolationHandler.DEFAULT_INTERPOLATION_STEPS, the length LivingEntity gives its handler.
    private static final int STEPS = 3;
    // A lerp between two points rounds at most a few ulps outside their hull.
    private static final double HULL_EPSILON = 1.0E-7D;
    private static final double MAX_INTERPOLATED_SYNC_SQR = 4096.0D;

    // Entity#position when the next ride tick begins: the last seat, or where the rider stood when it mounted.
    private double positionX;
    private double positionY;
    private double positionZ;
    private boolean positionKnown;
    // InterpolationData#position, and InterpolationHandler#previousTickPosition while hasPrevious.
    private double targetX;
    private double targetY;
    private double targetZ;
    private double previousX;
    private double previousY;
    private double previousZ;
    private boolean hasPrevious;
    // Whether the target and the previous position are known.
    private boolean targetKnown;
    private int steps;
    private float yRot;
    private float xRot;
    // InterpolationHandler#interpolate's target after its collision-checked shift, written by shiftTarget.
    private double shiftedX;
    private double shiftedY;
    private double shiftedZ;
    private final SimpleCollisionBox scratch = new SimpleCollisionBox();

    // Whether ClientLevel ticks the root of the vehicle chain in this client tick.
    private boolean rideTicks = true;

    /**
     * The handler of a rider mounting from where it stands, at {@code position}, or at an unknown place when null. A
     * running handler keeps its target, steps and rotation, and {@code previous}, where its last step left the rider:
     * the next InterpolationHandler#interpolate measures from there.
     */
    public UntrackedRiderInterpolation(
            @Nullable Vec3 position,
            @Nullable Vec3 previous,
            @Nullable Vec3 target,
            int steps,
            float yRot,
            float xRot) {
        this.steps = target == null ? 0 : steps;
        this.yRot = yRot;
        this.xRot = xRot;
        setPosition(position);
        hasPrevious = positionKnown;
        previousX = previous == null ? positionX : previous.x;
        previousY = previous == null ? positionY : previous.y;
        previousZ = previous == null ? positionZ : previous.z;
        if (target != null) {
            targetX = target.x;
            targetY = target.y;
            targetZ = target.z;
        }
        targetKnown = positionKnown && target != null;
    }

    /** InterpolationHandler#interpolateTo from a ClientboundMoveEntityPacket.Rot. */
    public void onRotation(float yaw, float pitch) {
        boolean running = steps > 0;
        if (running && Float.compare(yRot, yaw) == 0 && Float.compare(xRot, pitch) == 0) return;
        if (!running) {
            // InterpolationHandler#position falls back to the entity's own position.
            targetX = positionX;
            targetY = positionY;
            targetZ = positionZ;
            targetKnown = positionKnown;
        } else {
            targetKnown &= positionKnown;
        }
        steps = STEPS;
        yRot = yaw;
        xRot = pitch;
        previousX = positionX;
        previousY = positionY;
        previousZ = positionZ;
        hasPrevious = true;
    }

    /**
     * InterpolationHandler#interpolateTo from a ClientboundMoveEntityPacket.Pos or PosRot; a Pos keeps the handler's
     * rotation.
     */
    public void onPosition(double x, double y, double z, boolean hasRotation, float yaw, float pitch) {
        if (!hasRotation) {
            yaw = yRot;
            pitch = xRot;
        }
        if (steps > 0
                && targetKnown
                && Float.compare(yRot, yaw) == 0
                && Float.compare(xRot, pitch) == 0
                && targetX == x
                && targetY == y
                && targetZ == z) return;
        steps = STEPS;
        yRot = yaw;
        xRot = pitch;
        targetX = x;
        targetY = y;
        targetZ = z;
        targetKnown = positionKnown;
        previousX = positionX;
        previousY = positionY;
        previousZ = positionZ;
        hasPrevious = true;
    }

    /**
     * ClientPacketListener#handleEntityPositionSync: Entity#snapTo, which leaves the handler running, over 64 blocks
     * from the rider, else InterpolationHandler#interpolateTo.
     */
    public void onPositionSync(double x, double y, double z, float yaw, float pitch) {
        double dx = x - positionX;
        double dy = y - positionY;
        double dz = z - positionZ;
        if (!positionKnown || dx * dx + dy * dy + dz * dz > MAX_INTERPOLATED_SYNC_SQR) lose();
        else onPosition(x, y, z, true, yaw, pitch);
    }

    /** Whether the handler lerps the rider before its push in the next ride tick. */
    public boolean running() {
        return steps > 0;
    }

    /** Whether the handler lerps the rider to a known place before its push in the next ride tick. */
    public boolean knowsPushPlace() {
        return steps > 0 && positionKnown && targetKnown;
    }

    /** The lerp steps the handler still takes. */
    public int steps() {
        return steps;
    }

    /** InterpolationHandler#position of a running handler. Call only when {@link #knowsPushPlace} is true. */
    public Vec3 targetPosition() {
        return new Vec3(targetX, targetY, targetZ);
    }

    /**
     * How far the rider stands from InterpolationHandler#previousTickPosition, which the next step shifts the target
     * by. Call only when {@link #knowsPushPlace} is true.
     */
    public Vec3 movedSinceLastStep() {
        if (!hasPrevious) return Vec3.ZERO;
        return new Vec3(positionX - previousX, positionY - previousY, positionZ - previousZ);
    }

    public float yRot() {
        return yRot;
    }

    public float xRot() {
        return xRot;
    }

    /**
     * Whether {@link #pushBox} can lie horizontally within {@code near}: the lerp lies between the position and the
     * target, shifted or not. Allocates nothing and reads no blocks.
     */
    public boolean mayReach(CultPlayer player, PacketEntity rider, SimpleCollisionBox near) {
        if (!knowsPushPlace()) return false;
        double minX = Math.min(positionX, targetX);
        double maxX = Math.max(positionX, targetX);
        double minZ = Math.min(positionZ, targetZ);
        double maxZ = Math.max(positionZ, targetZ);
        if (hasPrevious) {
            double x = targetX + (positionX - previousX);
            double z = targetZ + (positionZ - previousZ);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        double half = BoundingBoxSize.getWidth(player, rider) / 2.0D + HULL_EPSILON;
        return minX - half <= near.maxX
                && maxX + half >= near.minX
                && minZ - half <= near.maxZ
                && maxZ + half >= near.minZ;
    }

    /**
     * The box the rider pushes from in the next ride tick, after InterpolationHandler#interpolate, or null when
     * {@link #knowsPushPlace} is false. Allocates the box; rule far riders out with {@link #mayReach} first.
     */
    @Nullable
    public SimpleCollisionBox pushBox(CultPlayer player, PacketEntity rider) {
        if (!knowsPushPlace()) return null;
        shiftTarget(player, rider);
        double d = 1.0 / steps;
        return GetBoundingBox.getPacketEntityBoundingBox(
                player,
                positionX + d * (shiftedX - positionX),
                positionY + d * (shiftedY - positionY),
                positionZ + d * (shiftedZ - positionZ),
                rider);
    }

    /**
     * The ride tick: InterpolationHandler#interpolate, then Entity#positionRider at {@code seat}, null when unknown.
     */
    public void tick(CultPlayer player, PacketEntity rider, @Nullable Vec3 seat) {
        if (steps <= 0) {
            hasPrevious = false;
        } else {
            if (positionKnown && targetKnown) {
                shiftTarget(player, rider);
                double d = 1.0 / steps;
                targetX = shiftedX;
                targetY = shiftedY;
                targetZ = shiftedZ;
                previousX = positionX + d * (targetX - positionX);
                previousY = positionY + d * (targetY - positionY);
                previousZ = positionZ + d * (targetZ - positionZ);
                hasPrevious = true;
            } else {
                targetKnown = false;
            }
            steps--;
        }
        setPosition(seat);
    }

    /** Before the client tick steps any vehicle: whether it ticks the root of the rider's vehicle chain. */
    public void setRideTicks(boolean rideTicks) {
        this.rideTicks = rideTicks;
    }

    public boolean rideTicks() {
        return rideTicks;
    }

    /** The client may have moved the rider to an unknown place: nothing about the handler is known after it. */
    public void lose() {
        positionKnown = false;
        targetKnown = false;
    }

    private void setPosition(@Nullable Vec3 position) {
        positionKnown = position != null;
        if (position == null) return;
        positionX = position.x;
        positionY = position.y;
        positionZ = position.z;
    }

    // InterpolationHandler#interpolate moves the target with the rider's move since the last step where the rider's
    // box fits there. Level#noCollision tests blocks and the world border at the rider's position, and also entity
    // colliders (boats, shulkers), which this does not test.
    private void shiftTarget(CultPlayer player, PacketEntity rider) {
        shiftedX = targetX;
        shiftedY = targetY;
        shiftedZ = targetZ;
        if (!hasPrevious || (positionX == previousX && positionY == previousY && positionZ == previousZ)) return;
        double x = targetX + (positionX - previousX);
        double y = targetY + (positionY - previousY);
        double z = targetZ + (positionZ - previousZ);
        GetBoundingBox.getPacketEntityBoundingBox(scratch, player, x, y, z, rider);
        if (Collisions.getCollisionBoxes(
                player,
                scratch,
                null,
                true,
                scratch.minY,
                JavaCollisionState.of(player, rider, 0.0D),
                null,
                positionX,
                positionZ)) return;
        shiftedX = x;
        shiftedY = y;
        shiftedZ = z;
    }
}
