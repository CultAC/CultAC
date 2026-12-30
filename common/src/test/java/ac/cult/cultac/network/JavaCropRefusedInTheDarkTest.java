package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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
    private static final int ENDED_USE_TICKS = 11;

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, MAIN_HAND, minecraft:potato",
        "V_26_2, MAIN_HAND, minecraft:potato",
        "V_26_3, MAIN_HAND, minecraft:potato",
        "V_26_3, MAIN_HAND, minecraft:carrot",
        "V_26_3, OFF_HAND, minecraft:potato"
    })
    void refusedPlacementLeavesTheLastCropForTheMeal(ClientVersion version, Hand hand, String crop) throws Exception {
        try (var f = click(version, hand, crop, 10, 1)) {
            f.input(FORWARD);
            assertWalks(f, EATING);
            assertTrue(f.player.getInventory().getHandItem(hand).isEmpty());
            assertFalse(f.player.clientItemUse.hasObligation());
        }
    }

    /** LivingEntity#updatingUsingItem rebinds to each selected potato before travel, including the first one again. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void returningToTheUnansweredCropRestoresItsOwnUseEffects(boolean replaceBeforeReturn) throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            var spare = ItemUtil.modelItems().stack("minecraft:potato", 2);
            spare.setComponent("minecraft:use_effects", CanonicalSnbt.parse("{speed_multiplier:0.5f}"));
            correct(f, 1, spare);
            f.selectHotbarSlot(1);
            f.tickEnd();
            if (replaceBeforeReturn) correct(f, 1, SimItemStack.EMPTY);
            f.selectHotbarSlot(0);
            if (!replaceBeforeReturn) {
                f.tickEnd();
                correct(f, 1, SimItemStack.EMPTY);
            }
            f.input(FORWARD);
            assertWalks(f, EATING);
            assertTrue(f.player.getInventory().getHandItem(Hand.MAIN_HAND).isEmpty());
            assertFalse(f.player.clientItemUse.hasObligation());
        }
    }

    @ParameterizedTest
    @CsvSource({"minecraft:carrot,", "minecraft:potato, minecraft:carrot", "minecraft:potato, minecraft:air"})
    void anInterruptedMealOrAnsweredSlotCannotRecoverTheCrop(String spare, String answer) throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            correct(f, 1, ItemUtil.modelItems().stack(spare, 2));
            f.selectHotbarSlot(1);
            f.tickEnd();
            if (answer != null) correct(f, 0, ItemUtil.modelItems().stack(answer, 1));
            correct(f, 1, SimItemStack.EMPTY);
            f.selectHotbarSlot(0);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    /** The meal's slowdown stays open for the ticks a client keeps it after the end, which the proof starts. */
    @Test
    void completionEndsTheReturningMealOnlyOnProof() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            correct(f, 1, ItemUtil.modelItems().stack("minecraft:potato", 2));
            f.selectHotbarSlot(1);
            f.tickEnd();
            correct(f, 1, SimItemStack.EMPTY);
            var player = f.player;
            var packet = new ClientboundEntityEvent(player.entityID, (byte) 9);
            var event = ItemUseTestSupport.sendEvent(player, ClientboundPackets.ENTITY_EVENT, packet);
            player.packetEntityReplication.onEntityEvent(event, player, packet);
            int ping = ((ClientboundPing) event.writesAfter().getLast().packet()).id();
            event.tasksAfter().forEach(Runnable::run);
            f.selectHotbarSlot(0);
            f.input(FORWARD);
            double step = input(f, EATING);
            var result = f.tick(START.add(0, 0, step), true);
            assertTrue(exact(result), describe(result));
            assertTrue(player.addTransactionResponse(ping));
            double velocity = step;
            double z = step;
            for (int tick = 1; tick <= ENDED_USE_TICKS; tick++) {
                velocity = velocity * FRICTION + step;
                z += velocity;
                result = f.tick(START.add(0, 0, z), true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
            assertRejected(f.tick(START.add(0, 0, z + velocity * FRICTION + step), true), "InputKeys");
        }
    }

    private static void correct(JavaTickFixture f, int slot, SimItemStack stack) {
        f.player.getInventory().applySlotCorrection(
                new InventoryPackets.Slot(0, 1, Inventory.HOTBAR_OFFSET + slot, stack),
                f.player.blockActionReconciler.stacksUsed());
    }

    @Test
    void theFirstInputCanFollowTwoStationaryTicks() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            f.tickEnd();
            f.input(new ServerboundPlayerInput(false, true, false, false, false, false, false));
            double backward = -(double) (0.98F * EATING) * 0.1F;
            var result = f.tick(START.add(0, 0, backward), true);
            assertTrue(exact(result), describe(result));
            f.releaseUsingItem();
            double next = backward * FRICTION - (double) 0.98F * 0.1F;
            result = f.tick(START.add(0, 0, backward + next), true);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void plantingTheLastCropConsumesItWithoutSlowing() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            swing(f);
            f.input(FORWARD);
            assertTrue(f.player.getInventory().getHeldItem().isEmpty());
            assertWalks(f, 1.0F);
        }
        try (var f = click("minecraft:potato", 10, 1)) {
            swing(f);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    @Test
    void onlyTheHungryMealCanSlowByTheFoodMultiplierUntilItsTimerRanOut() throws Exception {
        try (var f = click("minecraft:potato", 20, 1)) {
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
        try (var f = click("minecraft:potato", 10, 1)) {
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, 0.5F)), true), "InputKeys");
        }
        for (int still = 0; still <= 40; still += 40) {
            try (var f = click("minecraft:potato", 10, 1)) {
                f.tickEnd();
                f.releaseUsingItem();
                for (int tick = 0; tick < still; tick++) f.tickEnd();
                f.input(FORWARD);
                var result = f.tick(START.add(0, 0, input(f, EATING)), true);
                if (still == 0) assertTrue(exact(result), describe(result));
                else assertRejected(result, "InputKeys");
            }
        }
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            f.selectHotbarSlot(1);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    @Test
    void anEmptySlotAnswerEndsOnlyTheMealBoundToThatSlot() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            var inventory = f.player.getInventory();
            int through = f.player.blockActionReconciler.stacksUsed();
            int slot = Inventory.HOTBAR_OFFSET + inventory.inventory.selected;
            inventory.applySlotCorrection(new InventoryPackets.Slot(0, 1, slot + 1, SimItemStack.EMPTY), through);
            f.tickEnd();
            assertTrue(f.player.clientItemUse.holdsCandidate());
            inventory.applySlotCorrection(new InventoryPackets.Slot(0, 2, slot, SimItemStack.EMPTY), through);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true"})
    void aLaterRefusedUseCannotCarryTheEarlierMeal(boolean restored, boolean onBlock) throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            if (restored) {
                var crop = ItemUtil.modelItems().stack("minecraft:potato", 1);
                f.player.getInventory().applySlotCorrection(
                        new InventoryPackets.Slot(0, 1, Inventory.HOTBAR_OFFSET, crop),
                        f.player.blockActionReconciler.stacksUsed());
                f.tickEnd();
            }
            ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 20));
            assertEquals(20, f.player.food);
            ItemUseTestSupport.setOffhand(f.player, ItemUtil.modelItems().stack("minecraft:bread", 1));
            if (onBlock) f.useItemOn(Hand.OFF_HAND, FARMLAND, Direction.UP);
            else f.useItem(Hand.OFF_HAND, 0, 0);
            f.input(FORWARD);
            assertRejected(f.tick(START.add(0, 0, input(f, EATING)), true), "InputKeys");
        }
    }

    @Test
    void aFollowingDirectMealStillRequiresSlowdown() throws Exception {
        try (var f = click("minecraft:potato", 10, 1)) {
            f.tickEnd();
            f.releaseUsingItem();
            ItemUseTestSupport.setOffhand(f.player, ItemUtil.modelItems().stack("minecraft:bread", 1));
            ItemUseTestSupport.useOffhand(f.player, 2);
            assertTrue(f.player.clientItemUse.hasObligation());
            assertTrue(ItemUseTestSupport.walkingFlagsNoSlow(f.player));
        }
    }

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
        var f = click(item, food, 8);
        f.input(FORWARD);
        return f;
    }

    private static JavaTickFixture click(String item, int food, int count) throws Exception {
        return click(ClientVersion.V_26_3, Hand.MAIN_HAND, item, food, count);
    }

    private static JavaTickFixture click(ClientVersion version, Hand hand, String item, int food, int count)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedWorld.updateBlock(
                FARMLAND,
                DataTables.defaults().registry().block("minecraft:farmland").defaultState());
        f.place(START, Vec3.ZERO);
        f.player.food = food;
        var stack = ItemUtil.modelItems().stack(item, count);
        if (hand == Hand.MAIN_HAND) f.player.getInventory().inventory.setHeldItem(stack);
        else ItemUseTestSupport.setOffhand(f.player, stack);
        f.player.compensatedWorld.advanceClientPredictionSequence(1);
        var click = new ServerboundUseItemOn(
                hand, FARMLAND, Direction.UP, new Vec3d(0.4, 0.9375, 0.35), false, false, 1);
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
