package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client on a slime block that a sticky piston pushes up. From 26.3 Minecraft#tick runs
 * PistonMovingBlockEntity#moveCollidedEntities after the travel and before LocalPlayer#sendChanges: the packet of the
 * pass holds the shove, and the travel after it holds the launch of 1 the slime set.
 */
class JavaPistonSlimeLaunchTickTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final double SHOVE = 0.51;
    private static final Vec3 ON_BLOCK = new Vec3(0.5, FLOOR_Y + 2, 0.5);
    /** A fall from rest here ends above the first pass's sweep, and the next one on the block before the second. */
    private static final double ABOVE = 0.6;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void theLaunchMovesTheTravelAfterTheShove(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block")) {
            Vec3 at = shoved(f);
            at = at.add(0, 1.0, 0);
            PredictionResult launched = f.tick(at, false);
            assertTrue(exact(launched), "launched " + describe(launched));
            PredictionResult rising = f.tick(at.add(0, (1.0 - 0.08) * (double) 0.98F, 0), false);
            assertTrue(exact(rising), "rising " + describe(rising));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void theLaunchOfTheLastPassMovesTheTravelAfterIt(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block")) {
            Vec3 at = shovedByTheLastPass(f).add(0, 1.0, 0);
            PredictionResult launched = f.tick(at, false);
            assertTrue(exact(launched), "launched " + describe(launched));
            PredictionResult rising = f.tick(at.add(0, (1.0 - 0.08) * (double) 0.98F, 0), false);
            assertTrue(exact(rising), "rising " + describe(rising));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aRiseAfterTheLastPassFlags(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block")) {
            assertFlags(f.tick(shovedByTheLastPass(f).add(0, 1.01, 0), false));
        }
        try (var f = pushed(version, "minecraft:stone")) {
            assertFlags(f.tick(shovedByTheLastPass(f).add(0, 1.0, 0), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aRiseBesideTheLaunchFlags(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block")) {
            assertFlags(f.tick(shoved(f).add(0, 1.55, 0), false));
        }
        try (var f = pushed(version, "minecraft:slime_block")) {
            Vec3 at = shoved(f).add(0, 1.0, 0);
            f.tick(at, false);
            assertFlags(f.tick(at.add(0, 1.0, 0), false));
        }
        try (var f = pushed(version, "minecraft:stone")) {
            assertFlags(f.tick(shoved(f).add(0, 1.0, 0), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLaunchInThePacketOfTheShoveFlags(ClientVersion version) throws Exception {
        try (var f = pushed(version, "minecraft:slime_block")) {
            assertFlags(f.tick(ON_BLOCK.add(0, SHOVE + 1.0, 0), false));
        }
    }

    private static Vec3 shoved(JavaTickFixture f) {
        Vec3 at = ON_BLOCK.add(0, SHOVE, 0);
        PredictionResult shoved = f.tick(at, false);
        assertTrue(exact(shoved), "shoved " + describe(shoved));
        return at;
    }

    /** The client falls past the first pass onto the moving block, and the second pass shoves it off that. */
    private static Vec3 shovedByTheLastPass(JavaTickFixture f) {
        Vec3 at = ON_BLOCK.add(0, ABOVE, 0);
        f.place(at, new Vec3(0, FALL, 0));
        at = at.add(0, FALL, 0);
        PredictionResult falling = f.tick(at, false);
        assertTrue(exact(falling), "falling " + describe(falling));
        at = ON_BLOCK.add(0, 0.5 + SHOVE, 0);
        PredictionResult shoved = f.tick(at, false);
        assertTrue(exact(shoved), "shoved " + describe(shoved));
        return at;
    }

    private static JavaTickFixture pushed(ClientVersion version, String block) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        BlockPos base = new BlockPos(0, FLOOR_Y, 0);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(0, FLOOR_Y + 1, 0), REGISTRY.block(block).defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ON_BLOCK, new Vec3(0, FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        PredictionResult rest = f.tick(ON_BLOCK, true);
        assertTrue(exact(rest), "rest " + describe(rest));
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        return f;
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
