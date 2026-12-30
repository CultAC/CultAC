package ac.cult.cultac.bedrock.prediction.simulation.frame;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.model.AttributeState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.model.EquipmentState;
import ac.cult.cultac.bedrock.prediction.model.Medium;
import ac.cult.cultac.bedrock.prediction.model.MovementModifierState;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementUpdate;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.EntityContactState;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class BedrockRiptideMovementTest {
    @Test
    public void impulseStrengthScalesForEveryVanillaRiptideLevel() {
        BedrockInputFrame horizontalRelease = new BedrockInputFrame(
                2L, 0.0F, 0.0F, false, false, false, Set.of("RELEASE_USING_ITEM", "START_SPIN_ATTACK"));
        for (int level = 1; level <= 3; level++) {
            BedrockRiptideMovement.ActorNormalTick result = tick(
                    state(10L, false, 0L, BedrockCollisionFlags.AIR), horizontalRelease, context(true, false, level));
            assertEquals(0.75D * (level + 1), result.velocity().length(), 5.0E-7D);
        }
    }

    @Test
    public void groundedSpinActionAddsVerticalBoostUnlessExitingWater() {
        BedrockInputFrame release = frame("RELEASE_USING_ITEM", "START_SPIN_ATTACK");
        Vec3d airborne = BedrockAerialMovement.riptideImpulse(release, 1, false, false, false);
        Vec3d dryGround = BedrockAerialMovement.riptideImpulse(release, 1, true, false, false);
        Vec3d headInWater = BedrockAerialMovement.riptideImpulse(release, 1, true, true, true);

        assertEquals(airborne.y() + 0.08F, dryGround.y(), 5.0E-7D);
        assertEquals(airborne.y() + 0.08F, headInWater.y(), 5.0E-7D);
    }

    @Test
    public void spinStopsAtBedrockGroundAndLifetimeBoundaries() {
        BedrockRiptideMovement.ActorNormalTick grounded =
                tick(state(0L, true, 5L, BedrockCollisionFlags.ON_GROUND), frame(), context(false, false, 0));
        assertFalse(grounded.step().spinActive());

        BedrockRiptideMovement.ActorNormalTick expired =
                tick(state(0L, true, 19L, BedrockCollisionFlags.AIR), frame(), context(false, false, 0));
        assertFalse(expired.step().spinActive());
    }

    @Test
    public void aSpinTurnsBackAtAFifthOfItsSpeedOffEachMobItMeets() {
        Vec3d velocity = new Vec3d(1.5018492937088013D, 0.3400899257308381D, 1.568947672843933D);
        BedrockMovementState spinning = state(0L, true, 3L, BedrockCollisionFlags.AIR);

        var one = BedrockRiptideMovement.tickActorNormal(
                spinning, frame("STOP_SPIN_ATTACK"), frame("STOP_SPIN_ATTACK").intent(), meeting(1), velocity);
        assertEquals((float) velocity.x() * -0.2F, one.velocity().x(), 0.0D);
        assertEquals((float) velocity.y() * -0.2F, one.velocity().y(), 0.0D);
        assertEquals((float) velocity.z() * -0.2F, one.velocity().z(), 0.0D);
        assertFalse(one.step().spinActive());
        assertTrue(one.step().mobRebound());

        // Two mobs leave the spin moving forward at a twenty-fifth of its speed.
        var two = BedrockRiptideMovement.tickActorNormal(spinning, frame(), frame().intent(), meeting(2), velocity);
        assertEquals(0.0600739D, two.velocity().x(), 5.0E-7D);
        assertEquals(0.0136036D, two.velocity().y(), 5.0E-7D);
        assertEquals(0.0627579D, two.velocity().z(), 5.0E-7D);
        assertFalse(two.step().spinActive());
        assertEquals(0L, two.step().spinTicks());
    }

    @Test
    public void onlyASpinReboundsOffTheMobsAroundThePlayer() {
        Vec3d velocity = new Vec3d(0.3D, -0.1D, 0.2D);

        var walking = BedrockRiptideMovement.tickActorNormal(
                state(0L, false, 0L, BedrockCollisionFlags.AIR), frame(), frame().intent(), meeting(2), velocity);
        assertEquals(velocity, walking.velocity());
        assertFalse(walking.step().mobRebound());

        var clear = BedrockRiptideMovement.tickActorNormal(
                state(0L, true, 3L, BedrockCollisionFlags.AIR), frame(), frame().intent(), meeting(0), velocity);
        assertEquals(velocity, clear.velocity());
        assertTrue(clear.step().spinActive());
        assertEquals(4L, clear.step().spinTicks());
    }

    @Test
    public void anItemUseStartsRunsAndEndsOnTicksTheActorDoesNotMoveIn() {
        // Captured hop with the use key held: the client starts a new use on the first tick under the loading
        // screen and releases it on the next.
        BedrockMovementContext held = context(false, false, 3);
        BedrockMovementState placed =
                state(0L, false, 0L, BedrockCollisionFlags.AIR).withWasInWaterFlag(true);

        long started = BedrockRiptideMovement.chargeTicksWithoutActorTick(
                placed, frame("RIPTIDE_CHARGE_START").intent(), held);
        assertEquals(1L, started);
        BedrockMovementState charging = placed.withRiptideChargeTicks(started);
        assertEquals(2L, BedrockRiptideMovement.chargeTicksWithoutActorTick(charging, frame().intent(), held));
        assertEquals(
                0L,
                BedrockRiptideMovement.chargeTicksWithoutActorTick(
                        charging, frame("RELEASE_USING_ITEM").intent(), held));
        // No use starts dry, and none without a riptide trident in hand.
        assertEquals(
                0L,
                BedrockRiptideMovement.chargeTicksWithoutActorTick(
                        state(0L, false, 0L, BedrockCollisionFlags.AIR),
                        frame("RIPTIDE_CHARGE_START").intent(),
                        held));
        assertEquals(
                0L,
                BedrockRiptideMovement.chargeTicksWithoutActorTick(
                        charging, frame().intent(), context(false, false, 0)));
    }

    private static BedrockMovementContext meeting(int mobs) {
        return context(true, false, 3).withSpinHits(mobs);
    }

    private static BedrockRiptideMovement.ActorNormalTick tick(
            BedrockMovementState state, BedrockInputFrame frame, BedrockMovementContext context) {
        if (context.inWater()) {
            state = state.withWasInWaterFlag(true);
        }
        return BedrockRiptideMovement.tickActorNormal(state, frame, frame.intent(), context, Vec3d.ZERO);
    }

    private static BedrockMovementState state(
            long chargeTicks, boolean spinActive, long spinTicks, BedrockCollisionFlags collisionFlags) {
        BedrockMovementState initial = BedrockMovementState.fromPhysicalFeet(
                Vec3d.ZERO, Vec3d.ZERO, BedrockInputFrame.idle(0L), collisionFlags);
        return initial.advance(new BedrockMovementUpdate(
                Vec3d.ZERO,
                Vec3d.ZERO,
                BedrockInputFrame.idle(1L),
                collisionFlags,
                initial.boundingBoxMode(),
                initial.playerDimensions(),
                0.0F,
                0L,
                new BedrockMovementUpdate.Glide(false, false),
                false,
                0.0D,
                new BedrockMovementUpdate.Riptide(chargeTicks, spinActive, spinTicks),
                new BedrockMovementUpdate.ItemUse(false, 0L)));
    }

    private static BedrockInputFrame frame(String... input) {
        return new BedrockInputFrame(2L, 0.0F, -10.0F, false, false, false, Set.of(input));
    }

    private static BedrockMovementContext context(boolean water, boolean rain, int level) {
        Medium medium = water ? Medium.WATER : Medium.AIR;
        return new BedrockMovementContext(
                BedrockEffectState.NONE,
                AttributeState.DEFAULT,
                new WorldContactState(medium, FluidState.NONE, new BlockCollisionWorld(List.of())),
                new EquipmentState(0, 0, 0, level, false, false),
                EntityContactState.NONE,
                new MovementModifierState(false, false, false, false, 0.05D, false, level > 0, rain, false, 0.35D, 0L),
                PlayerDimensionsState.DEFAULT);
    }
}
