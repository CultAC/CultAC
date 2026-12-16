package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LivingEntity#aiStep runs travel, then applyEffectsFromBlocks, before LocalPlayer#sendPosition, and Minecraft#runTick
 * handles packets only between client ticks. A cobweb the client receives after a tick's move first sets
 * Entity#stuckSpeedMultiplier at the end of the next tick, so it slows the second move after it.
 */
class JavaCobwebArrivalTickTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput STILL =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** LivingEntity#getFrictionInfluencedSpeed on stone, times KeyboardInput's 0.98 forward impulse. */
    private static final double ACCEL = 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** LivingEntity#travelInAir's ground slowdown, 0.6F * 0.91F. */
    private static final double FRICTION = 0.54600006F;
    /** WebBlock#entityInside without Weaving. */
    private static final double WEB = 0.25;
    private static final BlockPos WEB_AT = new BlockPos(0, FLOOR_Y, 0);

    enum Client {
        V_1_21_11(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11),
        V_26_3(ProtocolVersion.MODEL, ClientVersion.V_26_3);

        final ProtocolVersion protocol;
        final ClientVersion version;

        Client(ProtocolVersion protocol, ClientVersion version) {
            this.protocol = protocol;
            this.version = version;
        }

        JavaTickFixture fixture() throws Exception {
            return protocol == ProtocolVersion.MODEL
                    ? new JavaTickFixture(protocol, version)
                    : JavaTickFixture.olderHost(protocol, version);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theFirstMoveAfterTheCobwebArrivesIsUnslowed(Client client) throws Exception {
        try (var f = client.fixture()) {
            double z = walkTwoTicks(f);
            double carried = (ACCEL * FRICTION + ACCEL) * FRICTION;

            f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());

            double unslowed = carried + ACCEL;
            z += unslowed;
            PredictionResult first = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(first), "first move after the cobweb: " + describe(first));

            z += WEB * (unslowed * FRICTION + ACCEL);
            PredictionResult stuck = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(stuck), "second move after the cobweb: " + describe(stuck));

            z += WEB * ACCEL;
            PredictionResult held = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(held), "third move after the cobweb: " + describe(held));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aClientTheCobwebNeverSlowsStillFlags(Client client) throws Exception {
        try (var f = client.fixture()) {
            double z = walkTwoTicks(f);
            double carried = (ACCEL * FRICTION + ACCEL) * FRICTION;

            f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());

            double unslowed = carried + ACCEL;
            z += unslowed;
            assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));

            z += unslowed * FRICTION + ACCEL;
            assertRejected(f.tick(new Vec3(0.5, FLOOR_Y, z), true), "Speed");
        }
    }

    /**
     * A tick end in bed commits no prediction, yet the client's LivingEntity#aiStep ran applyEffectsFromBlocks with
     * the cobweb in place, so the next move is slowed.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aTickEndInBedAfterTheCobwebArrivesSlowsTheNextMove(Client client) throws Exception {
        try (var f = client.fixture()) {
            standInCobweb(f);
            f.input(FORWARD);
            PredictionResult stuck = f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + WEB * ACCEL), true);
            assertTrue(exact(stuck), describe(stuck));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aTickEndInBedAfterTheCobwebArrivesStillFlagsAnUnslowedWalk(Client client) throws Exception {
        try (var f = client.fixture()) {
            standInCobweb(f);
            f.input(FORWARD);
            double z = 0.5 + ACCEL;
            f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            z += ACCEL * FRICTION + ACCEL;
            assertRejected(f.tick(new Vec3(0.5, FLOOR_Y, z), true), "Speed");
        }
    }

    /**
     * A player standing still on the floor, a cobweb arriving at its feet, then a movement-less tick end in bed, which
     * commits no prediction.
     */
    private static void standInCobweb(JavaTickFixture f) {
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(STILL);
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true)));
        f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());
        f.player.isInBed = true;
        f.tickEnd();
        f.player.isInBed = false;
    }

    /** Two forward ticks from rest on the floor; the z they end at. */
    private static double walkTwoTicks(JavaTickFixture f) {
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(FORWARD);
        double z = 0.5 + ACCEL;
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        z += ACCEL * FRICTION + ACCEL;
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        return z;
    }
}
