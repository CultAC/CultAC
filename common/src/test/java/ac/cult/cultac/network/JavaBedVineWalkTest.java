package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The player's centre passes through vines while one edge of the box walks along a bed. */
class JavaBedVineWalkTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double START = -0.4;
    private static final double X = 1.125;
    private static final double TOP = FLOOR_Y + 9.0 / 16;
    private static final double FALL = -0.08 * 0.98F;

    @ParameterizedTest
    @CsvSource({"true, -0.4, 17", "true, -0.51, 18", "false, -0.4, 13"})
    void everyContactBouncesIncludingTheLastMovePastTheEdge(boolean vines, double startZ, int contacts)
            throws Exception {
        try (var f = start(vines, startZ)) {
            Walk walk = new Walk(vines, startZ);
            int count = 0;
            while (walk.onBedOrApproaching()) {
                walk.step(f);
                if (walk.z > -0.3F) {
                    count++;
                    var carried = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
                    assertEquals(Set.of(walk.vy), carried.stream().map(v -> v.y).collect(Collectors.toSet()));
                }
            }
            assertEquals(contacts, count);
            double y = TOP;
            for (int tick = 0; tick < 3; tick++) {
                walk.advance(f, tick == 0);
                y += walk.vy;
                var result = f.tick(new Vec3(X, y, walk.z), false);
                check(result);
                assertEquals(walk.vy, result.getAcceptedClosestToTarget().y, 1.0E-12);
                walk.vy = (walk.vy - 0.08) * 0.98F;
            }
        }
    }

    @Test
    void aGroundClaimAfterClearingTheBedFlags() throws Exception {
        try (var f = start(true, START)) {
            Walk walk = cross(f);
            walk.advance(f, true);
            assertRejected(f.tick(new Vec3(X, TOP + walk.vy, walk.z), true), "GroundSpoof");
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.006, 0.006})
    void fallingTooFarOrTooLittleFlags(double extra) throws Exception {
        try (var f = start(true, START)) {
            Walk walk = cross(f);
            walk.advance(f, true);
            assertRejected(f.tick(new Vec3(X, TOP + walk.vy + extra, walk.z), false), "VerticalOffset");
        }
    }

    @Test
    void jumpingHigherThanTheGroundJumpFlags() throws Exception {
        try (var f = start(true, START)) {
            Walk walk = cross(f);
            f.input(new ServerboundPlayerInput(true, false, false, false, true, false, false));
            walk.advance(f, true);
            assertRejected(f.tick(new Vec3(X, TOP + 0.42F + 0.01, walk.z), false), "VerticalOffset");
        }
    }

    @Test
    void shiftOnTheVineStopsTheFallBeforeCollision() throws Exception {
        try (var f = start(true, START)) {
            Walk walk = new Walk(true, START);
            while (walk.z < 0.5) walk.step(f);
            var shift = new ServerboundPlayerInput(true, false, false, false, false, true, false);
            f.input(shift);
            double move = walk.vz + ClientMoveInput.of(f, shift, 0.3F, 0.1F, 0).z;
            var result = f.tick(new Vec3(X, TOP, walk.z + move), false);
            check(result);
            assertEquals(0.0, result.getValidMovements().getClosestTrace().preCollisionMovement().y);
        }
    }

    private static Walk cross(JavaTickFixture f) {
        Walk walk = new Walk(true, START);
        while (walk.onBedOrApproaching()) walk.step(f);
        return walk;
    }

    private static JavaTickFixture start(boolean vines, double startZ) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        var registry = DataTables.defaults().registry();
        int head = registry.with(
                registry.with(registry.block("minecraft:pink_bed").defaultState(), "facing", "north"), "part", "head");
        var world = f.player.compensatedWorld;
        world.updateBlock(new BlockPos(0, FLOOR_Y, 0), head);
        world.updateBlock(new BlockPos(0, FLOOR_Y, 1), registry.with(head, "part", "foot"));
        if (vines) {
            int vine = registry.with(registry.block("minecraft:vine").defaultState(), "east", "true");
            for (int z = 0; z < 2; z++) world.updateBlock(new BlockPos(1, FLOOR_Y, z), vine);
        }
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(X, FLOOR_Y, startZ), new Vec3(0, FALL, 0));
        f.input(FORWARD);
        return f;
    }

    private static final class Walk {
        final boolean vines;
        double z;
        double vz;
        double vy = FALL;

        Walk(boolean vines, double startZ) {
            z = startZ;
            this.vines = vines;
        }

        // Entity#checkSupportingBlock tries the old footprint when the new one clears the bed.
        boolean onBedOrApproaching() {
            return z < 2 + 0.3F;
        }

        void step(JavaTickFixture f) {
            advance(f, true);
            boolean bed = z > -0.3F;
            check(f.tick(new Vec3(X, bed ? TOP : FLOOR_Y, z), true));
            if (bed) vy = (-vy * 0.66F - 0.08) * 0.98F;
        }

        void advance(JavaTickFixture f, boolean grounded) {
            double move = vz + ClientMoveInput.of(f, FORWARD, 1.0F, grounded ? 0.1F : 0.02F, 0).z;
            if (vines && z >= 0 && z < 2) move = Math.min(move, 0.15F);
            z += move;
            vz = move * (grounded ? 0.6F * 0.91F : 0.91F);
        }
    }

    private static void check(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
