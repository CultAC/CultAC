package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A sprinter jumps head first into a single bubble column block over dry feet. Entity#updateSwimming asks for water at the
 * feet; the one of Forge and NeoForge asks canStartSwimming, the sampled eye alone, and starts the swim.
 */
class JavaModLoaderSwimStartTest {
    private static final ServerboundPlayerInput KEYS =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final float PITCH = 25.0F;

    /** {@code off} is how far the rise is from the one Player#travel gives a swimmer or, without one, a walker. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, forge, true, 0, true",
        "V1_21_11, V_1_21_11, neoforge, true, 0, true",
        "V1_21_11, V_1_21_11, vanilla, true, 0, false",
        "V1_21_11, V_1_21_11, vanilla, false, 0, true",
        "V1_21_11, V_1_21_11, vanilla, false, -0.05, false",
        "V1_21_11, V_1_21_11, forge, false, 0, true",
        "V1_21_11, V_1_21_11, forge, true, -0.05, false",
        "V1_21_11, V_1_21_11, vanilla, false, 0.2, false",
        "V1_21_11, V_1_21_11, forge, false, 0.2, false",
        "V26_2, V_26_2, forge, true, 0, true",
        "V26_2, V_26_2, neoforge, true, 0, true",
        "V26_2, V_26_2, vanilla, true, 0, false",
        "V26_2, V_26_2, neoforge, true, -0.05, false",
        "V26_2, V_26_2, neoforge, false, 0.2, false"
    })
    void aSwimStartsOverDryFeet(
            ProtocolVersion protocol, ClientVersion version, String brand, boolean swims, double off, boolean legal)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            int column = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 1), column);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.checkManager.getCheck(ClientBrand.class).restore(brand);
            f.player.xRot = 0.0F;
            f.player.yRot = PITCH;
            double look = -f.player.trigHandler.sin(PITCH * ((float) Math.PI / 180F));
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
            double z = ground(f);
            position = position.add(0, 0, z);
            exact("tick 1", f.tick(position, true));

            f.input(KEYS);
            z = z * 0.6F * 0.91F + ground(f) + 0.2;
            double y = 0.42F;
            position = position.add(0, y, z);
            exact("tick 2", f.tick(position, false));

            // The box reaches the column, whose top block adds .1; LivingEntity#jumpInLiquid adds .04 in water.
            z = z * 0.6F * 0.91F + ClientMoveInput.of(f, KEYS, 1.0F, 0.02F, 0.0F).z;
            y = (y - 0.08) * 0.98F + 0.1 + 0.04F;
            y += (look - y) * 0.085;
            position = position.add(0, y, z);
            exact("tick 3", f.tick(position, false));

            // The swimming box left the water, so the swim ends and the player stands up into the column again.
            z = z * 0.9F + ClientMoveInput.of(f, KEYS, 1.0F, 0.025999999F, 0.0F).z;
            y = y * 0.8F + 0.1;
            position = position.add(0, y, z);
            exact("tick 4", f.tick(position, false));

            z = z * 0.91F + ClientMoveInput.of(f, KEYS, 1.0F, 0.02F, 0.0F).z;
            y = (y - 0.08) * 0.98F + 0.04F;
            if (swims) y += (look - y) * 0.085;
            position = position.add(0, y + off, z);
            PredictionResult start = f.tick(position, false);
            if (legal) exact("start", start);
            else assertRejected(start, "VerticalOffset");
        }
    }

    /**
     * A sprinter swims up out of still water with jump held. The Entity#updateSwimming of Forge 26.1 keeps the swim
     * there, and with it the pull of Player#travel, until the server's flag ends it. NaN sends no flag.
     */
    @ParameterizedTest
    @CsvSource({
        "V26_1, V_26_1, forge, 0, true",
        "V26_1, V_26_1, forge, NaN, false",
        "V26_1, V_26_1, forge, 0.05, false",
        "V26_1, V_26_1, neoforge, 0, false",
        "V26_1, V_26_1, vanilla, 0, false",
        "V26_2, V_26_2, forge, 0, false"
    })
    void aSwimStaysOutOfTheWater(
            ProtocolVersion protocol, ClientVersion version, String brand, double off, boolean legal) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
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
            boolean flagged = !Double.isNaN(off);
            for (int tick = 0; tick < (flagged ? 3 : 10); tick++) {
                position = position.add(0, y + (flagged ? off : 0), z);
                PredictionResult out = f.tick(position, false);
                if (!legal && flagged) {
                    assertRejected(out, "VerticalOffset");
                    return;
                }
                exact("out " + tick, out);
                y = (y - 0.08) * 0.98F;
                y += (look - y) * 0.06;
                z = z * 0.91F + ClientMoveInput.of(f, KEYS, 1.0F, 0.025999999F, 0.0F).z;
            }
            if (flagged) JavaSprintSwimStartTest.sharedFlags(f, (byte) 0x08);
            position = position.add(0, y, z);
            assertRejected(f.tick(position, false), "VerticalOffset");
        }
    }

    private static double ground(JavaTickFixture f) {
        return ClientMoveInput.of(f, KEYS, 1.0F, 0.13F, 0.0F).z;
    }

    private static void exact(String tick, PredictionResult result) {
        assertEquals(0.0D, result.getOffset(), 1.0E-7D, tick + " " + describe(result));
    }
}
