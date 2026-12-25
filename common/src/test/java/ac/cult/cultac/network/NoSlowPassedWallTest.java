package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A client blocking on a dirt path is knocked towards a fence on the full block beside the path. Entity#collide moves
 * the box up first, so it passes over the full block's face and the fence post behind it clips z. The slowed input
 * towards or away from the post leaves no trace in that move; the input along it does.
 */
class NoSlowPassedWallTest {
    private static final ServerboundPlayerInput BACK_LEFT =
            new ServerboundPlayerInput(false, true, true, false, false, false, false);
    private static final double START_Z = 0.65;
    /** From the box's south face to the fence post's at z = 1.375. */
    private static final double TO_THE_POST = 1.375 - (START_Z + (double) (0.6F / 2.0F));

    /** Back and left lead mostly west. */
    private static final float YAW = 210.0F;
    /** LivingEntity#getFrictionInfluencedSpeed on the path: 0.1F times 0.21600002F / 0.6F cubed. */
    private static final float SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, 0.5, 0, 0.2, false",
        "V_26_3, 0.5, 0, 0.2, false",
        "V_1_21_11, 0.5, 0, 0.4, true",
        "V_26_3, 0.5, 0, 1.0, true",
        // Entity#collide clips the longer z before x, and x then takes the box off the post.
        "V_1_21_11, 0.17, -0.26, 0.2, false",
        "V_1_21_11, 0.17, -0.26, 0.4, true"
    })
    void theInputAlongAWallBehindAPassedFaceIsTheSlowedOne(
            ClientVersion version, double x, double knockbackX, float slowdown, boolean flags) throws Exception {
        Vec3 start = new Vec3(x, FLOOR_Y - 0.0625, START_Z);
        Vec3 knockback = new Vec3(knockbackX, 0.4, 0.65);
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            var blocks = DataTables.defaults().registry();
            for (int blockX = -1; blockX <= 0; blockX++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(blockX, FLOOR_Y - 1, 0),
                        blocks.block("minecraft:dirt_path").defaultState());
            }
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y, 1), blocks.block("minecraft:oak_fence").defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            var shield = ItemUtil.modelItems().stack("minecraft:shield", 1);
            ItemUseTestSupport.setOffhand(f.player, shield);
            f.player.xRot = YAW;
            f.place(start, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            PredictionResult stood = f.tick(start, true);
            assertTrue(exact(stood), describe(stood));

            f.player.clientItemUse.start(Hand.OFF_HAND, shield, ClientItemUseState.duration(shield), true);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 2; tick++) f.tick(start, true);
            f.input(BACK_LEFT);
            f.pongThrough(f.velocity(knockback));
            Vec3 input = ClientMoveInput.of(f, BACK_LEFT, slowdown, SPEED, YAW);
            PredictionResult knocked = f.tick(start.add(knockback.x + input.x, knockback.y, TO_THE_POST), false);
            var use = knocked.getItemUseResult();
            assertNotNull(use, describe(knocked));
            // An uncertain use makes every input legal.
            assertEquals(0.2F, use.state().legalMultiplier());
            double threshold = f.player.checkManager.getCheck(NoSlow.class).threshold();
            assertEquals(flags, use.deterministic(threshold), use + " " + describe(knocked));
        }
    }
}
