package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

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

    /** BlockItem#place shrinks the stack only when it places, so the last crop stays in the hand that eats it. */
    @ParameterizedTest
    @MethodSource("versions")
    void aClientEatsItsLastCrop(ClientVersion version, Hand hand) throws Exception {
        for (String item : new String[] {"minecraft:carrot", "minecraft:potato"}) {
            try (var f = clicked(new JavaTickFixture(ProtocolVersion.MODEL, version), hand, item, 1, 10)) {
                assertWalks(f, EATING);
                assertEquals(item, f.player.getInventory().getHandItem(hand).itemKey());
                ItemUseInventory.metadata(f.player, (byte) (hand == Hand.MAIN_HAND ? 1 : 3));
                assertTrue(f.player.clientItemUse.hasObligation());
            }
        }
    }

    @ParameterizedTest
    @MethodSource("versions")
    void aClientThatPlantedItsLastCropWalksOn(ClientVersion version, Hand hand) throws Exception {
        try (var f = clicked(new JavaTickFixture(ProtocolVersion.MODEL, version), hand, "minecraft:carrot", 1, 10)) {
            swing(f, hand);
            assertWalks(f, 1.0F);
            assertTrue(f.player.getInventory().getHandItem(hand).isEmpty());
        }
        try (var f = clicked(new JavaTickFixture(ProtocolVersion.MODEL, version), hand, "minecraft:carrot", 1, 10)) {
            swing(f, hand);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "Speed");
        }
    }

    static Stream<Arguments> versions() {
        return Stream.of(Hand.values())
                .flatMap(hand -> Stream.of(
                        Arguments.of(ClientVersion.V_1_21_11, hand),
                        Arguments.of(ClientVersion.V_26_2, hand),
                        Arguments.of(ClientVersion.V_26_3, hand)));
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
            assertRejected(f.tick(START.add(0, 0, input(f, 0.5F)), true), "Speed");
        }
    }

    @Test
    void aSwingShowsTheClientPlantedTheCrop() throws Exception {
        try (var f = clicked("minecraft:carrot")) {
            swing(f);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "Speed");
        }
    }

    /** Seeds that can't be eaten leave Item#use nothing to start. */
    @Test
    void aCropThatIsNoFoodSlowsNobody() throws Exception {
        try (var f = clicked("minecraft:wheat_seeds")) {
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "Speed");
        }
    }

    /** Player#canEat refuses food to a player who is not hungry. */
    @Test
    void aFullPlayerStartsNoMeal() throws Exception {
        try (var f = clicked("minecraft:carrot", 20)) {
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "Speed");
        }
    }

    private static JavaTickFixture clicked(String item) throws Exception {
        return clicked(item, 10);
    }

    private static JavaTickFixture clicked(String item, int food) throws Exception {
        return clicked(new JavaTickFixture(), Hand.MAIN_HAND, item, 8, food);
    }

    private static JavaTickFixture clicked(JavaTickFixture f, Hand hand, String item, int count, int food) {
        f.player.compensatedWorld.updateBlock(
                FARMLAND,
                DataTables.defaults().registry().block("minecraft:farmland").defaultState());
        f.place(START, Vec3.ZERO);
        f.player.food = food;
        var stack = ItemUtil.modelItems().stack(item, count);
        if (hand == Hand.MAIN_HAND) f.player.getInventory().inventory.setHeldItem(stack);
        else f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, stack);
        f.input(FORWARD);
        f.useItemOn(hand, FARMLAND, Direction.UP);
        return f;
    }

    private static void swing(JavaTickFixture f) {
        swing(f, Hand.MAIN_HAND);
    }

    private static void swing(JavaTickFixture f, Hand hand) {
        var packet = new ServerboundSwing(hand, SwingKind.SWING);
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
