package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A client that walks exactly diagonally into the corner of a block passes it along one axis, X on a tie. */
class JavaDiagonalCornerTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final float YAW = 135.0F;
    private static final int SHULKER = 100;
    private static final int HAT = 101;
    private static final double WALL_X = 0.0;
    private static final double WALL_Z = 5.0;

    @Test
    void aWalkIntoABlockCornerSlidesAlongTheAxisItsAxisStepOrderMovesFirst() throws Exception {
        for (int start = 0; start < 60; start++) assertTrue(walk(away(start), false, 0.0), "start " + start);
    }

    @Test
    void aWalkIntoAShulkerCornerSlidesAlongTheAxisItsAxisStepOrderMovesFirst() throws Exception {
        for (int start = 0; start < 60; start++) assertTrue(walk(away(start), true, 0.0), "start " + start);
    }

    @Test
    void aFasterSlideBehindABlockCornerStillFlags() throws Exception {
        for (int start = 0; start < 60; start += 7) assertFalse(walk(away(start), false, 0.03), "start " + start);
    }

    @Test
    void aFasterSlideBehindAShulkerCornerStillFlags() throws Exception {
        for (int start = 0; start < 60; start += 7) assertFalse(walk(away(start), true, 0.03), "start " + start);
    }

    private static double away(int start) {
        return 0.41 + start * 0.0171;
    }

    /** Whether every tick of the walk up to the corner and three ticks past it is exact. */
    private static boolean walk(double away, boolean shulker, double extra) throws Exception {
        try (var f = new JavaTickFixture()) {
            if (shulker) {
                Vec3 at = new Vec3(WALL_X - 0.5, FLOOR_Y, WALL_Z - 0.5);
                f.player.compensatedEntities.addEntity(SHULKER, EntityTypeIds.SHULKER, at, 0, 0, 0);
                // Entity#push leaves a player with a passenger alone.
                f.player.compensatedEntities.addEntity(HAT, EntityTypeIds.ITEM_DISPLAY, at.add(0, 3, 0), 0, 0, 0);
                f.setPassengers(f.player.entityID, List.of(HAT));
                f.pongThrough(f.player.lastTransactionSent.get());
            } else {
                BlockPos at = new BlockPos((int) WALL_X - 1, FLOOR_Y, (int) WALL_Z - 1);
                f.player.compensatedWorld.updateBlock(at, BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 at = new Vec3(WALL_X + away, FLOOR_Y, WALL_Z + away);
            f.place(at, new Vec3(0, FALL, 0));
            f.player.xRot = YAW;
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, YAW);
            double velocityX = 0.0, velocityZ = 0.0;
            int past = 0;
            for (int tick = 0; past < 3; tick++) {
                assertTrue(tick < 20, "the walk met no corner");
                double x = velocityX + input.x, z = velocityZ + input.z;
                boolean zFirst = Math.abs(x) < Math.abs(z);
                double movedX, movedZ;
                if (zFirst) {
                    movedZ = clip(at.z, z, WALL_Z, at.x, WALL_X);
                    movedX = clip(at.x, x, WALL_X, at.z + movedZ, WALL_Z);
                } else {
                    movedX = clip(at.x, x, WALL_X, at.z, WALL_Z);
                    movedZ = clip(at.z, z, WALL_Z, at.x + movedX, WALL_X);
                }
                boolean clipped = movedX != x || movedZ != z;
                if (clipped) past++;
                double extraX = clipped && movedX == x ? -extra : 0.0;
                double extraZ = clipped && movedZ == z ? -extra : 0.0;
                at = at.add(movedX + extraX, 0, movedZ + extraZ);
                if (!exact(f.tick(at, true))) return false;
                // Entity#move zeroes the axis a block stops.
                velocityX = movedX == x ? movedX * FRICTION : 0.0;
                velocityZ = movedZ == z ? movedZ * FRICTION : 0.0;
            }
            return true;
        }
    }

    /** Shapes#collide of a move down one axis from {@code from}, with the box at {@code other} on the other axis. */
    private static double clip(double from, double move, double wall, double other, double otherWall) {
        double half = (double) (0.6F / 2.0F);
        if (other - half >= otherWall - 1.0E-7 || from + move - half >= wall) return move;
        return Math.min(0.0, wall - (from - half));
    }
}
