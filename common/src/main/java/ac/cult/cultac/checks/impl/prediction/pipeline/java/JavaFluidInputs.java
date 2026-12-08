package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.nmsutil.ClientKeyInput;

/** LocalPlayer#goDownInWater before the aiStep cutoff, then LivingEntity#jumpInLiquid after it. */
public final class JavaFluidInputs {
    private JavaFluidInputs() {}

    private static boolean appliesTo(CultPlayer player, SimulationContext context) {
        return JavaTravelInputs.usesReportedKeys(player, context) && !player.isFlying;
    }

    public static PredVector beforeMovementThreshold(
            CultPlayer player, SimulationContext context, PredVector velocity) {
        if (appliesTo(player, context)
                && player.packetStateData.knownInput.shift()
                && context.getWorldData().isInWater())
            return velocity.add(0, -0.04F, 0, "LocalPlayer#goDownInWater");
        return velocity;
    }

    public static PredVector jumpInLiquid(CultPlayer player, SimulationContext context, PredVector velocity) {
        if (!appliesTo(player, context) || !ClientKeyInput.jumping(player)) return velocity;
        boolean water = context.getWorldData().isInWater();
        boolean lava = context.getWorldData().isInLava();
        if (!water && !lava) return velocity;
        double threshold = context.getPose().eyeHeight * context.getScale() < 0.4D ? 0.0D : 0.4D;
        boolean onGround = context.getLastOnGround().determineOptimistically();
        if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
            // EntityFluidInteraction#getFluidsToJumpIn: any touched fluid deeper than the threshold, which only an
            // entity on the ground has.
            double depth = onGround ? threshold : 0.0D;
            return water && context.getWorldData().getWaterHeight() > depth
                            || lava && context.getWorldData().getLavaHeight() > depth
                    ? velocity.add(0, 0.04F, 0, "LivingEntity#jumpInLiquid")
                    : velocity;
        }
        // LivingEntity#aiStep selects lava's cached height first, even when both tags touch the body.
        double height = lava ? context.getWorldData().getLavaHeight() : context.getWorldData().getWaterHeight();
        boolean waterJump = water && height > 0.0D && !(onGround && height <= threshold);
        boolean lavaJump = !waterJump && lava && !(onGround && height <= threshold);
        return waterJump || lavaJump ? velocity.add(0, 0.04F, 0, "LivingEntity#jumpInLiquid") : velocity;
    }
}
