package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A client rising in a one-block falling-water column against a wall, holding jump and shift. Crouched, its box
 * touches two falling cells, and Entity#baseTick pushes the carried 0.0550 down by their full 0.014 current before
 * LocalPlayer#aiStep's goDownInWater, so the sunk delta falls under LivingEntity#aiStep's 0.003 threshold and the move
 * is jumpInLiquid's 0.04F alone. The position, rotation,
 * carried delta and moves are a real 1.21.11 client's; the wall is solid where the client's had stairs and a trapdoor.
 */
class JavaFallingWaterSinkThresholdTest {
    private static final ServerboundPlayerInput JUMP_SHIFT =
            new ServerboundPlayerInput(false, false, false, false, true, true, false);
    private static final List<ClientVersion> CLIENTS = List.of(
            ClientVersion.V_1_21_4,
            ClientVersion.V_1_21_11,
            ClientVersion.V_26_1,
            ClientVersion.V_26_2,
            ClientVersion.V_26_3,
            ClientVersion.V_26_4);
    private static final Vec3 START = new Vec3(22.562295541524538, 102.42876518372, -14.699999988079071);
    private static final double CARRIED = 0.05501704876831582;
    private static final double MOVE = 0.03999999910593033;
    private static final double PREVIOUS_MOVE = 0.07502131096039477;
    private static final double EARLIER_MOVE = 0.1116933037027934;

    @Test
    void theCurrentLeavesTheSinkUnderTheThreshold() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult result = rise(client, true, MOVE);
            assertTrue(exact(result), client + ": " + describe(result));
        }
    }

    @Test
    void aMoveBelowTheJumpIsRejected() throws Exception {
        for (ClientVersion client : CLIENTS) {
            assertRejected(rise(client, true, MOVE - 0.004), "VerticalOffset");
        }
    }

    /** Still water has no current, so the sunk 0.0150 clears the threshold and the jump alone is not a vanilla move. */
    @Test
    void stillWaterKeepsTheSunkDelta() throws Exception {
        for (ClientVersion client : CLIENTS) {
            assertRejected(rise(client, false, MOVE), "VerticalOffset");
        }
    }

    private static PredictionResult rise(ClientVersion client, boolean column, double dy) throws Exception {
        try (var f = new JavaTickFixture()) {
            setField(CultPlayer.class, f.player, "resolvedClientVersion", client);
            if (column) {
                column(f);
                // The tick before, still standing: its box reaches the level-1 cell, so the current is two thirds.
                Vec3 before = START.add(0.0, -PREVIOUS_MOVE, 0.0);
                f.player.xRot = -1269.4915F;
                f.player.yRot = -83.966606F;
                f.place(before, new Vec3(0.0, EARLIER_MOVE * 0.8F - 0.005, 0.0));
                f.input(JUMP_SHIFT);
                PredictionResult previous = f.tick(START, false);
                assertTrue(exact(previous), client + " previous: " + describe(previous));
            } else {
                f.water(new BlockPos(20, 100, -18), new BlockPos(24, 106, -12));
                f.place(START, new Vec3(0.0, CARRIED, 0.0));
            }
            f.player.xRot = -1269.8053F;
            f.player.yRot = -84.75095F;
            if (!column) f.input(JUMP_SHIFT);
            return f.tick(START.add(0.0, dy, 0.0), false);
        }
    }

    /** Falling water at x 22, z -15 under a level-1 cell, a solid wall on its north side, air elsewhere. */
    private static void column(JavaTickFixture f) {
        BlockRegistry registry = DataTables.defaults().registry();
        int falling = registry.with(BlockIds.WATER.defaultState(), "level", "8");
        for (int y = 101; y <= 103; y++) set(f, 22, y, -15, falling);
        set(f, 22, 104, -15, registry.with(BlockIds.WATER.defaultState(), "level", "1"));
        int wood = registry.with(registry.block("minecraft:stripped_spruce_wood").defaultState(), "axis", "y");
        set(f, 22, 101, -16, wood);
        set(f, 22, 102, -16, wood);
        set(f, 22, 103, -16, wood);
        set(f, 22, 104, -16, wood);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }
}
