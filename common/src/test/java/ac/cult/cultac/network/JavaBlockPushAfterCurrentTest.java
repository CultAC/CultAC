package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client on the floor of a channel flowing south, a block appearing in the channel's west half around its side.
 * Entity#baseTick adds the 0.014 current on z, then LocalPlayer#moveTowardsClosestSpace sets x to 0.1 and keeps z, so
 * the move holds the whole current on z beside the keys' input.
 */
class JavaBlockPushAfterCurrentTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double CURRENT = 0.014;
    private static final Vec3 START = new Vec3(4.15, FLOOR_Y, 3.4);

    @Test
    void theAxisTheBlockPushKeepsHoldsTheWholeCurrent() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            PredictionResult result = pushed(version, true, 0.0);
            assertTrue(exact(result), version + " " + describe(result));
        }
    }

    @Test
    void inputPastTheKeptCurrentStillFlags() throws Exception {
        assertRejected(pushed(ClientVersion.V_26_3, true, 0.016), "Speed");
    }

    /** Still water adds no current for the kept axis to hold. */
    @Test
    void theSameMoveInStillWaterStillFlags() throws Exception {
        assertRejected(pushed(ClientVersion.V_26_3, false, CURRENT), "Speed");
    }

    /** One tick drifting in the channel, then the tick inside the block, {@code past} further along z than vanilla's. */
    private static PredictionResult pushed(ClientVersion version, boolean flowing, double past) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            channel(f, flowing);
            double current = flowing ? CURRENT : 0.0;
            f.player.xRot = 0.0F;
            f.place(START, Vec3.ZERO);
            f.input(NONE);
            Vec3 position = START.add(0.0, 0.0, current);
            PredictionResult drift = f.tick(position, true);
            assertTrue(exact(drift), version + " " + describe(drift));

            for (int z = 0; z <= 7; z++) set(f, 3, z, BlockIds.STONE.defaultState());
            settle(f);
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            double keptZ = current * 0.8F + current + input.z;
            return f.tick(position.add(0.1 + input.x, 0.0, keptZ + past), true);
        }
    }

    /** Two blocks wide between walls, its source row at z = 0. */
    private static void channel(JavaTickFixture f, boolean flowing) {
        BlockRegistry registry = DataTables.defaults().registry();
        int water = BlockIds.WATER.defaultState();
        for (int z = 0; z <= 7; z++) {
            int level = flowing ? registry.with(water, "level", String.valueOf(z)) : water;
            set(f, 2, z, BlockIds.STONE.defaultState());
            set(f, 3, z, level);
            set(f, 4, z, level);
            set(f, 5, z, BlockIds.STONE.defaultState());
        }
        settle(f);
    }

    private static void set(JavaTickFixture f, int x, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), state);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
