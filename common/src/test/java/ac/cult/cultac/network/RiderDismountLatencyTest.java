package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.anticheat.NettyScheduler;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.lists.EvictingQueue;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * LocalPlayer#tick sends a passenger's rotation each tick, and no position of its own. ServerPlayer#stopRiding sends
 * the rider its motion with the dismount, and the client answers both before it sends its first position on foot.
 */
class RiderDismountLatencyTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int VEHICLE = 100;
    private static final int DRIVER = 101;
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);
    /** max-knockback-ping-ms and the watchdog's 50 ms margin. */
    private static final int LIMIT_MS = 1_050;

    static List<Arguments> rides() {
        var rides = new ArrayList<Arguments>();
        for (var version : List.of(
                ClientVersion.V_1_21_4, ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            for (int type : List.of(
                    EntityTypeIds.PIG, EntityTypeIds.HORSE, EntityTypeIds.MINECART, EntityTypeIds.ARMOR_STAND))
                rides.add(Arguments.of(version, type, false));
            rides.add(Arguments.of(version, EntityTypeIds.OAK_BOAT, true));
        }
        return rides;
    }

    @ParameterizedTest
    @MethodSource("rides")
    void aRiderThatTickedUntilItGotOffIsNotSetBack(ClientVersion version, int type, boolean driven)
            throws Exception {
        try (var f = mounted(version, type, driven)) {
            f.rideTick();
            f.pongThrough(dismount(f, driven));
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertNotNull(f.player.checkManager.getKnockbackHandler().lastSent);
            assertFalse(watchdog(f, System.nanoTime()));
        }
    }

    /** The first position on foot is due from the last tick of the ride. */
    @ParameterizedTest
    @MethodSource("rides")
    void aRiderThatSendsNoTickAfterItGotOffIsSetBackAtTheLimit(ClientVersion version, int type, boolean driven)
            throws Exception {
        try (var f = mounted(version, type, driven)) {
            long before = System.nanoTime();
            f.rideTick();
            long after = System.nanoTime();
            f.pongThrough(dismount(f, driven));
            assertFalse(watchdog(f, before + (LIMIT_MS - 10) * MS), "within the limit");
            assertTrue(watchdog(f, after + (LIMIT_MS + 1) * MS), "past the limit");
        }
    }

    @ParameterizedTest
    @MethodSource("rides")
    void aRiderThatSentNoTickBeforeItGotOffIsSetBackAtOnce(ClientVersion version, int type, boolean driven)
            throws Exception {
        try (var f = mounted(version, type, driven)) {
            f.pongThrough(dismount(f, driven));
            assertTrue(watchdog(f, System.nanoTime()));
        }
    }

    /** The age of a motion runs from its send while its answer is held, whatever else the client sends. */
    @ParameterizedTest
    @MethodSource("rides")
    void aHeldMotionIsSetBackAtItsOwnAge(ClientVersion version, int type, boolean driven) throws Exception {
        try (var f = mounted(version, type, driven)) {
            f.setPassengers(VEHICLE, driven ? List.of(DRIVER) : List.of());
            int left = f.player.lastTransactionSent.get();
            f.velocity(Vec3.ZERO);
            TransactionVel motion = f.player.checkManager.getKnockbackHandler().lastSent;
            f.rideTick();
            f.pongThrough(left);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            moves(f).add(motion.getSentAt() + LIMIT_MS * MS);
            assertFalse(watchdog(f, motion.getSentAt() + (LIMIT_MS - 1) * MS), "within the limit");
            assertTrue(watchdog(f, motion.getSentAt() + (LIMIT_MS + 1) * MS), "past the limit");
        }
    }

    /** On the vehicle, twice the limit after the last position on foot. */
    private static JavaTickFixture mounted(ClientVersion version, int type, boolean driven) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.nettyScheduler.removeScheduler();
        f.place(SEAT, Vec3.ZERO);
        f.input(NONE);
        f.tick(SEAT, true);
        f.player.compensatedEntities.addEntity(VEHICLE, type, SEAT, 0, 0, 0);
        if (driven) f.player.compensatedEntities.addEntity(DRIVER, EntityTypeIds.PIG, SEAT, 0, 0, 0);
        int self = f.player.entityID;
        f.setPassengers(VEHICLE, driven ? List.of(DRIVER, self) : List.of(self));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        moves(f).clear();
        moves(f).add(System.nanoTime() - 2 * LIMIT_MS * MS);
        return f;
    }

    /** The ping behind the dismount and the motion sent with it. */
    private static int dismount(JavaTickFixture f, boolean driven) {
        f.setPassengers(VEHICLE, driven ? List.of(DRIVER) : List.of());
        return f.velocity(Vec3.ZERO);
    }

    private static EvictingQueue<Long> moves(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastMovementTime();
    }

    /** Whether the watchdog sets the player back at {@code now}. */
    private static boolean watchdog(JavaTickFixture f, long now) throws Exception {
        Method exceeded = NettyScheduler.class.getDeclaredMethod("knockbackLatencyExceeded", long.class);
        exceeded.setAccessible(true);
        return (boolean) exceeded.invoke(f.player.nettyScheduler, now);
    }
}
