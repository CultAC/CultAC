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
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockSnapshotResolver;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * A capture of a client walking +z out of a block column at (17, 19) whose x neighbours are solid. The
 * velocities are the ones it reported at the end of each tick.
 */
public final class BedrockEndTickBlockPushTest {
    private static final double FEET_Y = 120.50797D;
    private static final float PUSH = 0.1F;

    // Box still 0.059 inside the column, post-drag velocity z 0.096058: reported z exactly 0.1, x untouched.
    @Test
    public void slowerAxisIsRaisedToThePushSpeed() {
        Vec3d pushed = push(walled(), new Vec3d(17.539060D, FEET_Y, 20.240938D), new Vec3d(0.001859D, 0.0D, 0.096058D));

        assertEquals(new Vec3d(0.001859D, 0.0D, PUSH), pushed);
    }

    // A box one float step (0.00195 at z 20066) inside a wall's block only touches it: a box carried from a reported

    // Flag 117 (2026-11-13): a sprint jump against a one-high step at z 20152, in a frame whose origin is
    // (20064, 20176). The move was stopped at the step's face and the reported velocity kept z at 0; the carried box

    // A door closed on an actor standing in its doorway, in a frame whose origin is (20064, 20176): the reported

    // A fence gate's box does not excuse a block of another kind the box also overlaps.
    @Test
    public void blockBesideAOneWayBlockStillPushes() {
        var gate = PlacedBlockCollision.manual(
                new BlockPosition(17, 120, 20),
                "minecraft:oak_fence_gate[open=false]",
                "minecraft:fence_gate",
                List.of(new WorldCollisionBox(17.0D, 120.0D, 20.375D, 18.0D, 121.5D, 20.625D)));
        var blocks = new ArrayList<PlacedBlockCollision>(walled().blocks());
        blocks.add(gate);

        Vec3d pushed = push(
                new BlockCollisionWorld(blocks),
                new Vec3d(17.539060D, FEET_Y, 20.240938D),
                new Vec3d(0.001859D, 0.0D, 0.096058D));

        assertEquals(new Vec3d(0.001859D, 0.0D, PUSH), pushed);
    }

    // A kept box outlives its cell while the box still overlaps it, and goes once a tick starts clear of it.
    @Test
    public void keptBoxLastsWhileTheStartingBoxOverlapsIt() {
        var panel = northPanel(new BlockPosition(17, 120, 19));
        var world = new BlockCollisionWorld(List.of(cube(17, 119, 20)));
        var feet = new Vec3d(17.5D, 120.0D, 20.2995D);
        var idle = new Vec3d(0.0D, -0.0784D, 0.0D);
        var touching = standing(feet, idle, BedrockCoordinateFrame.IDENTITY).withOneWayBoxes(List.of(panel));
        var clear = standing(new Vec3d(17.5D, 120.0D, 20.3D), idle, BedrockCoordinateFrame.IDENTITY)
                .withOneWayBoxes(List.of(panel));

        assertEquals(List.of(panel), BedrockOneWayBoxes.afterTick(touching, touching.collisionBox(), world));
        assertEquals(List.of(), BedrockOneWayBoxes.afterTick(clear, clear.collisionBox(), world));
    }

    private static BedrockMovementState standing(Vec3d feet, Vec3d velocity, BedrockCoordinateFrame frame) {
        return BedrockMovementState.fromPhysicalFeet(
                        feet, velocity, BedrockInputFrame.idle(0L), BedrockCollisionFlags.ON_GROUND)
                .withCoordinateFrame(frame);
    }

    private static WorldCollisionBox northPanel(BlockPosition position) {
        return new WorldCollisionBox(
                position.x(),
                position.y(),
                position.z() + 0.8175D,
                position.x() + 1.0D,
                position.y() + 1.0D,
                position.z() + 1.0D);
    }

    private static Vec3d push(BlockCollisionWorld world, Vec3d feet, Vec3d velocity) {
        var state = BedrockMovementState.fromPhysicalFeet(
                feet, velocity, BedrockInputFrame.idle(0L), BedrockCollisionFlags.ON_GROUND);
        return BedrockEndTickBlockPush.apply(travelTick(world), state).velocity();
    }

    /** Any tick that travelled in the world: the push reads its shapes and dimensions from it. */
    private static BedrockMovementResult travelTick(BlockCollisionWorld world) {
        var context = new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, world),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);
        var state = BedrockMovementState.fromPhysicalFeet(
                new Vec3d(17.5D, 200.0D, 30.5D), Vec3d.ZERO, BedrockInputFrame.idle(0L), BedrockCollisionFlags.AIR);
        var frame = BedrockInputFrame.idle(1L);
        var snapshot = BedrockSnapshotResolver.forState(BedrockWorldSnapshot.fromContext(context), state, frame);
        return BedrockSimulation.candidates(new BedrockSimulation.Input(
                        state,
                        frame,
                        frame.intent(),
                        snapshot,
                        false,
                        0.0D,
                        BedrockMobJumpComponentState.DEFAULT,
                        true,
                        false))
                .getFirst()
                .movementResult();
    }

    private static BlockCollisionWorld column() {
        return new BlockCollisionWorld(List.of(cube(17, 120, 19), cube(17, 121, 19)));
    }

    private static BlockCollisionWorld walled() {
        var blocks = new ArrayList<PlacedBlockCollision>(column().blocks());
        for (int y = 120; y <= 121; y++) {
            blocks.add(cube(16, y, 19));
            blocks.add(cube(18, y, 19));
        }
        return new BlockCollisionWorld(blocks);
    }

    private static PlacedBlockCollision cube(int x, int y, int z) {
        return PlacedBlockCollision.manual(
                new BlockPosition(x, y, z),
                "minecraft:stone",
                "minecraft:stone",
                List.of(new WorldCollisionBox(x, y, z, x + 1, y + 1, z + 1)));
    }
}
