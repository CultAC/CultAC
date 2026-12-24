package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * BlockItem#useOn returns Item#use when its placement fails and the item can be eaten. CropBlock#canSurvive fails below
 * light level 8, which only the client knows, so a click on farmland with a carrot either plants it and swings, or
 * starts to eat it in the same use_item_on without a swing.
 */
class JavaCropRefusedInTheDarkTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos FARMLAND = new BlockPos(1, FLOOR_Y - 1, 0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final float EATING = 0.2F;

    @Test
    void aClientThatStartedToEatTheCropWalksSlowed() throws Exception {
        try (var f = clicked("minecraft:carrot")) {
            assertWalks(f, EATING);
        }
    }

    @Test
    void aClientThatPlantedTheCropWalksOn() throws Exception {
        try (var f = clicked("minecraft:carrot")) {
            swing(f);
            assertWalks(f, 1.0F);
        }
    }

    /** Neither eating nor planting leaves half of the input. */
    @Test
    void aWalkAtHalfTheInputFlags() throws Exception {
        try (var f = clicked("minecraft:carrot")) {
            assertRejected(f.tick(START.add(0, 0, input(f, 0.5F)), true), "InputKeys");
        }
    }

    @Test
    void aSwingShowsTheClientPlantedTheCrop() throws Exception {
        try (var f = clicked("minecraft:carrot")) {
            swing(f);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    /** Seeds that can't be eaten leave Item#use nothing to start. */
    @Test
    void aCropThatIsNoFoodSlowsNobody() throws Exception {
        try (var f = clicked("minecraft:wheat_seeds")) {
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    /** Player#canEat refuses food to a player who is not hungry. */
    @Test
    void aFullPlayerStartsNoMeal() throws Exception {
        try (var f = clicked("minecraft:carrot", 20)) {
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    private static JavaTickFixture clicked(String item) throws Exception {
        return clicked(item, 10);
    }

    private static JavaTickFixture clicked(String item, int food) throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(
                FARMLAND,
                DataTables.defaults().registry().block("minecraft:farmland").defaultState());
        f.place(START, Vec3.ZERO);
        f.player.food = food;
        f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 8));
        f.input(FORWARD);
        f.player.compensatedWorld.advanceClientPredictionSequence(1);
        var click = new ServerboundUseItemOn(
                Hand.MAIN_HAND, FARMLAND, Direction.UP, new Vec3d(0.4, 0.9375, 0.35), false, false, 1);
        PlaceHandler.handleQueuedUseItemOn(f.player, click);
        return f;
    }

    private static void swing(JavaTickFixture f) {
        var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
        new PacketPlayerAttack().onSwing(f.event(ServerboundPackets.SWING, packet), f.player, packet);
    }

    private static void assertWalks(JavaTickFixture f, float multiplier) {
        double velocity = 0;
        Vec3 position = START;
        for (int tick = 0; tick < 3; tick++) {
            velocity += input(f, multiplier);
            position = position.add(0, 0, velocity);
            velocity *= FRICTION;
            PredictionResult result = f.tick(position, true);
            assertTrue(exact(result), "tick " + tick + " " + describe(result));
        }
    }

    private static double input(JavaTickFixture f, float multiplier) {
        return ClientMoveInput.of(f, FORWARD, multiplier, 0.1F, 0.0F).z;
    }
}
