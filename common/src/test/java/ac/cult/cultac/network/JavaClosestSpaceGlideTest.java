package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A glider whose box overlaps a full block. LocalPlayer#aiStep runs LocalPlayer#moveTowardsClosestSpace for the four
 * corners before LivingEntity#travel, and each corner that escapes sets that axis of the velocity to 0.1 toward its
 * closest free side. LivingEntity#updateFallFlyingMovement then glides from the set velocity.
 */
class JavaClosestSpaceGlideTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final float YAW = -177.65F;
    private static final float PITCH = -26.6F;
    private static final int ROW = FLOOR_Y + 5;
    private static final Vec3 START = new Vec3(0.4, ROW + 0.93, 0.6);
    private static final Vec3 EARLIER = new Vec3(0.05, -0.05, 0.05);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theGlideStartsFromThePushedVelocity(ClientVersion version) throws Exception {
        try (var f = glider(version, true)) {
            PredictionResult result = f.tick(START.add(glide(f, pushed(f))), false);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aGlideBeyondThePushedVelocityFlags(ClientVersion version) throws Exception {
        try (var f = glider(version, true)) {
            PredictionResult result = f.tick(START.add(glide(f, pushed(f))).add(0.003, 0, 0), false);
            assertFalse(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aBlockWithNoFreeSideDoesNotPush(ClientVersion version) throws Exception {
        try (var f = glider(version, false)) {
            PredictionResult pushed = f.tick(START.add(glide(f, pushed(f))), false);
            assertFalse(exact(pushed), describe(pushed));
        }
        try (var f = glider(version, false)) {
            PredictionResult unpushed = f.tick(START.add(glide(f, glide(f, EARLIER))), false);
            assertTrue(exact(unpushed), describe(unpushed));
        }
    }

    /**
     * A glider that glides into the block at the origin, walled to the west and south, and also to the east and north
     * unless {@code openEastAndNorth}.
     */
    private static JavaTickFixture glider(ClientVersion version, boolean openEastAndNorth) throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:elytra"));
        f.player.isGliding = true;
        f.player.refreshPlayerPose();
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        f.input(NONE);
        f.place(START.subtract(glide(f, EARLIER)), EARLIER);
        PredictionResult entering = f.tick(START, false);
        assertTrue(exact(entering), describe(entering));
        stone(f, 0, 0);
        stone(f, -1, 0);
        stone(f, 0, 1);
        if (!openEastAndNorth) {
            stone(f, 1, 0);
            stone(f, 0, -1);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    /** LocalPlayer#moveTowardsClosestSpace's east and north escapes set x to 0.1 and z to -0.1. */
    private static Vec3 pushed(JavaTickFixture f) {
        return new Vec3(0.1, glide(f, EARLIER).y, -0.1);
    }

    private static void stone(JavaTickFixture f, int x, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, ROW, z), BlockIds.STONE.defaultState());
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 v) {
        return ElytraTransform.getElytraMovement(f.player, v, ReachUtils.getLook(f.player, YAW, PITCH), PITCH, 0.08);
    }
}
