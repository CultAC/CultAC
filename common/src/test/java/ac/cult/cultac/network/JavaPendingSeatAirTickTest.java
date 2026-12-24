package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A 26.3 client that has not yet handled a seat teleport and the set_passengers onto a pig keeps ticking on foot:
 * LivingEntity#travelInAir moves by its delta movement, then sets it to (vy - gravity) * 0.98F, once per tick. The pig's
 * own LivingEntity#aiStep damping is not the player's until ClientPacketListener#handleSetEntityPassengersPacket seats it.
 */
class JavaPendingSeatAirTickTest {
    private static final int PIG = 4920374;
    private static final int SEAT_TELEPORT = 19;
    private static final double GRAVITY = 0.08D;
    private static final double AIR_DRAG = 0.98F;
    /** The vertical velocity a capture carried into its first free tick after the seat teleport. */
    private static final double CAPTURED_VY = 0.16478133707142076D;
    private static final Vec3 START = new Vec3(0.5, 70.0, 0.5);
    private static final Vec3 PIG_AT = new Vec3(1.5, 64.0, 0.5);
    private static final Vec3 SEAT = new Vec3(1.5, 64.5625, 0.5);

    @Test
    void airTicksBeforeTheSeatIsHandledKeepOneDragPerTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 second = mountPending(f);
            PredictionResult free = f.tick(second, false);
            assertTrue(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
        }
    }

    @Test
    void aHoverBeforeTheSeatIsHandledStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 second = mountPending(f);
            Vec3 hover = second.add(0.0, 0.01, 0.0);
            PredictionResult free = f.tick(hover, false);
            assertFalse(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
            JavaTickFixture.assertRejected(free, "VerticalOffset");
        }
    }

    /**
     * The player in the air, the server's seat teleport and set_passengers onto a pig left unanswered, and one free air
     * tick; returns where the next free tick ends.
     */
    private static Vec3 mountPending(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        double launch = CAPTURED_VY / AIR_DRAG + GRAVITY;
        f.place(START, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(PIG, EntityTypeIds.PIG, PIG_AT, 0, 0, 0);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.playerPosition(START, Vec3.ZERO, Set.of());
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, launch, 0.0));

        f.startRiding(PIG, SEAT_TELEPORT, SEAT, PIG_AT, 0.0F, 0.0F);
        Vec3 first = START.add(0.0, launch, 0.0);
        PredictionResult firstTick = f.tick(first, false);
        assertTrue(JavaTickFixture.exact(firstTick), JavaTickFixture.describe(firstTick));
        assertFalse(f.player.inVehicle());

        double vy = (launch - GRAVITY) * AIR_DRAG;
        return first.add(0.0, vy, 0.0);
    }
}
