package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/**
 * The driver of a moving boat gets out at a place the boat has left. Entity#startRiding moves nobody, so the rider
 * behind the driver stays on the back seat until the boat's next tick seats it. In that tick the rider's
 * LivingEntity#pushEntities, which runs before Entity#positionRider, still pushes the player away from the back seat.
 */
class DriverLeavesAtSpeedTest {
    private static final int BOAT = 100;
    private static final int RIDER = 101;
    private static final Vec3 PLACE = new Vec3(0.5, FLOOR_Y + 10, 0.5);
    /** The boat's place ahead of the player: only its back seat is within reach. */
    private static final double AHEAD = 1.1;
    /** AbstractBoat#getPassengerAttachmentPoint's offset of a second passenger. */
    private static final double BACK_SEAT = -0.6F;
    /** Entity#push for a distance under 1, at most 0.05. */
    private static final double PUSH = Math.sqrt(AHEAD + BACK_SEAT) * 0.05F;

    private static final double GRAVITY = 0.08;
    private static final double AIR_DRAG = 0.91F;

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void theRiderBehindPushesTheDriverFromTheBackSeatOnce(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = leave(protocol, version)) {
            double z = -PUSH;
            double y = -GRAVITY * 0.98F;
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult result = f.tick(at(f).add(0.0, y, z), false);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                z *= AIR_DRAG;
                y = (y - GRAVITY) * 0.98F;
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFasterMoveThanThatPushIsRejected(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = leave(protocol, version)) {
            assertRejected(f.tick(at(f).add(0.0, -GRAVITY * 0.98F, -PUSH * 3.0), false), "Strafe");
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aPushInEveryTickIsRejected(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = leave(protocol, version)) {
            double y = -GRAVITY * 0.98F;
            double z = -PUSH;
            PredictionResult result = f.tick(at(f).add(0.0, y, z), false);
            assertTrue(exact(result), describe(result));
            for (int tick = 0; tick < 3; tick++) {
                y = (y - GRAVITY) * 0.98F;
                z = z * AIR_DRAG - 0.05F;
                result = f.tick(at(f).add(0.0, y, z), false);
            }
            assertRejected(result, "Strafe");
        }
    }

    /** Entity#stopRiding moves nobody either: a rider who gets off in the tick the driver does stays on the back seat. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, false", "V1_21_11, V_1_21_11, true",
        "V26_2, V_26_2, false", "V26_2, V_26_2, true",
        "V26_3, V_26_3, false", "V26_3, V_26_3, true"
    })
    void aRiderWhoGetsOffAfterTheDriverStaysOnTheBackSeat(
            ProtocolVersion protocol, ClientVersion version, boolean boatRemoved) throws Exception {
        try (var f = riding(protocol, version)) {
            SimpleCollisionBox seat = riderBox(f).copy();
            f.setPassengers(BOAT, List.of(RIDER));
            if (!boatRemoved) f.setPassengers(BOAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            if (boatRemoved) f.player.compensatedEntities.removeEntity(BOAT);
            assertNull(f.player.compensatedEntities.getEntity(RIDER).getRiding());
            assertSamePlace(seat, riderBox(f));
            f.tickEnd();
            assertSamePlace(seat, riderBox(f));
        }
    }

    /** Minecraft#pick meets a rider who got off with the driver where the back seat was, before and after their tick. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aHitMeetsTheRiderWhoGotOffAtTheBackSeat(ProtocolVersion protocol, ClientVersion version) throws Exception {
        double back = PLACE.z + AHEAD + BACK_SEAT;
        double front = PLACE.z + AHEAD;
        for (int ticks = 0; ticks < 2; ticks++) {
            assertEquals(0.0, attack(protocol, version, back, ticks), "back seat after " + ticks);
            assertTrue(attack(protocol, version, front, ticks) > 0.0, "front seat after " + ticks);
        }
    }

    /** The violations of both reach checks for a hit across the boat at {@code z}, {@code ticks} after both got off. */
    private static double attack(ProtocolVersion protocol, ClientVersion version, double z, int ticks)
            throws Exception {
        try (var f = riding(protocol, version)) {
            f.player.observer = new PlayerObserver() {};
            f.setPassengers(BOAT, List.of(RIDER));
            f.setPassengers(BOAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < ticks; tick++) f.tickEnd();
            PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
            PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            reach.setEnabled(true);
            hitboxes.setEnabled(true);
            Vec3 from = new Vec3(PLACE.x + 2.0, PLACE.y - 0.5, z);
            f.place(from, Vec3.ZERO);
            f.player.xRot = 90.0F;
            f.player.yRot = 0.0F;
            var packet = new ServerboundInteract(RIDER, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            reach.onInteract(event, f.player, packet);
            f.tick(from, false);
            return reach.violations + hitboxes.violations;
        }
    }

    private static SimpleCollisionBox riderBox(JavaTickFixture f) {
        return f.player.compensatedEntities.currentMovementBox(f.player.compensatedEntities.getEntity(RIDER));
    }

    private static void assertSamePlace(SimpleCollisionBox expected, SimpleCollisionBox box) {
        assertEquals(expected.minX, box.minX, 1.0E-6, box.toString());
        assertEquals(expected.minY, box.minY, 1.0E-6, box.toString());
        assertEquals(expected.minZ, box.minZ, 1.0E-6, box.toString());
        assertEquals(expected.maxZ, box.maxZ, 1.0E-6, box.toString());
    }

    private static Vec3 at(JavaTickFixture f) {
        return new Vec3(f.player.x, f.player.y, f.player.z);
    }

    /** The player in the air behind the boat it drove, after the tick that answered the teleport out of it. */
    private static JavaTickFixture leave(ProtocolVersion protocol, ClientVersion version) throws Exception {
        var f = riding(protocol, version);
        f.setPassengers(BOAT, List.of(RIDER));
        f.playerPosition(PLACE.add(0, 0.5625, 0), Vec3.ZERO, Set.of());
        PredictionResult answer = f.tick(at(f), false);
        assertTrue(exact(answer), describe(answer));
        return f;
    }

    /** The player driving the boat, with the rider behind. */
    private static JavaTickFixture riding(ProtocolVersion protocol, ClientVersion version) throws Exception {
        var f = new JavaTickFixture(protocol, version);
        f.player.platformPlayer = inWorld();
        f.place(PLACE, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, PLACE.add(0, 0, AHEAD), 0, 0, 0);
        f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, PLACE, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID, RIDER));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        for (int tick = 0; tick < 5; tick++) f.rideTick();
        return f;
    }

    private static PlatformPlayer inWorld() {
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        PlatformPlayer player = Mockito.mock(PlatformPlayer.class);
        Mockito.when(player.getWorld()).thenReturn(world);
        return player;
    }
}
