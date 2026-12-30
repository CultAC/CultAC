package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A 1.21.11 or 26.1 client that stood on a bed walks off its edge. Every grounded tick Entity#move clips the descending
 * velocity at the bed's top (y 69.5625), BedBlock#bounceUp reverses it at 0.66F and LivingEntity#travelInAir applies
 * gravity, so the vertical velocity settles where {@code v = (-0.66F * v - 0.08) * 0.98F}, about -0.0476, and the
 * first airborne move falls by it.
 */
class JavaBedSettledWalkOffTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    /** Facing +X. */
    private static final float YAW = -90.0F;
    /** LivingEntity#getFrictionInfluencedSpeed on a block of friction 0.6, and Player's airborne speed. */
    private static final float GROUND_SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
    private static final float AIR_SPEED = 0.02F;
    private static final double BED_TOP = 69.5625;
    private static final double FLOOR_TOP = 69.0;
    /** The bed's east face at x = 1 plus half the player's width. */
    private static final double EDGE_X = 1.3;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theFirstMoveOffTheBedFallsByTheSettledBounce(ClientVersion version) throws Exception {
        try (var f = standOnBed(version)) {
            Walk walk = walkToTheEdge(f);
            double velocityY = walk.velocityY;
            double y = BED_TOP;
            for (int tick = 0; y > FLOOR_TOP; tick++) {
                // The first tick past the edge still starts on the ground.
                walk.advance(f, tick == 0);
                boolean lands = y + velocityY <= FLOOR_TOP;
                y = lands ? FLOOR_TOP : y + velocityY;
                check(f, "off the bed " + tick, walk.x, y, walk.z, lands);
                velocityY = (velocityY - 0.08) * (double) 0.98F;
            }
        }
    }

    /** Leaving the bed with the velocity of a single bounce from rest, -0.0277, is a fall vanilla does not make. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void leavingTheBedWithAFreshBounceStillFlags(ClientVersion version) throws Exception {
        try (var f = standOnBed(version)) {
            Walk walk = walkToTheEdge(f);
            double freshBounce = (0.0784000015258789 * 0.66F - 0.08) * (double) 0.98F;
            walk.advance(f, true);
            PredictionResult result = f.tick(new Vec3(walk.x, BED_TOP + freshBounce, walk.z), false);
            assertRejected(result, "VerticalOffset");
        }
    }

    /** A floor at y 68, a bed at y 69 and the client standing still on it with the settled velocity. */
    private static JavaTickFixture standOnBed(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        int head = registry.with(
                registry.with(registry.block("minecraft:pink_bed").defaultState(), "facing", "north"), "part", "head");
        int foot = registry.with(head, "part", "foot");
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, 68, z), BlockIds.STONE.defaultState());
            }
        }
        f.player.compensatedWorld.updateBlock(new BlockPos(0, 69, 0), head);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, 69, 1), foot);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

        double velocityY = -0.0784000015258789;
        for (int tick = 0; tick < 200; tick++) velocityY = settle(velocityY);
        f.place(new Vec3(0.5, BED_TOP, 0.5), new Vec3(0.0, velocityY, 0.0));
        f.player.xRot = YAW;
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager
                .getSimulationProcessor()
                .setLastOnGround(DesyncStatus.fromBoolean(true));
        return f;
    }

    /** Walks forward from the middle of the bed until the box has left it. */
    private static Walk walkToTheEdge(JavaTickFixture f) throws Exception {
        f.input(FORWARD);
        double velocityY = -0.0784000015258789;
        for (int tick = 0; tick < 200; tick++) velocityY = settle(velocityY);
        Walk walk = new Walk(velocityY);
        while (walk.x <= EDGE_X) {
            walk.advance(f, true);
            check(f, "on the bed " + walk.x, walk.x, BED_TOP, walk.z, true);
        }
        return walk;
    }

    /** The client's horizontal position and movement, and the settled vertical velocity it leaves the bed with. */
    private static final class Walk {
        final double velocityY;
        double x = 0.5;
        double z = 0.5;
        private Vec3 carried = Vec3.ZERO;

        Walk(double velocityY) {
            this.velocityY = velocityY;
        }

        /** LivingEntity#travelInAir's input, move and friction for one tick that starts on the ground or not. */
        void advance(JavaTickFixture f, boolean onGround) {
            float speed = onGround ? GROUND_SPEED : AIR_SPEED;
            Vec3 move = carried.add(ClientMoveInput.of(f, FORWARD, 1.0F, speed, YAW));
            x += move.x;
            z += move.z;
            carried = move.scale(onGround ? 0.6F * 0.91F : 0.91F);
        }
    }

    private static void check(JavaTickFixture f, String tick, double x, double y, double z, boolean onGround) {
        PredictionResult result = f.tick(new Vec3(x, y, z), onGround);
        assertTrue(
                !result.isExempt()
                        && result.getOffset() < 1.0E-5
                        && result.getFlags().stream()
                                .map(flag -> flag.getCheck().getCheckName())
                                .noneMatch(name -> name.equals("VerticalOffset") || name.equals("Simulation")),
                tick + ": " + describe(result));
    }

    /** BedBlock#bounceUp of a falling velocity, then LivingEntity#travelInAir's gravity and drag. */
    private static double settle(double velocityY) {
        return (-velocityY * 0.66F - 0.08) * (double) 0.98F;
    }
}
