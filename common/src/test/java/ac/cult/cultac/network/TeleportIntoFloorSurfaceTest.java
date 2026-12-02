package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A player_position may place the feet a little inside the floor. Shapes#collide returns 0 for any remaining move
 * under 1.0E-7 before it reads the next shape, so the floor's small upward clip survives only when the floor under
 * the box is the last shape BlockCollisions yields for the move's swept box. A slide toward lower Z keeps the feet
 * where the teleport put them while the box spans two floor blocks, and lifts them onto the floor's top on the first
 * fall over a single block.
 */
class TeleportIntoFloorSurfaceTest {
    private static final double INSIDE_FLOOR = Math.nextDown((double) FLOOR_Y);
    private static final Vec3 TELEPORT = new Vec3(0.5, INSIDE_FLOOR, 1.25);
    private static final Vec3 SLIDE = new Vec3(0.0, 0.0, -0.4);
    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    private static final float AIR_FRICTION = 1.0F * 0.91F;
    private static final double FALL = (0.0 - 0.08) * (double) 0.98F;

    @Test
    void aSlideOffATeleportInsideTheFloorRisesOntoItsTop26_3() throws Exception {
        try (var f = new JavaTickFixture()) {
            arrive(f, false);
            assertExact(slide(f));
            assertExact(f.tick(new Vec3(TELEPORT.x, FLOOR_Y, thirdZ()), true));
        }
    }

    @Test
    void aSlideOffATeleportInsideTheFloorRisesOntoItsTop1_21_11() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            arrive(f, true);
            assertExact(slide(f));
            assertExact(f.tick(new Vec3(TELEPORT.x, FLOOR_Y, thirdZ()), true));
        }
    }

    @Test
    void aFallIntoTheFloorAfterTheSameSlideFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            arrive(f, false);
            assertExact(slide(f));
            JavaTickFixture.assertRejected(
                    f.tick(new Vec3(TELEPORT.x, INSIDE_FLOOR + FALL, thirdZ()), false), "VerticalOffset");
        }
    }

    @Test
    void aRiseOffTheFloorAfterTheSameSlideFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            arrive(f, false);
            assertExact(slide(f));
            JavaTickFixture.assertRejected(
                    f.tick(new Vec3(TELEPORT.x, FLOOR_Y - FALL, thirdZ()), true), "VerticalOffset");
        }
    }

    private static double secondZ() {
        return TELEPORT.z + SLIDE.z + SLIDE.z * (double) GROUND_FRICTION;
    }

    private static double thirdZ() {
        return secondZ() + SLIDE.z * (double) GROUND_FRICTION * (double) AIR_FRICTION;
    }

    /**
     * The slide's first tick moves along Z only and leaves the ground; the second falls onto two floor blocks, with air
     * friction after it as LivingEntity#travelInAir reads onGround before the move.
     */
    private static List<PredictionResult> slide(JavaTickFixture f) {
        PredictionResult first = f.tick(TELEPORT.add(SLIDE), false);
        PredictionResult second = f.tick(new Vec3(TELEPORT.x, INSIDE_FLOOR, secondZ()), true);
        return List.of(first, second);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
    }

    private static void assertExact(List<PredictionResult> results) {
        results.forEach(TeleportIntoFloorSurfaceTest::assertExact);
    }

    /** The teleport into the floor, answered, then the server's push toward lower Z. */
    private static void arrive(JavaTickFixture f, boolean legacyAcceptance) {
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(new Vec3(TELEPORT.x, FLOOR_Y, TELEPORT.z), Vec3.ZERO);
        var packet = new ClientboundPlayerPosition(
                1, new Vec3d(TELEPORT.x, TELEPORT.y, TELEPORT.z), new Vec3d(0, 0, 0), 0, 0, Set.of());
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, packet, false);
        new PacketServerTeleport().onPlayerPosition(event, f.player, packet);
        int leading = f.player.lastTransactionSent.get();
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(leading);
        if (legacyAcceptance) {
            f.acceptTeleport(1);
            // ClientPacketListener#handleMovePlayer sends PosRot(onGround=false) after the acceptance.
            var posRot = new ServerboundMovePlayer(
                    TELEPORT.x, TELEPORT.y, TELEPORT.z, f.player.xRot, f.player.yRot, false, false, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, posRot), f.player, posRot);
        } else {
            var accept = new ServerboundAcceptTeleportation(1, new Vec3d(TELEPORT.x, TELEPORT.y, TELEPORT.z), 0, 0);
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, accept), f.player, accept);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.velocity(SLIDE));
    }
}
