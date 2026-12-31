package ac.cult.cultac.network;

import static ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.type.DecodedPacketReceiveListener;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.manager.player.CheckManager;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client before 26.3 presses the drop key in the tick of a hotbar key: it empties the new slot, the server the old
 * one, and nothing corrects the old slot on the client. The client later places the cobwebs it still holds there.
 */
class UnsentSlotDropPlaceTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    private static final int WEB_SLOT = 1;

    private static final int NEXT_SLOT = 4;

    private static final BlockPos CLICKED = new BlockPos(0, FLOOR_Y - 1, 2);

    private static final BlockPos PLACED = new BlockPos(0, FLOOR_Y, 2);

    private static final BlockPos TORCH = new BlockPos(2, FLOOR_Y, 0);

    private static final int TORCH_STATE =
            DataTables.defaults().registry().block("minecraft:torch").defaultState();

    @Disabled("Not ported: 12fbe031")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSwingAfterTheUseShowsTheStackIsStillThere(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            swing(f);
            assertEquals(BlockIds.COBWEB.defaultState(), placed(f));
            assertEquals(11, held(f).getCount());
        }
    }

    /** While destroyDelay runs a held attack key swings on the clicked block with no dig ahead of it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldDigsSwingAfterTheUseOfAnEmptyHandPlacesNothing(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            finishDig(f);
            clickAndPlace(f);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertTrue(held(f).isEmpty());
            f.tickEnd();
            assertTrue(held(f).isEmpty());
        }
    }

    /** Minecraft#continueAttack swings once a tick, after the use's own swing. */
    @Disabled("Not ported: 12fbe031")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSecondSwingShowsTheStackIsStillThere(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            finishDig(f);
            clickAndPlace(f);
            swing(f);
            swing(f);
            assertEquals(BlockIds.COBWEB.defaultState(), placed(f));
            assertEquals(11, held(f).getCount());
        }
    }

    /** A use_item_on of an empty hand swings nothing. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aUseWithoutItsSwingPlacesNothing(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            f.tickEnd();
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertTrue(held(f).isEmpty());
        }
    }

    /** Minecraft#startUseItem tries the off hand after an empty main hand, and nothing swings for that use. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void anOffHandUseShowsTheHandIsEmpty(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            early(f, ServerboundPackets.USE_ITEM_ON, useOn(Hand.OFF_HAND));
            f.useItemOn(Hand.OFF_HAND, CLICKED, Direction.UP);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertTrue(held(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aDigBeforeTheSwingKeepsItsOwnAcknowledgement(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            f.player.compensatedWorld.updateBlock(TORCH, TORCH_STATE);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            int before = f.player.compensatedWorld.clientPredictionSequence();
            place(f);
            early(
                    f,
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, TORCH, Direction.UP, 0));
            f.dig(PlayerAction.START_DESTROY_BLOCK, TORCH, Direction.UP);
            assertEquals(before + 2, f.player.compensatedWorld.clientPredictionSequence());
            assertEquals(BlockIds.AIR.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(TORCH));
            swing(f);
            int placed = placed(f);
            // The server refused the dig; its sequence is the highest sent.
            f.player.compensatedWorld.handlePredictionConfirmation(
                    Integer.MAX_VALUE, f.player.lastTransactionReceived.get());
            assertEquals(TORCH_STATE, f.player.compensatedWorld.getBlockStateIdAt(TORCH));
            assertEquals(BlockIds.AIR.defaultState(), placed);
        }
    }

    /** No other slot follows the drop, so the client emptied the slot the server did. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aDropFromTheSentSlotLeavesNothingToPlace(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, false)) {
            place(f);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
        }
    }

    /** From 26.3 MultiPlayerGameMode#dropItem sends the slot first. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3"})
    void aLaterClientHoldsNothing(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
        }
    }

    /** The server answers the use before the swing, and the client has handled the answer: its block is gone again. */
    @Disabled("Not ported: 12fbe031")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSwingAfterTheHandledAnswerLeavesOnlyTheStack(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            f.player.compensatedWorld.handlePredictionConfirmation(
                    Integer.MAX_VALUE - 1, f.player.lastTransactionReceived.get());
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertEquals(11, held(f).getCount());
        }
    }

    /** An answer on its way leaves the client its block until its ping comes back. */
    @Disabled("Not ported: 12fbe031")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theBlockEndsAtThePingOfAnAnswerOnItsWay(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            place(f);
            int ping = f.player.lastTransactionReceived.get() + 1;
            f.player.compensatedWorld.handlePredictionConfirmation(Integer.MAX_VALUE - 1, ping);
            swing(f);
            assertEquals(BlockIds.COBWEB.defaultState(), placed(f));
            f.pongThrough(ping);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertEquals(11, held(f).getCount());
        }
    }

    /** The correction of a use the server does not receive gives the client the server's empty hand. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aUseAHandlerWithholdsPlacesNothing(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            var field = CheckManager.class.getDeclaredField("decodedReceiveListeners");
            field.setAccessible(true);
            var listeners = (List<DecodedPacketReceiveListener>) field.get(f.player.checkManager);
            DecodedPacketReceiveListener withholds = event -> event.setCancelled(true);
            listeners.add(withholds);
            place(f);
            listeners.remove(withholds);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertTrue(held(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldUseDroppedBeforeItsSwingPlacesNothing(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            var hold = f.player.user.getCultConnection().forwardHold();
            hold.gate();
            place(f);
            hold.settle(false);
            swing(f);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
            assertTrue(held(f).isEmpty());
        }
    }

    @Disabled("Not ported: 12fbe031")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHeldUseDroppedAfterItsSwingLosesItsBlock(ClientVersion version) throws Exception {
        try (var f = droppedThenSwitched(version, true)) {
            var hold = f.player.user.getCultConnection().forwardHold();
            hold.gate();
            place(f);
            swing(f);
            assertEquals(BlockIds.COBWEB.defaultState(), placed(f));
            hold.settle(false);
            assertEquals(BlockIds.AIR.defaultState(), placed(f));
        }
    }

    private static JavaTickFixture droppedThenSwitched(ClientVersion version, boolean switched) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.setExperimentalChecks(false);
        SimItemStack webs = item("minecraft:cobweb");
        webs.setCount(12);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET + WEB_SLOT, webs);
        f.selectHotbarSlot(WEB_SLOT);
        f.place(AT, Vec3.ZERO);
        f.tick(AT, true);
        f.dig(PlayerAction.DROP_ALL_ITEMS, new BlockPos(0, 0, 0), Direction.DOWN);
        f.tick(AT, true);
        if (switched) f.selectHotbarSlot(NEXT_SLOT);
        for (int tick = 0; tick < 5; tick++) f.tick(AT, true);
        if (switched) f.selectHotbarSlot(WEB_SLOT);
        assertTrue(held(f).isEmpty());
        return f;
    }

    private static ServerboundUseItemOn useOn(Hand hand) {
        return new ServerboundUseItemOn(hand, CLICKED, Direction.UP, new Vec3d(0.5, 1.0, 0.5), false, false, 0);
    }

    private static void place(JavaTickFixture f) {
        f.useItemOn(CLICKED, Direction.UP);
    }

    private static void clickAndPlace(JavaTickFixture f) throws Exception {
        early(f, ServerboundPackets.USE_ITEM_ON, useOn(Hand.MAIN_HAND));
        place(f);
    }

    private static void finishDig(JavaTickFixture f) throws Exception {
        early(
                f,
                ServerboundPackets.PLAYER_ACTION,
                new ServerboundPlayerAction(PlayerAction.STOP_DESTROY_BLOCK, TORCH, Direction.UP, 0));
        swing(f);
        f.tickEnd();
    }

    private static int placed(JavaTickFixture f) {
        return f.player.compensatedWorld.getBlockStateIdAt(PLACED);
    }

    private static SimItemStack held(JavaTickFixture f) {
        return f.player.getInventory().getHandItem(Hand.MAIN_HAND);
    }

    private static void swing(JavaTickFixture f) throws Exception {
        var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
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
