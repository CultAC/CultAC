package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class ForgeSwimExitTest {
    private static final ServerboundPlayerInput KEYS =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);

    @Test
    void aWetSwimLastsOnlyUntilTheServerClearsItOrItsWindowEnds() throws Exception {
        swimOut("forge", 0, 3);
        swimOut("forge", 0, 10);
    }

    @Test
    void neitherExtraRiseNorAnotherLoaderGetsThePull() throws Exception {
        swimOut("forge", 0.05, 0);
        swimOut("neoforge", 0, 0);
    }

    private static void swimOut(String brand, double extra, int dryTicks) throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_1, ClientVersion.V_26_1)) {
            for (int x = -4; x <= 4; x++)
                for (int z = -4; z <= 4; z++)
                    for (int y = 0; y < 3; y++)
                        f.player.compensatedWorld.updateBlock(
                                new BlockPos(x, FLOOR_Y + y, z), BlockIds.WATER.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.checkManager.getCheck(ClientBrand.class).restore(brand);
            f.player.xRot = 0.0F;
            f.player.yRot = -60.0F;
            double look = -f.player.trigHandler.sin(-60.0F * ((float) Math.PI / 180F));
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1, 0.5);
            f.place(position, Vec3.ZERO);
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(KEYS);
            double y = 0.04F;
            double z = ClientMoveInput.of(f, KEYS, 1.0F, 0.02F, 0.0F).z;
            boolean wet = true;
            for (int tick = 0; tick < 30; tick++) {
                position = position.add(0, y, z);
                exact("tick " + tick, f.tick(position, false));
                y = wet ? y * 0.8F : (y - 0.08) * 0.98F;
                z = z * (wet ? 0.9F : 0.91F);
                wet = position.y + 0.001 < FLOOR_Y + 2 + 8.0F / 9.0F;
                z += ClientMoveInput.of(f, KEYS, 1.0F, wet ? 0.02F : 0.025999999F, 0.0F).z;
                if (wet) y += 0.04F;
                y += (look - y) * 0.06;
                if (!wet) break;
            }
            for (int tick = 0; tick < dryTicks; tick++) {
                position = position.add(0, y, z);
                PredictionResult out = f.tick(position, false);
                exact("out " + tick, out);
                y = (y - 0.08) * 0.98F;
                y += (look - y) * 0.06;
                z = z * 0.91F + ClientMoveInput.of(f, KEYS, 1.0F, 0.025999999F, 0.0F).z;
            }
            if (dryTicks == 3) JavaSprintSwimStartTest.sharedFlags(f, (byte) 0x08);
            position = position.add(0, y + extra, z);
            assertRejected(f.tick(position, false), "VerticalOffset");
        }
    }

    private static void exact(String tick, PredictionResult result) {
        assertEquals(0.0D, result.getOffset(), 1.0E-7D, tick + " " + describe(result));
    }
}
