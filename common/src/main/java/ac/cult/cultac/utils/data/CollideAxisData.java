package ac.cult.cultac.utils.data;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.debug.DebugText;
import java.util.List;
import lombok.AccessLevel;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

@Data
public class CollideAxisData implements DebugText.Recordable {
    CollideResult x;
    CollideResult yPos;
    CollideResult yNeg;
    CollideResult z;
    List<SimpleCollisionBox> unknown;
    // The farthest floor every probe combined into yNeg stopped at; NaN when one of them stopped at none.
    double floorFace = Double.NaN;
    // Bit i: the probes recorded the ceiling faces of pose box i: the first probe's, and the nearest and farthest.
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    int ceilingPoses;
    // Bit i: a probe of pose box i met no ceiling.
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    int ceilingOpen;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    double firstCeiling0, firstCeiling1, firstCeiling2;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    double nearCeiling0, nearCeiling1, nearCeiling2, farCeiling0, farCeiling1, farCeiling2;

    public CollideAxisData(
            CollideResult x, CollideResult yPos, CollideResult yNeg, CollideResult z, List<SimpleCollisionBox> unknown) {
        this.x = x;
        this.yPos = yPos;
        this.yNeg = yNeg;
        this.z = z;
        this.unknown = unknown;
    }

    @Override
    public void appendTo(DebugText.Builder sb) {
        sb.append("CollideAxisData(x=")
                .append(x)
                .append(", yPos=")
                .append(yPos)
                .append(", yNeg=")
                .append(yNeg)
                .append(", z=")
                .append(z)
                .append(", unknown=")
                .appendAll(unknown)
                .append(')');
    }

    @Override
    public String toString() {
        return DebugText.print(this);
    }

    public void setX(CollideResult newX) {
        x = x == null ? newX : x.combine(newX);
    }

    public void setYPos(CollideResult newYPos) {
        ceilingPoses = 0;
        yPos = yPos == null ? newYPos : yPos.combine(newYPos);
    }

    public void setYNeg(CollideResult newYNeg) {
        floorFace = Double.NaN;
        yNeg = yNeg == null ? newYNeg : yNeg.combine(newYNeg);
    }

    public void setZ(CollideResult newZ) {
        z = z == null ? newZ : z.combine(newZ);
    }

    /** {@link #setX} with {@code new CollideResult(likelyCollide, result, side)}, allocating only for the first. */
    public void combineX(boolean likelyCollide, double result, int side) {
        if (x == null) x = new CollideResult(likelyCollide, result, side);
        else x.combine(likelyCollide, result, side);
    }

    public void combineYPos(boolean likelyCollide, double result) {
        if (yPos == null) yPos = new CollideResult(likelyCollide, result);
        else yPos.combine(likelyCollide, result, 0);
    }

    public void combineYNeg(boolean likelyCollide, double result) {
        if (yNeg == null) yNeg = new CollideResult(likelyCollide, result);
        else yNeg.combine(likelyCollide, result, 0);
    }

    public void combineZ(boolean likelyCollide, double result, int side) {
        if (z == null) z = new CollideResult(likelyCollide, result, side);
        else z.combine(likelyCollide, result, side);
    }

    /** {@link #combineYNeg} for a probe that {@code collided} with a face at {@code result} or stopped at none. */
    public void combineYNegFace(boolean collided, double result) {
        floorFace = yNeg == null ? face(collided, result) : fartherFace(floorFace, collided, result);
        combineYNeg(collided, result);
    }

    /**
     * Records a probe of pose box {@code pose} (0 to 2) that met a ceiling face at {@code face}, or none when NaN. A
     * probe records the Y-first step at the start position first, then at most two steps after X and Z, so the first,
     * nearest and farthest faces are every face it records.
     */
    public void combineCeilingFace(int pose, double face) {
        int bit = 1 << pose;
        boolean first = (ceilingPoses & bit) == 0;
        ceilingPoses |= bit;
        if (Double.isNaN(face)) {
            ceilingOpen |= bit;
            if (first) {
                setFirstCeiling(pose, Double.POSITIVE_INFINITY);
                setCeilingFaces(pose, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY);
            }
            return;
        }
        if (first) {
            ceilingOpen &= ~bit;
            setFirstCeiling(pose, face);
            setCeilingFaces(pose, face, face);
        } else {
            setCeilingFaces(pose, Math.min(nearCeiling(pose), face), Math.max(farCeiling(pose), face));
        }
    }

    /** Whether the probes recorded the ceiling faces of every pose box the client may move this tick. */
    public boolean hasCeilingFaces() {
        return ceilingPoses != 0;
    }

    /**
     * The end of a rise of {@code rise} closest to {@code target} among those Shapes#collide gives the recorded pose
     * boxes: the rise itself where a box met no ceiling, else the rise stopped at one of the box's faces.
     */
    public double closestCeilingEnd(double rise, double target) {
        double best = Double.NaN;
        for (int pose = 0; pose < 3; pose++) {
            int bit = 1 << pose;
            if ((ceilingPoses & bit) == 0) continue;
            if ((ceilingOpen & bit) != 0) best = closer(best, rise, target);
            double first = firstCeiling(pose);
            if (first != Double.POSITIVE_INFINITY) best = closer(best, Math.min(rise, first), target);
            double near = nearCeiling(pose);
            if (near != Double.POSITIVE_INFINITY) best = closer(best, Math.min(rise, near), target);
            double far = farCeiling(pose);
            if (far != Double.NEGATIVE_INFINITY) best = closer(best, Math.min(rise, far), target);
        }
        return Double.isNaN(best) ? rise : best;
    }

    private static double closer(double best, double end, double target) {
        return Double.isNaN(best) || Math.abs(end - target) < Math.abs(best - target) ? end : best;
    }

    private double firstCeiling(int pose) {
        return pose == 0 ? firstCeiling0 : pose == 1 ? firstCeiling1 : firstCeiling2;
    }

    private void setFirstCeiling(int pose, double face) {
        switch (pose) {
            case 0 -> firstCeiling0 = face;
            case 1 -> firstCeiling1 = face;
            default -> firstCeiling2 = face;
        }
    }

    private double nearCeiling(int pose) {
        return pose == 0 ? nearCeiling0 : pose == 1 ? nearCeiling1 : nearCeiling2;
    }

    private double farCeiling(int pose) {
        return pose == 0 ? farCeiling0 : pose == 1 ? farCeiling1 : farCeiling2;
    }

    private void setCeilingFaces(int pose, double near, double far) {
        switch (pose) {
            case 0 -> {
                nearCeiling0 = near;
                farCeiling0 = far;
            }
            case 1 -> {
                nearCeiling1 = near;
                farCeiling1 = far;
            }
            default -> {
                nearCeiling2 = near;
                farCeiling2 = far;
            }
        }
    }

    private static double face(boolean collided, double result) {
        return collided ? result : Double.NaN;
    }

    private static double fartherFace(double face, boolean collided, double result) {
        if (!collided || Double.isNaN(face)) return Double.NaN;
        return Math.abs(result) > Math.abs(face) ? result : face;
    }

    public boolean couldCollideHorizontally() {
        return x.isLikelyCollide() || z.isLikelyCollide();
    }

    /**
     * Collision data safe to share between players: every mutator of it and of its results throws, and its unknown
     * list is empty and unmodifiable.
     */
    public static CollideAxisData immutable(CollideResult x, CollideResult yPos, CollideResult yNeg, CollideResult z) {
        return new ImmutableCollideAxisData(
                ImmutableCollideResult.of(x),
                ImmutableCollideResult.of(yPos),
                ImmutableCollideResult.of(yNeg),
                ImmutableCollideResult.of(z));
    }

    private static final class ImmutableCollideAxisData extends CollideAxisData {
        ImmutableCollideAxisData(CollideResult x, CollideResult yPos, CollideResult yNeg, CollideResult z) {
            super(x, yPos, yNeg, z, List.of());
        }

        @Override
        public void setX(CollideResult newX) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setYPos(CollideResult newYPos) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setYNeg(CollideResult newYNeg) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setZ(CollideResult newZ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setUnknown(List<SimpleCollisionBox> unknown) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void combineX(boolean likelyCollide, double result, int side) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void combineYPos(boolean likelyCollide, double result) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void combineYNeg(boolean likelyCollide, double result) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void combineZ(boolean likelyCollide, double result, int side) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * Collision data its owner fills again for each probe: a result it combines into the first time stands in for a new
     * one, so nothing read from it may outlive the next {@link #reset}.
     */
    public static final class Reusable extends CollideAxisData {
        private final CollideResult spareX = new CollideResult(false, 0.0D);
        private final CollideResult spareYPos = new CollideResult(false, 0.0D);
        private final CollideResult spareYNeg = new CollideResult(false, 0.0D);
        private final CollideResult spareZ = new CollideResult(false, 0.0D);

        public Reusable() {
            super(null, null, null, null, List.of());
        }

        /** This with every axis unset and no unknown boxes, as {@code new CollideAxisData(null, ..., List.of())}. */
        public Reusable reset() {
            x = null;
            yPos = null;
            yNeg = null;
            z = null;
            unknown = List.of();
            floorFace = Double.NaN;
            ceilingPoses = 0;
            ceilingOpen = 0;
            return this;
        }

        @Override
        public void combineX(boolean likelyCollide, double result, int side) {
            if (x == null) x = spareX.reset(likelyCollide, result, side);
            else x.combine(likelyCollide, result, side);
        }

        @Override
        public void combineYPos(boolean likelyCollide, double result) {
            if (yPos == null) yPos = spareYPos.reset(likelyCollide, result, 0);
            else yPos.combine(likelyCollide, result, 0);
        }

        @Override
        public void combineYNeg(boolean likelyCollide, double result) {
            if (yNeg == null) yNeg = spareYNeg.reset(likelyCollide, result, 0);
            else yNeg.combine(likelyCollide, result, 0);
        }

        @Override
        public void combineZ(boolean likelyCollide, double result, int side) {
            if (z == null) z = spareZ.reset(likelyCollide, result, side);
            else z.combine(likelyCollide, result, side);
        }
    }

    private static final class ImmutableCollideResult extends CollideResult {
        private ImmutableCollideResult(CollideResult result) {
            super(result.isLikelyCollide, result.result, result.side);
            farthestPositiveFace = result.farthestPositiveFace;
            farthestNegativeFace = result.farthestNegativeFace;
        }

        static CollideResult of(CollideResult result) {
            return result == null ? null : new ImmutableCollideResult(result);
        }

        @Override
        public void setLikelyCollide(boolean isLikelyCollide) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setResult(double result) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setSide(int side) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CollideResult combine(CollideResult newResult) {
            throw new UnsupportedOperationException();
        }

        @Override
        CollideResult combine(boolean newLikelyCollide, double newResult, int newSide) {
            throw new UnsupportedOperationException();
        }
    }

    @Data
    public static class CollideResult implements DebugText.Recordable {
        boolean isLikelyCollide;
        double result;
        // Direction (+1/-1) the horizontal result was probed in, since a flush result of 0 has no sign; 0 if unknown.
        int side;
        // The farthest face a combined probe stopped at on the positive and on the negative side; NaN when none did.
        @Setter(AccessLevel.NONE)
        @EqualsAndHashCode.Exclude
        double farthestPositiveFace = Double.NaN;

        @Setter(AccessLevel.NONE)
        @EqualsAndHashCode.Exclude
        double farthestNegativeFace = Double.NaN;

        public CollideResult(boolean isLikelyCollide, double result, int side) {
            reset(isLikelyCollide, result, side);
        }

        public CollideResult(boolean isLikelyCollide, double result) {
            this(isLikelyCollide, result, 0);
        }

        /** The farthest face a probe combined into this one stopped at on {@code side}'s side; NaN when none did. */
        public double farthestFace(int side) {
            return side > 0 ? farthestPositiveFace : side < 0 ? farthestNegativeFace : Double.NaN;
        }

        @Override
        public void appendTo(DebugText.Builder sb) {
            sb.append(isLikelyCollide).append(' ').append(result);
        }

        @Override
        public String toString() {
            return isLikelyCollide + " " + result;
        }

        public CollideResult combine(CollideResult newResult) {
            combine(newResult.isLikelyCollide, newResult.result, newResult.side);
            farthestPositiveFace = farther(farthestPositiveFace, newResult.farthestPositiveFace);
            farthestNegativeFace = farther(farthestNegativeFace, newResult.farthestNegativeFace);
            return this;
        }

        private CollideResult reset(boolean isLikelyCollide, double result, int side) {
            this.isLikelyCollide = isLikelyCollide;
            this.result = result;
            this.side = side;
            farthestPositiveFace = side > 0 ? result : Double.NaN;
            farthestNegativeFace = side < 0 ? result : Double.NaN;
            return this;
        }

        private static double farther(double face, double other) {
            if (Double.isNaN(face)) return other;
            if (Double.isNaN(other)) return face;
            return Math.abs(other) > Math.abs(face) ? other : face;
        }

        CollideResult combine(boolean newLikelyCollide, double newResult, int newSide) {
            if (newSide > 0) farthestPositiveFace = farther(farthestPositiveFace, newResult);
            if (newSide < 0) farthestNegativeFace = farther(farthestNegativeFace, newResult);
            boolean ourSideCollided = side != 0 || isLikelyCollide;
            boolean newSideCollided = newSide != 0 || newLikelyCollide;
            isLikelyCollide = isLikelyCollide || newLikelyCollide;
            boolean areWeGreater = Math.abs(result) > Math.abs(newResult);
            if (areWeGreater) {
                side = newSide;
            } else if (Math.abs(result) == Math.abs(newResult) && side != newSide) {
                // A probe that stopped at no face gives no side; only two faces of the same reach conflict.
                if (!ourSideCollided) side = newSide;
                else if (newSideCollided) side = 0;
            }
            result = areWeGreater ? newResult : result;
            return this;
        }

        public double inMovementSpace(double stuckSpeedMultiplier) {
            return result * stuckSpeedMultiplier;
        }
    }
}
