package ac.cult.cultac.network;

import static ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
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

    /** Minecraft#continueAttack swings once a tick, after the use's own swing. */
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
