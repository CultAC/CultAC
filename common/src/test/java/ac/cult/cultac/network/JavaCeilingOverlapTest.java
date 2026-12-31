package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A crouching player rising under a boat whose bottom has come to lie a hair below the top of its head.
 * VoxelShape#collideX still stops a move at a face the box overlaps by less than 1.0E-7 and returns that overlap, so
 * Entity#collide turns the whole rise into a move down by it.
 */
class JavaCeilingOverlapTest {
    private static final ServerboundPlayerInput CROUCH_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final double RISE = 0.2;
    private static final double AIR_INPUT = 0.02F * 0.98F * 0.3F;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 1, 0.5);
    private static final double HEAD = START.y + (double) Pose.CROUCHING.height;

    @Test
    void aRiseUnderAFaceTheHeadOverlapsByARoundingErrorEndsAtTheFace() throws Exception {
        for (double overlap : new double[] {1.0E-13, 1.0E-10, 5.0E-8}) {
            double boat = HEAD - overlap;
            try (var f = risingUnder(boat)) {
                double end = START.y + (boat - HEAD);
                PredictionResult result = f.tick(new Vec3(START.x, end, START.z + AIR_INPUT), false);
                assertTrue(exact(result), overlap + ": " + describe(result));
            }
        }
    }

    @Test
    void aFallInsteadOfTheRiseFlags() throws Exception {
        try (var f = risingUnder(HEAD - 1.0E-10)) {
            assertFlagged(f.tick(START.add(0.0, -0.01, AIR_INPUT), false));
        }
    }

    private static JavaTickFixture risingUnder(double boatBottom) throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedEntities.addEntity(
                100, EntityTypeIds.OAK_BOAT, new Vec3(START.x, boatBottom, START.z), 0, 0, 0);
        f.player.pose = Pose.CROUCHING;
        f.place(START, new Vec3(0.0, RISE, 0.0));
        f.input(CROUCH_FORWARD);
        return f;
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(exact(result), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
