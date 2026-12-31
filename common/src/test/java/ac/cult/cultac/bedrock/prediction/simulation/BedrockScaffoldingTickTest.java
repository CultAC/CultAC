package ac.cult.cultac.bedrock.prediction.simulation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ac.cult.cultac.bedrock.prediction.api.BedrockMovementResult;
import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.geometry.WorldCollisionBox;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputMode;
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
import ac.cult.cultac.bedrock.prediction.world.BedrockClimbableContact;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision.BlockContactBehavior;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

/** Scaffolding ticks replayed from a sneaking client teleported onto a column and later inside it. */
public final class BedrockScaffoldingTickTest {
    private static final double STEP = 0.15F;
    private static final Vec3d RESTING = new Vec3d(0.0D, -0.0784D, 0.0D);

    // Teleported onto the top of a column with sneak held, the client stays put on the tick
    // it handles the teleport and on the next one, and descends 0.15 a tick from the third.
    @Test
    public void descentStartsOneTickAfterTheTeleportTick() {
        BedrockMovementContext world = column(0, 4);
        var top = BedrockMovementState.fromPhysicalFeet(
                new Vec3d(0.5D, 5.0D, 0.5D), RESTING, BedrockInputFrame.idle(0L), BedrockCollisionFlags.ON_GROUND);
        assertEquals(BedrockClimbableContact.NONE, top.climbableContact());

        var teleport = tick(top, sneak(1L, false), world, true);
        assertFalse(teleport.travelActive());
        assertEquals(0.0D, moved(teleport).y(), 0.0D);
        assertEquals(BedrockClimbableContact.NONE, teleport.predictedState().climbableContact());

        var standing = tick(teleport.predictedState(), sneak(2L, false), world, false);
        assertEquals(0.0D, moved(standing).y(), 0.0D);
        assertEquals(-0.0784D, standing.predictedVelocity().y(), 1.0E-6D);
        assertTrue(standing.predictedState().climbableContact().descendAllowed());
        assertTrue(standing.predictedState().climbableContact().overScaffolding());
        assertFalse(standing.predictedState().climbableContact().scaffolding());

        var descending = tick(standing.predictedState(), sneak(3L, false), world, false);
        assertEquals(-STEP, moved(descending).y(), 2.0E-6D);
        // Over the column, not yet in it, the descent still ends with its drag alone, -0.147: no gravity follows it.
        assertEquals(-0.147D, descending.predictedVelocity().y(), 1.0E-6D);
    }

    // Inside the bottom block of a column with jump and sneak both held, the client rises
    // 0.15 a tick (120.15, 120.30, 120.45 from the floor at 120), as it does with jump alone:
    // the row below its feet holds no scaffolding to fall through.
    @Test
    public void heldJumpAscendsInTheBottomBlockEvenWithSneakHeld() {
        BedrockMovementContext world = column(64, 67);
        for (boolean sneaking : new boolean[] {true, false}) {
            var state = inside(world, 64.0D, RESTING, true);
            for (int tick = 1; tick <= 3; tick++) {
                var result = tick(state, sneak(tick, true).withSneak(sneaking), world, false);
                assertEquals(STEP, moved(result).y(), 2.0E-6D);
                assertEquals(64.0D + STEP * tick, result.predictedPosition().y(), 2.0E-5D);
                state = result.predictedState();
            }
        }
    }

    // Higher in the column sneak falls through at 0.15 a tick, with or without jump held.
    @Test
    public void sneakFallsThroughWhileTheRowBelowHoldsScaffolding() {
        BedrockMovementContext world = column(64, 67);
        for (boolean jumping : new boolean[] {false, true}) {
            var result = tick(inside(world, 66.0D, Vec3d.ZERO, false), sneak(1L, jumping), world, false);
            assertEquals(-STEP, moved(result).y(), 2.0E-6D);
        }
    }

    // Standing on top of a column with sneak and jump both held, the client descends 0.15 a tick (feet 89.0, 88.85,
    // 88.7) and launches no jump, also at an edge over air. Jump alone launches, and so do both keys on a layer that
    // hangs over air, which holds a sneaking player up.
    @Test
    public void sneakOnTopOfAColumnDescendsWithJumpHeld() {
        BedrockMovementContext world = column(84, 88);
        for (double x : new double[] {0.5D, 1.25D}) {
            var state = standing(world, x, 89.0D);
            for (int tick = 1; tick <= 2; tick++) {
                assertEquals(Set.of(-15), rises(state, sneak(tick, true), world));
                state = tick(state, sneak(tick, true), world, false).predictedState();
            }
            assertEquals(Set.of(42), rises(standing(world, x, 89.0D), sneak(1L, true).withSneak(false), world));
        }

        BedrockMovementContext hanging = layer(88, false);
        assertEquals(Set.of(42), rises(standing(hanging, 0.5D, 89.0D), sneak(1L, true), hanging));
    }

    // No capture holds both keys where a solid block level with the column's top holds the box up too: the client may
    // stay on the block, its descent stopped, or launch from it.
    @Test
    public void bothKeysOnABlockBesideTheColumnStayOrLaunch() {
        List<PlacedBlockCollision> blocks =
                new ArrayList<>(column(84, 88).worldState().blockCollisionWorld().blocks());
        blocks.add(PlacedBlockCollision.manual(
                new BlockPosition(1, 88, 0),
                "minecraft:stone",
                "minecraft:stone",
                List.of(new WorldCollisionBox(1.0D, 88.0D, 0.0D, 2.0D, 89.0D, 1.0D))));
        BedrockMovementContext world = context(blocks);
        for (double x : new double[] {0.9D, 1.25D}) {
            assertEquals(Set.of(0, 42), rises(standing(world, x, 89.0D), sneak(1L, true), world));
            assertEquals(Set.of(0), rises(standing(world, x, 89.0D), sneak(1L, false), world));
        }
        // Off the column's reach nothing is fallen through.
        assertEquals(Set.of(42), rises(standing(world, 1.5D, 89.0D), sneak(1L, true), world));
    }

    // A capture of a sneaking descent to the foot of a column: from feet 121.100474 the
    // client steps -0.15 and reports -0.147; from 120.95047, inside the bottom block, it
    // steps that -0.147 in free fall and reports -0.22246.
    @Test
    public void forcedDescentEndsWhereTheRowBelowIsNotScaffolding() {
        BedrockMovementContext world = column(120, 124);
        var above = inside(world, 121.100474D, new Vec3d(0.0D, -0.147D, 0.0D), false);
        var last = tick(above, sneak(1L, false), world, false);
        assertEquals(-STEP, moved(last).y(), 2.0E-5D);
        // The forced step ends with its drag alone, -0.147: no gravity follows it.
        assertEquals(-0.147D, last.predictedVelocity().y(), 1.0E-6D);
        var bottom = BedrockForwardTick.finish(last, last.predictedState());
        assertEquals(-0.147D, bottom.velocity().y(), 1.0E-6D);
        assertTrue(bottom.climbableContact().scaffolding());
        assertFalse(bottom.climbableContact().descendAllowed());

        var falling = tick(bottom, sneak(2L, false), world, false);
        assertEquals(-0.147D, moved(falling).y(), 2.0E-5D);
        assertEquals(-0.22246D, falling.predictedVelocity().y(), 1.0E-5D);
    }

    // A sneaking fall onto one layer of scaffolding over air: from feet 120.57969 at -0.64919 a tick the
    // client lands on the layer at 120. It takes the 0.15 step only where a block holds the layer up.
    @Test
    public void sneakingFallLandsOnScaffoldingThatHangsOverAir() {
        Vec3d falling = new Vec3d(0.0D, -0.6491939425468445D, 0.0D);

        BedrockMovementContext hanging = layer(119, false);
        var landed = tick(above(hanging, 120.5796890258789D, falling), sneak(1L, false), hanging, false);
        assertEquals(-0.5796890258789D, moved(landed).y(), 2.0E-5D);
        assertTrue(landed.predictedState().collisionFlags().onGround());

        BedrockMovementContext resting = layer(119, true);
        var descending = tick(above(resting, 120.5796890258789D, falling), sneak(1L, false), resting, false);
        assertEquals(-STEP, moved(descending).y(), 2.0E-5D);
    }

    // A touch player falls through with the descend control of its own input mode, and stays up on sneak alone.
    @Test
    public void touchFallsThroughOnlyWithItsOwnDescendControl() {
        BedrockMovementContext world = column(64, 67);
        String touch = BedrockInputMode.TOUCH.inputData();

        var descending = tick(inside(world, 66.0D, Vec3d.ZERO, false), touch(1L, touch, "DESCEND_BLOCK"), world);
        assertEquals(-STEP, moved(descending).y(), 2.0E-6D);

        var sneaking = tick(
                inside(world, 66.0D, Vec3d.ZERO, false),
                touch(1L, touch, "SNEAKING", "SNEAK_DOWN", "WANT_DOWN"),
                world);
        assertEquals(0.0D, moved(sneaking).y(), 2.0E-6D);
        assertEquals(-0.0784D, sneaking.predictedVelocity().y(), 1.0E-6D);
    }

    private static BedrockInputFrame touch(long tick, String... inputData) {
        boolean sneak = Set.of(inputData).contains("SNEAKING");
        return new BedrockInputFrame(tick, 0.0F, 0.0F, false, sneak, false, Set.of(inputData));
    }

    private static BedrockMovementResult tick(
            BedrockMovementState state, BedrockInputFrame frame, BedrockMovementContext world) {
        var snapshot = BedrockSnapshotResolver.forState(BedrockWorldSnapshot.fromContext(world), state, frame);
        return BedrockSimulation.candidates(new BedrockSimulation.Input(
                        state,
                        frame,
                        frame.intent(),
                        snapshot,
                        true,
                        BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                        BedrockMobJumpComponentState.DEFAULT,
                        true,
                        false,
                        Vec3d.ZERO))
                .getFirst()
                .movementResult();
    }

    /** The rise of each move the client may make this tick, in hundredths of a block. */
    private static Set<Integer> rises(BedrockMovementState state, Keys keys, BedrockMovementContext world) {
        Set<Integer> rises = new HashSet<>();
        for (var candidate : candidates(state, keys, world, false)) {
            double rise = moved(candidate.movementResult()).y() * 100.0D;
            assertEquals(Math.rint(rise), rise, 1.0E-3D);
            rises.add((int) Math.rint(rise));
        }
        return rises;
    }

    private static BedrockMovementState standing(BedrockMovementContext world, double x, double feetY) {
        Vec3d feet = new Vec3d(x, feetY, 0.5D);
        var contact = BedrockClimbableContact.fromBlockWorld(world.worldState().blockCollisionWorld(), feet, 0.6D, 1.8D);
        return BedrockMovementState.fromPhysicalFeet(
                        feet, RESTING, BedrockInputFrame.idle(0L), BedrockCollisionFlags.ON_GROUND)
                .withClimbableContact(contact);
    }

    private static BedrockMovementState above(BedrockMovementContext world, double feetY, Vec3d velocity) {
        Vec3d feet = new Vec3d(0.5D, feetY, 0.5D);
        var contact = BedrockClimbableContact.fromBlockWorld(world.worldState().blockCollisionWorld(), feet, 0.6D, 1.8D);
        assertTrue(contact.overScaffolding());
        return BedrockMovementState.fromPhysicalFeet(
                        feet, velocity, BedrockInputFrame.idle(0L), BedrockCollisionFlags.AIR)
                .withClimbableContact(contact);
    }

    private static BedrockMovementState inside(
            BedrockMovementContext world, double feetY, Vec3d velocity, boolean onGround) {
        Vec3d feet = new Vec3d(0.5D, feetY, 0.5D);
        var contact = BedrockClimbableContact.fromBlockWorld(world.worldState().blockCollisionWorld(), feet, 0.6D, 1.8D);
        assertTrue(contact.scaffolding());
        return BedrockMovementState.fromPhysicalFeet(
                        feet,
                        velocity,
                        BedrockInputFrame.idle(0L),
                        onGround ? BedrockCollisionFlags.ON_GROUND : BedrockCollisionFlags.AIR)
                .withClimbableContact(contact);
    }

    private static Vec3d moved(BedrockMovementResult result) {
        return result.predictedPosition().subtract(result.previousState().physicalFeetPosition());
    }

    private static BedrockMovementResult tick(
            BedrockMovementState state, Keys keys, BedrockMovementContext world, boolean handlesTeleport) {
        return candidates(state, keys, world, handlesTeleport).getFirst().movementResult();
    }

    private static List<BedrockSimulation.Candidate> candidates(
            BedrockMovementState state, Keys keys, BedrockMovementContext world, boolean handlesTeleport) {
        BedrockInputFrame frame = keys.frame();
        var snapshot = BedrockSnapshotResolver.forState(BedrockWorldSnapshot.fromContext(world), state, frame);
        return BedrockSimulation.candidates(new BedrockSimulation.Input(
                state,
                frame,
                frame.intent(),
                snapshot,
                true,
                BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                BedrockMobJumpComponentState.DEFAULT,
                true,
                handlesTeleport,
                Vec3d.ZERO));
    }

    private static Keys sneak(long tick, boolean jump) {
        return new Keys(tick, jump, true);
    }

    private record Keys(long tick, boolean jump, boolean sneak) {
        Keys withSneak(boolean held) {
            return new Keys(tick, jump, held);
        }

        BedrockInputFrame frame() {
            return new BedrockInputFrame(
                    tick, 0.0F, 0.0F, jump, sneak, false, sneak ? Set.of("SNEAKING", "SNEAK_DOWN") : Set.of());
        }
    }

    /** One block of scaffolding at x 0, z 0, over air or on a stone block. */
    private static BedrockMovementContext layer(int y, boolean onStone) {
        List<PlacedBlockCollision> blocks = new ArrayList<>();
        if (onStone) {
            blocks.add(PlacedBlockCollision.manual(
                    new BlockPosition(0, y - 1, 0),
                    "minecraft:stone",
                    "minecraft:stone",
                    List.of(new WorldCollisionBox(0.0D, y - 1.0D, 0.0D, 1.0D, y, 1.0D))));
        }
        blocks.add(PlacedBlockCollision.manual(
                new BlockPosition(0, y, 0),
                "minecraft:scaffolding[bottom=false,distance=0,waterlogged=false]",
                "minecraft:scaffolding",
                List.of(new WorldCollisionBox(0.0D, y + 0.875D, 0.0D, 1.0D, y + 1.0D, 1.0D)),
                Set.of(BlockContactBehavior.CLIMBABLE, BlockContactBehavior.SCAFFOLDING)));
        return context(blocks);
    }

    /** A column of scaffolding at x 0, z 0 on a stone floor. Only its top block holds a player up. */
    private static BedrockMovementContext column(int bottomY, int topY) {
        List<PlacedBlockCollision> blocks = new ArrayList<>();
        blocks.add(PlacedBlockCollision.manual(
                new BlockPosition(0, bottomY - 1, 0),
                "minecraft:stone",
                "minecraft:stone",
                List.of(new WorldCollisionBox(-4.0D, bottomY - 1.0D, -4.0D, 4.0D, bottomY, 4.0D))));
        for (int y = bottomY; y <= topY; y++) {
            blocks.add(PlacedBlockCollision.manual(
                    new BlockPosition(0, y, 0),
                    "minecraft:scaffolding[bottom=false,distance=0,waterlogged=false]",
                    "minecraft:scaffolding",
                    y == topY ? List.of(new WorldCollisionBox(0.0D, y + 0.875D, 0.0D, 1.0D, y + 1.0D, 1.0D)) : List.of(),
                    Set.of(BlockContactBehavior.CLIMBABLE, BlockContactBehavior.SCAFFOLDING)));
        }
        return context(blocks);
    }

    private static BedrockMovementContext context(List<PlacedBlockCollision> blocks) {
        return new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(Medium.AIR, FluidState.NONE, new BlockCollisionWorld(blocks)),
                EquipmentState.NONE,
                EntityContactState.NONE,
                MovementModifierState.NONE,
                PlayerDimensionsState.DEFAULT);
    }
}
