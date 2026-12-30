package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Camel#tick and AbstractNautilus#tick count the dash cooldown down in every client tick. A client whose packets were
 * held sends those ticks at once, and the timer rejects the ends of the later ones: the cooldown runs out with them.
 */
class RejectedDashCooldownTest {
    private static final int MOUNT = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final long GAME_TIME = 100_000L;
    private static final long SECOND = 1_000_000_000L;

    static Stream<Arguments> mounts() {
        return Stream.of("camel", "nautilus")
                .flatMap(mount -> Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)
                        .map(version -> Arguments.of(mount, version)));
    }

    /** The dash and the 60 ticks after it arrive together, three seconds after the last answer before them. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aDashHeldWithItsCooldownIsFollowedByTheNext(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.dash(3 * SECOND);
            ride.rejectedTickEnds(60);
            assertEquals(0, ride.cooldown());
            assertTrue(ride.takesTheNextDash(), "the next dash was refused");
        }
    }

    /** The dash arrives in its time, and the packets of the next three seconds together. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aCooldownHeldAfterItsDashIsFollowedByTheNext(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.dash(0);
            ride.pass(3 * SECOND);
            ride.rejectedTickEnds(60);
            assertEquals(0, ride.cooldown());
            assertTrue(ride.takesTheNextDash(), "the next dash was refused");
        }
    }

    /** Half of the ticks in their time, the others after a stall. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aCooldownHeldHalfwayRunsOutInItsTime(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.dash(0);
            for (int tick = 0; tick < 20; tick++) {
                ride.f.rideTick();
                ride.pass(SECOND / 20);
            }
            int left = ride.cooldown();
            ride.pass(left * SECOND / 20);
            ride.rejectedTickEnds(left);
            assertEquals(0, ride.cooldown());
        }
    }

    /** The last ends arrive a little sooner after the dash than the client ran them. */
    @ParameterizedTest
    @MethodSource("mounts")
    void aCooldownWhoseLastTickEndsArriveEarlyRunsOut(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.dash(0);
            int left = ride.cooldown();
            ride.pass(left * SECOND / 20 - SECOND / 25);
            ride.rejectedTickEnds(left);
            assertEquals(0, ride.cooldown());
        }
    }

    @ParameterizedTest
    @MethodSource("mounts")
    void tickEndsTheClientHadNoTimeForLeaveTheCooldown(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.dash(0);
            int full = ride.cooldown();
            ride.rejectedTickEnds(60);
            assertTrue(ride.cooldown() >= full - 3, "left " + ride.cooldown() + " of " + full);
            assertTrue(!ride.takesTheNextDash(), "the next dash was taken");
        }
    }

    /** The ticks a client ran since the last ping it answered took their time before the dash. */
    @ParameterizedTest
    @MethodSource("mounts")
    void timeSpentOnTicksBeforeTheDashIsNoTimeForItsCooldown(String mount, ClientVersion version) throws Exception {
        try (Ride ride = new Ride(mount, version)) {
            ride.lastAnswer(3 * SECOND);
            for (int tick = 0; tick < 60; tick++) ride.f.rideTick();
            ride.dash();
            int full = ride.cooldown();
            ride.rejectedTickEnds(60);
            assertTrue(ride.cooldown() >= full - 3, "left " + ride.cooldown() + " of " + full);
            assertTrue(!ride.takesTheNextDash(), "the next dash was taken");
        }
    }

    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        private final PacketEntity mount;

        Ride(String type, ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
            f.place(AT, Vec3.ZERO);
            f.addEntity(MOUNT, "minecraft:" + type, AT);
            f.pongThrough(f.player.lastTransactionSent.get());
            mount = f.player.compensatedEntities.getEntity(MOUNT);
            mount.onGround = true;
            if (mount instanceof PacketEntityCamel camel) {
                camel.hasSaddle = true;
                camel.lastPoseChangeTick = GAME_TIME - 1000L;
            } else {
                ((PacketEntityNautilus) mount).hasSaddle = true;
                ((PacketEntityNautilus) mount).isTame = true;
            }
            f.setPassengers(MOUNT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
        }

        /** The mount dashes, {@code heldFor} after the ping the client last answered was sent. */
        void dash(long heldFor) throws Exception {
            lastAnswer(heldFor);
            dash();
        }

        /** The client's clock at the last ping it answered, which was sent {@code ago}. */
        void lastAnswer(long ago) throws Exception {
            JavaTickFixture.setField(CultPlayer.class, f.player, "playerClockAtLeast", System.nanoTime() - ago);
            f.player.vehicleData.tickClock = System.nanoTime() - ago;
        }

        void dash() {
            if (mount instanceof PacketEntityCamel camel) camel.takeRidingJump();
            else ((PacketEntityNautilus) mount).startDash();
            f.rideTick();
        }

        /** Lets {@code nanos} pass since the dash. */
        void pass(long nanos) throws Exception {
            f.passDashTime(mount, nanos);
        }

        void rejectedTickEnds(int ticks) throws Exception {
            for (int tick = 0; tick < ticks; tick++) {
                f.rejectedTickEnd(f::rideTick);
                // The violations that would set back.
                f.player.checkManager.getCheck(TimerCheck.class).violations = 0;
            }
        }

        int cooldown() {
            return mount instanceof PacketEntityCamel camel
                    ? camel.dashCooldown
                    : ((PacketEntityNautilus) mount).dashCooldown;
        }

        /** Whether the mount takes a jump its rider releases in the next tick. */
        boolean takesTheNextDash() {
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            f.rideTick();
            return mount instanceof PacketEntityCamel camel
                    ? camel.horseJump > 0
                    : ((PacketEntityNautilus) mount).pendingJumpScale > 0;
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
