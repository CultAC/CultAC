package ac.cult.cultac.bedrock.prediction.state;

import static org.junit.Assert.assertEquals;

import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import org.junit.Test;

public class BedrockUnsentTicksTest {
    @Test
    public void aDolphinBoostWearsOffOverEachUnsentTick() {
        BedrockMovementState boosted = swimming(1.0D).withDolphinBoost(new BedrockDolphinBoost(25, 32, true));

        assertEquals(new BedrockDolphinBoost(24, 22, false), boosted.afterUnsentTicks(10L, false).dolphinBoost());
        assertEquals(0, boosted.afterUnsentTicks(116L, false).dolphinBoost().effectTicks());
    }

    @Test
    public void aScanThatFallsOnTheFirstUnsentTickFindsTheDolphinNearTheDyingActor() {
        BedrockMovementState due = swimming(1.0D).withDolphinBoost(new BedrockDolphinBoost(1, 0, false));

        assertEquals(new BedrockDolphinBoost(60, 58, false), due.afterUnsentTicks(2L, true).dolphinBoost());
        assertEquals(new BedrockDolphinBoost(60, 0, false), due.afterUnsentTicks(2L, false).dolphinBoost());
    }

    private static BedrockMovementState swimming(double swimAmount) {
        BedrockMovementState initial = BedrockMovementState.fromPhysicalFeet(
                Vec3d.ZERO, Vec3d.ZERO, BedrockInputFrame.idle(0L), BedrockCollisionFlags.AIR);
        return initial.advance(new BedrockMovementUpdate(
                Vec3d.ZERO,
                Vec3d.ZERO,
                BedrockInputFrame.idle(1L),
                BedrockCollisionFlags.AIR,
                initial.boundingBoxMode(),
                initial.playerDimensions(),
                0.0F,
                0L,
                new BedrockMovementUpdate.Glide(false, false),
                swimAmount > 0.0D,
                swimAmount,
                new BedrockMovementUpdate.Riptide(0L, false, 0L),
                new BedrockMovementUpdate.ItemUse(false, 0L)));
    }
}
