package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A crouching 1.21.11 client steps up while Player#maybeBackOffFromEdge holds its other horizontal axis at an edge.
 * Entity#move backs off before Entity#collide steps, so the free axis moves with this tick's input and the held axis
 * keeps the input in deltaMovement.
 */
class JavaSneakEdgeWallStepTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD_LEFT_SHIFT =
            new ServerboundPlayerInput(true, false, true, false, false, true, false);
    // LivingEntity#travelInAir's ground friction, 0.6F * 0.91F.
    private static final double FRICTION = 0.6F * 0.91F;
    // LivingEntity#getFrictionInfluencedSpeed on a 0.6 friction block at the 0.1 movement speed.
    private static final float GROUND_SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
    // Each key axis of the diagonal at the 0.3 sneaking speed, after LivingEntity#aiStep's 0.98 scale.
    private static final float SNEAKING_KEY = 0.3F * 0.98F;
    // Each key axis of the unslowed diagonal after LivingEntity#aiStep's 0.98 scale.
    private static final float WALKING_KEY = 0.70710677F * 0.98F;
    // A yaw that turns the left key partly toward +x, off the edge, and the forward key mostly along +z.
    private static final float YAW = 20.0F;
    // The east edge of the floor: the box's min x is 0.001 over the last floor column.
    private static final double EDGE_X = 1.299D;
    private static final double START_Z = 0.5D;

    @Test
    void stepOntoAWallPostWhileAnEdgeHoldsTheOtherAxis() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            buildWallPost(f);
            f.player.xRot = -86.55006F;
            f.player.yRot = 39.900024F;
            f.place(new Vec3(4.942340595771384, FLOOR_Y, 4.699999988079071), Vec3.ZERO);
            List<String> out = new ArrayList<>();
            boolean ok = true;
            f.input(SHIFT);
            f.statusTick(true, false);
            f.tickEnd();
            f.tickEnd();
            double[][] moves = {
                {4.944109663809286, 0.0, 4.670653426917852},
                {4.946844643107397, 0.0, 4.625283641502392},
                {4.920760448854708, 0.0, 4.56939610658992},
                {4.878940984015571, 0.0, 4.507765879785438},
                {4.828530060438425, 0.0, 4.44300014284272},
                {4.773428199845512, 0.0, 4.376522417165688},
                {4.715765087345062, 0.0, 4.309109945532327},
                {4.706703531139283, 0.0, 4.241187102546974},
                {4.706703531139283, 0.0, 4.172985596771468},
                {4.706703531139283, 0.0, 4.10463194109434},
                {4.706703531139283, 0.5, 4.03619521156179},
            };
            for (int i = 0; i < moves.length; i++) {
                if (i == 0) f.input(new ServerboundPlayerInput(false, false, true, false, false, true, false));
                if (i == 2) f.input(new ServerboundPlayerInput(false, true, true, false, false, true, false));
                PredictionResult r = f.tick(new Vec3(moves[i][0], FLOOR_Y + moves[i][1], moves[i][2]), true);
                out.add(i + ": " + describe(r));
                ok &= exact(r);
            }
            assertTrue(ok, String.join("\n", out));
        }
    }

    @Test
    void stepOntoACarpetWhileAnEdgeHoldsTheOtherAxis() throws Exception {
        assertStepsExactly(REGISTRY.block("minecraft:white_carpet").defaultState(), 0.0625D);
    }

    @Test
    void stepOntoTwoSnowLayersWhileAnEdgeHoldsTheOtherAxis() throws Exception {
        assertStepsExactly(REGISTRY.with(BlockIds.SNOW.defaultState(), "layers", "2"), 0.125D);
    }

    @Test
    void stepOntoASlabWhileAnEdgeHoldsTheOtherAxis() throws Exception {
        assertStepsExactly(REGISTRY.block("minecraft:stone_slab").defaultState(), 0.5D);
    }

    @Test
    void anUnslowedStepWhileAnEdgeHoldsTheOtherAxisStillFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            List<PredictionResult> results =
                    walkOntoStep(f, REGISTRY.block("minecraft:stone_slab").defaultState(), 0.5D, WALKING_KEY);
            PredictionResult step = results.get(results.size() - 1);
            assertFalse(exact(step), describe(step));
        }
    }

    private static void assertStepsExactly(int state, double height) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            List<PredictionResult> results = walkOntoStep(f, state, height, SNEAKING_KEY);
            List<String> out = new ArrayList<>();
            boolean ok = true;
            for (int i = 0; i < results.size(); i++) {
                out.add(i + ": " + describe(results.get(i)));
                ok &= exact(results.get(i));
            }
            assertTrue(ok, String.join("\n", out));
        }
    }

    /**
     * Walks forward-left from rest along the floor's east edge, which holds x, onto {@code state} one block ahead on
     * the last floor column; the step tick moves with each key axis at {@code stepKey}.
     */
    private static List<PredictionResult> walkOntoStep(JavaTickFixture f, int state, double height, float stepKey) {
        for (int x = 1; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = YAW;
        f.player.yRot = 0.0F;
        f.place(new Vec3(EDGE_X, FLOOR_Y, START_Z), Vec3.ZERO);
        f.input(SHIFT);
        f.statusTick(true, false);
        f.tickEnd();
        f.input(FORWARD_LEFT_SHIFT);

        Vec3 input = input(SNEAKING_KEY);
        List<PredictionResult> results = new ArrayList<>();
        double velocityX = 0.0D;
        double velocityZ = 0.0D;
        double x = EDGE_X;
        double z = START_Z;
        while (true) {
            double deltaX = velocityX + input.x;
            double deltaZ = velocityZ + input.z;
            if (z + 0.3D + deltaZ > 1.0D) {
                Vec3 stepInput = input(stepKey);
                double stepX = backOffX(x, velocityX + stepInput.x);
                results.add(f.tick(new Vec3(x + stepX, FLOOR_Y + height, z + velocityZ + stepInput.z), true));
                assertTrue(results.size() > 1, "the step needs a held tick before it");
                return results;
            }
            x += backOffX(x, deltaX);
            z += deltaZ;
            results.add(f.tick(new Vec3(x, FLOOR_Y, z), true));
            velocityX = deltaX * FRICTION;
            velocityZ = deltaZ * FRICTION;
        }
    }

    /** Entity#getInputVector for the forward and left keys, each at {@code key}, on a 0.6 friction block. */
    private static Vec3 input(float key) {
        Vec3 movement = new Vec3(key, 0.0D, key).scale(GROUND_SPEED);
        float radians = YAW * ((float) Math.PI / 180F);
        float sin = VanillaMath.sin(ClientVersion.V_1_21_11, radians);
        float cos = VanillaMath.cos(ClientVersion.V_1_21_11, radians);
        return new Vec3(movement.x * cos - movement.z * sin, 0.0D, movement.z * cos + movement.x * sin);
    }

    /** Player#maybeBackOffFromEdge's x loop against the floor, which ends at x = 1. */
    private static double backOffX(double x, double deltaX) {
        while (deltaX != 0.0D && x - 0.3D + 1.0E-7D + deltaX >= 1.0D) {
            if (Math.abs(deltaX) <= 0.05D) return 0.0D;
            deltaX -= 0.05D;
        }
        return deltaX;
    }

    /** A mossy stone brick ledge with an unconnected andesite wall post beside it, ahead of the player. */
    private static void buildWallPost(JavaTickFixture f) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        int bricks = REGISTRY.block("minecraft:mossy_stone_bricks").defaultState();
        int wall = REGISTRY.block("minecraft:andesite_wall").defaultState();
        block(f, 4, -1, 3, wall);
        block(f, 5, -1, 4, bricks);
        block(f, 4, -1, 5, bricks);
        block(f, 5, -1, 5, bricks);
        block(f, 5, 0, 4, REGISTRY.with(wall, "south", "low"));
        block(f, 4, 0, 5, bricks);
        block(f, 5, 0, 5, bricks);
        block(f, 4, 1, 5, bricks);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void block(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + y, z), state);
    }
}
