package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A sprinting, crouching 1.21.11 client sprint-jumps diagonally into a vine. LivingEntity#handleOnClimbable clamps x to
 * 0.15F after LivingEntity#travel adds the slowed input, so the x input is clamped away and only z shows it.
 */
class JavaSneakVineEntryTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double[][] MOVES = {
        {1, 5.006006812300797, 64.41999998688698, 3.4671842436102907, -1513.977294921875, 7.096724033355713},
        {2, 5.156006818261261, 64.5375999891758, 3.5769621263506224, -1513.806640625, 7.178441524505615},
        {3, 5.299841173652339, 64.65519999146463, 3.679013630326949, -1513.6407470703125, 7.254990577697754},
        {4, 5.438059187319283, 64.77279999375345, 3.7740531077345167, -1513.48974609375, 7.324551105499268},
    };

    @Test
    void sprintSneakJumpIntoAVineClampsOneAxis() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            start(f);
            List<String> out = new ArrayList<>();
            boolean ok = true;
            for (double[] m : MOVES) {
                PredictionResult r = move(f, m);
                out.add((int) m[0] + ": " + describe(r));
                ok &= exact(r);
            }
            assertTrue(ok, String.join("\n", out));
        }
    }

    @Test
    void unslowedInputOnTheUnclampedAxisFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            start(f);
            move(f, MOVES[0]);
            // The z move an unslowed input reaches and the sneaking input does not; x stays at the clamp.
            double[] unslowed = MOVES[1].clone();
            unslowed[3] += 0.012D;
            assertRejected(move(f, unslowed), "NoSneakSlow");
        }
    }

    /**
     * FishingHook#pullEntity adds its pull to deltaMovement before LivingEntity#travel, so handleOnClimbable clamps the
     * start, the pull and the slowed input together: a +z pull that, with the sneaking input, carries z past 0.15F ends
     * z on the bound.
     */
    @Test
    void aRodPullTowardTheClampWithTheSneakingInputPasses() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            start(f);
            move(f, MOVES[0]);
            PredictionResult r = move(f, rodPulledToTheClamp(f, MOVES[1][1]));
            assertTrue(exact(r), describe(r));
        }
    }

    @Test
    void anUnslowedInputOffTheClampWithARodPullFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            start(f);
            move(f, MOVES[0]);
            // Ending x short of the clamp takes an x input no sneaking input reaches.
            assertRejected(move(f, rodPulledToTheClamp(f, MOVES[1][1] - 0.012D)), "NoSneakSlow");
        }
    }

    /** The second move with a +z rod pull pending that ends z on the clamp, and x at {@code x}. */
    private static double[] rodPulledToTheClamp(JavaTickFixture f, double x) {
        double eyeY = f.player.y + 0.8 * 1.8;
        double hookZ = f.player.z + 0.405D;
        f.player.compensatedEntities.fishingRodPulls.add(
                new SimpleCollisionBox(f.player.x, eyeY, hookZ, f.player.x, eyeY, hookZ));
        double[] m = MOVES[1].clone();
        m[1] = x;
        m[3] = MOVES[0][3] + (double) 0.15F;
        return m;
    }

    /** On the ground beside the vines, sprinting and crouched, with the previous tick's air move carried. */
    private static void start(JavaTickFixture f) throws Exception {
        build(f);
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(new ServerboundPlayerInput(true, false, false, true, true, true, false));
        double mx = 0.10816745713140108;
        double mz = 0.08925035809119208;
        f.player.xRot = -1514.1636962890625F;
        f.player.yRot = 7.0026116371154785F;
        f.place(
                new Vec3(4.68915964567168, FLOOR_Y, 3.283474835175582),
                new Vec3(mx * (double) 0.91F, 0.0, mz * (double) 0.91F));
        JavaTickFixture.setField(
                SimulationProcessor.class, f.player.checkManager.getSimulationProcessor(), "lastSneaking", true);
    }

    private static PredictionResult move(JavaTickFixture f, double[] m) {
        if ((int) m[0] == 3) f.input(new ServerboundPlayerInput(true, false, false, false, true, true, false));
        f.player.xRot = (float) m[4];
        f.player.yRot = (float) m[5];
        return f.tick(new Vec3(m[1], m[2], m[3]), false);
    }

    /** North vines in two columns beside the player; the floor is full blocks. */
    private static void build(JavaTickFixture f) {
        int vine = REGISTRY.with(REGISTRY.block("minecraft:vine").defaultState(), "north", "true");
        for (int y = FLOOR_Y; y <= FLOOR_Y + 4; y++) block(f, 5, y, 3, vine);
        for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) block(f, 6, y, 2, vine);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void block(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }
}
