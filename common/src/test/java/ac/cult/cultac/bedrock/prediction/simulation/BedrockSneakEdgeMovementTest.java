package ac.cult.cultac.bedrock.prediction.simulation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import ac.cult.cultac.bedrock.prediction.api.BedrockMovementResult;
import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.geometry.WorldCollisionBox;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.AttributeState;
import ac.cult.cultac.bedrock.prediction.model.BedrockBoundingBoxMode;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.model.EquipmentState;
import ac.cult.cultac.bedrock.prediction.model.Medium;
import ac.cult.cultac.bedrock.prediction.model.MovementModifierState;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.simulation.collision.BedrockSneakEdgeMovement;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.simulation.travel.BedrockMoveRequest;
import ac.cult.cultac.bedrock.prediction.simulation.travel.BedrockResolvedMove;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class BedrockSneakEdgeMovementTest {
    private static final PlayerDimensionsState SNEAKING = new PlayerDimensionsState(0.6F, 1.5F);
    private static final BedrockInputFrame FRAME = new BedrockInputFrame(
            3174L,
            -137.4837F,
            60.146454F,
            false,
            true,
            false,
            Set.of("ACTOR_SNEAKING", "SNEAK_DOWN", "SNEAK_CURRENT_RAW", "SNEAKING", "ACTOR_POSE_SNAPSHOT"));

    @Test
    public void fullyStoppedEdgeDoesNotCarryHiddenHorizontalVelocity() {
        Vec3d start = new Vec3d(1.3F, 1, 0.5F);
        BedrockMovementState previous = state(
                start, new Vec3d(0.06F, -0.0784F, 0), BedrockCollisionFlags.ON_GROUND, BedrockCoordinateFrame.IDENTITY);
        BlockCollisionWorld world = world(new WorldCollisionBox(0, 0, 0, 1, 1, 1), BedrockCoordinateFrame.IDENTITY);
        // Already outside the shrunk support box: both backoff steps must stop.
        BedrockMovementResult result = simulate(previous, FRAME, world, Vec3d.ZERO);

        assertEquals(
                previous.physicalFeetPosition().x(), result.predictedPosition().x(), 0.0D);
        assertEquals(0.0D, result.predictedVelocity().x(), 0.0D);
        assertFalse(result.predictedState().collisionFlags().horizontalCollision());
    }

    @Test
    public void partialBackoffKeepsMomentumForTheFollowingTick() {
        BlockCollisionWorld world = world(new WorldCollisionBox(0, 0, 0, 1, 1, 1), BedrockCoordinateFrame.IDENTITY);
        Vec3d move = new Vec3d(0.12F, -0.0784F, 0);
        BedrockMovementState previous = state(
                new Vec3d(1.20F, 1, 0.5F), move, BedrockCollisionFlags.ON_GROUND, BedrockCoordinateFrame.IDENTITY);

        BedrockMoveRequest result = adjust(previous, world, SNEAKING, 0.5625D, move);

        assertEquals((double) (0.12F - 0.05F), result.move().x(), 0.0D);
        assertEquals("Partial backoff must not erase velocity", move, result.collisionInputVelocity());
    }

    private static BedrockMoveRequest adjust(
            BedrockMovementState previous,
            BlockCollisionWorld world,
            PlayerDimensionsState dimensions,
            double step,
            Vec3d move) {
        return BedrockSneakEdgeMovement.applyBeforeCollision(
                previous, true, dimensions, step, request(previous, move), world);
    }

    private static BedrockMoveRequest request(BedrockMovementState previous, Vec3d move) {
        return new BedrockMoveRequest(
                new BedrockResolvedMove(false, move, move),
                previous.physicalFeetPosition().add(move));
    }

    private static BedrockMovementState state(
            Vec3d feet, Vec3d velocity, BedrockCollisionFlags flags, BedrockCoordinateFrame origin) {
        return BedrockMovementState.fromPhysicalFeet(
                        feet, velocity, FRAME, flags, flags.onGround() ? Medium.GROUND : Medium.AIR, origin)
                .withPlayerDimensions(BedrockBoundingBoxMode.SNEAKING, SNEAKING, true);
    }

    private static BlockCollisionWorld world(WorldCollisionBox box, BedrockCoordinateFrame origin) {
        return new BlockCollisionWorld(
                List.of(PlacedBlockCollision.manual(
                        new BlockPosition((int) Math.floor(box.minX()), (int) Math.floor(box.minY()), (int)
                                Math.floor(box.minZ())),
                        "minecraft:stone",
                        "minecraft:stone",
                        List.of(box))),
                origin);
    }

    private static BedrockMovementResult simulate(
            BedrockMovementState state, BedrockInputFrame frame, BlockCollisionWorld world, Vec3d control) {
        BedrockMovementContext context = new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, world),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                SNEAKING);
        return BedrockSimulation.movementTick(
                        new BedrockSimulation.Input(
                                state,
                                frame,
                                frame.intent(),
                                BedrockWorldSnapshot.fromContext(context),
                                true,
                                BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                                BedrockMobJumpComponentState.DEFAULT),
                        control)
                .movementResult();
    }
}
