package ac.cult.cultac.bedrock.prediction.simulation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
import ac.cult.cultac.bedrock.prediction.simulation.collision.BedrockCollisionProbe;
import ac.cult.cultac.bedrock.prediction.simulation.collision.BedrockCollisionProjectionResolver;
import ac.cult.cultac.bedrock.prediction.simulation.collision.BedrockCollisionSweep;
import ac.cult.cultac.bedrock.prediction.simulation.collision.BedrockEntityMove;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockTravelInput;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class BedrockBlockCollisionResolverTest {
    @Test
    public void candlestepping3Tick11520AuthProbeKeepsStepRetryAxis() {
        BlockCollisionWorld world = candleFieldWorld();

        Vec3d currentFeet = new Vec3d(270.85772705078125D, 82.14136505126953D, -79.86250305175781D);
        BedrockMovementState current = state(
                currentFeet,
                new Vec3d(-0.07287109375D, -0.23053058981895447D, 0.13776496887207032D),
                new BedrockCollisionFlags(false, true, false, true, false, false, false, false));
        Vec3d attemptedMove = new Vec3d(-0.08935546875D, -0.23053058981895447D, 0.13776496887207032D);
        BedrockCollisionProbe.Result probe = BedrockCollisionProbe.probe(
                current,
                world,
                PlayerDimensionsState.DEFAULT,
                attemptedMove,
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);

        assertFalse(probe.toString(), probe.zCollision());
        assertEquals(attemptedMove.z(), probe.zResult(), 1.0E-6D);
    }

    @Test
    public void fallingCandleOverlapResolvesThroughAutoStep() {
        BlockCollisionWorld world = candleFieldWorld();

        Vec3d currentFeet = new Vec3d(268.2824401855469D, 82.14136505126953D, -79.14517974853516D);
        Vec3d requestedMove = new Vec3d(-0.0714477708875171D, -0.23053058981895447D, -0.08712391487837494D);
        BedrockEntityMove.CollisionMove collisionMove = BedrockEntityMove.collide(
                airState(currentFeet),
                requestedMove,
                world,
                PlayerDimensionsState.DEFAULT,
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);
        BedrockEntityMove.Result result = BedrockEntityMove.move(
                airState(currentFeet),
                BedrockInputFrame.idle(0L),
                world,
                PlayerDimensionsState.DEFAULT,
                currentFeet.add(requestedMove),
                requestedMove,
                requestedMove.y(),
                true);

        assertTrue(collisionMove.toString() + " / " + result, result.steppedUp());
        assertEquals(82.375D, result.position().y(), 1.0E-6D);
        assertTrue(result.verticalCollision());
        assertTrue(result.onGround());
    }

    @Test
    public void cakePaneOverlapDepenetratesHorizontallyWithoutLifting() {
        BlockCollisionWorld world = collisionWorld(List.of(PlacedBlockCollision.manual(
                new BlockPosition(235, 83, -75),
                "minecraft:glass_pane",
                "minecraft:glass_pane[north=false,east=true,south=false,west=false,waterlogged=false]",
                List.of(new WorldCollisionBox(235.4375D, 83.0D, -74.5625D, 236.0D, 84.0D, -74.4375D)))));
        Vec3d feet = new Vec3d(235.19252014160156D, 82.94999694824219D, -74.54266357421875D);
        Vec3d requestedMove = new Vec3d(-0.001708984375D, -0.07840000092983246D, -0.09865570068359375D);

        BedrockCollisionSweep.MoveResult result = BedrockCollisionSweep.sweep(
                feet, requestedMove, BedrockCollisionSweep.collisionObstacles(world), PlayerDimensionsState.DEFAULT);

        assertTrue(result.appliedDelta().x() < requestedMove.x());
        assertEquals(requestedMove.y(), result.appliedDelta().y(), 1.0E-6D);
        assertEquals(requestedMove.z(), result.appliedDelta().z(), 1.0E-6D);
        assertFalse(result.yCollision());
    }

    @Test
    public void sneakingSuppressesForwardSlimeRebound() {
        BlockCollisionWorld world = collisionWorld(List.of(PlacedBlockCollision.manual(
                new BlockPosition(0, 0, 0),
                "minecraft:slime_block",
                "minecraft:slime_block",
                List.of(new WorldCollisionBox(0, 0, 0, 1, 1, 1)))));
        var previous = state(new Vec3d(0.5, 1.25, 0.5), new Vec3d(0, -0.5, 0), BedrockCollisionFlags.AIR);
        var frame = new BedrockInputFrame(1, 0, 0, false, true, false);
        var result = BedrockForwardTick.simulate(new BedrockSimulation.Input(
                        previous,
                        frame,
                        frame.intent(),
                        ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot.fromContext(airContext(world)),
                        true,
                        BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                        null,
                        true,
                        false,
                        Vec3d.ZERO))
                .getFirst()
                .movementResult();
        assertEquals(1.0, result.predictedPosition().y(), 1.0E-6);
        assertEquals(-0.07840000092983246, result.predictedVelocity().y(), 1.0E-6);
        assertFalse(result.standingBounceBounced());
    }

    @Test
    public void bedLandingThatSlidesOffTheBedStillBounces() {
        // Packet log 1790385330392-c6642195, flag 51 (auth tick 8875): the downward sweep lands on the bed corner and
        // the same move carries the post-move box past x=304. ComputeBlockRestitutionSystem still resolves the bed:
        // CollisionShapes::getBlockPosCurrentlyStandingOn searches the fetched move shapes without an overlap test.
        BlockCollisionWorld world = collisionWorld(List.of(bed(302, "foot"), bed(303, "head"), stoneFloor()));
        BedrockMovementState current = state(
                new Vec3d(304.21728515625D, 82.62297821044922D, -90.97579956054688D),
                new Vec3d(0.1145404577255249D, -0.2993042469024658D, 0.15379442274570465D),
                BedrockCollisionFlags.AIR);

        BedrockMovementResult result = BedrockSimulation.move(
                current,
                BedrockInputFrame.idle(0L),
                airContext(world),
                BedrockTravelInput.ScaffoldingVerticalBranch.SOURCE,
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);

        assertEquals(82.5625D, result.predictedPosition().y(), 1.0E-6D);
        assertTrue(result.predictedPosition().x() - 0.3D > 304.0D);
        assertTrue(result.standingBounceBounced());
        assertEquals(0.1570242D, result.predictedVelocity().y(), 1.0E-6D);
    }

    private static PlacedBlockCollision bed(int x, String part) {
        return PlacedBlockCollision.manual(
                new BlockPosition(x, 82, -92),
                "minecraft:bed",
                "minecraft:green_bed[facing=east,occupied=false,part=" + part + "]",
                List.of(new WorldCollisionBox(x, 82.0D, -92.0D, x + 1.0D, 82.5625D, -91.0D)));
    }

    private static PlacedBlockCollision stoneFloor() {
        return PlacedBlockCollision.manual(
                new BlockPosition(302, 81, -92),
                "minecraft:stone",
                "minecraft:stone",
                List.of(new WorldCollisionBox(302.0D, 81.0D, -92.0D, 306.0D, 82.0D, -88.0D)));
    }

    @Test
    public void bedReplayTick97StepsOntoTheBedFromTheFloorTheFallEndsOn() {
        BlockCollisionWorld world = collisionWorld(List.of(bed(302, "foot"), bed(303, "head"), stoneFloor()));
        Vec3d previousFeet = new Vec3d(302.79913330078125D, 82.12128448486328D, -90.69999694824219D);
        Vec3d requestedMove = new Vec3d(0.04949951171875D, -0.44482332468032837D, -0.02260589599609375D);
        BedrockMovementState current = state(
                previousFeet, requestedMove, new BedrockCollisionFlags(false, true, false, true, false, false, true));
        BedrockCollisionProbe.Result probe = BedrockCollisionProbe.probe(
                current,
                world,
                PlayerDimensionsState.DEFAULT,
                requestedMove,
                false,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);

        BedrockEntityMove.Result result = BedrockEntityMove.move(
                current,
                BedrockInputFrame.idle(0L),
                world,
                PlayerDimensionsState.DEFAULT,
                previousFeet.add(requestedMove),
                requestedMove,
                requestedMove.y(),
                true);
        BedrockMovementResult movementResult = BedrockSimulation.move(
                current,
                BedrockInputFrame.idle(0L),
                airContext(world),
                BedrockTravelInput.ScaffoldingVerticalBranch.SOURCE,
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP);

        assertTrue(probe.yNegCollision());
        assertEquals(
                82.5625D,
                BedrockCollisionProjectionResolver.resolvedPosition(movementResult, requestedMove)
                        .orElseThrow()
                        .y(),
                1.0E-6D);
        assertEquals(82.5625D, result.position().y(), 1.0E-6D);
        assertTrue(result.verticalCollision());
        assertTrue(result.onGround());
    }

    private static BlockCollisionWorld candleFieldWorld() {
        List<PlacedBlockCollision> blocks = new ArrayList<>();
        for (int x = 267; x <= 274; x++) {
            for (int z = -84; z <= -77; z++) {
                blocks.add(PlacedBlockCollision.manual(
                        new BlockPosition(x, 81, z),
                        "minecraft:stone",
                        "minecraft:stone",
                        List.of(new WorldCollisionBox(x, 81.0D, z, x + 1.0D, 82.0D, z + 1.0D))));
            }
        }
        for (int x = 268; x <= 272; x++) {
            for (int z = -82; z <= -78; z++) {
                blocks.add(PlacedBlockCollision.manual(
                        new BlockPosition(x, 82, z),
                        "minecraft:pink_candle[candles=1,lit=false,waterlogged=false]",
                        "minecraft:pink_candle",
                        List.of(new WorldCollisionBox(
                                x + 0.4375D, 82.0D, z + 0.4375D, x + 0.5625D, 82.375D, z + 0.5625D))));
            }
        }
        return new BlockCollisionWorld(blocks);
    }

    private static BedrockMovementState airState(Vec3d feet) {
        return state(feet, Vec3d.ZERO, BedrockCollisionFlags.AIR);
    }

    private static BedrockMovementState state(Vec3d feet, Vec3d velocity, BedrockCollisionFlags flags) {
        return BedrockMovementState.fromPhysicalFeet(feet, velocity, BedrockInputFrame.idle(0L), flags);
    }

    private static BlockCollisionWorld collisionWorld(List<PlacedBlockCollision> blocks) {
        return new BlockCollisionWorld(blocks);
    }

    private static BedrockMovementContext airContext(BlockCollisionWorld blockWorld) {
        return new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, blockWorld),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);
    }
}
