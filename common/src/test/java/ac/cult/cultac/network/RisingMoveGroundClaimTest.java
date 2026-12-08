package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Entity#move sets onGround from verticalCollisionBelow, which needs a downward requested move: a move that only
 * rises never grounds the player, whatever it ends beside.
 */
class RisingMoveGroundClaimTest {
    private static final int STONE_SLAB =
            DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    /** Facing +x. */
    private static final float EAST = -90.0F;
    private static final float STONE_FRICTION = 0.6F * 0.91F;
    /** LivingEntity#getFrictionInfluencedSpeed on stone at 0.1 movement speed. */
    private static final float GROUND_SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));

    @Test
    void aGroundClaimOnARisingTickBesideALedgeTopFlags() throws Exception {
        try (var f = ledge(BlockIds.STONE.defaultState(), new Vec3(0.45, FLOOR_Y, 0.5))) {
            f.input(FORWARD_JUMP);
            Vec3 at = new Vec3(0.45, FLOOR_Y, 0.5);
            double vx = 0.0;
            double vy = 0.42F;
            PredictionResult result = null;
            for (int tick = 0; tick < 3; tick++) {
                boolean ground = tick == 0;
                double dx = vx + ClientMoveInput.of(f, FORWARD_JUMP, 1.0F, ground ? 0.1F : 0.02F, EAST).x;
                at = at.add(dx, vy, 0.0);
                boolean claim = tick == 2;
                if (claim) {
                    assertTrue(vy > 0 && at.y > FLOOR_Y + 1, "the claim is made on a rising tick past the ledge top");
                    at = new Vec3(at.x, FLOOR_Y + 1, 0.5);
                }
                result = f.tick(at, claim);
                if (!claim) assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                vx = dx * (ground ? STONE_FRICTION : 0.91F);
                vy = (vy - 0.08) * 0.98F;
            }
            assertRejected(result, "GroundSpoof");
            Vec3 from = at;
            double dx = vx + ClientMoveInput.of(f, FORWARD_JUMP, 1.0F, 0.1F, EAST).x;
            PredictionResult rejump = f.tick(from.add(dx, 0.42F, 0.0), false);
            assertFalse(exact(rejump), describe(rejump));
        }
    }

    @Test
    void walkingUpASlabClaimsTheGround() throws Exception {
        Vec3 start = new Vec3(0.65, FLOOR_Y, 0.5);
        try (var f = ledge(STONE_SLAB, start)) {
            f.input(NONE);
            f.tickEnd();
            f.input(FORWARD);
            double dx = ClientMoveInput.of(f, FORWARD, 1.0F, GROUND_SPEED, EAST).x;
            assertTrue(start.x + 0.3 + dx > 1.0, "the walk reaches the slab");
            PredictionResult result = f.tick(new Vec3(start.x + dx, FLOOR_Y + 0.5, 0.5), true);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void aJumpStoppedByTheCeilingStaysAirborne() throws Exception {
        try (var f = underCeiling()) {
            PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y + 0.2, 0.5), false);
            assertTrue(exact(result), describe(result));
        }
    }

    private static JavaTickFixture ledge(int block, Vec3 start) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), block);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.player.xRot = EAST;
        f.player.yRot = 0.0F;
        f.place(start, Vec3.ZERO);
        return f;
    }

    /** A block whose underside is 2.0 above the floor stops the 0.42 jump of a 1.8 tall player after 0.2. */
    private static JavaTickFixture underCeiling() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(NONE);
        f.tickEnd();
        f.input(JUMP);
        return f;
    }
}
