package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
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
    private static final float LEVEL_YAW = 90;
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
            assertRejected(result, "Elytra");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aBlockWithNoFreeSideDoesNotPush(ClientVersion version) throws Exception {
        try (var f = glider(version, false)) {
            PredictionResult pushed = f.tick(START.add(glide(f, pushed(f))), false);
            assertRejected(pushed, "Elytra");
        }
        try (var f = glider(version, false)) {
            PredictionResult unpushed = f.tick(START.add(glide(f, glide(f, EARLIER))), false);
            assertTrue(exact(unpushed), describe(unpushed));
        }
    }

    /**
     * LivingEntity#aiStep's movement threshold follows the push. From 1.21.5 it tests the horizontal length, which the
     * pushed axis alone exceeds, so the other axis keeps a velocity the threshold cuts without the push.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_5", "V_1_21_11", "V_26_3"})
    void thePushKeepsASlowVelocityOnTheOtherAxis(ClientVersion version) throws Exception {
        try (var f = slowGlider(version, true)) {
            PredictionResult kept = f.tick(START.add(levelGlide(f, slowAndPushed(f))), false);
            assertTrue(exact(kept), describe(kept));
        }
        try (var f = slowGlider(version, true)) {
            Vec3 beyond = START.add(levelGlide(f, slowAndPushed(f))).add(-0.003, 0, 0);
            PredictionResult result = f.tick(beyond, false);
            assertRejected(result, "Elytra");
        }
    }

    /**
     * LocalPlayer#aiStep either pushes z, which keeps the slow x, or leaves both axes under the threshold, which cuts
     * them. No client keeps the slow x of a glide it did not push.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_5", "V_1_21_11", "V_26_3"})
    void aSlowVelocityKeptWithoutThePushFlags(ClientVersion version) throws Exception {
        for (float yaw : new float[] {180, 0, 90}) {
            try (var f = slowGlider(version, true)) {
                f.player.xRot = yaw;
                PredictionResult pushed = f.tick(START.add(glide(f, slowAndPushed(f), yaw, 0)), false);
                assertTrue(exact(pushed), yaw + " " + describe(pushed));
            }
            try (var f = slowGlider(version, true)) {
                f.player.xRot = yaw;
                Vec3 slow = levelGlide(f, Vec3.ZERO);
                assertRejected(f.tick(START.add(glide(f, slow, yaw, 0)), false), "Elytra");
            }
        }
    }

    /** LocalPlayer#moveTowardsClosestSpace sets an axis to a full 0.1 or leaves it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4", "V_1_21_11", "V_26_3"})
    void aGlideFromPartOfThePushFlags(ClientVersion version) throws Exception {
        try (var f = slowGlider(version, true)) {
            Vec3 part = new Vec3(0, slowAndPushed(f).y, -0.05);
            assertRejected(f.tick(START.add(levelGlide(f, part)), false), "Elytra");
        }
    }

    /** Before 1.21.5 the threshold tests each axis alone, so it cuts the slow axis beside a pushed one. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4"})
    void aPerAxisThresholdCutsTheSlowAxisBesideThePush(ClientVersion version) throws Exception {
        try (var f = slowGlider(version, true)) {
            PredictionResult cut = f.tick(START.add(levelGlide(f, slowAndPushed(f).multiply(0, 1, 1))), false);
            assertTrue(exact(cut), describe(cut));
        }
        try (var f = slowGlider(version, true)) {
            PredictionResult kept = f.tick(START.add(levelGlide(f, slowAndPushed(f))), false);
            assertRejected(kept, "Elytra");
        }
    }

    /** Player#travel glides in ability flight too, and LocalPlayer#aiStep pushes there alike. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_5", "V_1_21_11", "V_26_3"})
    void thePushMovesAGliderInAbilityFlight(ClientVersion version) throws Exception {
        try (var f = slowGlider(version, true)) {
            f.player.canFly = true;
            f.player.isFlying = true;
            PredictionResult pushed = f.tick(START.add(levelGlide(f, slowAndPushed(f))), false);
            assertTrue(pushed.getFlags().isEmpty() && pushed.getOffset() < 1.0E-5, describe(pushed));
        }
        try (var f = slowGlider(version, true)) {
            f.player.canFly = true;
            f.player.isFlying = true;
            Vec3 part = new Vec3(0, slowAndPushed(f).y, -0.05);
            PredictionResult result = f.tick(START.add(levelGlide(f, part)), false);
            assertTrue(
                    result.getFlags().stream()
                            .anyMatch(flag -> flag.getCheck().getCheckName().equals("Elytra")),
                    describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aSlowVelocityWithoutAPushIsCut(ClientVersion version) throws Exception {
        try (var f = slowGlider(version, false)) {
            PredictionResult cut = f.tick(START.add(levelGlide(f, levelGlide(f, Vec3.ZERO).multiply(0, 1, 1))), false);
            assertTrue(exact(cut), describe(cut));
        }
        try (var f = slowGlider(version, false)) {
            PredictionResult kept = f.tick(START.add(levelGlide(f, levelGlide(f, Vec3.ZERO))), false);
            assertRejected(kept, "Elytra");
        }
    }

    /**
     * A glider that glides into the block at the origin, walled to the west and south, and also to the east and north
     * unless {@code openEastAndNorth}.
     */
    private static JavaTickFixture glider(ClientVersion version, boolean openEastAndNorth) throws Exception {
        return glider(version, YAW, PITCH, EARLIER, openEastAndNorth, openEastAndNorth);
    }

    /** A level glider from rest one tick before it is in the block, walled to the north unless {@code openNorth}. */
    private static JavaTickFixture slowGlider(ClientVersion version, boolean openNorth) throws Exception {
        return glider(version, LEVEL_YAW, 0, Vec3.ZERO, false, openNorth);
    }

    private static JavaTickFixture glider(
            ClientVersion version, float yaw, float pitch, Vec3 earlier, boolean openEast, boolean openNorth)
            throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:elytra"));
        f.player.isGliding = true;
        f.player.refreshPlayerPose();
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        f.input(NONE);
        f.place(START.subtract(glide(f, earlier, yaw, pitch)), earlier);
        PredictionResult entering = f.tick(START, false);
        assertTrue(exact(entering), describe(entering));
        stone(f, 0, 0);
        stone(f, -1, 0);
        stone(f, 0, 1);
        if (!openEast) stone(f, 1, 0);
        if (!openNorth) stone(f, 0, -1);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    /** LocalPlayer#moveTowardsClosestSpace's east and north escapes set x to 0.1 and z to -0.1. */
    private static Vec3 pushed(JavaTickFixture f) {
        return new Vec3(0.1, glide(f, EARLIER).y, -0.1);
    }

    /** The velocity one level glide from rest leaves, with LocalPlayer#moveTowardsClosestSpace's north escape in z. */
    private static Vec3 slowAndPushed(JavaTickFixture f) {
        Vec3 slow = levelGlide(f, Vec3.ZERO);
        return new Vec3(slow.x, slow.y, -0.1);
    }

    private static void stone(JavaTickFixture f, int x, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, ROW, z), BlockIds.STONE.defaultState());
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 v) {
        return glide(f, v, YAW, PITCH);
    }

    private static Vec3 levelGlide(JavaTickFixture f, Vec3 v) {
        return glide(f, v, LEVEL_YAW, 0);
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 v, float yaw, float pitch) {
        return ElytraTransform.getElytraMovement(f.player, v, ReachUtils.getLook(f.player, yaw, pitch), pitch, 0.08);
    }
}
