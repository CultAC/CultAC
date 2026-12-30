package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.jetbrains.annotations.Nullable;

/**
 * The SteppedInterpolationHandler of a living rider from 26.3. ClientLevel#tickPassenger runs Entity#commonTick, whose
 * AbstractInterpolationHandler#interpolate moves the rider along its queued steps, before Entity#rideTick, whose
 * LivingEntity#aiStep pushes and which seats the rider last. An idle handler starts from the seat. The move the seat
 * made since the last step shifts the queued steps where the rider's box fits at their end.
 */
public final class SteppedRiderInterpolation extends RiderInterpolation {
    private static final double MAX_INTERPOLATED_SYNC_SQR = 4096.0D;
    // AbstractInterpolationHandler#adjustInterpolationTargetFromDeltas compares lengthSqr with this float.
    private static final double MIN_SHIFT_SQR = 1.0E-5F;

    private final ReachInterpolationData handler;
    // Entity#position when the next ride tick begins, or null when unknown.
    private @Nullable Vec3 position;
    // AbstractInterpolationHandler#lastPositionAndRotation while the handler runs.
    private @Nullable Vec3 last;
    // The most ride ticks an unknown handler can still run; its state is known again at 0.
    private int unknownTicks;

    /** The stepped {@code handler} of a rider mounting from {@code position}, null when unknown. */
    public SteppedRiderInterpolation(ReachInterpolationData handler, @Nullable Vec3 position) {
        this.handler = handler.copy();
        this.position = position;
        // A rider that left its last vehicle this tick stands on the seat, off the place the last step left it at.
        this.last =
                this.handler.hasActiveInterpolationTarget() ? this.handler.steppedCurrent().position() : position;
        if (position == null) lose();
    }

    @Override
    public void onMove(@Nullable EntityPositionPath path, boolean hasRotation, float yaw, float pitch) {
        boolean running = handler.hasActiveInterpolationTarget();
        if (position == null && !running) {
            unknownTicks = Math.max(unknownTicks, handler.getTotalInterpolationSteps());
            return;
        }
        if (path == null) {
            path = EntityPositionPath.linear(running ? handler.steppedTarget().position() : position);
        }
        append(
                path,
                hasRotation ? yaw : running ? handler.getTargetYaw() : handler.getCurrentYaw(),
                hasRotation ? pitch : running ? handler.getTargetPitch() : handler.getCurrentPitch());
    }

    @Override
    public void onPositionSync(EntityPositionPath path, float yaw, float pitch) {
        if (position == null || position.distanceToSqr(path.endPosition()) > MAX_INTERPOLATED_SYNC_SQR) lose();
        else append(path, yaw, pitch);
    }

    private void append(EntityPositionPath path, float yaw, float pitch) {
        ReachInterpolationData.Transform target = handler.steppedTarget();
        if (handler.hasActiveInterpolationTarget()
                && target.position().equals(path.endPosition())
                && target.yaw() == yaw
                && target.pitch() == pitch) return;
        if (position == null) {
            handler.appendPath(path, yaw, pitch);
            lose();
            return;
        }
        handler.setPhysicalBeforePathAppend(
                path, yaw, pitch, position, handler.getCurrentYaw(), handler.getCurrentPitch());
        handler.appendPath(path, yaw, pitch);
        last = position;
        if (unknownTicks > 0) lose();
    }

    @Override
    public boolean running() {
        return handler.hasActiveInterpolationTarget() || unknownTicks > 0;
    }

    @Override
    public boolean knowsPushPlace() {
        return unknownTicks == 0 && position != null && handler.hasActiveInterpolationTarget();
    }

    @Override
    public boolean mayReach(CultPlayer player, PacketEntity rider, SimpleCollisionBox near) {
        if (!knowsPushPlace()) return false;
        Vec3 next = handler.nextSteppedTransform().position();
        Vec3 shift = seatMove();
        double half = BoundingBoxSize.getWidth(player, rider) / 2.0D;
        return touches(near, next.x, next.z, half)
                || shift != null && touches(near, next.x + shift.x, next.z + shift.z, half);
    }

    private static boolean touches(SimpleCollisionBox near, double x, double z, double half) {
        return x - half <= near.maxX && x + half >= near.minX && z - half <= near.maxZ && z + half >= near.minZ;
    }

    @Override
    @Nullable
    public SimpleCollisionBox pushBox(CultPlayer player, PacketEntity rider) {
        if (!knowsPushPlace()) return null;
        ReachInterpolationData stepped = handler;
        Vec3 shift = seatMove();
        if (shift != null) {
            stepped = handler.copy();
            stepped.shiftTargetIfCollisionFree(player, shift);
        }
        Vec3 next = stepped.nextSteppedTransform().position();
        return GetBoundingBox.getPacketEntityBoundingBox(player, next.x, next.y, next.z, rider);
    }

    @Override
    public void tick(CultPlayer player, PacketEntity rider, @Nullable Vec3 seat) {
        if (unknownTicks > 0) {
            if (handler.hasActiveInterpolationTarget()) handler.tickMovement(true, true);
            if (--unknownTicks == 0) clearQueue();
        } else if (handler.hasActiveInterpolationTarget()) {
            if (position == null) {
                lose();
            } else {
                Vec3 shift = seatMove();
                if (shift != null) handler.shiftTargetIfCollisionFree(player, shift);
                last = handler.nextSteppedTransform().position();
                handler.tickMovement(true, true);
            }
        }
        position = seat;
    }

    @Override
    public void leave(CultPlayer player, PacketEntity rider, SimpleCollisionBox seat) {
        rider.keepInterpolating(seat, handler.copy());
    }

    @Override
    public void lose() {
        unknownTicks = Math.max(unknownTicks, handler.remainingSteppedTicks());
        if (unknownTicks == 0) clearQueue();
    }

    private void clearQueue() {
        while (handler.hasActiveInterpolationTarget()) handler.tickMovement(true, true);
    }

    @Nullable
    private Vec3 seatMove() {
        Vec3 move = position.subtract(last);
        return move.lengthSqr() > MIN_SHIFT_SQR ? move : null;
    }
}
