package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A crouching 1.21.11 client under a slab that leaves exactly crouching height walks off a stair edge while
 * Player#maybeBackOffFromEdge holds its z axis, then jumps. Standing does not fit there, so LocalPlayer#aiStep crouches
 * whatever the keys, and deltaMovement keeps the slowed input the edge held. Player#maybeBackOffFromEdge leaves the
 * rising jump tick's delta whole, so that hidden velocity moves the player even though the ceiling stops the rise.
 */
class JavaSneakEdgeCeilingJumpTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int JUMP_TICK = 44;

    @Test
    void jumpUnderASlabCeilingOffAnEdgeHeldAxis() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            List<String> out = new ArrayList<>();
            boolean ok = true;
            for (Object[] m : MOVES) {
                PredictionResult r = move(f, m);
                out.add(m[0] + ": " + describe(r));
                ok &= exact(r);
            }
            assertTrue(ok, String.join("\n", out));
        }
    }

    @Test
    void unslowedInputOnTheJumpUnderASlabCeilingFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            for (Object[] m : MOVES) {
                if ((int) m[0] < JUMP_TICK) {
                    move(f, m);
                    continue;
                }
                // The z move an unslowed input reaches and the sneaking input does not.
                Object[] unslowed = m.clone();
                unslowed[3] = (double) m[3] - 0.05D;
                assertRejected(move(f, unslowed), "NoSneakSlow");
                return;
            }
        }
    }

    private static final Object[][] MOVES = {
        {15, 1.2661147347626396, 64.0, 2.4906819862877114, true, false},
        {16, 1.234321988592383, 64.0, 2.523164943447398, true, false},
        {17, 1.2174095966892144, 64.0, 2.582476125687947, true, false},
        {18, 1.208621879159578, 64.0, 2.65643552052407, true, false},
        {19, 1.2042702343531517, 64.0, 2.699999988079071, true, true},
        {20, 1.2047166838752181, 64.0, 2.699999988079071, true, true},
        {21, 1.2051631333972845, 64.0, 2.699999988079071, true, true},
        {22, 1.205609582919351, 64.0, 2.699999988079071, true, true},
        {23, 1.2060560324414173, 64.0, 2.699999988079071, true, true},
        {24, 1.2065024819634838, 64.41999998688698, 2.699999988079071, false, true},
        {25, 1.2065917718645707, 64.7531999805212, 2.699999988079071, false, true},
        {26, 1.2066810617656576, 65.0, 2.7083150848835658, false, false},
        {27, 1.2068516054790754, 65.0, 2.724196919998235, true, false},
        {28, 1.207453249784825, 65.0, 2.7802248759404193, true, false},
        {29, 1.1872172295892962, 65.0, 2.83182711098479, true, false},
        {30, 1.1556038432545588, 65.0, 2.881012902138295, true, false},
        {31, 1.138342932310892, 65.0, 2.907868347227435, true, false},
        {32, 1.107907506294284, 65.0, 2.901966903924631, true, false},
        {33, 1.070278794212331, 65.0, 2.8781801974824077, true, false},
        {34, 1.0287225474825064, 65.0, 2.8446281362317904, true, false},
        {35, 1.0055863846104858, 65.0, 2.7847332230897877, true, false},
        {36, 0.9925075886930158, 65.0, 2.710455111144441, true, false},
        {37, 0.9849201157705622, 65.0, 2.710455111144441, true, false},
        {38, 0.9803309055516434, 65.0, 2.710455111144441, true, false},
        {39, 0.9773787469590026, 65.0, 2.710455111144441, true, false},
        {40, 0.9753204186581304, 65.0, 2.710455111144441, true, false},
        {41, 0.9737501217532497, 65.0, 2.710455111144441, true, false},
        {42, 0.9724462900215313, 65.0, 2.710455111144441, true, false},
        {43, 0.9712879482912583, 65.0, 2.710455111144441, true, false},
        {JUMP_TICK, 0.9702090441110015, 65.0, 2.619015765125127, false, false},
        {45, 0.969530672459071, 64.92159999847412, 2.56077477959505, false, false},
    };

    /** Builds the scene before the first move, then sends the keys and the move of {@code m}. */
    private static PredictionResult move(JavaTickFixture f, Object[] m) {
        int tick = (int) m[0];
        if (tick == 15) {
            build(f);
            f.player.xRot = -1845.6156F;
            f.player.yRot = 1.6695492F;
            f.place(new Vec3(1.2866792527872633, 64.0, 2.4696710187410247), Vec3.ZERO);
            for (int rest = 1; rest <= 14; rest++) {
                if (rest == 11) f.input(keys(false, false, false, false, false));
                f.tickEnd();
            }
        }
        switch (tick) {
            case 15 -> f.input(keys(false, false, false, true, false));
            case 17 -> f.input(keys(true, false, false, true, false));
            case 24 -> f.input(keys(true, false, false, true, true));
            case 29 -> f.input(keys(false, false, false, true, true));
            case 30 -> f.input(keys(false, false, false, true, false));
            case 31 -> f.input(keys(false, false, true, true, false));
            case 32 -> f.input(keys(false, true, true, true, false));
            case 35 -> f.input(keys(false, true, true, false, false));
            case JUMP_TICK -> f.input(keys(false, true, true, false, true));
            default -> {}
        }
        return tick(f, new Vec3((double) m[1], (double) m[2], (double) m[3]), (boolean) m[4], (boolean) m[5]);
    }

    private static ServerboundPlayerInput keys(
            boolean forward, boolean backward, boolean left, boolean right, boolean jump) {
        return new ServerboundPlayerInput(forward, backward, left, right, jump, true, true);
    }

    private static PredictionResult tick(JavaTickFixture f, Vec3 to, boolean onGround, boolean horizontalCollision) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var packet = new ServerboundMovePlayer(
                to.x, to.y, to.z, f.player.xRot, f.player.yRot, onGround, horizontalCollision, true, false);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertNotNull(result);
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    /** Top spruce stairs facing south on a full floor, diorite slabs beyond, and top spruce slabs above the stairs. */
    private static void build(JavaTickFixture f) {
        int stairs = REGISTRY.block("minecraft:spruce_stairs").defaultState();
        int southTop = REGISTRY.with(REGISTRY.with(stairs, "facing", "south"), "half", "top");
        int diorite = REGISTRY.block("minecraft:polished_diorite_slab").defaultState();
        int slab = REGISTRY.block("minecraft:spruce_slab").defaultState();
        int topSlab = REGISTRY.with(slab, "type", "top");
        for (int x = -2; x <= 2; x++) {
            block(f, x, FLOOR_Y, 3, southTop);
            block(f, x, FLOOR_Y, 4, REGISTRY.with(diorite, "type", "bottom"));
            block(f, x, FLOOR_Y, 5, REGISTRY.with(diorite, "type", "bottom"));
            block(f, x, FLOOR_Y + 2, 2, topSlab);
            block(f, x, FLOOR_Y + 3, 2, topSlab);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void block(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }
}
