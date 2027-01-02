package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A set_entity_motion for the player behind the add_entity and set_passengers of its vehicle. Entity#rideTick clears
 * the rider's delta movement, so nothing the client sends shows that velocity.
 */
class RiderVelocityBeforeSpawnTest {
    private static final int HORSE = 100;
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 PUSH = new Vec3(0.4, 0.3, 0);

    @Test
    void aRidersVelocityIsNotAwaited() throws Exception {
        try (var f = mounting()) {
            assertNull(f.player.compensatedEntities.getEntity(HORSE), "the client answered the spawn");
            f.velocity(PUSH);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.checkManager.getKnockbackHandler().hasPacketVelocity());
        }
    }

    @Test
    void aVelocityBehindTheDismountIsAwaited() throws Exception {
        try (var f = mounting()) {
            f.setPassengers(HORSE, List.of());
            f.pongThrough(f.velocity(PUSH));
            f.tick(new Vec3(f.player.x, f.player.y, f.player.z), true);
            assertTrue(f.player.checkManager.getKnockbackHandler().violations > 0);
        }
    }

    /** The server sent the horse's spawn and the mount in one go, and the client has answered neither. */
    private static JavaTickFixture mounting() throws Exception {
        var f = new JavaTickFixture();
        f.observeOnly();
        f.place(SEAT, Vec3.ZERO);
        f.tick(SEAT, true);
        f.addEntity(HORSE, "minecraft:horse", SEAT);
        f.setPassengers(HORSE, List.of(f.player.entityID));
        return f;
    }
}
