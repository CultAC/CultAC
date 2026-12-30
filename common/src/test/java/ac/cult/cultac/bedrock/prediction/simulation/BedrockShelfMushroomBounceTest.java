package ac.cult.cultac.bedrock.prediction.simulation;

import static org.junit.Assert.assertEquals;

import ac.cult.cultac.bedrock.prediction.api.BedrockMovementResult;
import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.geometry.WorldCollisionBox;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.AttributeState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.model.EquipmentState;
import ac.cult.cultac.bedrock.prediction.model.Medium;
import ac.cult.cultac.bedrock.prediction.model.MovementModifierState;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockTravelInput;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.List;
import org.junit.Test;

public final class BedrockShelfMushroomBounceTest {
    private static final double SHELF_MUSHROOM_TOP = 0.6875D;

    @Test
    public void shelfMushroomReboundsLikeABed() {
        // A real client landing on a shelf mushroom top (0.6875) at 0.3015347 a tick with 0.1092224 left to it
        // rebounded at about 0.17038, where a plain landing gives -0.0784.
        assertEquals(0.17037888D, bounce(-0.3015347123146057D, 0.10922241D), 1.0E-5D);
    }

    @Test
    public void aFullJumpOntoAShelfMushroomRebounds() {
        // The landing of a jump from the top itself: 0.4448271 a tick with 0.1212883 left, rebound about 0.2694244.
        assertEquals(0.2694244D, bounce(-0.44482710361480715D, 0.12128829956054688D), 1.0E-5D);
    }

    private static double bounce(double fallingVelocityY, double distanceToTop) {
        PlacedBlockCollision mushroom = PlacedBlockCollision.manual(
                new BlockPosition(0, 0, 0),
                "minecraft:shelf_mushroom[age=0,facing=north]",
                "minecraft:shelf_mushroom",
                List.of(new WorldCollisionBox(0.1875D, 0.25D, 0.5625D, 0.8125D, SHELF_MUSHROOM_TOP, 1.0D)));
        BedrockMovementState falling = BedrockMovementState.fromPhysicalFeet(
                new Vec3d(0.5D, SHELF_MUSHROOM_TOP + distanceToTop, 0.75D),
                new Vec3d(0.0D, fallingVelocityY, 0.0D),
                BedrockInputFrame.idle(1L),
                BedrockCollisionFlags.AIR);
        BedrockMovementContext context = new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, new BlockCollisionWorld(List.of(mushroom))),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);

        BedrockMovementResult result = BedrockSimulation.move(
                falling,
                BedrockInputFrame.idle(2L),
                context,
                BedrockTravelInput.ScaffoldingVerticalBranch.SOURCE,
                false,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);

        assertEquals(SHELF_MUSHROOM_TOP, result.predictedPosition().y(), 1.0E-9D);
        return result.predictedVelocity().y();
    }
}
