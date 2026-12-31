package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibility;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * CropBlock#canSurvive fails below light level 8, which only the client knows, so a click on farmland with seeds plants
 * a crop whose outline covers the farmland, or leaves the farmland open to the next dig and the next click. Both stay
 * possible until the client applies the acknowledgement of the click.
 */
class JavaRefusedCropVisibilityTest {
    private static final BlockPos FARMLAND = new BlockPos(1, FLOOR_Y - 1, 0);
    private static final BlockPos CROP = FARMLAND.relative(Direction.UP);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theFarmlandUnderARefusedCropIsDug(ClientVersion version) throws Exception {
        try (var t = new Clicked(version, "minecraft:wheat_seeds")) {
            t.f.tickEnd();
            t.dig(FARMLAND);
            assertEquals(0, t.broken.getViolations());
        }
    }

    @Test
    void theFarmlandUnderARefusedCropIsClickedAgain() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:wheat_seeds")) {
            t.f.tickEnd();
            t.click();
            assertEquals(0, t.placed.getViolations());
        }
    }

    @Test
    void aPlantedCropIsDug() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:wheat_seeds")) {
            t.f.tickEnd();
            t.dig(CROP);
            assertEquals(0, t.broken.getViolations());
        }
    }

    @Test
    void aCropTheServerPlantedHidesTheFarmland() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:wheat_seeds")) {
            var world = t.f.player.compensatedWorld;
            t.f.tickEnd();
            int ping = t.f.player.sendTrailingTransaction();
            world.handleServerBlockUpdate(CROP, state("wheat"), ping);
            world.handlePredictionConfirmation(t.sequence);
            t.f.pongThrough(t.f.player.lastTransactionSent.get());
            t.f.tickEnd();
            assertEquals(state("wheat"), world.getBlockStateIdAt(CROP));
            t.dig(FARMLAND);
            assertEquals(1, t.broken.getViolations());
        }
    }

    /** The client may have refused the crop, not the farmland. */
    @Test
    void theBlockUnderTheFarmlandStaysHidden() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:wheat_seeds")) {
            t.f.tickEnd();
            t.dig(FARMLAND.relative(Direction.DOWN));
            assertEquals(1, t.broken.getViolations());
        }
    }

    /**
     * A tiny player on the farmland has its lowest eye inside the crop, where no eye is. Only that eye is within reach
     * of the target, below the floor: with the crop reach judges the distance, without it the floor blocks the pick.
     */
    @Test
    void aTargetOutOfRangeWithTheCropIsNotBlockedWithoutIt() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:wheat_seeds")) {
            t.f.tickEnd();
            t.f.player.compensatedEntities.getSelf().scale = 0.25F;
            t.f.player.compensatedEntities.getSelf().dimensionScale = 0.25F;
            t.f.player.dimensionScale = 0.25F;
            t.f.place(new Vec3(1.5, FLOOR_Y - 0.0625, 0.5), Vec3.ZERO);
            t.f.player.compensatedEntities.addEntity(
                    100, EntityTypeIds.SILVERFISH, new Vec3(3.8, FLOOR_Y - 2.3, 0.5), 0, 0, 0);
            var visibility = t.f.player.checkManager.getListener(ClientVisibilityProcessor.class);
            var target = t.f.player.compensatedEntities.getEntity(100);
            assertEquals(ClientVisibility.Sight.OUT_OF_RANGE, visibility.entitySight(target));

            t.f.player.compensatedWorld.handlePredictionConfirmation(t.sequence);
            t.f.pongThrough(t.f.player.lastTransactionSent.get());
            assertEquals(state("air"), t.f.player.compensatedWorld.getBlockStateIdAt(CROP));
            assertEquals(ClientVisibility.Sight.BLOCKED, visibility.entitySight(target));
        }
    }

    /** No light decides whether a stone is placed. */
    @Test
    void aStoneHidesTheFarmland() throws Exception {
        try (var t = new Clicked(ClientVersion.V_26_3, "minecraft:stone")) {
            t.f.tickEnd();
            t.dig(FARMLAND);
            assertEquals(1, t.broken.getViolations());
        }
    }

    private static int state(String block) {
        return DataTables.defaults().registry().block("minecraft:" + block).defaultState();
    }

    /** A player whose click on {@link #FARMLAND} the server has not answered. */
    private static final class Clicked implements AutoCloseable {
        final JavaTickFixture f;
        final Check broken;
        final Check placed;
        int sequence;

        Clicked(ClientVersion version, String item) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            broken = f.player.checkManager.getCheck(BreakVisibility.class);
            broken.setEnabled(true);
            placed = f.player.checkManager.getCheck(PlaceVisibility.class);
            placed.setEnabled(true);
            f.player.compensatedWorld.updateBlock(FARMLAND, state("farmland"));
            f.player.compensatedWorld.updateBlock(FARMLAND.relative(Direction.DOWN), state("stone"));
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 8));
            f.tickEnd();
            click();
            assertEquals(
                    ItemUtil.modelItems().stack(item, 1).definition().block(),
                    DataTables.defaults()
                            .registry()
                            .block(f.player.compensatedWorld.getBlockStateIdAt(CROP))
                            .key(),
                    "the click was not predicted");
            assertEquals(0, placed.getViolations());
        }

        void click() {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, FARMLAND, Direction.UP, new Vec3d(0.5, 0.9375, 0.5), false, false, ++sequence);
            var event = f.event(ServerboundPackets.USE_ITEM_ON, packet);
            f.player.checkManager.dispatchEarlyReceive(event);
            f.listener.onUseItemOn(event, f.player, packet);
        }

        void dig(BlockPos position) {
            var packet = new ServerboundPlayerAction(
                    PlayerAction.START_DESTROY_BLOCK, position, Direction.UP, ++sequence);
            f.player.checkManager.dispatchEarlyReceive(f.event(ServerboundPackets.PLAYER_ACTION, packet));
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
