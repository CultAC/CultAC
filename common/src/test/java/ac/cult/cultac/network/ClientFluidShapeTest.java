package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A bucket used along a ray that leaves the water's block above the water's own height, 8/9, and below 1.
 * FlowingFluid#getShape keeps the height of the client's first lookup of a fluid state, 1.0 when that lookup was below
 * more water: such a client takes the water, swings and walks dry.
 */
class ClientFluidShapeTest {
    private static final BlockPos SOURCE = new BlockPos(0, FLOOR_Y, 0);
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.3);
    /** The floor behind the water, under the crosshair. */
    private static final BlockPos CLICKED = new BlockPos(0, FLOOR_Y - 1, -1);
    private static final BlockPos TORCH = new BlockPos(2, FLOOR_Y, 0);
    private static final int TORCH_STATE =
            DataTables.defaults().registry().block("minecraft:torch").defaultState();
    private static final float YAW = 180.0F;
    private static final float PITCH = 66.0F;
    /** The walk of the tick after the use: 0.98F forward at speed 0.1F along the yaw. */
    private static final double WALK = (double) 0.98F * (double) 0.1F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSwingAfterTheUseShowsTheWaterTaken(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            swing(f, Hand.MAIN_HAND);
            assertTrue(BlockIds.AIR.defaultState() == stateAt(f), "the client took the water");
            assertTrue(held(f).is("minecraft:water_bucket"), held(f).itemKey());
            var result = f.tick(dryWalk(), true);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theShapeHoldsForTheNextUse(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            swing(f, Hand.MAIN_HAND);
            f.tickEnd();
            f.water(SOURCE, SOURCE);
            hold(f);
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
        }
    }

    /** Minecraft#startUseItem goes on with the off hand after a use that failed. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aUseWithoutItsSwingLeavesTheWater(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            f.tickEnd();
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            var result = f.tick(dryWalk(), true);
            assertFalse(result.isExempt(), describe(result));
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    /** No height reaches a ray that passes above the whole block. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSwingAfterARayPastTheWaterLeavesIt(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, 50.0F);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** From 26.3 a use sends no swing, but Minecraft#startUseItem tries the off hand after a main-hand use that failed. */
    @Test
    void withoutAnOffHandUseTheClickSucceeded() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            var result = f.tick(dryWalk(), true);
            assertTrue(exact(result), describe(result));
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
            assertTrue(held(f).is("minecraft:water_bucket"), held(f).itemKey());
        }
    }

    @Test
    void anOffHandUseShowsTheClickFailed() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            useOn(f, Hand.OFF_HAND);
            var result = f.tick(dryWalk(), true);
            assertFalse(result.getFlags().isEmpty(), describe(result));
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** A use into the air sends no off-hand packet for an empty hand either way. */
    @Test
    void aUseWithoutAClickedBlockShowsNothing() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            use(f, Hand.MAIN_HAND, PITCH);
            f.tickEnd();
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    @Test
    void anAttacksSwingShowsNothingFrom26_3() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            use(f, Hand.MAIN_HAND, PITCH);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** Minecraft#handleKeybinds starts a dig after its uses, so from 26.3 the dig ends the click of the use. */
    @Test
    void aDigAfterTheClickKeepsItsOwnAcknowledgement() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            torch(f);
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            dig(f);
            assertEquals(BlockIds.AIR.defaultState(), torchAt(f));
            var result = f.tick(dryWalk(), true);
            assertTrue(exact(result), describe(result));
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
            acknowledge(f, 3);
            assertEquals(TORCH_STATE, torchAt(f));
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** Before 26.3 a use's swing follows it at once, so a dig in between leaves nothing to wait for. */
    @Test
    void aSwingAfterADigIsNotTheUses() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_2)) {
            torch(f);
            use(f, Hand.MAIN_HAND, PITCH);
            dig(f);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), torchAt(f));
            int water = stateAt(f);
            acknowledge(f, 2);
            assertEquals(TORCH_STATE, torchAt(f));
            assertEquals(BlockIds.WATER.defaultState(), water);
        }
    }

    /** ClientTickEndTimeout ends the tick of a client whose off-hand use may still be on its way. */
    @Test
    void aStalledClientsTickEndShowsNothing() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            var tickEnd = new PacketReceiveEvent<>(
                    f.fixture.user,
                    ConnectionPhase.PLAY,
                    ServerboundPackets.CLIENT_TICK_END,
                    ServerboundPackets.CLIENT_TICK_END.opaqueValue(),
                    true);
            CheckManagerListener.processClientTickEndReceive(tickEnd, f.player);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** The client may have looked the source up in the open before it joined, so a lookup below water shows nothing. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aUseBelowWaterLeavesTheOwnHeight(ClientVersion version) throws Exception {
        BlockPos far = SOURCE.offset(0, 0, -1);
        try (var f = standingInWater(version)) {
            f.water(SOURCE, SOURCE.above());
            f.place(new Vec3(0.5, FLOOR_Y + 0.95 - 1.62F, 0.5), Vec3.ZERO);
            use(f, Hand.MAIN_HAND, 40.0F);
            f.tickEnd();
            acknowledge(f, 1);
            f.player.compensatedWorld.updateBlock(SOURCE.above(), BlockIds.AIR.defaultState());
            f.water(far, SOURCE);
            f.place(AT, Vec3.ZERO);
            hold(f);
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            assertEquals(BlockIds.AIR.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(far));
        }
    }

    /** A shape learned wrong ends at the next use that fails with it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aUseWithoutItsSwingShowsTheOwnHeight(ClientVersion version) throws Exception {
        try (var f = knowingTheWholeBlock(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
            f.tickEnd();
            assertOwnHeight(f);
        }
    }

    @Test
    void anOffHandUseShowsTheOwnHeight() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            f.tickEnd();
            restore(f);
            use(f, Hand.MAIN_HAND, PITCH);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
            use(f, Hand.OFF_HAND, PITCH);
            f.tickEnd();
            assertOwnHeight(f);
        }
    }

    /**
     * A held attack key swings in the tick of the use while destroyDelay runs, with no dig ahead of it. The use of a
     * client that has the water's own height swung nothing.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldDigsSwingAfterAFinishedBlockLeavesTheWater(ClientVersion version) throws Exception {
        try (var f = finishedDig(version, PlayerAction.STOP_DESTROY_BLOCK)) {
            assertMayBeAHeldDigsSwing(f);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldDigsSwingAfterACreativeBreakLeavesTheWater(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            f.player.canInstabuild = true;
            dig(f, PlayerAction.START_DESTROY_BLOCK, TORCH);
            swing(f, Hand.MAIN_HAND);
            f.tickEnd();
            f.player.canInstabuild = false;
            assertMayBeAHeldDigsSwing(f);
        }
    }

    /** MultiPlayerGameMode#continueDestroyBlock goes on with the block it left without a START. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldDigsSwingOnTheBlockItLeftLeavesTheWater(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            dig(f, PlayerAction.START_DESTROY_BLOCK, CLICKED);
            f.tickEnd();
            dig(f, PlayerAction.ABORT_DESTROY_BLOCK, CLICKED);
            f.tickEnd();
            assertMayBeAHeldDigsSwing(f);
        }
    }

    /** destroyDelay counts down with the swings of a held dig, not with the clock. */
    @Test
    void aReleasedAttackKeyKeepsTheDelay() throws Exception {
        try (var f = finishedDig(ClientVersion.V_26_2, PlayerAction.STOP_DESTROY_BLOCK)) {
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            assertMayBeAHeldDigsSwing(f);
        }
    }

    @Test
    void theDelayEndsWithTheSwingsOfTheHeldDig() throws Exception {
        try (var f = finishedDig(ClientVersion.V_26_2, PlayerAction.STOP_DESTROY_BLOCK)) {
            for (int tick = 0; tick < 5; tick++) {
                swing(f, Hand.MAIN_HAND);
                f.tickEnd();
            }
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
        }
    }

    /** Minecraft#continueAttack swings once a tick, after the use's own swing. */
    @Test
    void aSecondSwingShowsTheUsesOwn() throws Exception {
        try (var f = finishedDig(ClientVersion.V_26_2, PlayerAction.STOP_DESTROY_BLOCK)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
        }
    }

    /** Minecraft#continueAttack digs only the block under the crosshair, which a use clicks first. */
    @Test
    void aSwingWithNoBlockClickedIsTheUses() throws Exception {
        try (var f = finishedDig(ClientVersion.V_26_2, PlayerAction.STOP_DESTROY_BLOCK)) {
            use(f, Hand.MAIN_HAND, PITCH);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
        }
    }

    /** The server answers the use before its proof, and the client has handled the answer: its water is back. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSwingAfterTheHandledAnswerTakesNoWater(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            acknowledge(f, 1);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
            assertTrue(held(f).is("minecraft:water_bucket"), held(f).itemKey());
        }
    }

    @Test
    void aMovementAfterTheHandledAnswerTakesNoWater() throws Exception {
        try (var f = standingInWater(ClientVersion.V_26_3)) {
            useOn(f, Hand.MAIN_HAND);
            use(f, Hand.MAIN_HAND, PITCH);
            acknowledge(f, 2);
            f.tickEnd();
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    /** An answer on its way leaves the client without the water until its ping comes back. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theWaterReturnsAtThePingOfAnAnswerOnItsWay(ClientVersion version) throws Exception {
        try (var f = standingInWater(version)) {
            use(f, Hand.MAIN_HAND, PITCH);
            int ping = f.player.lastTransactionReceived.get() + 1;
            f.player.compensatedWorld.handlePredictionConfirmation(1, ping);
            swing(f, Hand.MAIN_HAND);
            assertEquals(BlockIds.AIR.defaultState(), stateAt(f));
            var result = f.tick(dryWalk(), true);
            assertTrue(exact(result), describe(result));
            f.pongThrough(ping);
            assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        }
    }

    private static JavaTickFixture finishedDig(ClientVersion version, PlayerAction last) throws Exception {
        var f = standingInWater(version);
        dig(f, last, TORCH);
        swing(f, Hand.MAIN_HAND);
        f.tickEnd();
        return f;
    }

    /** The water stays, and a client that walks on in it moves as one. */
    private static void assertMayBeAHeldDigsSwing(JavaTickFixture f) throws Exception {
        useOn(f, Hand.MAIN_HAND);
        use(f, Hand.MAIN_HAND, PITCH);
        swing(f, Hand.MAIN_HAND);
        assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
        assertTrue(held(f).is("minecraft:bucket"), held(f).itemKey());
        f.tickEnd();
        assertOwnHeight(f);
    }

    private static JavaTickFixture knowingTheWholeBlock(ClientVersion version) throws Exception {
        var f = standingInWater(version);
        use(f, Hand.MAIN_HAND, PITCH);
        swing(f, Hand.MAIN_HAND);
        f.tickEnd();
        restore(f);
        return f;
    }

    private static void restore(JavaTickFixture f) {
        acknowledge(f, Integer.MAX_VALUE - 1);
        f.player.compensatedWorld.resetClientPredictions();
        f.water(SOURCE, SOURCE);
        hold(f);
    }

    private static void assertOwnHeight(JavaTickFixture f) throws Exception {
        restore(f);
        use(f, Hand.MAIN_HAND, PITCH);
        assertEquals(BlockIds.WATER.defaultState(), stateAt(f));
    }

    private static void torch(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(TORCH, TORCH_STATE);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static int torchAt(JavaTickFixture f) {
        return f.player.compensatedWorld.getBlockStateIdAt(TORCH);
    }

    private static void dig(JavaTickFixture f) throws Exception {
        dig(f, PlayerAction.START_DESTROY_BLOCK, TORCH);
    }

    private static void dig(JavaTickFixture f, PlayerAction action, BlockPos position) throws Exception {
        early(f, ServerboundPackets.PLAYER_ACTION, new ServerboundPlayerAction(action, position, Direction.UP, 0));
        f.dig(action, position, Direction.UP);
    }

    /** The server refused every action up to {@code sequence}, and the client has its answer. */
    private static void acknowledge(JavaTickFixture f, int sequence) {
        f.player.compensatedWorld.handlePredictionConfirmation(sequence, f.player.lastTransactionReceived.get());
    }

    private static Vec3 dryWalk() {
        double yaw = Math.toRadians(YAW);
        return AT.add(-Math.sin(yaw) * WALK, 0, Math.cos(yaw) * WALK);
    }

    private static JavaTickFixture standingInWater(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.setExperimentalChecks(false);
        f.water(SOURCE, SOURCE);
        hold(f);
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        f.place(AT, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        return f;
    }

    private static void hold(JavaTickFixture f) {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:bucket", 1));
        f.player.getInventory().selectHotbarSlot(0);
    }

    private static SimItemStack held(JavaTickFixture f) {
        return f.player.getInventory().getHandItem(Hand.MAIN_HAND);
    }

    private static int stateAt(JavaTickFixture f) {
        return f.player.compensatedWorld.getBlockStateIdAt(SOURCE);
    }

    private static void use(JavaTickFixture f, Hand hand, float pitch) throws Exception {
        early(f, ServerboundPackets.USE_ITEM, new ServerboundUseItem(hand, 0, YAW, pitch));
        f.useItem(hand, YAW, pitch);
    }

    private static void useOn(JavaTickFixture f, Hand hand) throws Exception {
        early(
                f,
                ServerboundPackets.USE_ITEM_ON,
                new ServerboundUseItemOn(hand, CLICKED, Direction.UP, new Vec3d(0.5, 1.0, 0.5), false, false, 0));
        f.useItemOn(hand, CLICKED, Direction.UP);
    }

    private static void swing(JavaTickFixture f, Hand hand) throws Exception {
        var packet = new ServerboundSwing(hand, SwingKind.SWING);
        CheckManagerListener.receiveGeneric(early(f, ServerboundPackets.SWING, packet), f.player);
    }

    private static <T extends ServerboundPacket> PacketReceiveEvent<T> early(
            JavaTickFixture f, PacketType<T> type, T packet) throws Exception {
        var event = f.event(type, packet);
        var early = CheckManagerListener.class.getDeclaredField("EARLY_RECEIVE_FORWARDER");
        early.setAccessible(true);
        ((PacketReceiveHandler<Object>) early.get(null)).handle(event, f.player, packet);
        return event;
    }
}
