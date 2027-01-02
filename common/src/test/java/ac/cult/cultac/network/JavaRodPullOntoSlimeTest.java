package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.FishingRodPull;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * FishingHook#pullEntity adds its whole pull to a player on a slime floor. Entity#move stops the downward part there and
 * reports y 0, SlimeBlock#bounceUp (from 26.2 Entity#restituteMovementAfterCollisions) returns it, and
 * SlimeBlock#stepOn slows the slide only when the bounce, less gravity, leaves under 0.1 vertical speed.
 */
class JavaRodPullOntoSlimeTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double RESTING_Y = (0.0 - 0.08) * (double) 0.98F;
    private static final double SLIME_FRICTION = 0.8F * 0.91F;
    private static final Vec3 OWNER_BELOW = STANDING.add(4.5, -10.0, 5.5);
    private static final Vec3 OWNER_LEVEL = STANDING.add(6.0, 0.25, 9.5);
    /** The carried y of a player a bounce too small to leave the floor has just moved. */
    private static final double SMALL_BOUNCE_Y = 0.09;

    enum Client {
        V_1_21_11(ClientVersion.V_1_21_11),
        V_26_1(ClientVersion.V_26_1),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullIntoSlimeBouncesAndKeepsItsSlide(Client client) throws Exception {
        try (var f = standing(client, RESTING_Y)) {
            Vec3 delta = pulledDelta(OWNER_BELOW, RESTING_Y);
            pull(f, OWNER_BELOW);
            Vec3 slid = STANDING.add(delta.x, 0.0, delta.z);
            PredictionResult first = f.tick(slid, true);
            assertTrue(exact(first), describe(first));

            Vec3 carried = afterLanding(client, delta);
            Vec3 bounced = slid.add(carried);
            PredictionResult second = f.tick(bounced, false);
            assertTrue(exact(second), describe(second));

            PredictionResult third = f.tick(bounced.add(airborne(carried, SLIME_FRICTION)), false);
            assertTrue(exact(third), describe(third));
        }
    }

    /** A pull too weak to bounce leaves the player on the floor, where SlimeBlock#stepOn slows the slide. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullTooWeakToBounceIsSlowedBySlime(Client client) throws Exception {
        try (var f = standing(client, SMALL_BOUNCE_Y)) {
            Vec3 delta = pulledDelta(OWNER_LEVEL, SMALL_BOUNCE_Y);
            pull(f, OWNER_LEVEL);
            Vec3 slid = STANDING.add(delta.x, 0.0, delta.z);
            PredictionResult first = f.tick(slid, true);
            assertTrue(exact(first), describe(first));

            Vec3 carried = afterLanding(client, delta);
            PredictionResult second = f.tick(slid.add(carried.x, 0.0, carried.z), true);
            assertTrue(exact(second), describe(second));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theSameSlideWithoutThePullFlags(Client client) throws Exception {
        try (var f = standing(client, RESTING_Y)) {
            Vec3 delta = pulledDelta(OWNER_BELOW, RESTING_Y);
            assertFlags(f.tick(STANDING.add(delta.x, 0.0, delta.z), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aBounceHigherThanThePullFlags(Client client) throws Exception {
        try (var f = standing(client, RESTING_Y)) {
            Vec3 delta = pulledDelta(OWNER_BELOW, RESTING_Y);
            pull(f, OWNER_BELOW);
            Vec3 slid = STANDING.add(delta.x, 0.0, delta.z);
            assertTrue(exact(f.tick(slid, true)));
            assertFlags(f.tick(slid.add(afterLanding(client, delta)).add(0.0, 0.2, 0.0), false));
        }
    }

    /** The slide only a bounce leaves whole, made without leaving the floor. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void anUnslowedSlideAfterAWeakPullFlags(Client client) throws Exception {
        try (var f = standing(client, SMALL_BOUNCE_Y)) {
            Vec3 delta = pulledDelta(OWNER_LEVEL, SMALL_BOUNCE_Y);
            pull(f, OWNER_LEVEL);
            Vec3 slid = STANDING.add(delta.x, 0.0, delta.z);
            assertTrue(exact(f.tick(slid, true)));
            assertFlags(f.tick(slid.add(delta.x * SLIME_FRICTION, 0.0, delta.z * SLIME_FRICTION), true));
        }
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    /** 0.1 of the owner's position less the hook's, which FishingHook#tick holds at the player's Entity#getY(0.8). */
    private static Vec3 pulledDelta(Vec3 owner, double y) {
        return new Vec3(
                (owner.x - STANDING.x) * 0.1,
                y + (owner.y - (STANDING.y + (double) 1.8F * 0.8)) * 0.1,
                (owner.z - STANDING.z) * 0.1);
    }

    /** The deltaMovement after a tick whose move {@code delta} the slime floor stopped at once. */
    private static Vec3 afterLanding(Client client, Vec3 delta) {
        double bounced = client.version.isNewerThanOrEquals(ClientVersion.V_26_2) && -delta.y <= 0.08 ? 0.0 : -delta.y;
        double y = (bounced - 0.08) * (double) 0.98F;
        double stepOn = Math.abs(y) < 0.1 ? 0.4 + Math.abs(y) * 0.2 : 1.0;
        return new Vec3(delta.x * SLIME_FRICTION * stepOn, y, delta.z * SLIME_FRICTION * stepOn);
    }

    private static Vec3 airborne(Vec3 delta, double friction) {
        return new Vec3(delta.x * friction, (delta.y - 0.08) * (double) 0.98F, delta.z * friction);
    }

    private static void pull(JavaTickFixture f, Vec3 owner) {
        f.player.compensatedEntities.fishingRodPulls.add(FishingRodPull.of(
                GetBoundingBox.getBoundingBoxFromPosAndSize(owner.x, owner.y, owner.z, 0.6F, 1.8F), null, null, 0.6F, 1.8F, 0.0D, null));
    }

    private static JavaTickFixture standing(Client client, double y) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_3, client.version);
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, FLOOR_Y - 1, z), BlockIds.SLIME_BLOCK.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STANDING, new Vec3(0.0, y, 0.0));
        f.input(NONE);
        return f;
    }
}
