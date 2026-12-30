// This file was designed and is an original check for GrimACBukkitLoaderPlugin
// Copyright (C) 2021 DefineOutside
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program.  If not, see <http://www.gnu.org/licenses/>.
package ac.cult.cultac.utils.data;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHook;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.RootVehicleInterpolationCollision;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

// You may not copy the check unless you are licensed under GPL
public class ReachInterpolationData {
    public static final double REACH_PACKET_POSITION_UNCERTAINTY = 0.03125D;
    /** A start extent within this of the new size is that size; the size change rounds by less. */
    private static final double SIZE_EPSILON = 1.0E-7D;
    /** Queue length past which the two oldest steps fold into one. */
    static final int MAX_QUEUED_STEPS = 128;

    private SimpleCollisionBox targetLocation;
    // The feet position targetLocation is built from, when it moved only by position offsets since.
    private boolean targetFeetKnown;
    private double targetFeetX, targetFeetY, targetFeetZ;
    // Stepped interpolation state; null for legacy/linear entities.
    private SteppedState stepped;
    private CultPlayer interpolationPlayer;
    private SimpleCollisionBox startingLocation;
    private float currentYaw;
    private float currentPitch;
    private float targetYaw;
    private float targetPitch;
    private int interpolationStepsLowBound = 0;
    private int interpolationStepsHighBound = 0;
    private int interpolationSteps = 1;
    // The exact box an interpolating entity holds at heldStep, answered for that step; others use startingLocation.
    private SimpleCollisionBox heldLocation;
    private int heldStep = -1;
    // Where a Bedrock actor's next lerp step starts from in y; see dueBedrockStoredFeet.
    private DoubleUnaryOperator bedrockStoredFeet;
    private final boolean reachesUsePacketPositionUncertainty;
    // Reach judges a Java snapshot without the margin until a queue fold or an uncertain receipt clears this.
    private boolean positionExact;
    // getPossibleMovementLocationCombined while boundsValid; every write to its inputs clears boundsValid.
    private boolean boundsValid;
    private double boundsMinX, boundsMinY, boundsMinZ, boundsMaxX, boundsMaxY, boundsMaxZ;
    private boolean boundsFullBlock;
    // The entity whose movement bounds memo reads this state's bounds; told on every bounds invalidation.
    private @Nullable PacketEntity boundsOwner;
    private long boundsStamp;

    private boolean settled;
    // The entity that mirrors settled; told on every write that clears it.
    private @Nullable PacketEntity settledOwner;
    private long probeMinX, probeMinY, probeMinZ, probeMaxX, probeMaxY, probeMaxZ;

    private ReachInterpolationData(ReachInterpolationData other) {
        this.targetLocation = other.targetLocation.copy();
        this.targetFeetKnown = other.targetFeetKnown;
        this.targetFeetX = other.targetFeetX;
        this.targetFeetY = other.targetFeetY;
        this.targetFeetZ = other.targetFeetZ;
        this.stepped = other.stepped == null ? null : other.stepped.copy();
        this.interpolationPlayer = other.interpolationPlayer;
        this.startingLocation = other.startingLocation.copy();
        this.currentYaw = other.currentYaw;
        this.currentPitch = other.currentPitch;
        this.targetYaw = other.targetYaw;
        this.targetPitch = other.targetPitch;
        this.interpolationStepsLowBound = other.interpolationStepsLowBound;
        this.interpolationStepsHighBound = other.interpolationStepsHighBound;
        this.interpolationSteps = other.interpolationSteps;
        this.reachesUsePacketPositionUncertainty = other.reachesUsePacketPositionUncertainty;
        this.positionExact = other.positionExact;
        if (other.heldStep >= 0) this.heldLocation = other.heldLocation.copy();
        this.heldStep = other.heldStep;
        this.bedrockStoredFeet = other.bedrockStoredFeet;
    }

    public ReachInterpolationData copy() {
        return new ReachInterpolationData(this);
    }

    public ReachInterpolationData(
            CultPlayer player, SimpleCollisionBox startingLocation, double x, double y, double z, PacketEntity entity) {
        this(
                player,
                startingLocation,
                x,
                y,
                z,
                entity.clientPhysicalYaw,
                entity.clientPhysicalPitch,
                entity.clientPhysicalYaw,
                entity.clientPhysicalPitch,
                entity);
    }

    public ReachInterpolationData(
            CultPlayer player,
            SimpleCollisionBox startingLocation,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch,
            PacketEntity entity) {
        this(startingLocation.copy(), player, x, y, z, currentYaw, currentPitch, targetYaw, targetPitch, entity);
    }

    /** The constructor without its defensive copy: the result owns {@code startingLocation}. */
    public static ReachInterpolationData takingStart(
            CultPlayer player,
            SimpleCollisionBox startingLocation,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch,
            PacketEntity entity) {
        return new ReachInterpolationData(
                startingLocation, player, x, y, z, currentYaw, currentPitch, targetYaw, targetPitch, entity);
    }

    /**
     * This for an entity that stands at its start: a start rebuilt from its box can round to a place beside it, which
     * is no step the client queues.
     */
    public ReachInterpolationData atRest() {
        if (stepped == null) return this;
        cancelSteppedInterpolation();
        stepped.setTarget(0.0D, 0.0D, 0.0D, 0.0F, 0.0F);
        return this;
    }

    private ReachInterpolationData(
            SimpleCollisionBox startingLocation,
            CultPlayer player,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch,
            PacketEntity entity) {
        this.reachesUsePacketPositionUncertainty = true;
        start(
                startingLocation,
                new SimpleCollisionBox(),
                player,
                x,
                y,
                z,
                currentYaw,
                currentPitch,
                targetYaw,
                targetPitch,
                entity);
    }

    /**
     * Reinitializes this dropped snapshot to the state {@link #takingStart} builds from the same arguments, reusing
     * its boxes and copying {@code startingLocation}; false, leaving it untouched, for a finished snapshot.
     */
    public boolean restart(
            CultPlayer player,
            SimpleCollisionBox startingLocation,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch,
            PacketEntity entity) {
        if (!reachesUsePacketPositionUncertainty) return false;
        stepped = null;
        interpolationPlayer = null;
        interpolationStepsLowBound = 0;
        interpolationStepsHighBound = 0;
        interpolationSteps = 1;
        invalidateBounds();
        boundsMinX = boundsMinY = boundsMinZ = boundsMaxX = boundsMaxY = boundsMaxZ = 0.0D;
        boundsFullBlock = false;
        clearSettled();
        probeMinX = probeMinY = probeMinZ = probeMaxX = probeMaxY = probeMaxZ = 0L;
        start(
                this.startingLocation.set(startingLocation),
                targetLocation,
                player,
                x,
                y,
                z,
                currentYaw,
                currentPitch,
                targetYaw,
                targetPitch,
                entity);
        return true;
    }

    private void start(
            SimpleCollisionBox startingLocation,
            SimpleCollisionBox target,
            CultPlayer player,
            double x,
            double y,
            double z,
            float currentYaw,
            float currentPitch,
            float targetYaw,
            float targetPitch,
            PacketEntity entity) {
        this.startingLocation = startingLocation;
        this.heldStep = -1;
        this.targetLocation = GetBoundingBox.getBoundingBoxFromPosAndSize(
                target,
                x,
                y,
                z,
                BoundingBoxSize.getWidth(player, entity),
                BoundingBoxSize.getHeight(player, entity));
        this.targetFeetKnown = true;
        this.targetFeetX = x;
        this.targetFeetY = y;
        this.targetFeetZ = z;
        this.currentYaw = currentYaw;
        this.currentPitch = currentPitch;
        this.targetYaw = targetYaw;
        this.targetPitch = targetPitch;
        this.positionExact = !player.isBedrockMovement();
        this.interpolationSteps = vanillaInterpolationStepsFor(player, entity);

        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            interpolationPlayer = player;
            if (EntityTypeUtil.isLiving(entity.type)
                    && entity.type != EntityTypeIds.SHULKER
                    && !entity.usesLinearInterpolationHandler()) {
                interpolationSteps = EntityTypeUtil.modelType(entity.type).updateInterval();
                boolean weighted = false;
                int weight = 0;
                if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
                    weighted = true;
                    weight = interpolationSteps;
                    // Player#createInterpolationHandler takes 3 steps whatever its type's update interval.
                    if (entity.type == EntityTypeIds.PLAYER) interpolationSteps = 3;
                }
                double startX = (startingLocation.minX + startingLocation.maxX) / 2.0D;
                double startY = startingLocation.minY;
                double startZ = (startingLocation.minZ + startingLocation.maxZ) / 2.0D;
                SteppedState s = new SteppedState(weighted, weight);
                s.setCurrent(startX, startY, startZ, currentYaw, currentPitch);
                s.setLast(startX, startY, startZ, currentYaw, currentPitch);
                s.setTarget(0.0D, 0.0D, 0.0D, 0.0F, 0.0F);
                stepped = s;
                if (Double.compare(startX, x) != 0
                        || Double.compare(startY, y) != 0
                        || Double.compare(startZ, z) != 0
                        || currentYaw != targetYaw
                        || currentPitch != targetPitch) {
                    appendSteppedLinear(x, y, z, targetYaw, targetPitch);
                }
            } else if (entity.type == EntityTypeIds.FISHING_BOBBER) {
                interpolationSteps = 3;
            }
        }
    }

    /** Whether this follows the 26.3 client's InterpolationHandler, which Entity#commonTick runs for every entity. */
    public boolean followsInterpolationHandler() {
        return interpolationPlayer != null;
    }

    public boolean usesSteppedInterpolation() {
        return stepped != null;
    }

    /** Where the last step, or the client's placement before the last path, left a stepped entity. */
    public Transform steppedCurrent() {
        return stepped == null ? null : stepped.currentTransform();
    }

    /** The end of the queued stepped path, with the rotation of the call that queued it. */
    public Transform steppedTarget() {
        return stepped == null ? null : stepped.targetTransform();
    }

    /** Whether reach judges this snapshot without the packet-position margin. */
    public boolean hasExactPosition() {
        return positionExact;
    }

    public void markPositionInexact() {
        positionExact = false;
    }

    public void setPhysicalBeforePathAppend(
            EntityPositionPath path, float targetYaw, float targetPitch, Vec3 position, float yaw, float pitch) {
        clearSettled();
        if (stepped != null && !matchesActiveSteppedTarget(path.endPosition(), targetYaw, targetPitch)) {
            invalidateBounds();
            stepped.setCurrent(position.x, position.y, position.z, yaw, pitch);
            currentYaw = yaw;
            currentPitch = pitch;
        }
    }

    public void appendPath(EntityPositionPath path, float yaw, float pitch) {
        clearSettled();
        if (stepped == null) throw new IllegalStateException("Not a stepped entity");
        appendSteppedPath(path, yaw, pitch);
        invalidateBounds();
        Vec3 endPos = path.endPosition();
        targetLocation.offset(
                endPos.x - (targetLocation.minX + targetLocation.maxX) / 2.0D,
                endPos.y - targetLocation.minY,
                endPos.z - (targetLocation.minZ + targetLocation.maxZ) / 2.0D);
        targetFeetKnown = false;
        targetYaw = yaw;
        targetPitch = pitch;
    }

    private void appendSteppedLinear(double endX, double endY, double endZ, float yaw, float pitch) {
        SteppedState s = stepped;
        if (interpolationSteps == 0) {
            invalidateBounds();
            s.setCurrent(endX, endY, endZ, yaw, pitch);
            s.setTarget(endX, endY, endZ, yaw, pitch);
            cancelSteppedInterpolation();
            return;
        }
        if (matchesActiveSteppedTarget(endX, endY, endZ, yaw, pitch)) return;
        if (!hasActiveInterpolationTarget()) {
            s.copyCurrentToLast();
            s.currentStepTicks = 1.0F;
        }
        addStep(endX, endY, endZ, yaw, pitch, s.weightedSteps ? s.stepWeight : interpolationSteps);
        s.setTarget(endX, endY, endZ, yaw, pitch);
        if (s.weightedSteps) s.remainingTicks = interpolationSteps;
    }

    private void appendSteppedPath(EntityPositionPath path, float yaw, float pitch) {
        SteppedState s = stepped;
        Vec3 endPos = path.endPosition();
        double endX = endPos.x, endY = endPos.y, endZ = endPos.z;
        if (interpolationSteps == 0) {
            invalidateBounds();
            s.setCurrent(endX, endY, endZ, yaw, pitch);
            s.setTarget(endX, endY, endZ, yaw, pitch);
            cancelSteppedInterpolation();
            return;
        }
        if (matchesActiveSteppedTarget(endX, endY, endZ, yaw, pitch)) return;
        if (s.weightedSteps && path.startImmediately()) cancelSteppedInterpolation();
        if (!hasActiveInterpolationTarget()) {
            s.copyCurrentToLast();
            s.currentStepTicks = 1.0F;
        }
        List<EntityPositionPath.Step> pathSteps = path.steps();
        if (pathSteps.isEmpty() || s.targetPositionEquals(endX, endY, endZ)) {
            addStep(endX, endY, endZ, yaw, pitch, s.weightedSteps ? s.stepWeight : interpolationSteps);
        } else {
            int total = 0;
            for (int i = 0, n = pathSteps.size(); i < n; i++) total += pathSteps.get(i).tickOffset();
            int offset = 0;
            boolean sameRot = yaw == s.targetYaw && pitch == s.targetPitch;
            for (int i = 0, n = pathSteps.size(); i < n; i++) {
                EntityPositionPath.Step step = pathSteps.get(i);
                offset += step.tickOffset();
                float a = (float) offset / total;
                Vec3 pos = step.position();
                addStep(
                        pos.x,
                        pos.y,
                        pos.z,
                        sameRot ? yaw : CultMath.rotLerp(a, s.targetYaw, yaw),
                        sameRot ? pitch : CultMath.lerp(a, s.targetPitch, pitch),
                        step.tickOffset());
            }
        }
        s.setTarget(endX, endY, endZ, yaw, pitch);
        if (s.weightedSteps) s.remainingTicks = interpolationSteps;
    }

    private void addStep(double x, double y, double z, float yaw, float pitch, int ticks) {
        SteppedState s = stepped;
        if (s.qSize >= MAX_QUEUED_STEPS) {
            // Folding the two oldest steps keeps the queued ticks, so catch-up speed still matches the client.
            s.foldOldestTwo();
            positionExact = false;
        }
        s.addLast(x, y, z, yaw, pitch, ticks);
        if (s.weightedSteps) s.totalWeight += ticks;
        else s.remainingTicks += ticks;
    }

    private void tickSteppedMovement(float relativeTickSpeed) {
        SteppedState s = stepped;
        if (!hasActiveInterpolationTarget()) {
            cancelSteppedInterpolation();
            return;
        }
        if (s.weightedSteps) {
            tickWeightedSteps(relativeTickSpeed);
            return;
        }
        // Vanilla samples first, consumes completed steps, then advances tick progress.
        sampleSteppedMovementIntoCurrent();
        invalidateBounds();
        float targetSpeed = Math.max(s.remainingTicks / interpolationSteps, 1.0F);
        s.interpolationSpeed = CultMath.lerp(1.0F / interpolationSteps, s.interpolationSpeed, targetSpeed);
        float advance;
        if (relativeTickSpeed * s.interpolationSpeed < s.remainingTicks) {
            advance = relativeTickSpeed * s.interpolationSpeed;
        } else {
            advance = s.remainingTicks;
            s.interpolationSpeed = 1.0F;
        }
        s.currentStepTicks += advance;
        s.remainingTicks -= advance;
    }

    /**
     * SteppedInterpolationHandler#doInterpolate from 26.4: InterpolationData#advance spends this tick's share of the
     * queued weight, moving the handler's own transform along the steps, and Entity#setRot wraps what the entity
     * takes from it.
     */
    private void tickWeightedSteps(float relativeTickSpeed) {
        SteppedState s = stepped;
        float advance = relativeTickSpeed * s.totalWeight / s.remainingTicks;
        s.totalWeight -= advance;
        s.remainingTicks -= relativeTickSpeed;
        boolean stepLeft = false;
        while (s.qSize > 0) {
            int head = s.qHead;
            float weight = s.qticks[head];
            if (advance < weight) {
                float a = advance / weight;
                if (a > 0.0F) {
                    s.lastX = CultMath.lerp(a, s.lastX, s.qx[head]);
                    s.lastY = CultMath.lerp(a, s.lastY, s.qy[head]);
                    s.lastZ = CultMath.lerp(a, s.lastZ, s.qz[head]);
                    s.lastYaw = CultMath.rotLerp(a, s.lastYaw, s.qyaw[head]);
                    s.lastPitch = CultMath.lerp(a, s.lastPitch, s.qpitch[head]);
                }
                s.qticks[head] = weight - advance;
                stepLeft = true;
                break;
            }
            advance -= weight;
            s.lastX = s.qx[head];
            s.lastY = s.qy[head];
            s.lastZ = s.qz[head];
            s.lastYaw = s.qyaw[head];
            s.lastPitch = s.qpitch[head];
            s.removeFirst();
        }
        if (!stepLeft) cancelSteppedInterpolation();
        invalidateBounds();
        s.setCurrent(s.lastX, s.lastY, s.lastZ, s.lastYaw % 360.0F, s.lastPitch % 360.0F);
    }

    /** Samples the current stepped movement into {@link SteppedState}'s current transform, wrapping rotation by 360. */
    private void sampleSteppedMovementIntoCurrent() {
        SteppedState s = stepped;
        while (s.qSize > 0) {
            int head = s.qHead;
            float ticks = s.qticks[head];
            if (s.currentStepTicks < ticks) {
                float a = s.currentStepTicks / ticks;
                s.setCurrent(
                        CultMath.lerp(a, s.lastX, s.qx[head]),
                        CultMath.lerp(a, s.lastY, s.qy[head]),
                        CultMath.lerp(a, s.lastZ, s.qz[head]),
                        CultMath.rotLerp(a, s.lastYaw, s.qyaw[head]) % 360.0F,
                        CultMath.lerp(a, s.lastPitch, s.qpitch[head]) % 360.0F);
                return;
            }
            s.currentStepTicks -= ticks;
            s.lastX = s.qx[head];
            s.lastY = s.qy[head];
            s.lastZ = s.qz[head];
            s.lastYaw = s.qyaw[head];
            s.lastPitch = s.qpitch[head];
            s.removeFirst();
        }
        s.setCurrent(s.targetX, s.targetY, s.targetZ, s.targetYaw % 360.0F, s.targetPitch % 360.0F);
    }

    private boolean matchesActiveSteppedTarget(Vec3 endPos, float yaw, float pitch) {
        return matchesActiveSteppedTarget(endPos.x, endPos.y, endPos.z, yaw, pitch);
    }

    private boolean matchesActiveSteppedTarget(double endX, double endY, double endZ, float yaw, float pitch) {
        SteppedState s = stepped;
        return hasActiveInterpolationTarget()
                && s.targetPositionEquals(endX, endY, endZ)
                && s.targetYaw == yaw
                && s.targetPitch == pitch;
    }

    private void cancelSteppedInterpolation() {
        SteppedState s = stepped;
        s.clearQueue();
        s.remainingTicks = 0.0F;
        s.interpolationSpeed = 1.0F;
        s.totalWeight = 0.0F;
    }

    /** Call only after the native destination collision test has succeeded. */
    private void shiftSteppedPath(Vec3 movement, float yaw, float pitch) {
        stepped.shift(movement.x, movement.y, movement.z, yaw, pitch);
    }

    public record Transform(Vec3 position, float yaw, float pitch) {}

    /**
     * Primitive-backed state and circular step queue for a 26.3+ stepped interpolation. Allocated only for stepped
     * entities so per-tick stepping and sampling allocate no Transform, Vec3, Step, or queue iterator.
     */
    private static final class SteppedState {
        double curX, curY, curZ;
        float curYaw, curPitch;
        double targetX, targetY, targetZ;
        float targetYaw, targetPitch;
        double lastX, lastY, lastZ;
        float lastYaw, lastPitch;

        double sampleFromX, sampleFromY, sampleFromZ;
        float sampleFromYaw, sampleFromPitch;
        double sampleToX, sampleToY, sampleToZ;
        float sampleToYaw, sampleToPitch;
        float sampleAmount;

        float currentStepTicks;
        float remainingTicks;
        float interpolationSpeed = 1.0F;
        final boolean weightedSteps;
        final int stepWeight;
        float totalWeight;

        long probeCurX, probeCurY, probeCurZ;
        int probeCurYaw, probeCurPitch, probeYaw, probePitch, probeRemaining, probeSpeed;

        double[] qx = new double[4];
        double[] qy = new double[4];
        double[] qz = new double[4];
        float[] qyaw = new float[4];
        float[] qpitch = new float[4];
        float[] qticks = new float[4];
        int qHead;
        int qSize;

        SteppedState(boolean weightedSteps, int stepWeight) {
            this.weightedSteps = weightedSteps;
            this.stepWeight = stepWeight;
        }

        void setCurrent(double x, double y, double z, float yaw, float pitch) {
            this.curX = x;
            this.curY = y;
            this.curZ = z;
            this.curYaw = yaw;
            this.curPitch = pitch;
        }

        void setTarget(double x, double y, double z, float yaw, float pitch) {
            this.targetX = x;
            this.targetY = y;
            this.targetZ = z;
            this.targetYaw = yaw;
            this.targetPitch = pitch;
        }

        void setLast(double x, double y, double z, float yaw, float pitch) {
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;
            this.lastYaw = yaw;
            this.lastPitch = pitch;
        }

        void copyCurrentToLast() {
            this.lastX = curX;
            this.lastY = curY;
            this.lastZ = curZ;
            this.lastYaw = curYaw;
            this.lastPitch = curPitch;
        }

        boolean targetPositionEquals(double x, double y, double z) {
            return Double.compare(targetX, x) == 0
                    && Double.compare(targetY, y) == 0
                    && Double.compare(targetZ, z) == 0;
        }

        Transform currentTransform() {
            return new Transform(new Vec3(curX, curY, curZ), curYaw, curPitch);
        }

        Transform targetTransform() {
            return new Transform(new Vec3(targetX, targetY, targetZ), targetYaw, targetPitch);
        }

        void clearQueue() {
            qHead = 0;
            qSize = 0;
        }

        void addLast(double x, double y, double z, float yaw, float pitch, float ticks) {
            int cap = qx.length;
            if (qSize == cap) {
                int newCap = cap << 1;
                double[] nx = new double[newCap];
                double[] ny = new double[newCap];
                double[] nz = new double[newCap];
                float[] nyaw = new float[newCap];
                float[] npitch = new float[newCap];
                float[] nticks = new float[newCap];
                int firstLen = cap - qHead;
                System.arraycopy(qx, qHead, nx, 0, firstLen);
                System.arraycopy(qy, qHead, ny, 0, firstLen);
                System.arraycopy(qz, qHead, nz, 0, firstLen);
                System.arraycopy(qyaw, qHead, nyaw, 0, firstLen);
                System.arraycopy(qpitch, qHead, npitch, 0, firstLen);
                System.arraycopy(qticks, qHead, nticks, 0, firstLen);
                if (qHead > 0) {
                    System.arraycopy(qx, 0, nx, firstLen, qHead);
                    System.arraycopy(qy, 0, ny, firstLen, qHead);
                    System.arraycopy(qz, 0, nz, firstLen, qHead);
                    System.arraycopy(qyaw, 0, nyaw, firstLen, qHead);
                    System.arraycopy(qpitch, 0, npitch, firstLen, qHead);
                    System.arraycopy(qticks, 0, nticks, firstLen, qHead);
                }
                qx = nx;
                qy = ny;
                qz = nz;
                qyaw = nyaw;
                qpitch = npitch;
                qticks = nticks;
                qHead = 0;
                cap = newCap;
            }
            int idx = (qHead + qSize) & (cap - 1);
            qx[idx] = x;
            qy[idx] = y;
            qz[idx] = z;
            qyaw[idx] = yaw;
            qpitch[idx] = pitch;
            qticks[idx] = ticks;
            qSize++;
        }

        void foldOldestTwo() {
            int mask = qx.length - 1;
            int s0 = qHead;
            int s1 = (qHead + 1) & mask;
            qticks[s1] = qticks[s0] + qticks[s1];
            qHead = s1;
            qSize--;
        }

        void removeFirst() {
            qHead = (qHead + 1) & (qx.length - 1);
            qSize--;
        }

        void shift(double dx, double dy, double dz, float dyaw, float dpitch) {
            targetX += dx;
            targetY += dy;
            targetZ += dz;
            targetYaw += dyaw;
            targetPitch += dpitch;
            lastX += dx;
            lastY += dy;
            lastZ += dz;
            lastYaw += dyaw;
            lastPitch += dpitch;
            int mask = qx.length - 1;
            for (int i = 0; i < qSize; i++) {
                int idx = (qHead + i) & mask;
                qx[idx] += dx;
                qy[idx] += dy;
                qz[idx] += dz;
                qyaw[idx] += dyaw;
                qpitch[idx] += dpitch;
            }
        }

        SteppedState copy() {
            SteppedState c = new SteppedState(weightedSteps, stepWeight);
            c.curX = curX;
            c.curY = curY;
            c.curZ = curZ;
            c.curYaw = curYaw;
            c.curPitch = curPitch;
            c.targetX = targetX;
            c.targetY = targetY;
            c.targetZ = targetZ;
            c.targetYaw = targetYaw;
            c.targetPitch = targetPitch;
            c.lastX = lastX;
            c.lastY = lastY;
            c.lastZ = lastZ;
            c.lastYaw = lastYaw;
            c.lastPitch = lastPitch;
            c.currentStepTicks = currentStepTicks;
            c.remainingTicks = remainingTicks;
            c.interpolationSpeed = interpolationSpeed;
            c.totalWeight = totalWeight;
            if (qSize > 0) {
                int cap = qx.length;
                if (cap != c.qx.length) {
                    c.qx = new double[cap];
                    c.qy = new double[cap];
                    c.qz = new double[cap];
                    c.qyaw = new float[cap];
                    c.qpitch = new float[cap];
                    c.qticks = new float[cap];
                }
                int mask = cap - 1;
                for (int i = 0; i < qSize; i++) {
                    int src = (qHead + i) & mask;
                    c.qx[i] = qx[src];
                    c.qy[i] = qy[src];
                    c.qz[i] = qz[src];
                    c.qyaw[i] = qyaw[src];
                    c.qpitch[i] = qpitch[src];
                    c.qticks[i] = qticks[src];
                }
                c.qHead = 0;
                c.qSize = qSize;
            }
            return c;
        }

        boolean sameQueueAndLast(SteppedState other) {
            if (Double.compare(lastX, other.lastX) != 0
                    || Double.compare(lastY, other.lastY) != 0
                    || Double.compare(lastZ, other.lastZ) != 0
                    || Float.compare(lastYaw, other.lastYaw) != 0
                    || Float.compare(lastPitch, other.lastPitch) != 0
                    || qSize != other.qSize) {
                return false;
            }
            int maskA = qx.length - 1;
            int maskB = other.qx.length - 1;
            for (int i = 0; i < qSize; i++) {
                int a = (qHead + i) & maskA;
                int b = (other.qHead + i) & maskB;
                if (Double.compare(qx[a], other.qx[b]) != 0
                        || Double.compare(qy[a], other.qy[b]) != 0
                        || Double.compare(qz[a], other.qz[b]) != 0
                        || Float.compare(qyaw[a], other.qyaw[b]) != 0
                        || Float.compare(qpitch[a], other.qpitch[b]) != 0
                        || Float.compare(qticks[a], other.qticks[b]) != 0) {
                    return false;
                }
            }
            return true;
        }
    }

    private static Vec3 feet(SimpleCollisionBox box) {
        return new Vec3((box.minX + box.maxX) / 2.0D, box.minY, (box.minZ + box.maxZ) / 2.0D);
    }

    private SimpleCollisionBox steppedBox(double x, double y, double z) {
        return steppedBox(x, y, z, new SimpleCollisionBox());
    }

    private SimpleCollisionBox steppedBox(double x, double y, double z, SimpleCollisionBox out) {
        double feetX = (targetLocation.minX + targetLocation.maxX) / 2.0D;
        double feetY = targetLocation.minY;
        double feetZ = (targetLocation.minZ + targetLocation.maxZ) / 2.0D;
        return out.set(targetLocation).offset(x - feetX, y - feetY, z - feetZ);
    }

    /** The transform the next stepped tick moves to, without advancing this interpolation. */
    public Transform nextSteppedTransform() {
        SteppedState s = stepped;
        if (!hasActiveInterpolationTarget()) return s.currentTransform();
        if (!locateSteppedSample()) {
            return new Transform(
                    new Vec3(s.targetX, s.targetY, s.targetZ), s.targetYaw % 360.0F, s.targetPitch % 360.0F);
        }
        float a = s.sampleAmount;
        if (s.weightedSteps && !(a > 0.0F)) {
            return new Transform(
                    new Vec3(s.sampleFromX, s.sampleFromY, s.sampleFromZ),
                    s.sampleFromYaw % 360.0F,
                    s.sampleFromPitch % 360.0F);
        }
        return new Transform(
                new Vec3(
                        CultMath.lerp(a, s.sampleFromX, s.sampleToX),
                        CultMath.lerp(a, s.sampleFromY, s.sampleToY),
                        CultMath.lerp(a, s.sampleFromZ, s.sampleToZ)),
                CultMath.rotLerp(a, s.sampleFromYaw, s.sampleToYaw) % 360.0F,
                CultMath.lerp(a, s.sampleFromPitch, s.sampleToPitch) % 360.0F);
    }

    /** {@link #nextSteppedTransform()}'s yaw. */
    private float nextSteppedYaw() {
        SteppedState s = stepped;
        if (!hasActiveInterpolationTarget()) return s.curYaw;
        float yaw = locateSteppedSample()
                ? CultMath.rotLerp(s.sampleAmount, s.sampleFromYaw, s.sampleToYaw)
                : s.targetYaw;
        return yaw % 360.0F;
    }

    /** {@link #nextSteppedTransform()}'s pitch. */
    private float nextSteppedPitch() {
        SteppedState s = stepped;
        if (!hasActiveInterpolationTarget()) return s.curPitch;
        float pitch = locateSteppedSample()
                ? CultMath.lerp(s.sampleAmount, s.sampleFromPitch, s.sampleToPitch)
                : s.targetPitch;
        return pitch % 360.0F;
    }

    /**
     * Stores the step pair and amount the next stepped tick lerps between, returning false when it samples the
     * target; the fields are read before any other call.
     */
    private boolean locateSteppedSample() {
        SteppedState s = stepped;
        int size = s.qSize;
        int mask = s.qx.length - 1;
        if (s.weightedSteps) {
            // The handler ends on its last step, which a shift or a turn past 180 degrees leaves off the target.
            float advance = relativeTickSpeed() * s.totalWeight / s.remainingTicks;
            double fromX = s.lastX, fromY = s.lastY, fromZ = s.lastZ;
            float fromYaw = s.lastYaw, fromPitch = s.lastPitch;
            for (int i = 0; i < size; i++) {
                int idx = (s.qHead + i) & mask;
                float ticks = s.qticks[idx];
                if (advance < ticks) {
                    s.sampleFromX = fromX;
                    s.sampleFromY = fromY;
                    s.sampleFromZ = fromZ;
                    s.sampleFromYaw = fromYaw;
                    s.sampleFromPitch = fromPitch;
                    s.sampleToX = s.qx[idx];
                    s.sampleToY = s.qy[idx];
                    s.sampleToZ = s.qz[idx];
                    s.sampleToYaw = s.qyaw[idx];
                    s.sampleToPitch = s.qpitch[idx];
                    s.sampleAmount = advance / ticks;
                    return true;
                }
                advance -= ticks;
                fromX = s.qx[idx];
                fromY = s.qy[idx];
                fromZ = s.qz[idx];
                fromYaw = s.qyaw[idx];
                fromPitch = s.qpitch[idx];
            }
            s.sampleFromX = s.sampleToX = fromX;
            s.sampleFromY = s.sampleToY = fromY;
            s.sampleFromZ = s.sampleToZ = fromZ;
            s.sampleFromYaw = s.sampleToYaw = fromYaw;
            s.sampleFromPitch = s.sampleToPitch = fromPitch;
            s.sampleAmount = 0.0F;
            return true;
        }
        float stepTicks = s.currentStepTicks;
        double fromX = s.lastX, fromY = s.lastY, fromZ = s.lastZ;
        float fromYaw = s.lastYaw, fromPitch = s.lastPitch;
        for (int i = 0; i < size; i++) {
            int idx = (s.qHead + i) & mask;
            float ticks = s.qticks[idx];
            if (stepTicks < ticks) {
                s.sampleFromX = fromX;
                s.sampleFromY = fromY;
                s.sampleFromZ = fromZ;
                s.sampleFromYaw = fromYaw;
                s.sampleFromPitch = fromPitch;
                s.sampleToX = s.qx[idx];
                s.sampleToY = s.qy[idx];
                s.sampleToZ = s.qz[idx];
                s.sampleToYaw = s.qyaw[idx];
                s.sampleToPitch = s.qpitch[idx];
                s.sampleAmount = stepTicks / ticks;
                return true;
            }
            stepTicks -= ticks;
            fromX = s.qx[idx];
            fromY = s.qy[idx];
            fromZ = s.qz[idx];
            fromYaw = s.qyaw[idx];
            fromPitch = s.qpitch[idx];
        }
        return false;
    }

    private static int vanillaInterpolationStepsFor(CultPlayer player, PacketEntity entity) {
        // A Bedrock client lerps every actor over 3 ticks. From 26.51 the move's own tick count can raise that, which
        // Geyser never sets.
        if (player.isBedrockMovement()) return 3;
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            // ExperienceOrb's handler takes the default 3 steps.
            if (entity.type == EntityTypeIds.EXPERIENCE_ORB) return 3;
            // A display's handler takes teleport_duration steps. A 0-step display snaps to each packet position,
            // so only its spawn path, which covers no distance, is built with these steps.
            if (entity.isDisplay()) return Math.max(entity.displayTeleportDuration(), 1);
        }
        // FishingHook interpolates over InterpolationHandler's default 3 steps.
        if (entity.type == EntityTypeIds.FISHING_BOBBER && PacketEntityHook.modelsFlight(player)) return 3;
        if (EntityTypeUtil.isBoat(entity.type)) {
            // MCP-Reborn AbstractBoat constructs its client interpolation handler
            // with 3 steps. Older 10-step assumptions leave collision entities
            // behind the client-visible boat.
            return 3;
        }
        if (EntityTypeUtil.isMinecart(entity.type)) {
            // Without FeatureFlags.MINECART_IMPROVEMENTS, AbstractMinecart uses
            // OldMinecartBehavior, whose InterpolationHandler is constructed with
            // the default 3 client ticks. Through 1.21.4 its lerpTo (AbstractMinecart#lerpTo before 1.21.2) runs
            // the packet's 3 steps plus 2.
            return !player.isBedrockMovement() && player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)
                    ? 5
                    : 3;
        }
        if (entity.type == EntityTypeIds.SHULKER) {
            return 1;
        }
        return EntityTypeUtil.isLiving(entity.type) ? 3 : 1;
    }

    // While riding entities, there is no interpolation.
    public ReachInterpolationData(SimpleCollisionBox finishedLoc) {
        this.startingLocation = finishedLoc.copy();
        this.targetLocation = finishedLoc.copy();
        this.reachesUsePacketPositionUncertainty = false;
        this.positionExact = true;
    }

    /** Whether this state was built by {@link #ReachInterpolationData(SimpleCollisionBox)} or copied from one. */
    public boolean isFinished() {
        return !reachesUsePacketPositionUncertainty;
    }

    /**
     * Puts a state built by {@link #ReachInterpolationData(SimpleCollisionBox)}, or copied from one, back to the state
     * that constructor builds from {@code finishedLoc}. Returns false, changing nothing, for any other state.
     */
    public boolean resetFinished(SimpleCollisionBox finishedLoc) {
        if (reachesUsePacketPositionUncertainty) return false;
        targetLocation.set(finishedLoc);
        targetFeetKnown = false;
        stepped = null;
        interpolationPlayer = null;
        startingLocation.set(finishedLoc);
        heldStep = -1;
        currentYaw = 0.0F;
        currentPitch = 0.0F;
        targetYaw = 0.0F;
        targetPitch = 0.0F;
        interpolationStepsLowBound = 0;
        interpolationStepsHighBound = 0;
        interpolationSteps = 1;
        positionExact = true;
        invalidateBounds();
        boundsMinX = boundsMinY = boundsMinZ = boundsMaxX = boundsMaxY = boundsMaxZ = 0.0D;
        boundsFullBlock = false;
        clearSettled();
        probeMinX = probeMinY = probeMinZ = probeMaxX = probeMaxY = probeMaxZ = 0L;
        return true;
    }

    private int getInterpolationSteps() {
        return interpolationSteps;
    }

    public static SimpleCollisionBox combineCollisionBox(SimpleCollisionBox one, SimpleCollisionBox two) {
        return combineCollisionBox(one, two, new SimpleCollisionBox());
    }

    /** Writes the union into {@code out}, which may be either input. */
    public static SimpleCollisionBox combineCollisionBox(
            SimpleCollisionBox one, SimpleCollisionBox two, SimpleCollisionBox out) {
        double minX = Math.min(one.minX, two.minX);
        double maxX = Math.max(one.maxX, two.maxX);
        double minY = Math.min(one.minY, two.minY);
        double maxY = Math.max(one.maxY, two.maxY);
        double minZ = Math.min(one.minZ, two.minZ);
        double maxZ = Math.max(one.maxZ, two.maxZ);

        return out.set(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public SimpleCollisionBox getPossibleLocationCombined(SimpleCollisionBox out) {
        SimpleCollisionBox box = getPossibleMovementLocationCombined(out);
        if (reachesUsePacketPositionUncertainty && !positionExact) {
            // Packet-position uncertainty applies to reach queries only: vanilla
            // EntityGetter#getEntityCollisions uses the concrete bounding box, so
            // movement physics must never see this expansion.
            box.expand(REACH_PACKET_POSITION_UNCERTAINTY);
        }
        return box;
    }

    // To avoid huge branching when bruteforcing interpolation -
    // we combine the collision boxes for the steps.
    //
    // Designed around being unsure of minimum interp, maximum interp, and target location on 1.9 clients
    public SimpleCollisionBox getPossibleMovementLocationCombined() {
        return getPossibleMovementLocationCombined(new SimpleCollisionBox());
    }

    private void invalidateBounds() {
        boundsValid = false;
        PacketEntity owner = boundsOwner;
        if (owner != null) owner.invalidateMovementBounds();
    }

    /** Makes {@code owner} the entity told when these bounds change, telling the previous one first. */
    public void claimBoundsOwner(PacketEntity owner) {
        PacketEntity previous = boundsOwner;
        if (previous == owner) return;
        if (previous != null) previous.invalidateMovementBounds();
        boundsOwner = owner;
        boundsStamp = owner.nextMovementBoundsStamp();
    }

    /** The stamp {@code owner} gave these bounds when it claimed them, else -1. */
    public long boundsStamp(PacketEntity owner) {
        return boundsOwner == owner ? boundsStamp : -1L;
    }

    public SimpleCollisionBox getPossibleMovementLocationCombined(SimpleCollisionBox out) {
        if (boundsValid)
            return out.set(boundsMinX, boundsMinY, boundsMinZ, boundsMaxX, boundsMaxY, boundsMaxZ, boundsFullBlock);
        if (stepped != null) steppedBox(stepped.curX, stepped.curY, stepped.curZ, out);
        else if (interpolationStepsLowBound == heldStep && interpolationStepsHighBound == heldStep)
            out.set(heldLocation);
        else
            combinedInterpolatedBounds(
                    startingLocation,
                    targetLocation,
                    getInterpolationSteps(),
                    interpolationStepsLowBound,
                    interpolationStepsHighBound,
                    out);
        boundsMinX = out.minX;
        boundsMinY = out.minY;
        boundsMinZ = out.minZ;
        boundsMaxX = out.maxX;
        boundsMaxY = out.maxY;
        boundsMaxZ = out.maxZ;
        boundsFullBlock = out.isFullBlock();
        boundsValid = true;
        return out;
    }

    static SimpleCollisionBox combinedInterpolatedBounds(
            SimpleCollisionBox start, SimpleCollisionBox target, int steps, int low, int high) {
        return combinedInterpolatedBounds(start, target, steps, low, high, new SimpleCollisionBox());
    }

    /** Grim 2.0's endpoint union: every corner is monotone over the interpolation range. */
    private static SimpleCollisionBox combinedInterpolatedBounds(
            SimpleCollisionBox start, SimpleCollisionBox target, int steps, int low, int high, SimpleCollisionBox out) {
        double minStepX = (target.minX - start.minX) / steps;
        double minStepY = (target.minY - start.minY) / steps;
        double minStepZ = (target.minZ - start.minZ) / steps;
        double maxStepX = (target.maxX - start.maxX) / steps;
        double maxStepY = (target.maxY - start.maxY) / steps;
        double maxStepZ = (target.maxZ - start.maxZ) / steps;
        if (low == high) {
            return out.set(
                    start.minX + low * minStepX,
                    start.minY + low * minStepY,
                    start.minZ + low * minStepZ,
                    start.maxX + low * maxStepX,
                    start.maxY + low * maxStepY,
                    start.maxZ + low * maxStepZ);
        }
        return out.set(
                Math.min(start.minX + low * minStepX, start.minX + high * minStepX),
                Math.min(start.minY + low * minStepY, start.minY + high * minStepY),
                Math.min(start.minZ + low * minStepZ, start.minZ + high * minStepZ),
                Math.max(start.maxX + low * maxStepX, start.maxX + high * maxStepX),
                Math.max(start.maxY + low * maxStepY, start.maxY + high * maxStepY),
                Math.max(start.maxZ + low * maxStepZ, start.maxZ + high * maxStepZ));
    }

    private SimpleCollisionBox movementLocationAtStep(int step, SimpleCollisionBox out) {
        if (step == heldStep) return out.set(heldLocation);
        int interpSteps = getInterpolationSteps();
        double stepMinX = (targetLocation.minX - startingLocation.minX) / interpSteps;
        double stepMaxX = (targetLocation.maxX - startingLocation.maxX) / interpSteps;
        double stepMinY = (targetLocation.minY - startingLocation.minY) / interpSteps;
        double stepMaxY = (targetLocation.maxY - startingLocation.maxY) / interpSteps;
        double stepMinZ = (targetLocation.minZ - startingLocation.minZ) / interpSteps;
        double stepMaxZ = (targetLocation.maxZ - startingLocation.maxZ) / interpSteps;
        return out.set(
                startingLocation.minX + (step * stepMinX),
                startingLocation.minY + (step * stepMinY),
                startingLocation.minZ + (step * stepMinZ),
                startingLocation.maxX + (step * stepMaxX),
                startingLocation.maxY + (step * stepMaxY),
                startingLocation.maxZ + (step * stepMaxZ));
    }

    public List<SimpleCollisionBox> getPossibleMovementLocations() {
        if (stepped != null) return List.of(steppedBox(stepped.curX, stepped.curY, stepped.curZ));
        List<SimpleCollisionBox> locations =
                new ArrayList<>(interpolationStepsHighBound - interpolationStepsLowBound + 1);
        for (int step = interpolationStepsLowBound; step <= interpolationStepsHighBound; step++) {
            locations.add(movementLocationAtStep(step, new SimpleCollisionBox()));
        }

        return locations;
    }

    /** The number of {@link #getPossibleMovementLocations()}. */
    public int possibleMovementLocationCount() {
        return stepped != null ? 1 : interpolationStepsHighBound - interpolationStepsLowBound + 1;
    }

    /** Writes the {@code index}th of {@link #getPossibleMovementLocations()} into {@code out}. */
    public SimpleCollisionBox possibleMovementLocation(int index, SimpleCollisionBox out) {
        if (stepped != null) return steppedBox(stepped.curX, stepped.curY, stepped.curZ, out);
        return movementLocationAtStep(interpolationStepsLowBound + index, out);
    }

    public boolean hasExactMovementLocationAfterClientTick() {
        return interpolationStepsLowBound == interpolationStepsHighBound;
    }

    /**
     * Whether the location after the next client tick is a single position: the interpolation starts from one, not from
     * the union of several possible ones, or that tick lands on the target.
     */
    public boolean hasOnePositionAfterClientTick() {
        return stepped != null
                || interpolationStepsLowBound + 1 >= getInterpolationSteps()
                || Math.abs((startingLocation.maxX - startingLocation.minX)
                                        - (targetLocation.maxX - targetLocation.minX))
                                <= SIZE_EPSILON
                        && Math.abs((startingLocation.maxY - startingLocation.minY)
                                        - (targetLocation.maxY - targetLocation.minY))
                                <= SIZE_EPSILON
                        && Math.abs((startingLocation.maxZ - startingLocation.minZ)
                                        - (targetLocation.maxZ - targetLocation.minZ))
                                <= SIZE_EPSILON;
    }

    /**
     * Writes into {@code out} the location {@link #copyAdvancedForClientTick copyAdvancedForClientTick(true, true)}
     * would report. Call only when {@link #hasExactMovementLocationAfterClientTick()}.
     */
    public SimpleCollisionBox exactMovementLocationAfterClientTick(SimpleCollisionBox out) {
        if (stepped != null) {
            SteppedState s = stepped;
            if (!hasActiveInterpolationTarget()) return steppedBox(s.curX, s.curY, s.curZ, out);
            if (!locateSteppedSample()) return steppedBox(s.targetX, s.targetY, s.targetZ, out);
            double amount = s.sampleAmount;
            return steppedBox(
                    CultMath.lerp(amount, s.sampleFromX, s.sampleToX),
                    CultMath.lerp(amount, s.sampleFromY, s.sampleToY),
                    CultMath.lerp(amount, s.sampleFromZ, s.sampleToZ),
                    out);
        }
        int step = Math.min(interpolationStepsLowBound + 1, getInterpolationSteps());
        return movementLocationAtStep(step, out);
    }

    /**
     * Whether {@link #exactPositionAfterClientTickFromPhysical} advances a legacy interpolation from the physical
     * location. Stepped interpolations keep both step bounds at zero, so their physical answer equals
     * {@link #exactMovementLocationAfterClientTick}.
     */
    public boolean interpolatesFromPhysicalAfterClientTick() {
        return stepped == null
                && interpolationStepsLowBound == interpolationStepsHighBound
                && hasActiveInterpolationTarget()
                && getInterpolationSteps() - interpolationStepsLowBound > 0;
    }

    /**
     * The position a legacy interpolation moves {@code physical} to: Entity#lerpPositionAndRotationStep (1.21.2 to
     * 1.21.4), InterpolationHandler#interpolate (1.21.5) and LinearInterpolationHandler#doInterpolate (26.3) lerp the
     * position, and Entity#setPos builds the box from it.
     * Call only when {@link #interpolatesFromPhysicalAfterClientTick()}.
     */
    public Vec3 exactPositionAfterClientTickFromPhysical(Vec3 physical) {
        double lerpAmount = exactLerpAmountAfterClientTick();
        return new Vec3(
                exactXAfterClientTickFromPhysical(physical.x, lerpAmount),
                exactYAfterClientTickFromPhysical(physical.y, lerpAmount),
                exactZAfterClientTickFromPhysical(physical.z, lerpAmount));
    }

    /** The lerp fraction for {@link #exactPositionAfterClientTickFromPhysical(Vec3)}. */
    public double exactLerpAmountAfterClientTick() {
        return 1.0D / (getInterpolationSteps() - interpolationStepsLowBound);
    }

    public double exactXAfterClientTickFromPhysical(double physicalX, double lerpAmount) {
        return lerp(physicalX, targetCenterX(), lerpAmount);
    }

    public double exactYAfterClientTickFromPhysical(double physicalY, double lerpAmount) {
        return lerp(physicalY, targetMinY(), lerpAmount);
    }

    public double exactZAfterClientTickFromPhysical(double physicalZ, double lerpAmount) {
        return lerp(physicalZ, targetCenterZ(), lerpAmount);
    }

    public SimpleCollisionBox getExactMovementLocation() {
        if (interpolationStepsLowBound != interpolationStepsHighBound) {
            return null;
        }

        return getPossibleMovementLocationCombined();
    }

    /** {@link #getExactMovementLocation()} written into {@code out}. */
    public SimpleCollisionBox getExactMovementLocation(SimpleCollisionBox out) {
        if (interpolationStepsLowBound != interpolationStepsHighBound) {
            return null;
        }

        return getPossibleMovementLocationCombined(out);
    }

    public int getExactInterpolationStep() {
        return interpolationStepsLowBound == interpolationStepsHighBound ? interpolationStepsLowBound : -1;
    }

    public int getTotalInterpolationSteps() {
        return getInterpolationSteps();
    }

    /**
     * Client ticks the queued stepped path can still take. SteppedInterpolationHandler.InterpolationData#advance
     * consumes at least one tick of the path per client tick.
     */
    public int remainingSteppedTicks() {
        return stepped == null || !hasActiveInterpolationTarget() ? 0 : (int) Math.ceil(stepped.remainingTicks);
    }

    int queuedStepCount() {
        return stepped == null ? 0 : stepped.qSize;
    }

    float steppedRemainingTicks() {
        return stepped == null ? 0.0F : stepped.remainingTicks;
    }

    /**
     * Client ticks the path can still take: {@link #remainingSteppedTicks()} for a stepped path, else the most lerp
     * steps left to the target, as InterpolationHandler#interpolate takes one per client tick.
     */
    public int remainingPathTicks() {
        if (stepped != null) return remainingSteppedTicks();
        return hasActiveInterpolationTarget() ? getInterpolationSteps() - interpolationStepsLowBound : 0;
    }

    /** Whether the steps left on this path are those of {@code other}, both from the same position. */
    public boolean leadsAs(ReachInterpolationData other) {
        int left = remainingPathTicks();
        if (left != other.remainingPathTicks()) return false;
        if (left == 0) return true;
        if (Double.compare(targetCenterX(), other.targetCenterX()) != 0
                || Double.compare(targetMinY(), other.targetMinY()) != 0
                || Double.compare(targetCenterZ(), other.targetCenterZ()) != 0) return false;
        if (stepped == null || other.stepped == null) {
            return stepped == other.stepped;
        }
        return stepped.currentStepTicks == other.stepped.currentStepTicks
                && stepped.remainingTicks == other.stepped.remainingTicks
                && stepped.totalWeight == other.stepped.totalWeight
                && stepped.interpolationSpeed == other.stepped.interpolationSpeed
                && stepped.sameQueueAndLast(other.stepped);
    }

    public SimpleCollisionBox getTargetLocation() {
        return targetLocation.copy();
    }

    /** The feet position the target was built from, while only offsets moved it since; else {@link #targetPosition()}. */
    public Vec3 targetFeet() {
        return targetFeetKnown ? new Vec3(targetFeetX, targetFeetY, targetFeetZ) : targetPosition();
    }

    /** The lerp steps left to the target, the last landing on it. Call only when the step is exact. */
    public int remainingLerpSteps() {
        return getInterpolationSteps() - interpolationStepsLowBound;
    }

    /**
     * InterpolationHandler#position while the target is active: the packet position itself, kept exact while known,
     * since the centre of {@link #getTargetLocation()} need not rebuild it bit for bit.
     */
    public Vec3 targetPosition() {
        return new Vec3(targetCenterX(), targetMinY(), targetCenterZ());
    }

    public double targetCenterX() {
        return targetFeetKnown ? targetFeetX : (targetLocation.maxX - targetLocation.minX) / 2.0D + targetLocation.minX;
    }

    public double targetMinY() {
        return targetFeetKnown ? targetFeetY : targetLocation.minY;
    }

    public double targetCenterZ() {
        return targetFeetKnown ? targetFeetZ : (targetLocation.maxZ - targetLocation.minZ) / 2.0D + targetLocation.minZ;
    }

    public float getCurrentYaw() {
        return currentYaw;
    }

    public float getCurrentPitch() {
        return currentPitch;
    }

    public float getTargetYaw() {
        return targetYaw;
    }

    public float getTargetPitch() {
        return targetPitch;
    }

    public void setExactMovementLocation(SimpleCollisionBox exactLocation) {
        clearSettled();
        invalidateBounds();
        if (stepped != null) {
            double x = (exactLocation.minX + exactLocation.maxX) / 2.0D;
            double y = exactLocation.minY;
            double z = (exactLocation.minZ + exactLocation.maxZ) / 2.0D;
            if (!steppedCurrentIs(x, y, z, currentYaw, currentPitch)) {
                stepped.setCurrent(x, y, z, currentYaw, currentPitch);
            }
            return;
        }
        if (interpolationStepsLowBound != interpolationStepsHighBound) {
            return;
        }

        int interpSteps = getInterpolationSteps();
        int step = interpolationStepsLowBound;
        if (step <= 0) {
            heldStep = -1;
            startingLocation.set(exactLocation);
            return;
        }
        if (step >= interpSteps) {
            heldStep = -1;
            startingLocation.set(targetLocation);
            return;
        }

        double targetFraction = (double) step / interpSteps;
        double startFraction = 1.0D - targetFraction;
        startingLocation.set(
                solveStartCoordinate(exactLocation.minX, targetLocation.minX, targetFraction, startFraction),
                solveStartCoordinate(exactLocation.minY, targetLocation.minY, targetFraction, startFraction),
                solveStartCoordinate(exactLocation.minZ, targetLocation.minZ, targetFraction, startFraction),
                solveStartCoordinate(exactLocation.maxX, targetLocation.maxX, targetFraction, startFraction),
                solveStartCoordinate(exactLocation.maxY, targetLocation.maxY, targetFraction, startFraction),
                solveStartCoordinate(exactLocation.maxZ, targetLocation.maxZ, targetFraction, startFraction));
        if (heldLocation == null) heldLocation = new SimpleCollisionBox();
        heldLocation.set(exactLocation);
        heldStep = step;
    }

    private boolean steppedCurrentIs(double x, double y, double z, float yaw, float pitch) {
        SteppedState s = stepped;
        return Double.doubleToRawLongBits(s.curX) == Double.doubleToRawLongBits(x)
                && Double.doubleToRawLongBits(s.curY) == Double.doubleToRawLongBits(y)
                && Double.doubleToRawLongBits(s.curZ) == Double.doubleToRawLongBits(z)
                && Float.floatToRawIntBits(s.curYaw) == Float.floatToRawIntBits(yaw)
                && Float.floatToRawIntBits(s.curPitch) == Float.floatToRawIntBits(pitch);
    }

    private static double solveStartCoordinate(
            double exact, double target, double targetFraction, double startFraction) {
        return (exact - (targetFraction * target)) / startFraction;
    }

    private static double lerp(double from, double to, double amount) {
        return from + amount * (to - from);
    }

    private static float lerp(float from, float to, float amount) {
        return from + amount * (to - from);
    }

    /** Moves the start and the target each by the step {@code stepFrom} gives for its own position. */
    public void offset(UnaryOperator<Vec3> stepFrom) {
        invalidateBounds();
        startingLocation.offset(stepFrom.apply(feet(startingLocation)));
        targetLocation.offset(stepFrom.apply(feet(targetLocation)));
        if (targetFeetKnown) {
            Vec3 step = stepFrom.apply(new Vec3(targetFeetX, targetFeetY, targetFeetZ));
            targetFeetX += step.x;
            targetFeetY += step.y;
            targetFeetZ += step.z;
        }
        if (heldStep >= 0) heldLocation.offset(stepFrom.apply(feet(heldLocation)));
    }

    /** {@code Entity#reapplyPosition}: every box keeps its position and takes the new dimensions. */
    public void resize(float width, float height) {
        invalidateBounds();
        // A pending second transaction leaves the start a union of boxes the target's size; each keeps its feet.
        double widthChange = width - (targetLocation.maxX - targetLocation.minX);
        double heightChange = height - (targetLocation.maxY - targetLocation.minY);
        SimpleCollisionBox start = new SimpleCollisionBox(
                startingLocation.minX - widthChange / 2.0D,
                startingLocation.minY,
                startingLocation.minZ - widthChange / 2.0D,
                startingLocation.maxX + widthChange / 2.0D,
                startingLocation.maxY + heightChange,
                startingLocation.maxZ + widthChange / 2.0D);
        // A start smaller than the target never shrinks below the new size; the box constructor does not sort.
        if (start.maxX - start.minX < width - SIZE_EPSILON) {
            double centerX = (startingLocation.minX + startingLocation.maxX) / 2.0D;
            start.minX = centerX - width / 2.0D;
            start.maxX = centerX + width / 2.0D;
        }
        if (start.maxZ - start.minZ < width - SIZE_EPSILON) {
            double centerZ = (startingLocation.minZ + startingLocation.maxZ) / 2.0D;
            start.minZ = centerZ - width / 2.0D;
            start.maxZ = centerZ + width / 2.0D;
        }
        if (start.maxY - start.minY < height - SIZE_EPSILON) start.maxY = start.minY + height;
        startingLocation = start;
        targetLocation = resized(targetLocation, width, height);
        if (heldStep >= 0) heldLocation = resized(heldLocation, width, height);
    }

    private static SimpleCollisionBox resized(SimpleCollisionBox box, float width, float height) {
        Vec3 feet = feet(box);
        return GetBoundingBox.getBoundingBoxFromPosAndSize(feet.x, feet.y, feet.z, width, height);
    }

    public void shiftTargetIfCollisionFree(CultPlayer player, Vec3 movement) {
        clearSettled();
        if (movement.lengthSqr() == 0.0D) {
            return;
        }

        SimpleCollisionBox shiftedTarget = targetLocation.copy().offset(movement);
        if (Collisions.isEmpty(player, shiftedTarget, shiftedTarget.minY)) {
            invalidateBounds();
            targetLocation.offset(movement);
            if (targetFeetKnown) {
                targetFeetX += movement.x;
                targetFeetY += movement.y;
                targetFeetZ += movement.z;
            }
            if (stepped != null) shiftSteppedPath(movement, 0, 0);
        }
    }

    public void shiftRootVehicleTargetIfCollisionFree(CultPlayer player, PacketEntity entity, Vec3 movement) {
        clearSettled();
        if (movement.lengthSqr() == 0.0D) {
            return;
        }

        Vec3 targetPosition = new Vec3(
                (targetLocation.minX + targetLocation.maxX) / 2.0D,
                targetLocation.minY,
                (targetLocation.minZ + targetLocation.maxZ) / 2.0D);
        if (RootVehicleInterpolationCollision.shouldShiftRootInterpolationTarget(
                player, entity, targetPosition, movement)) {
            invalidateBounds();
            targetLocation.offset(movement);
            if (targetFeetKnown) {
                targetFeetX += movement.x;
                targetFeetY += movement.y;
                targetFeetZ += movement.z;
            }
            if (stepped != null) shiftSteppedPath(movement, 0, 0);
        }
    }

    public void shiftTargetRotationByPhysical(float physicalYaw, float physicalPitch) {
        clearSettled();
        if (interpolationStepsLowBound != interpolationStepsHighBound || !hasActiveInterpolationTarget()) {
            return;
        }

        if (stepped != null) shiftSteppedPath(Vec3.ZERO, physicalYaw - currentYaw, physicalPitch - currentPitch);
        targetYaw += physicalYaw - currentYaw;
        targetPitch += physicalPitch - currentPitch;
    }

    /**
     * {@code lerpsInDouble} for a 1.21.11 to 26.2 InterpolationHandler, whose interpolate lerps the rotation in double.
     */
    public float getExactYawAfterClientTickFromPhysical(float physicalYaw, boolean lerpsInDouble) {
        if (stepped != null) return nextSteppedYaw();
        int remainingSteps = getInterpolationSteps() - interpolationStepsLowBound;
        if (remainingSteps <= 0) {
            return physicalYaw;
        }

        // LinearInterpolationHandler#doInterpolate lerps the yaw in double.
        if (lerpsInDouble || (followsInterpolationHandler() && !usesSteppedInterpolation()))
            return (float) CultMath.rotLerp(1.0 / remainingSteps, physicalYaw, targetYaw);
        return CultMath.rotLerp(1.0F / remainingSteps, physicalYaw, targetYaw);
    }

    public float getExactPitchAfterClientTickFromPhysical(float physicalPitch, boolean lerpsInDouble) {
        if (stepped != null) return nextSteppedPitch();
        int remainingSteps = getInterpolationSteps() - interpolationStepsLowBound;
        if (remainingSteps <= 0) {
            return physicalPitch;
        }

        // LinearInterpolationHandler#doInterpolate lerps the pitch in double.
        if (lerpsInDouble || followsInterpolationHandler())
            return (float) CultMath.lerp(1.0 / remainingSteps, physicalPitch, targetPitch);
        return lerp(physicalPitch, targetPitch, 1.0F / remainingSteps);
    }

    public void setExactRotation(float yaw, float pitch) {
        clearSettled();
        if (stepped != null) {
            invalidateBounds();
            stepped.curYaw = yaw;
            stepped.curPitch = pitch;
        }
        this.currentYaw = yaw;
        this.currentPitch = pitch;
    }

    public void setCurrentAndTargetRotation(float yaw, float pitch) {
        clearSettled();
        this.currentYaw = yaw;
        this.currentPitch = pitch;
        this.targetYaw = yaw;
        this.targetPitch = pitch;
    }

    public boolean hasActiveInterpolationTarget() {
        // SteppedInterpolationHandler#hasActiveInterpolation: steps left, and from 26.4 ticks left.
        if (stepped != null) return stepped.weightedSteps ? stepped.remainingTicks > 0.0F : stepped.qSize > 0;
        return reachesUsePacketPositionUncertainty && interpolationStepsLowBound < getInterpolationSteps();
    }

    public void updatePossibleStartingLocation(SimpleCollisionBox possibleLocationCombined) {
        clearSettled();
        if (stepped != null) return;
        invalidateBounds();
        // CultACBukkitLoaderPlugin.staticGetLogger().info(ChatColor.BLUE + "Updated new starting location as second
        // trans hasn't arrived " + startingLocation);
        combineCollisionBox(startingLocation, possibleLocationCombined, startingLocation);
        heldStep = -1;
        // CultAC.staticGetLogger().info(ChatColor.BLUE + "Finished updating new starting location as second trans
        // hasn't arrived " + startingLocation);
    }

    /**
     * Whether an idle client tick has proven itself a no-op on this state and no mutator has run since. Only the idle
     * tick paths {@link #beginIdleProbe} admits reach this.
     */
    public boolean isSettled() {
        return settled;
    }

    private void clearSettled() {
        settled = false;
        PacketEntity owner = settledOwner;
        if (owner != null) owner.settledCleared(this);
    }

    /** Makes {@code owner} the entity told when this state stops being settled, telling the previous one first. */
    public void claimSettledOwner(PacketEntity owner) {
        PacketEntity previous = settledOwner;
        if (previous == owner) return;
        if (previous != null) previous.settledCleared(this);
        settledOwner = owner;
    }

    /**
     * Records the fields an idle client tick writes, returning false when the state is not idle: a stepped
     * interpolation with an empty queue, or a legacy one with both step bounds at the final step.
     */
    public boolean beginIdleProbe() {
        if (stepped != null) {
            SteppedState s = stepped;
            // The idle tick's cancel clears a weight or step left over once the handler's ticks ran out.
            if (s.qSize > 0 || s.totalWeight != 0.0F) return false;
            s.probeCurX = Double.doubleToRawLongBits(s.curX);
            s.probeCurY = Double.doubleToRawLongBits(s.curY);
            s.probeCurZ = Double.doubleToRawLongBits(s.curZ);
            s.probeCurYaw = Float.floatToRawIntBits(s.curYaw);
            s.probeCurPitch = Float.floatToRawIntBits(s.curPitch);
            s.probeYaw = Float.floatToRawIntBits(currentYaw);
            s.probePitch = Float.floatToRawIntBits(currentPitch);
            s.probeRemaining = Float.floatToRawIntBits(s.remainingTicks);
            s.probeSpeed = Float.floatToRawIntBits(s.interpolationSpeed);
            return true;
        }
        int steps = getInterpolationSteps();
        if (interpolationStepsLowBound != steps || interpolationStepsHighBound != steps) return false;
        probeMinX = Double.doubleToRawLongBits(startingLocation.minX);
        probeMinY = Double.doubleToRawLongBits(startingLocation.minY);
        probeMinZ = Double.doubleToRawLongBits(startingLocation.minZ);
        probeMaxX = Double.doubleToRawLongBits(startingLocation.maxX);
        probeMaxY = Double.doubleToRawLongBits(startingLocation.maxY);
        probeMaxZ = Double.doubleToRawLongBits(startingLocation.maxZ);
        return true;
    }

    /** Marks this state settled when the idle tick since {@link #beginIdleProbe} left every field it writes as it was. */
    public boolean settleIfIdleTickUnchanged() {
        boolean unchanged;
        if (stepped != null) {
            SteppedState s = stepped;
            unchanged = s.qSize == 0
                    && Double.doubleToRawLongBits(s.curX) == s.probeCurX
                    && Double.doubleToRawLongBits(s.curY) == s.probeCurY
                    && Double.doubleToRawLongBits(s.curZ) == s.probeCurZ
                    && Float.floatToRawIntBits(s.curYaw) == s.probeCurYaw
                    && Float.floatToRawIntBits(s.curPitch) == s.probeCurPitch
                    && Float.floatToRawIntBits(currentYaw) == s.probeYaw
                    && Float.floatToRawIntBits(currentPitch) == s.probePitch
                    && Float.floatToRawIntBits(s.remainingTicks) == s.probeRemaining
                    && Float.floatToRawIntBits(s.interpolationSpeed) == s.probeSpeed;
        } else {
            int steps = getInterpolationSteps();
            unchanged = interpolationStepsLowBound == steps
                    && interpolationStepsHighBound == steps
                    && Double.doubleToRawLongBits(startingLocation.minX) == probeMinX
                    && Double.doubleToRawLongBits(startingLocation.minY) == probeMinY
                    && Double.doubleToRawLongBits(startingLocation.minZ) == probeMinZ
                    && Double.doubleToRawLongBits(startingLocation.maxX) == probeMaxX
                    && Double.doubleToRawLongBits(startingLocation.maxY) == probeMaxY
                    && Double.doubleToRawLongBits(startingLocation.maxZ) == probeMaxZ;
        }
        if (unchanged) settled = true;
        else clearSettled();
        return unchanged;
    }

    public ReachInterpolationData copyAdvancedForClientTick(boolean incrementLowBound, boolean tickingReliably) {
        ReachInterpolationData copy = new ReachInterpolationData(this);
        copy.tickMovement(incrementLowBound, tickingReliably);
        return copy;
    }

    /**
     * After a Bedrock lerp step: the y the next step starts from, while the shown box keeps the step's; null when it
     * starts from the step's. Monotone, so a range of feet maps to its mapped ends.
     */
    public void dueBedrockStoredFeet(@Nullable DoubleUnaryOperator storedFeet) {
        bedrockStoredFeet = stepped == null ? storedFeet : null;
    }

    public @Nullable DoubleUnaryOperator bedrockStoredFeet() {
        return bedrockStoredFeet;
    }

    /**
     * A Bedrock actor whose step left the position its next lerp starts from where it was keeps showing {@code shown},
     * even at the step that ends the lerp.
     */
    public void holdBedrockShownLocation(SimpleCollisionBox shown) {
        if (stepped != null || interpolationStepsLowBound != interpolationStepsHighBound) return;
        if (heldLocation == null) heldLocation = new SimpleCollisionBox();
        heldLocation.set(shown);
        heldStep = interpolationStepsLowBound;
        invalidateBounds();
        clearSettled();
    }

    /** The steps left after the last one, when the step count is exact; else -1. */
    public int bedrockStepsLeft() {
        if (stepped != null || interpolationStepsLowBound != interpolationStepsHighBound) return -1;
        return getInterpolationSteps() - interpolationStepsLowBound;
    }

    /**
     * Before a Bedrock actor's next lerp step: restarts the remaining steps from the box the last step left, its feet
     * where {@link #dueBedrockStoredFeet} said. True when that moved them.
     */
    public boolean rebaseBedrock(double height) {
        DoubleUnaryOperator storedFeet = bedrockStoredFeet;
        if (storedFeet == null) return false;
        int remaining = bedrockStepsLeft();
        // A finished lerp takes no step; its start feet wait for the next move.
        if (remaining <= 0) return false;
        bedrockStoredFeet = null;
        SimpleCollisionBox current = movementLocationAtStep(interpolationStepsLowBound, new SimpleCollisionBox());
        double lowFeet = current.minY;
        double highFeet = current.maxY - height;
        double storedLow = storedFeet.applyAsDouble(lowFeet);
        double storedHigh = storedFeet.applyAsDouble(highFeet);
        if (storedLow == lowFeet && storedHigh == highFeet) return false;
        startingLocation = current;
        startingLocation.minY = storedLow;
        startingLocation.maxY = storedHigh + height;
        interpolationSteps = remaining;
        interpolationStepsLowBound = 0;
        interpolationStepsHighBound = 0;
        heldStep = -1;
        invalidateBounds();
        clearSettled();
        return true;
    }

    /** Level#getRelativeTickSpeed, by which a stepped interpolation advances each client tick. */
    private float relativeTickSpeed() {
        return Math.max(interpolationPlayer.packetStateData.serverTickRate / 20.0F, 1.0F);
    }

    public void tickMovement(boolean incrementLowBound, boolean tickingReliably) {
        clearSettled();
        if (stepped != null) {
            tickSteppedMovement(relativeTickSpeed());
            currentYaw = stepped.curYaw;
            currentPitch = stepped.curPitch;
            return;
        }
        int steps = getInterpolationSteps();
        int nextHigh = tickingReliably ? Math.min(interpolationStepsHighBound + 1, steps) : steps;
        int nextLow = incrementLowBound ? Math.min(interpolationStepsLowBound + 1, steps) : interpolationStepsLowBound;
        if (nextLow != interpolationStepsLowBound || nextHigh != interpolationStepsHighBound) {
            invalidateBounds();
            this.interpolationStepsLowBound = nextLow;
            this.interpolationStepsHighBound = nextHigh;
        }
    }

    @Override
    public String toString() {
        return "ReachInterpolationData{" + "targetLocation="
                + targetLocation + ", startingLocation="
                + startingLocation + ", currentYaw="
                + currentYaw + ", currentPitch="
                + currentPitch + ", targetYaw="
                + targetYaw + ", targetPitch="
                + targetPitch + ", interpolationStepsLowBound="
                + interpolationStepsLowBound + ", interpolationStepsHighBound="
                + interpolationStepsHighBound + '}';
    }
}
