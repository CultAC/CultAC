package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Observe-only accepts a flagged move in place of the setback. Entity#move zeroed the deltaMovement of each axis a block
 * stopped in that move, so the client's next travel starts without it.
 */
class AcceptedMoveCollisionTest {
    private static final double HEAD_ROOM = 0.2;
    private static final double RISE = 0.3;
    private static final int CEILING_Y = FLOOR_Y + 20;

    @Test
    void aCeilingEndsTheAcceptedMovesRise() throws Exception {
        try (var f = observing()) {
            Vec3 at = acceptUnderCeiling(f);
            PredictionResult next = f.tick(at.add(0.5 * (double) 0.91F, (0.0 - 0.08) * (double) 0.98F, 0), false);
            assertTrue(exact(next), describe(next));
        }
    }

    @Test
    void hoveringUnderTheCeilingStillFlags() throws Exception {
        try (var f = observing()) {
            Vec3 at = acceptUnderCeiling(f);
            PredictionResult next = f.tick(at.add(0.5 * (double) 0.91F, 0, 0), false);
            assertTrue(next.hasEffectiveFlags(), describe(next));
        }
    }

    @Test
    void anAcceptedStepLeavesNoRise() throws Exception {
        try (var f = observing()) {
            double x = 0.3;
            Vec3 at = acceptOntoSlab(f, x);
            PredictionResult next = f.tick(at.add(x * (0.6F * 0.91F), 0, 0), true);
            assertTrue(exact(next), describe(next));
        }
    }

    @Test
    void risingOnAfterAnAcceptedStepFlags() throws Exception {
        try (var f = observing()) {
            double x = 0.3;
            Vec3 at = acceptOntoSlab(f, x);
            PredictionResult next = f.tick(at.add(x * (0.6F * 0.91F), (0.5 - 0.08) * (double) 0.98F, 0), false);
            assertTrue(next.hasEffectiveFlags(), describe(next));
        }
    }

    /** A step onto a slab with a sideways move the engine cannot explain, accepted in place of its setback. */
    private static Vec3 acceptOntoSlab(JavaTickFixture f, double x) {
        for (int slab = 1; slab <= 4; slab++)
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(slab, FLOOR_Y, 0),
                    DataTables.defaults().registry().block("minecraft:stone_slab").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        Vec3 at = new Vec3(0.6, FLOOR_Y, 0.5);
        f.place(at, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(at, Vec3.ZERO));
        at = at.add(x, 0.5, 0);
        PredictionResult flagged = f.tick(at, true);
        assertTrue(flagged.isAcceptedInPlaceOfSetback(), describe(flagged));
        return at;
    }

    /** A rise into the ceiling with a sideways move the engine cannot explain, accepted in place of its setback. */
    private static Vec3 acceptUnderCeiling(JavaTickFixture f) {
        for (int x = -3; x <= 3; x++)
            for (int z = -3; z <= 3; z++)
                f.player.compensatedWorld.updateBlock(new BlockPos(x, CEILING_Y, z), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        Vec3 at = new Vec3(0.5, CEILING_Y - (double) 1.8F - HEAD_ROOM, 0.5);
        f.place(at, new Vec3(0, RISE, 0));
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(at, Vec3.ZERO));
        at = at.add(0.5, HEAD_ROOM, 0);
        PredictionResult flagged = f.tick(at, false);
        assertTrue(flagged.hasEffectiveFlags(), describe(flagged));
        assertTrue(flagged.isAcceptedInPlaceOfSetback(), describe(flagged));
        return at;
    }

    private static JavaTickFixture observing() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
        return f;
    }
}
