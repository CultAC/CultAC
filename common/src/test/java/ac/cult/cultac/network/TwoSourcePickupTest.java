package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TwoSourcePickupTest {
    private static final BlockPos LOWER = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockPos UPPER = new BlockPos(0, FLOOR_Y + 1, 0);
    private static final int WATER = BlockIds.WATER.defaultState();
    private static final int AIR = BlockIds.AIR.defaultState();

    @ParameterizedTest
    @CsvSource({"0,true,false", "1,true,false", "0.5,false,false", "1.5,false,false", "1,true,true"})
    void upwardSwim(double fraction, boolean legal, boolean lookingUp) throws Exception {
        for (var version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            upwardSwim(version, fraction, legal, lookingUp);
        }
    }

    private static void upwardSwim(ClientVersion version, double fraction, boolean legal, boolean lookingUp)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(LOWER, UPPER);
            f.player.pose = Pose.SWIMMING;
            // Eye above 8/9, below 1. Both FlowingFluid shapes fill the bucket.
            var start = new Vec3(0.5, FLOOR_Y + 0.57, 0.5);
            double carry = lookingUp ? 0.084 : 0.18;
            f.place(start, new Vec3(0, carry, 0));
            var world = f.player.compensatedWorld;
            var heard = new HashMap<BlockPos, Integer>(Map.of(LOWER, WATER, UPPER, WATER));
            world.terrainListener(new CompensatedWorld.TerrainListener() {
                @Override
                public void columnLoaded(int chunkX, int chunkZ) {}

                @Override
                public void columnUnloaded(int chunkX, int chunkZ) {}

                @Override
                public void blockChanged(int x, int y, int z, int state) {
                    heard.put(new BlockPos(x, y, z), state);
                }
            });
            pickUp(f, version);
            int ping = f.player.lastTransactionReceived.get() + 1;
            world.handlePredictionConfirmation(1, ping);
            assertEquals(AIR, world.getBlockStateIdAt(UPPER));

            f.player.yRot = lookingUp ? -50 : 0;
            f.player.swimState.onClientTick(true, false, false);
            f.player.isSprinting = true;
            f.player.sprintState.onClientTick(true);
            var keys = new ServerboundPlayerInput(true, false, false, false, false, false, true);
            f.input(keys);
            double look = -f.player.trigHandler.sin(-50F * ((float) Math.PI / 180F));
            // Look level to keep both clips possible for three ticks, or up throughout.
            // With the level look, the fourth tick starts above the lower source’s own height.
            double vz = 0;
            double input = ClientMoveInput.of(f, keys, 1, 0.02F, 0).z;
            for (int tick = 0; tick < 3; tick++) {
                double dy = carry + ((lookingUp ? look : 0) - carry) * 0.06;
                start = start.add(0, dy, vz + input);
                var shared = f.tick(start, false);
                assertTrue(exact(shared), "tick " + tick + " " + describe(shared));
                carry = dy * 0.8F;
                vz = (vz + input) * 0.9F;
            }
            f.player.yRot = -50;
            double rise = carry + fraction * (look - carry) * 0.06;
            double forward = fraction == 0 ? ClientMoveInput.of(f, keys, 1, 0.026F, 0).z : input;
            var result = f.tick(start.add(0, rise, vz + forward), false);
            assertTrue(world.hasPendingBlockPrediction(fraction == 1 ? LOWER : UPPER));
            if (legal) assertTrue(exact(result), describe(result));
            else assertTrue(!result.isExempt() && result.hasFlag(VerticalOffset.class), describe(result));
            assertEquals(fraction == 1 ? AIR : WATER, world.getBlockStateIdAt(LOWER));
            assertEquals(fraction == 1 ? WATER : AIR, world.getBlockStateIdAt(UPPER));
            assertEquals(world.getBlockStateIdAt(LOWER), heard.get(LOWER));
            assertEquals(world.getBlockStateIdAt(UPPER), heard.get(UPPER));
            assertEquals(legal, f.player.clientFluidShapes.waterShapeKnown());
            f.pongThrough(ping);
            assertEquals(Map.of(LOWER, WATER, UPPER, WATER), heard);
            assertEquals(WATER, world.getBlockStateIdAt(LOWER));
            assertEquals(WATER, world.getBlockStateIdAt(UPPER));
            assertTrue(!world.hasPendingBlockPrediction(LOWER) && !world.hasPendingBlockPrediction(UPPER));

            // The next identical ray uses the learned shape immediately. A rejected move taught nothing.
            f.player.pose = Pose.SWIMMING;
            f.place(new Vec3(0.5, FLOOR_Y + 0.57, 0.5), Vec3.ZERO);
            pickUp(f, version);
            assertEquals(fraction == 1 ? AIR : WATER, world.getBlockStateIdAt(LOWER));
            assertEquals(fraction == 1 ? WATER : AIR, world.getBlockStateIdAt(UPPER));
        }
    }

    private static void pickUp(JavaTickFixture f, ClientVersion version) {
        f.player.getInventory().inventory.getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:bucket", 1));
        f.player.getInventory().selectHotbarSlot(0);
        f.player.xRot = 0;
        f.player.yRot = -50;
        f.useItem(Hand.MAIN_HAND, 0, -50);
        if (version == ClientVersion.V_1_21_11) f.player.clientFluidShapes.swung(Hand.MAIN_HAND);
        f.player.clientFluidShapes.clicksEnded();
        assertTrue(f.player.getInventory().getHandItem(Hand.MAIN_HAND).is("minecraft:water_bucket"));
    }
}
