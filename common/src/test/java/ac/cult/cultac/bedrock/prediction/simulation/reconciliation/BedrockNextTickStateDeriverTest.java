package ac.cult.cultac.bedrock.prediction.simulation.reconciliation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import ac.cult.cultac.bedrock.prediction.api.BedrockMovementResult;
import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.geometry.WorldCollisionBox;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.AttributeState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.model.BlockMovementSlowdownState;
import ac.cult.cultac.bedrock.prediction.model.EquipmentState;
import ac.cult.cultac.bedrock.prediction.model.Medium;
import ac.cult.cultac.bedrock.prediction.model.MovementModifierState;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.simulation.BedrockSimulation;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockClimbMovement;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockLiquidVerticalMovement;
import ac.cult.cultac.bedrock.prediction.simulation.postmove.BedrockLiquidClimbOutMovement;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.HoneySlideState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.List;
import org.junit.Test;

public final class BedrockNextTickStateDeriverTest {
    private static final Vec3d POSITION = new Vec3d(0.5D, 64.0D, 0.5D);
    private static final Vec3d ZERO = new Vec3d(0.0D, 0.0D, 0.0D);

    @Test
    public void lavaTravelDragsAcceptedDiffWhileActorGlidingRemainsActive() {
        Vec3d acceptedDiff = new Vec3d(-0.064849853515625D, -0.100860595703125D, 0.1639251708984375D);
        BedrockMovementState source = state(
                        POSITION.add(acceptedDiff), acceptedDiff, BedrockCollisionFlags.AIR, Medium.LAVA)
                .withGliding(true);
        BedrockMovementState previous = state(
                        POSITION,
                        new Vec3d(-0.1190185546875D, -0.161712646484375D, 0.29013824462890625D),
                        BedrockCollisionFlags.AIR,
                        Medium.LAVA)
                .withGliding(true);
        BedrockMovementResult result = movementResult(
                previous,
                source,
                source.physicalFeetPosition(),
                context(Medium.LAVA, BlockCollisionWorld.EMPTY),
                BedrockLiquidVerticalMovement.LAVA_FRICTION,
                false,
                false);

        List<BedrockNextTickStateDeriver.DerivedState> states =
                BedrockNextTickStateDeriver.withAcceptedDiff(result, List.of(source), acceptedDiff);

        assertEquals(1, states.size());
        BedrockMovementState carried = states.getFirst().state();
        assertTrue(carried.gliding());
        assertEquals(
                acceptedDiff.x() * BedrockLiquidVerticalMovement.LAVA_FRICTION,
                carried.velocity().x(),
                0.0D);
        assertEquals(
                BedrockLiquidVerticalMovement.lavaNextTickVelocityY(acceptedDiff.y(), true),
                carried.velocity().y(),
                0.0D);
        assertEquals(
                acceptedDiff.z() * BedrockLiquidVerticalMovement.LAVA_FRICTION,
                carried.velocity().z(),
                0.0D);
    }

    @Test
    public void selectedZCollisionCannotZeroXCarryVelocity() {
        Vec3d acceptedDiff = new Vec3d(0.12D, -0.08D, -0.2D);
        BedrockMovementState source = state(POSITION, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementResult result = movementResult(source, source, context(Medium.AIR, BlockCollisionWorld.EMPTY));

        List<BedrockNextTickStateDeriver.DerivedState> states =
                BedrockNextTickStateDeriver.withAcceptedDiff(result, List.of(source), acceptedDiff, false, true);

        assertEquals(2, states.size());
        assertFalse(hasVelocityXZ(states, 0.0D, acceptedDiff.z()));
        assertTrue(hasVelocityXZ(states, acceptedDiff.x(), 0.0D));
    }

    @Test
    public void acceptedEndpointWaterRebuildsNextTickTravelBranch() {
        BlockCollisionWorld waterWorld = new BlockCollisionWorld(List.of(PlacedBlockCollision.manual(
                new BlockPosition(0, 64, 0), "minecraft:water[level=0]", "minecraft:water", List.of())));
        Vec3d acceptedPosition = POSITION;
        Vec3d predictedPosition = new Vec3d(POSITION.x(), POSITION.y(), POSITION.z() + 1.0D);
        BedrockMovementState previous = state(POSITION, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState predicted = state(predictedPosition, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState acceptedSource = state(acceptedPosition, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                movementResult(previous, predicted, context(Medium.AIR, waterWorld)), List.of(acceptedSource), ZERO);

        assertEquals(1, states.size());
        assertTrue(states.getFirst().state().waterTravelFlag());
        assertEquals(Medium.WATER, states.getFirst().state().movementBranch());
    }

    @Test
    public void recordedLiquidClimbOutAddsOnlySwimHopAndBaseStates() {
        BedrockCollisionFlags flags = BedrockCollisionFlags.AIR.withLiquidClimbOut(true);
        BedrockMovementState source = state(POSITION, ZERO, flags, Medium.WATER);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                movementResult(source, source, context(Medium.WATER, BlockCollisionWorld.EMPTY)),
                List.of(source),
                ZERO);

        assertEquals(2, states.size());
        assertTrue(hasVelocityY(states, BedrockLiquidClimbOutMovement.CLIMB_OUT_VELOCITY_Y));
        assertTrue(
                states.stream().anyMatch(state -> state.state().collisionFlags().liquidClimbOut()));
        assertTrue(states.stream()
                .anyMatch(state -> !state.state().collisionFlags().liquidClimbOut()));
    }

    @Test
    public void freshClimbableBoundaryProducesOneCycleContactCarry() {
        BlockCollisionWorld ladderWorld = new BlockCollisionWorld(List.of(PlacedBlockCollision.manual(
                new BlockPosition(1, 64, 0), "minecraft:ladder", "minecraft:ladder", List.of())));
        Vec3d previousPosition = POSITION;
        Vec3d acceptedPosition = new Vec3d(1.5D, 64.0D, 0.5D);
        Vec3d acceptedDiff = acceptedPosition.subtract(previousPosition);
        BedrockMovementState previous = state(previousPosition, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState accepted = state(acceptedPosition, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                movementResult(previous, accepted, context(Medium.AIR, ladderWorld)), List.of(accepted), acceptedDiff);

        assertEquals(2, states.size());
        assertTrue(states.stream()
                .anyMatch(state -> state.state().climbableContact().climbing()));
        assertTrue(states.stream()
                .anyMatch(state -> !state.state().climbableContact().climbing()));
    }

    @Test
    public void horizontalCollisionOnClimbableAddsOnlyNamedClimbableVelocityState() {
        BlockCollisionWorld ladderWorld = new BlockCollisionWorld(List.of(PlacedBlockCollision.manual(
                new BlockPosition(0, 64, 0), "minecraft:ladder", "minecraft:ladder", List.of())));
        BedrockCollisionFlags flags = new BedrockCollisionFlags(false, true, false);
        BedrockMovementState source = state(POSITION, ZERO, flags, Medium.AIR);
        Vec3d acceptedDiff = new Vec3d(0.0D, -0.2D, 0.0D);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                movementResult(source, source, context(Medium.AIR, ladderWorld)), List.of(source), acceptedDiff);

        assertEquals(2, states.size());
        assertTrue(hasVelocityY(states, BedrockClimbMovement.LADDER_ASCEND_VELOCITY));
        for (BedrockNextTickStateDeriver.DerivedState state : states) {
            assertSame(source, state.lineageState());
        }
    }

    @Test
    public void predictedAutoClimbAddsOnlyNamedClimbableVelocityState() {
        BedrockMovementState source = state(POSITION, ZERO, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState predicted = source.withAutoClimbTravel(true);
        Vec3d acceptedDiff = new Vec3d(0.0D, 0.1D, 0.0D);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                movementResult(source, predicted, context(Medium.AIR, BlockCollisionWorld.EMPTY)),
                List.of(source),
                acceptedDiff);

        assertEquals(2, states.size());
        assertTrue(hasVelocityY(states, BedrockClimbMovement.LADDER_ASCEND_VELOCITY));
        for (BedrockNextTickStateDeriver.DerivedState state : states) {
            assertSame(source, state.lineageState());
        }
    }

    @Test
    public void acceptedStoneSideOfSlimeBoundaryDoesNotRetainCandidateBounce() {
        BlockCollisionWorld world = stoneSlimeBoundaryWorld();
        Vec3d previousPosition = new Vec3d(297.4566345214844D, 82.0D, -92.2D);
        Vec3d acceptedPosition = new Vec3d(297.4566345214844D, 82.0D, -92.01184844970703D);
        Vec3d acceptedDiff = acceptedPosition.subtract(previousPosition);
        Vec3d fallingVelocity = new Vec3d(0.0D, -0.4D, 0.0D);
        BedrockMovementState previous = state(previousPosition, fallingVelocity, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState candidateBounce = state(
                acceptedPosition,
                new Vec3d(0.0D, 0.37840333580970764D, 0.0D),
                BedrockCollisionFlags.ON_GROUND,
                Medium.AIR);
        BedrockMovementState acceptedSource =
                state(acceptedPosition, acceptedDiff, BedrockCollisionFlags.ON_GROUND, Medium.AIR);
        BedrockMovementResult result = movementResult(
                previous,
                candidateBounce,
                previousPosition.add(new Vec3d(acceptedDiff.x(), fallingVelocity.y(), acceptedDiff.z())),
                context(Medium.AIR, world),
                1.0D,
                true);

        List<BedrockNextTickStateDeriver.DerivedState> states =
                BedrockNextTickStateDeriver.withAcceptedDiff(result, List.of(acceptedSource), acceptedDiff);

        assertEquals(1, states.size());
        assertEquals(
                BedrockNextTickStateDeriver.airDraggedVelocityWithGravity(0.0D),
                states.getFirst().state().velocity().y(),
                0.0D);
    }

    @Test
    public void acceptedSlimeSideOfBoundaryAppliesBounce() {
        BlockCollisionWorld world = stoneSlimeBoundaryWorld();
        Vec3d previousPosition = new Vec3d(297.4566345214844D, 82.0D, -91.8D);
        Vec3d acceptedPosition = new Vec3d(297.4566345214844D, 82.0D, -91.98815155029297D);
        Vec3d acceptedDiff = acceptedPosition.subtract(previousPosition);
        Vec3d fallingVelocity = new Vec3d(0.0D, -0.4D, 0.0D);
        BedrockMovementState previous = state(previousPosition, fallingVelocity, BedrockCollisionFlags.AIR, Medium.AIR);
        BedrockMovementState predicted = state(acceptedPosition, ZERO, BedrockCollisionFlags.ON_GROUND, Medium.AIR);
        BedrockMovementState acceptedSource =
                state(acceptedPosition, acceptedDiff, BedrockCollisionFlags.ON_GROUND, Medium.AIR);
        BedrockMovementResult result = movementResult(
                previous,
                predicted,
                previousPosition.add(new Vec3d(acceptedDiff.x(), fallingVelocity.y(), acceptedDiff.z())),
                context(Medium.AIR, world),
                1.0D,
                false);

        List<BedrockNextTickStateDeriver.DerivedState> states =
                BedrockNextTickStateDeriver.withAcceptedDiff(result, List.of(acceptedSource), acceptedDiff);

        assertEquals(1, states.size());
        assertTrue(states.getFirst().state().velocity().y() > 0.0D);
    }

    @Test
    public void selectedUnknownCollisionStepCommitsVerticalCollisionState() {
        Vec3d previousPosition = new Vec3d(310.19219970703125D, 82.18250274658203D, -114.26569366455078D);
        Vec3d acceptedDiff = new Vec3d(0.0323486328125D, 0.4174957275390625D, 0.01369476318359375D);
        Vec3d acceptedPosition = previousPosition.add(acceptedDiff);
        BedrockMovementState previous = state(
                previousPosition,
                new Vec3d(0.032342103335940925D, -0.07840000092983246D, 0.013696655817693682D),
                BedrockCollisionFlags.ON_GROUND,
                Medium.GROUND);
        BedrockMovementState predicted = state(previousPosition, ZERO, BedrockCollisionFlags.ON_GROUND, Medium.GROUND);
        BedrockMovementState acceptedSource =
                state(acceptedPosition, acceptedDiff, BedrockCollisionFlags.ON_GROUND, Medium.GROUND);
        BedrockMovementResult result = movementResult(
                previous,
                predicted,
                previousPosition.add(new Vec3d(acceptedDiff.x(), -0.07840000092983246D, acceptedDiff.z())),
                context(Medium.AIR, BlockCollisionWorld.EMPTY),
                1.0D,
                false);

        List<BedrockNextTickStateDeriver.DerivedState> states = BedrockNextTickStateDeriver.withAcceptedDiff(
                result, List.of(acceptedSource), acceptedDiff, false, false, true);

        assertEquals(1, states.size());
        assertEquals(
                BedrockNextTickStateDeriver.airDraggedVelocityWithGravity(0.0D),
                states.getFirst().state().velocity().y(),
                0.0D);
        assertTrue(states.getFirst().state().collisionFlags().verticalCollision());
    }

    private static BlockCollisionWorld stoneSlimeBoundaryWorld() {
        return blockWorld(fullBlock(297, 81, -93, "minecraft:stone"), fullBlock(297, 81, -92, "minecraft:slime_block"));
    }

    private static PlacedBlockCollision fullBlock(int x, int y, int z, String block) {
        return PlacedBlockCollision.manual(
                new BlockPosition(x, y, z),
                block,
                block,
                List.of(new WorldCollisionBox(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)));
    }

    private static boolean hasVelocityY(List<BedrockNextTickStateDeriver.DerivedState> states, double velocityY) {
        return states.stream()
                .anyMatch(state -> Math.abs(state.state().velocity().y() - velocityY) <= 1.0E-12D);
    }

    private static boolean hasVelocityXZ(
            List<BedrockNextTickStateDeriver.DerivedState> states, double velocityX, double velocityZ) {
        return states.stream()
                .anyMatch(state -> Math.abs(state.state().velocity().x() - velocityX) <= 1.0E-12D
                        && Math.abs(state.state().velocity().z() - velocityZ) <= 1.0E-12D);
    }

    private static BlockCollisionWorld blockWorld(PlacedBlockCollision... blocks) {
        return new BlockCollisionWorld(List.of(blocks));
    }

    private static PlacedBlockCollision fullBlock(int x, int y, int z) {
        return PlacedBlockCollision.manual(
                new BlockPosition(x, y, z),
                "minecraft:stone",
                "minecraft:stone",
                List.of(new WorldCollisionBox(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)));
    }

    private static BedrockMovementState state(
            Vec3d position, Vec3d velocity, BedrockCollisionFlags flags, Medium movementBranch) {
        return BedrockMovementState.fromPhysicalFeet(
                position, velocity, BedrockInputFrame.idle(0L), flags, movementBranch);
    }

    private static BedrockMovementState state(
            Vec3d position,
            Vec3d velocity,
            BedrockInputFrame frame,
            BedrockCollisionFlags flags,
            Medium movementBranch) {
        return BedrockMovementState.fromPhysicalFeet(position, velocity, frame, flags, movementBranch);
    }

    private static BedrockMovementResult movementResult(
            BedrockMovementState previous, BedrockMovementState predicted, BedrockMovementContext context) {
        return movementResult(previous, predicted, context, false);
    }

    private static BedrockMovementResult movementResult(
            BedrockMovementState previous,
            BedrockMovementState predicted,
            BedrockMovementContext context,
            boolean standingBounceBounced) {
        return movementResult(
                previous, predicted, predicted.physicalFeetPosition(), context, 1.0D, standingBounceBounced);
    }

    private static BedrockMovementResult movementResult(
            BedrockMovementState previous,
            BedrockMovementState predicted,
            Vec3d rawPredictedPosition,
            BedrockMovementContext context,
            double horizontalFriction) {
        return movementResult(previous, predicted, rawPredictedPosition, context, horizontalFriction, false);
    }

    private static BedrockMovementResult movementResult(
            BedrockMovementState previous,
            BedrockMovementState predicted,
            Vec3d rawPredictedPosition,
            BedrockMovementContext context,
            double horizontalFriction,
            boolean standingBounceBounced) {
        return movementResult(
                previous, predicted, rawPredictedPosition, context, horizontalFriction, standingBounceBounced, false);
    }

    private static BedrockMovementResult movementResult(
            BedrockMovementState previous,
            BedrockMovementState predicted,
            Vec3d rawPredictedPosition,
            BedrockMovementContext context,
            double horizontalFriction,
            boolean standingBounceBounced,
            boolean selectedGlidingTravel) {
        return new BedrockMovementResult(
                previous,
                context,
                context,
                predicted,
                rawPredictedPosition,
                previous.velocity(),
                false,
                false,
                standingBounceBounced,
                false,
                BlockMovementSlowdownState.NONE,
                HoneySlideState.NONE,
                selectedGlidingTravel,
                predicted.waterTravelFlag(),
                0.0D,
                horizontalFriction,
                false,
                false,
                false,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                true,
                false,
                null);
    }

    private static BedrockMovementContext context(Medium medium, BlockCollisionWorld blockWorld) {
        return new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(medium, FluidState.NONE, blockWorld),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);
    }
}
