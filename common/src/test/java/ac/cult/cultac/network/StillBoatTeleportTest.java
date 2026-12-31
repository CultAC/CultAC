package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A plain "/tp boat x y z" of a boat that floats still under its rider. AbstractBoat#floatBoat never quite stops its
 * bobbing. From 1.21.11 to 26.2 InterpolationHandler#interpolate adds however small a travel to the target, which
 * ServerboundMoveVehiclePacket#fromEntity reports; from 26.3 AbstractInterpolationHandler adds only one whose squared
 * length is over 1.0E-5F.
 */
class StillBoatTeleportTest {
    private static final int BOAT = 100;
    private static final int WATER_Y = FLOOR_Y + 1;
    private static final double HEIGHT = 0.5625F;
    /** The height where AbstractBoat#floatBoat's buoyancy carries the boat's weight. */
    private static final double AFLOAT = (WATER_Y + 8.0F / 9.0F) - 0.65 * HEIGHT;

    private static final Vec3 REST = new Vec3(0.5, AFLOAT, 0.5);

    /** AbstractBoat#tick on still water with no keys held, after its interpolation step. */
    private static final class Bobbing {
        final double smallestCarried;
        double x = REST.x;
        double y = REST.y;
        double velocity;
        double targetX;
        double targetY;
        double lerpedY;
        double lerpedX;
        int steps;

        Bobbing(ClientVersion version) {
            smallestCarried = version.isNewerThanOrEquals(ClientVersion.V_26_3) ? 1.0E-5F : 0;
        }

        void teleport(double toX, double toY) {
            targetX = toX;
            targetY = toY;
            velocity = 0;
            lerpedX = x;
            lerpedY = y;
            steps = 3;
        }

        void tick() {
            double surface = WATER_Y + 8.0F / 9.0F;
            if (steps > 0) {
                double carriedX = x - lerpedX;
                double carriedY = y - lerpedY;
                if (carriedX * carriedX + carriedY * carriedY > smallestCarried) {
                    targetX += carriedX;
                    targetY += carriedY;
                }
                x += 1.0 / steps * (targetX - x);
                y += 1.0 / steps * (targetY - y);
                lerpedX = x;
                lerpedY = y;
                steps--;
            }
            velocity = (velocity - 0.04 + (surface - y) / HEIGHT * (0.04 / 0.65)) * 0.75;
            y += velocity;
        }

        Vec3 report() {
            return steps > 0 ? new Vec3(targetX, targetY, REST.z) : new Vec3(x, y, REST.z);
        }
    }

    /** The longer the boat has floated, the smaller the travel its path hides. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3", "V26_4, V_26_4"})
    void aFloatingBoatFollowsAPlainTeleport(ProtocolVersion protocol, ClientVersion version) throws Exception {
        for (int afloat = 2; afloat <= 62; afloat += 3) {
            try (var f = new JavaTickFixture(protocol, version);
                    var ignored = observeOnly()) {
                Bobbing boat = afloat(f, afloat, 0.01);
                teleport(f, boat, boat.y);
                assertFollows(f, boat, "afloat " + afloat);
            }
        }
    }

    private static void assertFollows(JavaTickFixture f, Bobbing boat, String name) {
        for (int tick = 0; tick < 6; tick++) {
            boat.tick();
            PredictionResult result = f.rideTick(boat.report(), false);
            String at = name + " tick " + tick + " " + describe(result);
            assertTrue(!result.hasEffectiveFlags() && !result.isExempt(), at);
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations, at);
        }
    }

    /** A height typed with three decimals is a little off the one the boat rests at, and only that makes it bob. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, 0.0003",
        "V1_21_11, V_1_21_11, -0.0003",
        "V26_2, V_26_2, 0.0003",
        "V26_2, V_26_2, -0.0003",
        "V26_3, V_26_3, 0.0003",
        "V26_3, V_26_3, -0.0003",
        "V26_4, V_26_4, 0.0003",
        "V26_4, V_26_4, -0.0003"
    })
    void aBoatAtRestFollowsATeleportToARoundedHeight(ProtocolVersion protocol, ClientVersion version, double off)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Bobbing boat = afloat(f, 10, 0);
            assertEquals(AFLOAT, boat.y, 1.0E-9);
            teleport(f, boat, AFLOAT + off);
            assertFollows(f, boat, "off " + off);
        }
    }

    /** A report beside the boat's own flags in every tick of the path and after it. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3", "V26_4, V_26_4"})
    void aMoveBesideTheTeleportedBoatFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        for (int shifted = 0; shifted < 5; shifted++) {
            try (var f = new JavaTickFixture(protocol, version);
                    var ignored = observeOnly()) {
                Bobbing boat = afloat(f, 50, 0.01);
                teleport(f, boat, boat.y);
                for (int tick = 0; tick < shifted; tick++) {
                    boat.tick();
                    f.rideTick(boat.report(), false);
                }
                boat.tick();
                PredictionResult result = f.rideTick(boat.report().add(0, 0, 0.05), false);
                assertTrue(result.hasFlag(VehicleOffset.class), "tick " + shifted + " " + describe(result));
            }
        }
    }

    /** The player on a boat {@code ticks} after it began to settle {@code above} its resting height. */
    private static Bobbing afloat(JavaTickFixture f, int ticks, double above) throws Exception {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        var offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.water(new BlockPos(-4, WATER_Y, -4), new BlockPos(8, WATER_Y, 4));
        Vec3 start = REST.add(0, above, 0);
        f.place(start, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.addEntity(BOAT, "minecraft:oak_boat", start);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        Bobbing boat = new Bobbing(f.player.getClientVersion());
        boat.y = start.y;
        for (int tick = 0; tick < ticks; tick++) {
            if (tick % 40 == 0) f.resetTimerBalances();
            boat.tick();
            PredictionResult result = f.rideTick(boat.report(), false);
            assertTrue(!result.hasFlag(VehicleOffset.class), "afloat " + tick + " " + describe(result));
        }
        offset.violations = 0;
        return boat;
    }

    /** Three blocks along x to {@code height}, with the rotation left as it is. */
    private static void teleport(JavaTickFixture f, Bobbing boat, double height) {
        Vec3 to = new Vec3(REST.x + 3, height, REST.z);
        boat.teleport(to.x, to.y);
        var packet = new ClientboundTeleportEntity(
                BOAT, vec3d(to), new Vec3d(0, 0, 0), 0F, 0F, Set.of(Relative.Y_ROT, Relative.X_ROT), false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
