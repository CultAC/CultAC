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

    /** ElytraTransform glides from the pushed velocity, so a certain fall-flying travel is not pushed here. */
    private static boolean mightBePushed(SimulationContext context) {
        return context.getWorldData().isMightBeInBlock()
                && !(context.usesFallFlyingMovement() && !context.getWorldData().maybeInLiquid());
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
        if (!mightBePushed(context)) return start;
        // LocalPlayer#aiStep pushes out of blocks before LivingEntity#jumpFromGround adds the sprint jump's boost.
        Vec3 added = start.additionOfReason(VelocityTransformer.SPRINT_JUMP_REASON);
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
        return start.with(goodVector, "block pushing");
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
