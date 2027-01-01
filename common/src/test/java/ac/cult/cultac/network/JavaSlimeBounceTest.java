package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client falls onto slime and bounces. Through 26.1 SlimeBlock#bounceUp turns the whole fall around; from 26.2
 * Entity#restituteMovementAfterCollisions weighs the part of the tick after the landing.
 */
class JavaSlimeBounceTest {
    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98F;
    private static final double FALL = -0.5;
    private static final double HEIGHT = 0.3;

    /**
     * The fall enters a column of falling water beside a wall as it lands. LivingEntity#checkFallDamage adds the
     * current before the bounce through 26.3, and SlimeBlock#stepOn reads the bounce after gravity and drag.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aCurrentOnEntryChangesTheBounceBeforeTheSlimeStep(ClientVersion version) throws Exception {
        PredictionResult next = afterLandingInACurrent(version, 0.0);
        assertTrue(exact(next), describe(next));
        PredictionResult faster = afterLandingInACurrent(version, -0.1);
        assertFalse(faster.getFlags().isEmpty(), describe(faster));
    }

    /** The move after the landing, {@code extra} further than the client's along Z. */
    private static PredictionResult afterLandingInACurrent(ClientVersion version, double extra) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var world = f.player.compensatedWorld;
            int water = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "8");
            world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 1), BlockIds.SLIME_BLOCK.defaultState());
            world.updateBlock(new BlockPos(0, FLOOR_Y, 0), water);
            world.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);

            double height = 0.09;
            double fall = -0.17;
            double speed = -0.12;
            Vec3 at = new Vec3(0.5, FLOOR_Y + height, 1.36);
            f.place(at, new Vec3(0, fall, speed));
            Vec3 floor = at.add(0, -height, speed);
            PredictionResult landing = f.tick(floor, true);
            assertTrue(exact(landing), describe(landing));

            double impact = version == ClientVersion.V_26_4 ? fall : fall - 0.014;
            double portion = height / -impact;
            double bounce = version.isNewerThanOrEquals(ClientVersion.V_26_2)
                    ? (portion * GRAVITY - impact) * (1.0 + portion * (DRAG - 1.0))
                    : -impact;
            double rise = (bounce - GRAVITY) * DRAG;
            double drift = speed * 0.91F;
            var carry = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            assertTrue(
                    carry.stream().anyMatch(v -> Math.abs(v.y - rise) < 1.0E-10 && Math.abs(v.z - drift) < 1.0E-10),
                    carry.toString());
            // The new tick sees the water in Entity#baseTick, before the move.
            return f.tick(floor.add(0, rise - 0.014, drift + extra), false);
        }
    }

    /** SlimeBlock#bounceUp turns a rise a ceiling clipped where the current outweighs it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aCurrentOnEntryTurnsAClippedRise(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var world = f.player.compensatedWorld;
            var registry = DataTables.defaults().registry();
            int trapdoor = registry.block("minecraft:oak_trapdoor").defaultState();
            world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 1), BlockIds.SLIME_BLOCK.defaultState());
            world.updateBlock(new BlockPos(0, FLOOR_Y + 1, 1), registry.with(trapdoor, "half", "top"));
            world.updateBlock(new BlockPos(0, FLOOR_Y, 0), registry.with(BlockIds.WATER.defaultState(), "level", "8"));
            world.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);

            double rise = 0.005;
            double speed = -0.12;
            double ceiling = FLOOR_Y + 1.0 + 13.0 / 16.0 - 1.8F;
            Vec3 at = new Vec3(0.5, ceiling - 0.0025, 1.36);
            f.place(at, new Vec3(0, rise, speed));
            PredictionResult clipped = f.tick(new Vec3(at.x, ceiling, at.z + speed), false);
            assertTrue(exact(clipped), describe(clipped));

            double carried = (0.014 - rise - GRAVITY) * DRAG;
            var carry = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            assertTrue(carry.stream().anyMatch(v -> Math.abs(v.y - carried) < 1.0E-10), carry.toString());
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theBounceIsExactAndAHigherOneIsNot(ClientVersion version) throws Exception {
        double landed = HEIGHT / -FALL;
        double turned = version.isNewerThanOrEquals(ClientVersion.V_26_2)
                ? (landed * GRAVITY - FALL) * (1.0 + landed * (DRAG - 1.0))
                : -FALL;
        double rise = (turned - GRAVITY) * DRAG;
        PredictionResult bounce = risesBy(version, rise);
        assertTrue(exact(bounce), describe(bounce));
        assertFalse(exact(risesBy(version, rise + 0.02)), "higher");
        assertFalse(exact(risesBy(version, rise - 0.02)), "lower");
    }

    private static PredictionResult risesBy(ClientVersion version, double rise) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, z), BlockIds.SLIME_BLOCK.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(new Vec3(0.5, FLOOR_Y + HEIGHT, 0.5), new Vec3(0, FALL, 0));
            PredictionResult landing = f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true);
            assertTrue(exact(landing), describe(landing));
            return f.tick(new Vec3(0.5, FLOOR_Y + rise, 0.5), false);
        }
    }
}
