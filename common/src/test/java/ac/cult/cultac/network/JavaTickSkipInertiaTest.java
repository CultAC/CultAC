package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.PointThree;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client withholds its position while it has moved less than LocalPlayer#sendPosition's threshold since the
 * last one it sent. Over two such ticks the hidden move is under the threshold and the last tick's delta under twice
 * it, so the delta it carries on is that times the share LivingEntity#travel keeps over the last of them, from that
 * tick's start states: travelInFluid's slowdown in water, and travelInAir's blockFriction * 0.91 from the ground and
 * 0.91 in the air.
 */
class JavaTickSkipInertiaTest {
    private static final double THRESHOLD = 2.0E-4;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0.0, -0.08 * 0.98F, 0.0);
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    /** Under the threshold, so the first tick from it sends nothing. */
    private static final double SLOW = 1.9E-4;

    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void theBoundAfterAGroundedTickCarriesTheGroundFriction() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(AT, GROUNDED);
            f.player.lastOnGround = false;
            PredictionResult carried = f.tick(AT, true);
            PredictionResult current = f.tick(AT, true);
            assertEquals(DesyncStatus.TRUE, carried.getSimulationContext().getLastOnGround());
            assertBound(GROUND_FRICTION, current, carried);
        }
    }

    @Test
    void theBoundAfterAnAirborneTickCarriesTheAirDrag() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 above = AT.add(0.0, 4.0, 0.0);
            f.place(above, GROUNDED);
            PredictionResult carried = f.tick(above.add(GROUNDED), false);
            PredictionResult current = f.tick(above.add(GROUNDED).add(0.0, (GROUNDED.y - 0.08) * 0.98F, 0.0), false);
            assertEquals(DesyncStatus.FALSE, carried.getSimulationContext().getLastOnGround());
            assertBound(0.91F, current, carried);
        }
    }

    @Test
    void theBoundOnTheGroundInWaterCarriesTheWaterSlowdown() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.water(new BlockPos(-1, FLOOR_Y, -1), new BlockPos(1, FLOOR_Y + 2, 1));
            f.place(AT, GROUNDED);
            f.player.lastOnGround = false;
            PredictionResult carried = f.tick(AT, true);
            PredictionResult current = f.tick(AT, true);
            assertEquals(DesyncStatus.TRUE, carried.getSimulationContext().getWorldData().getInWater());
            // LivingEntity#travelInFluid keeps 0.8 of a walking player's deltaMovement in water.
            assertBound(0.8, current, carried);
        }
    }

    @Test
    void theBoundAfterALandingTickCarriesTheAirDragOfItsStart() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(AT.add(0.0, 0.05, 0.0), GROUNDED);
            PredictionResult landing = f.tick(AT, true);
            PredictionResult current = f.tick(AT, true);
            assertEquals(DesyncStatus.FALSE, landing.getSimulationContext().getLastOnGround());
            assertEquals(DesyncStatus.TRUE, current.getSimulationContext().getLastOnGround());
            // LivingEntity#travelInAir read onGround() false before the landing move, so it kept 0.91 of it.
            assertBound(0.91F, current, landing);
        }
    }

    @Test
    void theBoundAfterATakeOffTickCarriesTheGroundFrictionOfItsStart() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(AT, GROUNDED);
            f.player.lastOnGround = false;
            f.input(JUMP);
            PredictionResult takeOff = f.tick(AT.add(0.0, 0.42, 0.0), false);
            f.input(NONE);
            PredictionResult current = f.tick(AT.add(0.0, 0.42 + (0.42 - 0.08) * 0.98F, 0.0), false);
            assertEquals(DesyncStatus.TRUE, takeOff.getSimulationContext().getLastOnGround());
            assertEquals(DesyncStatus.FALSE, current.getSimulationContext().getLastOnGround());
            // LivingEntity#travelInAir read onGround() true before the jump's move, so it kept blockFriction * 0.91.
            assertBound(GROUND_FRICTION, current, takeOff);
        }
    }

    @Test
    void theBoundInWaterOnAnUnknownGroundCarriesTheSlowdownOffTheGround() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.water(new BlockPos(-1, FLOOR_Y, -1), new BlockPos(1, FLOOR_Y + 2, 1));
            f.player.compensatedEntities.updateAttributes(
                    f.player.entityID,
                    List.of(new AttributeSnapshot("minecraft:water_movement_efficiency", 1.0, List.of())));
            f.place(AT, GROUNDED);
            f.player.lastOnGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.UNKNOWN);
            PredictionResult carried = f.tick(AT, true);
            PredictionResult current = f.tick(AT, true);
            SimulationContext start = carried.getSimulationContext();
            assertEquals(DesyncStatus.UNKNOWN, start.getLastOnGround());
            assertEquals(DesyncStatus.TRUE, start.getWorldData().getInWater());
            // LivingEntity#travelInWater halves the water movement efficiency off the ground before its slowdown lerp.
            assertBound(0.8F + (0.54600006F - 0.8F) * 0.5F, current, carried);
        }
    }

    @Test
    void aGroundedDriftThroughAWithheldTickIsExact() throws Exception {
        try (var f = drifting()) {
            PredictionResult result = f.tick(AT.add(SLOW * (1.0 + GROUND_FRICTION), 0.0, 0.0), true);
            assertTrue(exact(result), describe(result));
        }
    }

    /** On the floor at {@link #SLOW} along +x with no keys: the first tick moves under the threshold and sends none. */
    private static JavaTickFixture drifting() throws Exception {
        var f = new JavaTickFixture();
        f.place(AT, new Vec3(SLOW, GROUNDED.y, 0.0));
        f.player.lastOnGround = false;
        f.tickEnd();
        return f;
    }

    /** PointThree's bound on {@code current}'s tick after {@code carried}'s, for a start vector from a tick skip. */
    private static void assertBound(double inertia, PredictionResult current, PredictionResult carried) {
        assertNotSame(current, carried);
        PredVector skipped = new PredVector(Vec3.ZERO);
        skipped.setTickSkip(true);
        SimulationContext context = current.getSimulationContext();
        double scaled = THRESHOLD * context.getTargetScalarHoriz();
        double bound = new PointThree().getOffsetHorizontal(current.getPlayer(), skipped, context, carried);
        assertEquals(inertia * 2 * THRESHOLD + scaled, bound, 1.0E-12);
    }
}
