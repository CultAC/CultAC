package ac.cult.cultac.bedrock.prediction.simulation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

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
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** A move no longer than a float's step at 1 is the last one along its axis. */
public final class BedrockStoppedAxisTest {
    private static final float LAST = Math.ulp(1.0F);
    private static final Vec3d FEET = new Vec3d(0.5D, 64.0D, 0.5D);

    @Test
    public void theGroundStopsAnAxisAfterItsLastMove() {
        Vec3d velocity = after(BedrockCollisionFlags.ON_GROUND, new Vec3d(-LAST, -0.0784F, Math.nextUp(LAST)));

        assertEquals(0.0D, velocity.x(), 0.0D);
        assertNotEquals(0.0D, velocity.z(), 0.0D);
    }

    @Test
    public void soDoesTheAir() {
        Vec3d velocity = after(BedrockCollisionFlags.AIR, new Vec3d(Math.nextUp(LAST), 0.2F, LAST));

        assertNotEquals(0.0D, velocity.x(), 0.0D);
        assertEquals(0.0D, velocity.z(), 0.0D);
    }

    private static Vec3d after(BedrockCollisionFlags flags, Vec3d velocity) {
        var state = BedrockMovementState.fromPhysicalFeet(FEET, velocity, BedrockInputFrame.idle(0L), flags);
        var frame = BedrockInputFrame.idle(1L);
        var floor = PlacedBlockCollision.manual(
                new BlockPosition(0, 63, 0),
                "minecraft:stone",
                "minecraft:stone",
                Map.of(),
                List.of(new WorldCollisionBox(0.0D, 63.0D, 0.0D, 1.0D, 64.0D, 1.0D)));
        var context = new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, new BlockCollisionWorld(List.of(floor))),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);
        var input = new BedrockSimulation.Input(
                state,
                frame,
                frame.intent(),
                BedrockWorldSnapshot.fromContext(context),
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                BedrockMobJumpComponentState.DEFAULT);
        var result = BedrockSimulation.movementTick(input, Vec3d.ZERO).movementResult();
        return BedrockForwardTick.finish(result, result.predictedState())
                .getFirst()
                .velocity();
    }
}
