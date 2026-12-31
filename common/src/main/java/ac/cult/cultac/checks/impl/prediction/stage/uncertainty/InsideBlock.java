package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

public class InsideBlock implements UncertaintyHandler {
    /** The clients whose LocalPlayer#moveTowardsClosestSpace the escape bounds follow; others keep the ±0.1 box. */
    private static final Set<ClientVersion> ESCAPE_BOUNDED =
            EnumSet.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !mightBePushed(context);
    }

    /** VelocityTransformer pushes the start of a glide, so a certain fall-flying travel is not pushed here. */
    private static boolean mightBePushed(SimulationContext context) {
        return context.getWorldData().isMightBeInBlock()
                && !(context.usesFallFlyingMovement() && !context.getWorldData().maybeInLiquid());
    }

    /** The shove a trace holds beside its travel stays whatever deltaMovement the push out of a block sets. */
    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            MovementTrace trace,
            Vec3 end) {
        // CollisionModifier leaves the shove out of the extents, whose position form is positionInto.
        boolean extent = valid != null && valid.isTestingMaxStartingVelExtents(end);
        Vec3 shove = extent ? Vec3.ZERO : trace.collisionBaseOffset();
        return trace.withPosition(pushOut(context, trace.position(), end, shove));
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector start,
            Vec3 end) {
        return pushOut(context, start, end, Vec3.ZERO);
    }

    private static PredVector pushOut(SimulationContext context, PredVector start, Vec3 end, Vec3 shove) {
        if (!mightBePushed(context)) return start;
        // LocalPlayer#aiStep pushes out of blocks before LivingEntity#jumpFromGround adds the sprint jump's boost.
        Vec3 added = start.additionOfReason(VelocityTransformer.SPRINT_JUMP_REASON)
                .add(shove);
        PredVector pushed = push(context, start, end, added);
        FluidPush.Current current = FluidPush.currentAt(start);
        if (current == null) return pushed;
        // Entity#baseTick's current precedes the push, so the axis LocalPlayer#moveTowardsClosestSpace leaves alone
        // keeps its whole share of it, whatever the share of the axis it sets was.
        PredVector nearest = pushed;
        if (pushed.x != start.x) {
            nearest = nearer(nearest, push(context, current.along(false, start.y, end), end, added), end);
        }
        if (pushed.z != start.z) {
            nearest = nearer(nearest, push(context, current.along(true, start.y, end), end, added), end);
        }
        return nearest;
    }

    private static PredVector nearer(PredVector first, PredVector second, Vec3 end) {
        return second.distanceToSqr(end) < first.distanceToSqr(end) ? second : first;
    }

    private static PredVector push(SimulationContext context, PredVector start, Vec3 end, Vec3 added) {
        if (!ESCAPE_BOUNDED.contains(context.getVersion())) return apply(start, end, true, added);
        int escapes = context.getWorldData().getClosestSpaceEscapes();
        Vec3 goodVector = VectorUtils.cutBoxToVector(
                end,
                new SimpleCollisionBox(
                        low(start.x, added.x, escapes, WorldData.ESCAPE_WEST, WorldData.ESCAPE_EAST),
                        start.y,
                        low(start.z, added.z, escapes, WorldData.ESCAPE_NORTH, WorldData.ESCAPE_SOUTH),
                        high(start.x, added.x, escapes, WorldData.ESCAPE_WEST, WorldData.ESCAPE_EAST),
                        start.y,
                        high(start.z, added.z, escapes, WorldData.ESCAPE_NORTH, WorldData.ESCAPE_SOUTH)));
        return new Pushed(start, goodVector, added, escapes);
    }

    /**
     * A velocity cut from the box of {@link #low} and {@link #high} towards the target. The box spans what
     * LocalPlayer#moveTowardsClosestSpace can leave on each axis; {@link #outcomesX} and {@link #outcomesZ} are the
     * values it leaves.
     */
    public static final class Pushed extends PredVector {
        private final PredVector before;
        private final Vec3 added;
        private final int escapes;

        Pushed(PredVector before, Vec3 pushed, Vec3 added, int escapes) {
            super(pushed, before, "block pushing");
            this.before = before;
            this.added = added;
            this.escapes = escapes;
        }

        public PredVector before() {
            return before;
        }

        /** The carried x, or 0.1 towards each free x neighbor plus what is added after the push. */
        public double[] outcomesX() {
            return outcomes(before.x, added.x, WorldData.ESCAPE_WEST, WorldData.ESCAPE_EAST);
        }

        /** The carried z, or 0.1 towards each free z neighbor plus what is added after the push. */
        public double[] outcomesZ() {
            return outcomes(before.z, added.z, WorldData.ESCAPE_NORTH, WorldData.ESCAPE_SOUTH);
        }

        private double[] outcomes(double velocity, double added, int negative, int positive) {
            double[] values = new double[3];
            int count = 0;
            values[count++] = velocity;
            if ((escapes & negative) != 0) values[count++] = added - 0.1;
            if ((escapes & positive) != 0) values[count++] = added + 0.1;
            return Arrays.copyOf(values, count);
        }
    }

    /**
     * LocalPlayer#moveTowardsClosestSpace sets an axis to 0.1 towards a free neighbor or keeps it, so the axis spans
     * the kept velocity and the 0.1 steps towards the escapes on that axis.
     */
    private static double low(double velocity, double added, int escapes, int negative, int positive) {
        double low = velocity;
        if ((escapes & negative) != 0) low = Math.min(low, added - 0.1);
        if ((escapes & positive) != 0) low = Math.min(low, added + 0.1);
        return low;
    }

    private static double high(double velocity, double added, int escapes, int negative, int positive) {
        double high = velocity;
        if ((escapes & negative) != 0) high = Math.max(high, added - 0.1);
        if ((escapes & positive) != 0) high = Math.max(high, added + 0.1);
        return high;
    }

    @Override
    public void positionInto(
            double[] xyz,
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector carrier,
            double endX,
            double endY,
            double endZ) {
        boolean mightBePushed = mightBePushed(context);
        // No handler with a position form records the sprint jump's reason, so the lineage since carrier holds none.
        Vec3 addedAfterPush = carrier.additionOfReason(VelocityTransformer.SPRINT_JUMP_REASON);
        if (mightBePushed && !ESCAPE_BOUNDED.contains(context.getVersion())) {
            double x = xyz[0];
            double y = xyz[1];
            double z = xyz[2];
            double allowedX = CultMath.clamp(endX, addedAfterPush.x - 0.1, addedAfterPush.x + 0.1);
            double allowedY = CultMath.clamp(endY, y, y);
            double allowedZ = CultMath.clamp(endZ, addedAfterPush.z - 0.1, addedAfterPush.z + 0.1);
            xyz[0] = CultMath.clamp(endX, Math.min(x, allowedX), Math.max(x, allowedX));
            xyz[1] = CultMath.clamp(endY, Math.min(y, allowedY), Math.max(y, allowedY));
            xyz[2] = CultMath.clamp(endZ, Math.min(z, allowedZ), Math.max(z, allowedZ));
        } else if (mightBePushed) {
            int escapes = context.getWorldData().getClosestSpaceEscapes();
            double x = xyz[0];
            double z = xyz[2];
            xyz[0] = CultMath.clamp(
                    endX,
                    low(x, addedAfterPush.x, escapes, WorldData.ESCAPE_WEST, WorldData.ESCAPE_EAST),
                    high(x, addedAfterPush.x, escapes, WorldData.ESCAPE_WEST, WorldData.ESCAPE_EAST));
            xyz[2] = CultMath.clamp(
                    endZ,
                    low(z, addedAfterPush.z, escapes, WorldData.ESCAPE_NORTH, WorldData.ESCAPE_SOUTH),
                    high(z, addedAfterPush.z, escapes, WorldData.ESCAPE_NORTH, WorldData.ESCAPE_SOUTH));
        }
    }

    public static PredVector apply(PredVector start, Vec3 end, boolean mightBePushed) {
        return apply(start, end, mightBePushed, Vec3.ZERO);
    }

    private static PredVector apply(PredVector start, Vec3 end, boolean mightBePushed, Vec3 addedAfterPush) {
        if (mightBePushed) {
            Vec3 movementsAllowed = VectorUtils.cutBoxToVector(
                    end,
                    new SimpleCollisionBox(
                            addedAfterPush.x - 0.1,
                            start.y,
                            addedAfterPush.z - 0.1,
                            addedAfterPush.x + 0.1,
                            start.y,
                            addedAfterPush.z + 0.1));
            Vec3 goodVector = VectorUtils.cutBoxToVector(end, new SimpleCollisionBox(start, movementsAllowed).sort());
            return start.with(goodVector, "block pushing");
        }
        return start;
    }
}
