package ac.cult.cultac.utils.data;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.debug.DebugText;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

@Data
public class CollideAxisData implements DebugText.Recordable {
    CollideResult x;
    CollideResult yPos;
    CollideResult yNeg;
    CollideResult z;
    List<SimpleCollisionBox> unknown;
    // The farthest floor every probe combined into yNeg stopped at; NaN when one of them stopped at none.
    double floorFace = Double.NaN;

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
        private ImmutableCollideResult(boolean isLikelyCollide, double result, int side) {
            super(isLikelyCollide, result, side);
        }

        static CollideResult of(CollideResult result) {
            return result == null
                    ? null
                    : new ImmutableCollideResult(result.isLikelyCollide, result.result, result.side);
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

    @AllArgsConstructor
    @Data
    public static class CollideResult implements DebugText.Recordable {
        boolean isLikelyCollide;
        double result;
        // Direction (+1/-1) the horizontal result was probed in, since a flush result of 0 has no sign; 0 if unknown.
        int side;

        public CollideResult(boolean isLikelyCollide, double result) {
            this(isLikelyCollide, result, 0);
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
            return combine(newResult.isLikelyCollide, newResult.result, newResult.side);
        }

        private CollideResult reset(boolean isLikelyCollide, double result, int side) {
            this.isLikelyCollide = isLikelyCollide;
            this.result = result;
            this.side = side;
            return this;
        }

        CollideResult combine(boolean newLikelyCollide, double newResult, int newSide) {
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
