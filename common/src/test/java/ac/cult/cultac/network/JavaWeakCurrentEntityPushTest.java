package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client holding jump in a one-block shaft, its box in the shaft's corner and its feet 0.07 below the top of a
 * falling-water block under a still one. The mean current is 0.014 * 0.07 / 2 down, which Entity#baseTick raises to
 * the minimum push of 0.0045 only for a deltaMovement whose x and z are both under 0.003. Entity#push puts the push of
 * an entity in the shaft into deltaMovement before that, while the walls keep the push out of the position.
 */
class JavaWeakCurrentEntityPushTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final Vec3 START = new Vec3(4.30000001192, 64.93, 4.69999998808);
    /** Between the raised current's reach of LivingEntity#aiStep's 0.003 threshold and the weak current's. */
    private static final double CARRIED_Y = 0.00627;
    /** The two cells' mean flow, the lower one scaled by its height over the feet. */
    private static final double CURRENT_Y = -(65.0 - 64.93) / 2 * 0.014;
    /** North-east of the player, so Entity#push moves it into the corner. */
    private static final Vec3 IN_THE_SHAFT = new Vec3(4.45, 64.93, 4.55);

    @Test
    void anEntityPushIntoTheCornerKeepsTheWeakCurrent() throws Exception {
        for (ClientVersion version :
                new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3}) {
            PredictionResult result = rise(version, true, CARRIED_Y + CURRENT_Y + (double) 0.04F);
            assertTrue(exact(result), version + " " + describe(result));
        }
    }

    /** The raised current takes the carried y under the threshold, so the jump alone moves the player. */
    @Test
    void anUnpushedPlayerRisesByTheJumpAlone() throws Exception {
        PredictionResult raised = rise(ClientVersion.V_26_2, false, (double) 0.04F);
        assertTrue(exact(raised), describe(raised));
        assertRejected(rise(ClientVersion.V_26_2, false, CARRIED_Y + CURRENT_Y + (double) 0.04F), "VerticalOffset");
    }

    @Test
    void aPushedPlayerRisingPastTheCarriedVelocityStillFlags() throws Exception {
        assertRejected(rise(ClientVersion.V_26_2, true, CARRIED_Y + 0.002 + (double) 0.04F), "VerticalOffset");
    }

    private static PredictionResult rise(ClientVersion version, boolean pushed, double y) throws Exception {
        ProtocolVersion protocol = version == ClientVersion.V_1_21_11
                ? ProtocolVersion.V1_21_11
                : version == ClientVersion.V_26_2 ? ProtocolVersion.V26_2 : ProtocolVersion.V26_3;
        try (var f = new JavaTickFixture(protocol, version)) {
            shaft(f);
            f.place(START, new Vec3(0.0, CARRIED_Y, 0.0));
            if (pushed) {
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, IN_THE_SHAFT, 0, 0, 0);
                f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
            }
            f.input(JUMP);
            return f.tick(START.add(0.0, y, 0.0), false);
        }
    }

    private static void shaft(JavaTickFixture f) {
        BlockRegistry registry = DataTables.defaults().registry();
        int stone = BlockIds.STONE.defaultState();
        int falling = registry.with(BlockIds.WATER.defaultState(), "level", "8");
        int still = BlockIds.WATER.defaultState();
        for (int x = 3; x <= 5; x++) {
            for (int z = 3; z <= 5; z++) {
                boolean inside = x == 4 && z == 4;
                set(f, x, 64, z, inside ? falling : stone);
                set(f, x, 65, z, inside ? still : stone);
                set(f, x, 66, z, inside ? BlockIds.AIR.defaultState() : stone);
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }
}
