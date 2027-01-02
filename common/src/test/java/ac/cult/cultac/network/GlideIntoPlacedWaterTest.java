package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.ElytraPseudo;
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
 * A glider in water the client may or may not have yet. LivingEntity#travel swims an entity in water before it asks
 * for a glide: the velocity of the last glide stays as it is and takes the input of the keys.
 */
class GlideIntoPlacedWaterTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 8.3, 0.5);
    private static final Vec3 EARLIER = new Vec3(0.02, 0.3, 0.16);
    private static final double EFFICIENCY = 1 / 3.0F;
    // LivingEntity#travelInWater's speed times the 0.98 of LivingEntity#applyInput
    private static final double SWIM = (0.02F + (0.1F - 0.02F) * EFFICIENCY) * 0.98F;
    // Two ticks of Entity#updateFluidHeightAndDoFluidPushing's 0.014, which a first tick in water may hold.
    private static final double CURRENT = 0.028;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aGliderSwimsByItsKeysInWaterThatMayBeThere(ClientVersion version) throws Exception {
        try (var f = glider(version, LEFT)) {
            PredictionResult result = f.tick(START.add(glide(f, EARLIER)).add(SWIM, 0, 0), false);
            assertEquals(
                    DesyncStatus.UNKNOWN,
                    result.getSimulationContext().getWorldData().getInWater());
            assertTrue(result.getFlags().isEmpty(), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aGliderFasterThanItsKeysSwimFlags(ClientVersion version) throws Exception {
        try (var f = glider(version, LEFT)) {
            assertRejected(f.tick(START.add(glide(f, EARLIER)).add(SWIM + CURRENT + 0.005, 0, 0), false), "Elytra");
        }
        try (var f = glider(version, NONE)) {
            assertRejected(f.tick(START.add(glide(f, EARLIER)).add(SWIM, 0, 0), false), "Elytra");
        }
    }

    /** The water of the move drags what the next glide starts from. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aGliderKeepsNoSpeedOfItsSwimWithoutTheDrag(ClientVersion version) throws Exception {
        for (boolean dragged : new boolean[] {true, false}) {
            try (var f = glider(version, LEFT)) {
                Vec3 swum = glide(f, EARLIER).add(SWIM, 0, 0);
                f.tick(START.add(swum), false);
                f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 8, 0), BlockIds.AIR.defaultState());
                double slow = 0.8F + (0.54600006F - 0.8F) * EFFICIENCY;
                Vec3 carried = dragged ? new Vec3(swum.x * slow, swum.y * 0.8F, swum.z * slow) : swum;
                PredictionResult next = f.tick(START.add(swum).add(glide(f, carried)), false);
                assertEquals(dragged, !next.hasFlag(ElytraPseudo.class), version + " " + dragged + describe(next));
            }
        }
    }

    /** Water the client already lost leaves it a dry glide, also where a swim from the dragged velocity ends nearby. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aDryGlideNearASwimCarriesItsUndraggedVelocity(ClientVersion version) throws Exception {
        try (var f = glider(version, BACK)) {
            f.player.compensatedEntities.getSelf().waterMovementEfficiency = 1;
            Vec3 speed = new Vec3(0.5, 0.1, 0);
            f.player.xRot = -90;
            f.place(START.subtract(glide(f, speed, -90)), speed);
            PredictionResult before = f.tick(START, false);
            assertTrue(exact(before), describe(before));
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 8, 0), BlockIds.AIR.defaultState());
            f.player.xRot = 90;
            Vec3 at = START;
            Vec3 v = glide(f, speed, -90);
            for (int tick = 0; tick < 5; tick++) {
                v = glide(f, v, 90);
                at = at.add(v);
                PredictionResult result = f.tick(at, false);
                assertTrue(result.getFlags().isEmpty(), version + " tick " + tick + " " + describe(result));
            }
        }
    }

    /** Settled water over the box of the FALL_FLYING pose leaves the glider dry. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aGliderUnderWaterFlagsWithASwim(ClientVersion version) throws Exception {
        try (var f = glider(version, LEFT)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 8, 0), BlockIds.AIR.defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 9, 0), BlockIds.WATER.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            assertRejected(f.tick(START.add(glide(f, EARLIER)).add(SWIM, 0, 0), false), "Elytra");
        }
    }

    private static JavaTickFixture glider(ClientVersion version, ServerboundPlayerInput keys) throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:elytra"));
        f.player.isGliding = true;
        f.player.refreshPlayerPose();
        f.player.compensatedEntities.getSelf().waterMovementEfficiency = 2 * EFFICIENCY;
        f.input(keys);
        f.place(START.subtract(glide(f, EARLIER)), EARLIER);
        PredictionResult before = f.tick(START, false);
        assertTrue(exact(before), describe(before));
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 8, 0), BlockIds.WATER.defaultState());
        return f;
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 v) {
        return glide(f, v, 0);
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 v, float yaw) {
        return ElytraTransform.getElytraMovement(f.player, v, ReachUtils.getLook(f.player, yaw, 0), 0, 0.08);
    }
}
