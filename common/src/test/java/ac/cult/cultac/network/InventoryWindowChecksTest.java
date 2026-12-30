package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsP;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsWindow;
import ac.cult.cultac.checks.impl.chat.ChatD;
import ac.cult.cultac.checks.impl.chat.ChatE;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsH;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.checks.impl.sprint.SprintH;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundShowDialog;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.ChatVisibility;
import ac.cult.cultac.protocol.value.ClientInformation;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MainHand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.ParticleStatus;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.MenuType;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.grim.grimac.api.event.events.FlagEvent;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class InventoryWindowChecksTest {
    @Test
    void acknowledgedServerOpenReplacesClosedAndPreviousWindowPossibilities() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var state = f.player.openWindow;
            assertFalse(state.mustBeOpen());
            serverOpen(f, 7);
            acknowledge(f, 1);
            assertFalse(state.mustBeOpen());
            assertTrue(state.getPossibilities().stream().anyMatch(w -> w != null && w.id() == 7));
            acknowledge(f, 2);
            assertTrue(state.mustBeOpen());
            serverOpen(f, 8);
            acknowledge(f, 3);
            assertEquals(2, state.getPossibilities().size());
            acknowledge(f, 4);
            assertEquals(8, state.getPossibilities().iterator().next().id());
        }
    }

    @Test
    void clientCloseCannotDiscardAServerWindowItHasNotProcessedYet() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            serverOpen(f, 7);
            acknowledge(f, 2);
            serverOpen(f, 8);
            f.player.openWindow.onClientOpenOrCloseWindow(false);
            assertFalse(f.player.openWindow.mustBeOpen());
            acknowledge(f, 4);
            assertTrue(f.player.openWindow.mustBeOpen());
            assertEquals(
                    8, f.player.openWindow.getPossibilities().iterator().next().id());
            f.player.openWindow.onClientOpenOrCloseWindow(false);
            assertFalse(f.player.openWindow.mustBeOpen());
        }
    }

    @Test
    void serverCloseIsPossibleBeforeItsProofAndCertainAfterward() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            serverOpen(f, 7);
            acknowledge(f, 2);
            var packet = new ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose(7);
            var event = new PacketSendEvent<>(
                    f.user, ConnectionPhase.PLAY, ClientboundPackets.CONTAINER_CLOSE, packet, true);
            f.player.openWindow.onServerWindow(event, 0, null);
            assertEquals(1, event.getWritesBeforeSend().size());
            assertEquals(1, event.getWritesAfterSend().size());
            assertTrue(f.player.openWindow.mustBeOpen());
            acknowledge(f, 3);
            assertFalse(f.player.openWindow.mustBeOpen());
            acknowledge(f, 4);
            assertEquals(1, f.player.openWindow.getPossibilities().size());
            assertTrue(f.player.openWindow.getPossibilities().contains(null));
        }
    }

    @Test
    void closedPlayerInventoryCanOpenThroughAFirstClickButAnotherWindowCannot() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.user.bind(mock(PlatformPlayer.class));
            var state = f.player.openWindow;
            var click = click(0, 36, WindowClickType.PICKUP);
            var event = clickEvent(f, click);
            new PacketPlayerWindow().onContainerClick(event, f.player, click);
            assertTrue(state.mustBeOpen());
            var check = spy(new BadPacketsWindow(f.player));
            doReturn(true).when(check).alert(any(java.util.function.Supplier.class));
            doReturn(true).when(check).shouldModifyPackets();
            check.onContainerClick(event, f.player, click);
            assertFalse(event.isCancelled());
            var wrongClick = click(9, 0, WindowClickType.PICKUP);
            var wrongEvent = clickEvent(f, wrongClick);
            check.onContainerClick(wrongEvent, f.player, wrongClick);
            assertTrue(wrongEvent.isCancelled());
        }
    }

    @Test
    void inventoryInputChecksUseKeysRatherThanMomentum() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var check = spy(new MultiActionsH(f.player));
            doReturn(true).when(check).flag();
            doReturn(true).when(check).shouldModifyPackets();
            f.player.packetStateData.knownInput = KnownInput.DEFAULT;
            check.onPlayerTickEnd(null);
            verify(check, never()).flag();
            f.player.packetStateData.knownInput = new KnownInput(true, false, false, false, false, false, false);
            check.onPlayerTickEnd(null);
            verify(check).flag();
        }
    }

    @Test
    void inventoryMovementChecksSkipTicksWhoseLocalPlayerDoesNotRun() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var inventory = spy(new MultiActionsH(f.player));
            doReturn(true).when(inventory).flag();
            doReturn(true).when(inventory).shouldModifyPackets();
            f.player.setExperimentalChecks(true);
            SprintH sprint = f.player.checkManager.getCheck(SprintH.class);
            sprint.setEnabled(true);
            sprint.reload();
            sprint.violations = 0;
            f.player.packetStateData.knownInput = new KnownInput(true, false, false, false, false, false, true);
            f.player.packetStateData.playerLoadedIntoLevel = false;
            inventory.onPlayerTickEnd(null);
            sprint.onPlayerTickEnd(null);
            verify(inventory, never()).flag();
            assertEquals(0, sprint.violations);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            inventory.onPlayerTickEnd(null);
            sprint.onPlayerTickEnd(null);
            verify(inventory).flag();
            assertEquals(1, sprint.violations);
        }
    }

    @Test
    void aVanillaInventoryDropSwingMustBeFollowedByADropClick() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            var swing = new PacketReceiveEvent<>(
                    f.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, ServerboundSwing.PUNCH);
            check.onDecodedPacketReceive(swing);
            check.onDecodedPacketReceive(clickEvent(f, click(0, 36, WindowClickType.THROW)));
            verify(check, never()).flag();
            check.onDecodedPacketReceive(swing);
            check.onDecodedPacketReceive(clickEvent(f, click(0, 36, WindowClickType.PICKUP)));
            verify(check).flag();
        }
    }

    @ParameterizedTest
    @CsvSource({"2,''", "3,action=swing", "4,action=swing", "5,''"})
    void aSwingNamesItsActionWhereItSharesItsNameWithOtherActions(int nameVersion, String expected) {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            f.player.setExperimentalChecks(true);
            var check = new MultiActionsS(f.player);
            check.reload(StampedConfig.nameVersion(nameVersion));
            var flagged = new ArrayList<String>();
            FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
            FlagEvent.SupplierHandler record = (user, by, verbose, cancelled) -> {
                if (by == check) flagged.add(verbose.get());
                return true;
            };
            flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), record, 0, false);
            try {
                check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(swing(f));
            } finally {
                flags.unsubscribe(record);
            }
            assertEquals(List.of(expected), flagged);
        }
    }

    @Test
    void aSplitSwapWithoutAClientDropPacketStillFlags() throws Exception {
        try (var f = client(ClientVersion.V_26_3)) {
            openScreen(f, 21, "minecraft:enchantment");
            fillMainInventory(f);
            setResult(f, 0);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, enchantmentSwap()));
            verify(check).flag();
        }
    }

    private static InventoryClick enchantmentSwap() {
        return new InventoryClick(
                21, 0, 0, 0, WindowClickType.SWAP,
                Map.of(0, ItemUtil.of(ItemTypes.END_CRYSTAL, 1), 29, ItemUtil.of(ItemTypes.END_CRYSTAL, 63)),
                SimItemStack.EMPTY);
    }

    @ParameterizedTest
    @CsvSource({"5,7,carved_pumpkin", "5,40,carved_pumpkin", "42,4,white_bed"})
    void splitSwapNeedsTheExactPredictionAndMainHand(int target, int button, String item) throws Exception {
        try (var f = client1_21_11()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            fillMainInventory(f);
            var menu = f.player.getInventory().menu;
            int source = button == 40 ? 45 : 36 + button;
            var stack = ItemUtil.modelItems().stack("minecraft:" + item, 4);
            menu.getSlot(source).set(stack);
            menu.getSlot(target).set(ItemUtil.modelItems().stack("minecraft:iron_helmet", 1));
            var claims = Map.of(target, stack.copyWithCount(1), source, stack.copyWithCount(3));
            var click = new InventoryClick(0, 0, target, button, WindowClickType.SWAP, claims, SimItemStack.EMPTY);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            verify(check, never()).flag();

            check.onDecodedPacketReceive(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY,
                    ServerboundPackets.SWING, new ServerboundSwing(Hand.OFF_HAND, SwingKind.PUNCH)));
            check.onDecodedPacketReceive(clickEvent(f, click));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(0, 0, target, button, WindowClickType.SWAP,
                    Map.of(target, stack.copyWithCount(1), source, stack.copyWithCount(2)), SimItemStack.EMPTY)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(0, 0, target, button, WindowClickType.SWAP,
                    claims, SimItemStack.EMPTY, (slot, predicted) -> false)));
            menu.getSlot(target).set(SimItemStack.EMPTY);
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            verify(check, times(4)).flag();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void splitSwapDropsTheDisplacedItemOnlyWhenStorageIsFull(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            openScreen(f, 21, "minecraft:enchantment");
            fillMainInventory(f);
            setResult(f, 0);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            var click = enchantmentSwap();
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            verify(check, never()).flag();

            f.player.canInstabuild = true;
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            f.player.canInstabuild = false;
            storage.setItem(Inventory.SLOT_OFFHAND, result());
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            storage.setItem(Inventory.SLOT_OFFHAND, SimItemStack.EMPTY);
            storage.setItem(Inventory.ITEMS_START, SimItemStack.EMPTY);
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            verify(check, times(3)).flag();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aCraftingResultQuickMoveMayFollowTheSwingOfItsOverflowDrop(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 64)));
            verify(check, never()).flag();
        }
    }

    /** From 26.3 on Player#drop plays the predicted swing without sending it. */
    @Test
    void aSwingBeforeAResultOverflowStillFlagsOn26_3() throws Exception {
        try (var f = client(ClientVersion.V_26_3)) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 64)));
            verify(check).flag();
        }
    }

    @Test
    void aResultTakeThatDropsNothingStillFlags() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.QUICK_MOVE)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.PICKUP, 2, 37, 64)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.SWAP, 2, 37, 64)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 0, 37, 64)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 3, 37, 64)));
            verify(check, times(5)).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 61);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 0, 37, 64)));
            verify(check).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET, SimItemStack.EMPTY);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 1)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 64)));
            verify(check, times(2)).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.of(ItemTypes.FIRE_CHARGE, 10));
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 64)));
            verify(check).flag();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void anInventoryResultQuickMoveMayFollowTheSwingOfItsOverflowDrop(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            assertTrue(f.player.openWindow.mustBeOpen());
            assertEquals(0, f.player.getInventory().openWindowID);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(0, 0, WindowClickType.QUICK_MOVE, 2, 36, 64)));
            verify(check, never()).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(0, 9, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
    }

    @Test
    void aSwingBeforeAResultTakeWithAFreeInventorySlotStillFlags() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.ITEMS_START, SimItemStack.EMPTY);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.QUICK_MOVE)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.PICKUP)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.SWAP)));
            verify(check, times(3)).flag();
        }
        try (var f = client1_21_11()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(0, 0, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 23, "minecraft:stonecutter");
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(23, 1, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
    }

    @Test
    void aSwingBeforeAResultTakeWhoseClaimsFillTheInventoryWithAnotherItemStillFlags() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            setResult(f, 0);
            Map<Integer, SimItemStack> claims = new HashMap<>();
            claims.put(0, SimItemStack.EMPTY);
            for (int slot = 10; slot < 46; slot++) {
                claims.put(slot, ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
            }
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(
                    f, new InventoryClick(21, 0, 0, 0, WindowClickType.QUICK_MOVE, claims, SimItemStack.EMPTY)));
            verify(check).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(
                    f,
                    new InventoryClick(
                            21, 0, 0, 0, WindowClickType.QUICK_MOVE,
                            Map.of(0, SimItemStack.EMPTY, 10, result()), SimItemStack.EMPTY)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.SWAP)));
            verify(check, times(2)).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
    }

    @Test
    void theRecordedCraftingTableOverflowTakeMayFollowItsSwing() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            ItemDefinition sign = modelItem("minecraft:acacia_sign");
            ItemDefinition planks = modelItem("minecraft:acacia_planks");
            ItemDefinition stick = modelItem("minecraft:stick");
            var slots = f.player.getInventory().menu.getSlots();
            slots.get(0).set(ItemUtil.of(sign, 3));
            for (int grid = 1; grid <= 6; grid++) slots.get(grid).set(ItemUtil.of(planks, 5));
            slots.get(8).set(ItemUtil.of(stick, 3));
            slots.get(40).set(ItemUtil.of(sign, 15));
            Map<Integer, SimItemStack> claims = new HashMap<>();
            claims.put(0, ItemUtil.of(sign, 2));
            for (int grid = 1; grid <= 6; grid++) claims.put(grid, ItemUtil.of(planks, 4));
            claims.put(8, ItemUtil.of(stick, 2));
            claims.put(40, ItemUtil.of(sign, 16));
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(
                    f,
                    new InventoryClick(
                            21, 109, 0, 0, WindowClickType.QUICK_MOVE, claims,
                            ItemUtil.of(planks, 2))));
            verify(check, never()).flag();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void honeyCraftDropsOneBottlePerRemainingStack(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, false);
            checkHoney(f, claims, ItemUtil.of(ItemTypes.SUGAR, 3), 1, true);
            claims.put(25, ItemUtil.of(ItemTypes.SUGAR, 64));
            checkHoney(f, claims, SimItemStack.EMPTY, 1, true);

            // One sugar fits, the other two and the glass bottle drop separately.
            f.player.getInventory().menu.getSlot(25).set(ItemUtil.of(ItemTypes.SUGAR, 63));
            claims.put(0, ItemUtil.of(ItemTypes.SUGAR, 2));
            checkHoney(f, claims, SimItemStack.EMPTY, 2, true);
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void hotbarCraftFillsLastSpaceBeforeBottleReturn(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, false);
            var slots = f.player.getInventory().menu.getSlots();
            var dirt = modelItem("minecraft:dirt");
            for (int i = 9; i < 45; i++) slots.get(i).set(ItemUtil.of(dirt, 64));
            slots.get(1).set(ItemUtil.of(ItemTypes.HONEY_BOTTLE, 8));
            slots.get(36).set(ItemUtil.of(ItemTypes.HONEY_BOTTLE, 8));
            slots.get(40).set(SimItemStack.EMPTY);
            claims.put(1, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 7));
            claims.put(40, ItemUtil.of(ItemTypes.SUGAR, 3));
            checkCraftSwap(f, claims, 4, 1, true);
            checkCraftSwap(f, claims, 4, 2, false);
            checkCraftSwap(f, claims, 3, 1, false);
            checkCraftSwap(f, claims, 40, 1, false);
            claims.put(40, ItemUtil.of(ItemTypes.SUGAR, 2));
            checkCraftSwap(f, claims, 4, 1, false);
            claims.put(40, ItemUtil.of(ItemTypes.SUGAR, 3));
            slots.get(40).set(ItemUtil.of(ItemTypes.SUGAR, 1));
            checkCraftSwap(f, claims, 4, 1, false);
            slots.get(40).set(SimItemStack.EMPTY);
            slots.get(25).set(SimItemStack.EMPTY);
            checkCraftSwap(f, claims, 4, 1, false);
            slots.get(25).set(ItemUtil.of(ItemTypes.GLASS_BOTTLE, 63));
            claims.put(25, ItemUtil.of(ItemTypes.GLASS_BOTTLE, 64));
            checkCraftSwap(f, claims, 4, 1, false);
        }
    }

    private static void checkCraftSwap(RecordReceiveFixture f, Map<Integer, SimItemStack> claims,
            int button, int swings, boolean valid) {
        var check = spy(new MultiActionsS(f.player));
        doReturn(true).when(check).flag();
        for (int i = 0; i < swings; i++) check.onDecodedPacketReceive(swing(f));
        check.onDecodedPacketReceive(clickEvent(f,
                new InventoryClick(f.player.getInventory().openWindowID, 0, 0, button,
                        WindowClickType.SWAP, claims, SimItemStack.EMPTY)));
        verify(check, valid ? never() : atLeastOnce()).flag();
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void honeyBlockDropsFourBottles(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, true);
            checkHoney(f, claims, ItemUtil.of(ItemTypes.HONEY_BLOCK, 1), 4, true);
            claims.put(25, ItemUtil.of(ItemTypes.HONEY_BLOCK, 64));
            checkHoney(f, claims, SimItemStack.EMPTY, 4, true);
            checkHoney(f, claims, SimItemStack.EMPTY, 3, false);
            checkHoney(f, claims, SimItemStack.EMPTY, 5, false);
        }
    }

    @Test
    void craftingTableReturnsSingleBottleInGridAndMergesGlassBeforeDropping() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            var slots = f.player.getInventory().menu.getSlots();
            slots.get(0).set(ItemUtil.of(ItemTypes.HONEY_BLOCK, 1));
            slots.get(5).set(ItemUtil.of(ItemTypes.HONEY_BOTTLE, 1));
            slots.get(25).set(ItemUtil.of(ItemTypes.GLASS_BOTTLE, 63));
            var claims = new HashMap<Integer, SimItemStack>();
            claims.put(0, SimItemStack.EMPTY);
            claims.put(5, ItemUtil.of(ItemTypes.GLASS_BOTTLE, 1));
            claims.put(25, ItemUtil.of(ItemTypes.GLASS_BOTTLE, 64));
            for (int i : new int[] {6, 8, 9}) {
                slots.get(i).set(ItemUtil.of(ItemTypes.HONEY_BOTTLE, 3));
                claims.put(i, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 2));
            }
            var cursor = ItemUtil.of(ItemTypes.HONEY_BLOCK, 1);
            checkHoney(f, claims, cursor, 2, true);
            checkThrow(f, claims, 0, 3, true);
            checkThrow(f, claims, 0, 2, false);
            checkThrow(f, claims, 0, 4, false);
            checkHoney(f, claims, cursor, 3, false);
            slots.get(45).set(SimItemStack.EMPTY);
            claims.put(45, cursor);
            checkCraftSwap(f, claims, 8, 2, true);
            checkCraftSwap(f, claims, 8, 1, false);
            claims.remove(45);
            slots.get(45).set(ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
            slots.get(1).set(slots.get(9).getItem());
            slots.get(9).set(SimItemStack.EMPTY);
            claims.put(1, claims.remove(9));
            checkHoney(f, claims, cursor, 2, false);
        }
    }

    @Test
    void honeyDropRequiresExactSwingsAndChanges() throws Exception {
        try (var f = client1_21_11()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, false);
            var slots = f.player.getInventory().menu.getSlots();
            checkHoney(f, claims, ItemUtil.of(ItemTypes.SUGAR, 2), 1, false);
            claims.put(25, ItemUtil.of(ItemTypes.SUGAR, 64));
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.SWING,
                    new ServerboundSwing(Hand.OFF_HAND, SwingKind.SWING)));
            check.onDecodedPacketReceive(clickEvent(f,
                    new InventoryClick(0, 0, 0, 0, WindowClickType.QUICK_MOVE, claims, SimItemStack.EMPTY)));
            verify(check).flag();

            slots.get(9).set(SimItemStack.EMPTY);
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
            slots.get(9).set(ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
            slots.get(45).set(ItemUtil.of(ItemTypes.GLASS_BOTTLE, 63));
            claims.put(45, ItemUtil.of(ItemTypes.GLASS_BOTTLE, 64));
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
            slots.get(45).set(SimItemStack.EMPTY);
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
            claims.remove(45);
            claims.put(25, ItemUtil.of(ItemTypes.SUGAR, 63));
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
            claims.put(25, ItemUtil.of(ItemTypes.SUGAR, 64));
            claims.put(1, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 1));
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
            claims.put(1, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 2));
            slots.get(2).set(result());
            checkHoney(f, claims, SimItemStack.EMPTY, 1, false);
        }
    }

    @Test
    void creativeSugarThatFitsOnlyPartlySwingsOnce() throws Exception {
        try (var f = client1_21_11()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            f.player.canInstabuild = true;
            var claims = honeyRecipe(f, false);
            f.player.getInventory().menu.getSlots().get(25).set(ItemUtil.of(ItemTypes.SUGAR, 63));
            claims.put(0, ItemUtil.of(ItemTypes.SUGAR, 2));
            claims.put(25, ItemUtil.of(ItemTypes.SUGAR, 64));
            checkHoney(f, claims, SimItemStack.EMPTY, 1, true);
            checkHoney(f, claims, SimItemStack.EMPTY, 2, false);
        }
    }

    @Test
    void honeyCraftNoLongerSendsSwingsOn26_3() throws Exception {
        try (var f = client(ClientVersion.V_26_3)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, true);
            checkThrow(f, claims, 0, 5, false);
            claims.put(25, ItemUtil.of(ItemTypes.HONEY_BLOCK, 64));
            checkHoney(f, claims, SimItemStack.EMPTY, 4, false);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void throwingSugarDropsBottleBeforeWholeResult(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, false);
            checkThrow(f, claims, 0, 2, true);
            checkThrow(f, claims, 1, 2, true);
            checkThrow(f, claims, 0, 1, false);
            checkThrow(f, claims, 0, 3, false);
            checkThrow(f, claims, 2, 2, false);
            claims.put(0, ItemUtil.of(ItemTypes.SUGAR, 2));
            checkThrow(f, claims, 0, 2, false);
            claims.put(0, SimItemStack.EMPTY);
            f.player.canInstabuild = true;
            checkThrow(f, claims, 0, 1, true);
            checkThrow(f, claims, 0, 2, false);
            f.player.canInstabuild = false;
            var slots = f.player.getInventory().menu.getSlots();
            slots.get(25).set(SimItemStack.EMPTY);
            checkThrow(f, claims, 0, 2, false);
            claims.put(25, ItemUtil.of(ItemTypes.GLASS_BOTTLE, 1));
            checkThrow(f, claims, 0, 1, true);
            slots.get(25).set(ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
            claims.remove(25);
            var cane = modelItem("minecraft:sugar_cane");
            slots.get(0).set(ItemUtil.of(ItemTypes.SUGAR, 1));
            slots.get(1).set(ItemUtil.of(cane, 3));
            claims.put(1, ItemUtil.of(cane, 2));
            checkThrow(f, claims, 0, 1, true);
            checkThrow(f, claims, 0, 2, false);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void throwingHoneyBlockDropsAtMostFiveStacks(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, true);
            checkThrow(f, claims, 0, 5, true);
            checkThrow(f, claims, 1, 5, true);
            checkThrow(f, claims, 0, 4, false);
            checkThrow(f, claims, 0, 6, false);
            claims.put(4, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 1));
            checkThrow(f, claims, 0, 5, false);
            claims.put(4, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 2));
            // An extra group of four must still flag even if the suffix matches a legal throw.
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            for (int i = 0; i < 9; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(0, 0, 0, 0,
                    WindowClickType.THROW, claims, SimItemStack.EMPTY)));
            verify(check, times(8)).flag();
            f.player.canInstabuild = true;
            checkThrow(f, claims, 0, 5, false);
            checkThrow(f, claims, 0, 1, true);
        }
    }

    private static void checkThrow(RecordReceiveFixture f, Map<Integer, SimItemStack> claims,
            int button, int swings, boolean valid) {
        var check = spy(new MultiActionsS(f.player));
        doReturn(true).when(check).flag();
        for (int i = 0; i < swings; i++) check.onDecodedPacketReceive(swing(f));
        check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(f.player.getInventory().openWindowID,
                0, 0, button, WindowClickType.THROW, claims, SimItemStack.EMPTY)));
        verify(check, valid ? never() : atLeastOnce()).flag();
    }

    private static Map<Integer, SimItemStack> honeyRecipe(RecordReceiveFixture f, boolean block) {
        fillMainInventory(f);
        var slots = f.player.getInventory().menu.getSlots();
        var output = block ? ItemTypes.HONEY_BLOCK : ItemTypes.SUGAR;
        int amount = block ? 1 : 3;
        slots.get(0).set(ItemUtil.of(output, amount));
        slots.get(25).set(ItemUtil.of(output, 64 - amount));
        Map<Integer, SimItemStack> claims = new HashMap<>();
        claims.put(0, SimItemStack.EMPTY);
        for (int i = 1; i <= (block ? 4 : 1); i++) {
            slots.get(i).set(ItemUtil.of(ItemTypes.HONEY_BOTTLE, 3));
            claims.put(i, ItemUtil.of(ItemTypes.HONEY_BOTTLE, 2));
        }
        return claims;
    }

    private static void checkHoney(RecordReceiveFixture f, Map<Integer, SimItemStack> claims,
            SimItemStack cursor, int swings, boolean valid) {
        var check = spy(new MultiActionsS(f.player));
        doReturn(true).when(check).flag();
        for (int i = 0; i < swings; i++) check.onDecodedPacketReceive(swing(f));
        var type = cursor.isEmpty() ? WindowClickType.QUICK_MOVE : WindowClickType.PICKUP;
        check.onDecodedPacketReceive(clickEvent(f,
                new InventoryClick(f.player.getInventory().openWindowID, 0, 0, 0, type, claims, cursor)));
        verify(check, valid ? never() : atLeastOnce()).flag();
    }

    private static ItemDefinition modelItem(String key) {
        return DataTables.defaults()
                .items()
                .get(ModelRegistryData.load(ProtocolVersion.MODEL).registry("minecraft:item").id(key));
    }

    private static SimItemStack result() {
        return ItemUtil.of(ItemTypes.FIRE_CHARGE, 3);
    }

    private static void setResult(RecordReceiveFixture f, int slot) {
        f.player.getInventory().menu.getSlots().get(slot).set(result());
    }

    private static void setHotbarResult(RecordReceiveFixture f, int count) {
        f.player.getInventory().inventory.getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.of(ItemTypes.FIRE_CHARGE, count));
    }

    private static InventoryClick resultClick(
            int window, int resultSlot, WindowClickType type, int resultLeft, int hotbarSlot, int hotbarCount) {
        Map<Integer, SimItemStack> claims = new HashMap<>();
        claims.put(
                resultSlot,
                resultLeft == 0
                        ? SimItemStack.EMPTY
                        : ItemUtil.of(ItemTypes.FIRE_CHARGE, resultLeft));
        claims.put(hotbarSlot, ItemUtil.of(ItemTypes.FIRE_CHARGE, hotbarCount));
        return new InventoryClick(window, 0, resultSlot, 0, type, claims, SimItemStack.EMPTY);
    }

    private static void fillMainInventory(RecordReceiveFixture f) {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        for (int slot = Inventory.ITEMS_START; slot < Inventory.ITEMS_END; slot++) {
            storage.setItem(slot, ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
        }
    }

    @Test
    void aSwingBeforeAClickNoResultTakeCanDropStillFlags() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            setHotbarResult(f, 63);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 1, WindowClickType.QUICK_MOVE)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(22, 0, WindowClickType.QUICK_MOVE)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.PICKUP_ALL)));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(21, 0, WindowClickType.QUICK_MOVE, 2, 37, 64)));
            verify(check, times(4)).flag();
        }
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            openScreen(f, 21, "minecraft:crafting");
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(21, 0, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 22, "minecraft:generic_9x3");
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click(22, 0, WindowClickType.QUICK_MOVE)));
            verify(check).flag();
        }
        try (var f = client1_21_11()) {
            openScreen(f, 23, "minecraft:stonecutter");
            fillMainInventory(f);
            setResult(f, 1);
            setHotbarResult(f, 63);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(23, 1, WindowClickType.QUICK_MOVE, 2, 29, 64)));
            verify(check, never()).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, resultClick(23, 1, WindowClickType.PICKUP, 2, 29, 64)));
            verify(check).flag();
        }
    }

    private static RecordReceiveFixture client1_21_11() throws Exception {
        return client(ClientVersion.V_1_21_11);
    }

    private static RecordReceiveFixture client(ClientVersion clientVersion) throws Exception {
        var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11);
        Field version = CultPlayer.class.getDeclaredField("resolvedClientVersion");
        version.setAccessible(true);
        version.set(f.player, clientVersion);
        return f;
    }

    private static PacketReceiveEvent<ServerboundSwing> swing(RecordReceiveFixture f) {
        return new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, ServerboundSwing.PUNCH);
    }

    private static void openScreen(RecordReceiveFixture f, int id, String menuType) {
        if (f.user.getPlayer() == null) f.user.bind(mock(PlatformPlayer.class));
        var packet = new ClientboundOpenScreen(id, menuType);
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
        f.player.openWindow.onServerWindow(event, id, MenuType.fromRegistryKey(menuType));
        f.player.getInventory().onOpenScreen(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        for (int transaction = 1; transaction <= f.player.lastTransactionSent.get(); transaction++) {
            acknowledge(f, transaction);
        }
        assertTrue(f.player.openWindow.mustBeOpen());
        assertEquals(id, f.player.getInventory().openWindowID);
    }

    @Test
    void rateLimitedClickStillCarriesValidatedClientPrediction() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var inventory = f.player.getInventory();
            var stone = ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item("minecraft:stone");
            inventory.inventory.getInventoryStorage().setItem(36, stone.copy());
            int[] slots = {36, 37, 37, 38};
            PacketReceiveEvent<InventoryClick> last = null;
            for (int i = 0; i < slots.length; i++) {
                boolean pickup = (i & 1) == 0;
                var packet = new InventoryClick(
                        0,
                        0,
                        slots[i],
                        0,
                        WindowClickType.PICKUP,
                        Map.of(slots[i], pickup ? SimItemStack.EMPTY : stone.copy()),
                        pickup ? stone.copy() : SimItemStack.EMPTY);
                last = clickEvent(f, packet);
                inventory.onContainerClick(last, f.player, packet);
                assertEquals(i == 3, last.isCancelled());
            }
            assertEquals(
                    "minecraft:stone",
                    inventory.inventory.getInventoryStorage().getItem(38).itemKey());
            assertTrue(inventory.menu.getCarried().isEmpty());
        }
    }

    @Test
    void cancelledWireClicksResendTheServerViewAndKeepPredictionUntilTheCorrectionProof() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            // No server authority: the correction is built only from packets the server sent.
            var platform = mock(PlatformPlayer.class);
            f.user.bind(platform);
            f.player.platformPlayer = platform;
            var inventory = f.player.getInventory();
            var stone = ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item("minecraft:stone");
            var authoritative = new ArrayList<SimItemStack>();
            for (int i = 0; i < inventory.menu.getSlots().size(); i++) authoritative.add(SimItemStack.EMPTY);
            authoritative.set(36, stone.copy());
            sendContent(f, new InventoryPackets.Content(0, 42, authoritative, SimItemStack.EMPTY));
            acknowledge(f, f.player.lastTransactionSent.get());
            assertEquals(
                    "minecraft:stone",
                    inventory.inventory.getInventoryStorage().getItem(36).itemKey());
            assertEquals(42, inventory.stateID);

            var type = clickEvent(f, click(0, 36, WindowClickType.PICKUP)).getPacketType();
            f.registrar.register(routes ->
                    routes.receive(type, PacketListenerPriority.NORMAL, (event, player, packet) -> {
                        inventory.onContainerClick(event, player, packet);
                        if (event.isCancelled()) inventory.resyncCancelledClick(packet);
                        else inventory.onClickForwarded(packet);
                    }));
            int[] slots = {36, 37, 37, 38, 38, 39};
            for (int i = 0; i < slots.length; i++) {
                boolean pickup = (i & 1) == 0;
                var frame = f.id(type, "container_click");
                Wire.writeVarInt(frame, 0);
                Wire.writeVarInt(frame, 42);
                frame.writeShort(slots[i]).writeByte(0);
                Wire.writeVarInt(frame, WindowClickType.PICKUP.ordinal());
                Wire.writeVarInt(frame, 1);
                frame.writeShort(slots[i]);
                writeClickItem(frame, pickup ? SimItemStack.EMPTY : stone);
                writeClickItem(frame, pickup ? stone : SimItemStack.EMPTY);
                if (i < 3) f.forward(frame);
                else {
                    assertFalse(f.channel.writeInbound(frame));
                    assertNull(f.channel.readInbound());
                    assertEquals(0, frame.refCnt());
                }
            }
            // The client applied the cancelled clicks locally; keep that prediction until the proof.
            assertEquals(
                    "minecraft:stone",
                    inventory.inventory.getInventoryStorage().getItem(39).itemKey());
            assertTrue(inventory.menu.getCarried().isEmpty());

            // The server accepted only the first three clicks: the stone is on its cursor.
            acknowledge(f, f.player.lastTransactionSent.get());
            for (int slot = 36; slot <= 39; slot++)
                assertTrue(
                        inventory.inventory.getInventoryStorage().getItem(slot).isEmpty(), "slot " + slot);
            assertEquals("minecraft:stone", inventory.menu.getCarried().itemKey());
            assertEquals(42, inventory.stateID);
        }
    }

    @Test
    void aCancelledClickNeverResendsSlotsTheServerHasNotDescribed() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.user.bind(mock(PlatformPlayer.class));
            var inventory = f.player.getInventory();
            var stone = ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item("minecraft:stone");
            inventory.inventory.getInventoryStorage().setItem(36, stone.copy());
            int sent = f.player.lastTransactionSent.get();
            inventory.resyncCancelledClick(new InventoryClick(
                    0, 0, 36, 0, WindowClickType.PICKUP, Map.of(36, SimItemStack.EMPTY), stone.copy()));
            assertEquals(sent, f.player.lastTransactionSent.get());
            assertEquals(
                    "minecraft:stone",
                    inventory.inventory.getInventoryStorage().getItem(36).itemKey());
        }
    }

    @Test
    void aRejectedLocalPredictionIsCorrectedFromTheSettledServerView() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.user.bind(mock(PlatformPlayer.class));
            var inventory = f.player.getInventory();
            var stone = ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item("minecraft:stone");
            var authoritative = new ArrayList<SimItemStack>();
            for (int i = 0; i < inventory.menu.getSlots().size(); i++) authoritative.add(SimItemStack.EMPTY);
            var two = stone.copy();
            two.setCount(2);
            authoritative.set(36, two);
            sendContent(f, new InventoryPackets.Content(0, 7, authoritative, SimItemStack.EMPTY));
            acknowledge(f, f.player.lastTransactionSent.get());

            // A local placement consumed one; the server rejected it and never echoes its unchanged slot.
            var one = stone.copy();
            one.setCount(1);
            var storage = (ac.cult.cultac.utils.lists.CorrectingPlayerInventoryStorage)
                    inventory.inventory.getInventoryStorage();
            storage.setItem(36, one);
            var ticks = ac.cult.cultac.CultAPI.INSTANCE.getTickManager();
            int start = ticks.currentTick;
            try {
                storage.tickServerView();
                assertEquals(1, storage.getItem(36).getCount());
                ticks.currentTick = start + 5;
                storage.tickServerView();
                assertEquals(1, storage.getItem(36).getCount());
                acknowledge(f, f.player.lastTransactionSent.get());
                assertEquals(2, storage.getItem(36).getCount());
            } finally {
                ticks.currentTick = start;
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = PlayerAction.class,
            names = {"DROP_ITEM", "DROP_ALL_ITEMS"})
    void aHotbarDropIsNeverResentFromTheServerView(PlayerAction action) throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.user.bind(mock(PlatformPlayer.class));
            var inventory = f.player.getInventory();
            var stone = ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item("minecraft:stone");
            var authoritative = new ArrayList<SimItemStack>();
            for (int i = 0; i < inventory.menu.getSlots().size(); i++) authoritative.add(SimItemStack.EMPTY);
            var two = stone.copy();
            two.setCount(2);
            authoritative.set(36, two);
            sendContent(f, new InventoryPackets.Content(0, 7, authoritative, SimItemStack.EMPTY));
            acknowledge(f, f.player.lastTransactionSent.get());

            // ServerPlayer#drop(boolean) records the slot it emptied with setRemoteSlot and sends nothing.
            var drop = new ServerboundPlayerAction(action, new BlockPos(0, 0, 0), Direction.DOWN, 0);
            inventory.onPlayerAction(
                    new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, drop),
                    f.player,
                    drop);
            int remaining = action == PlayerAction.DROP_ALL_ITEMS ? 0 : 1;
            var storage = (ac.cult.cultac.utils.lists.CorrectingPlayerInventoryStorage)
                    inventory.inventory.getInventoryStorage();
            var ticks = ac.cult.cultac.CultAPI.INSTANCE.getTickManager();
            int start = ticks.currentTick;
            int sent = f.player.lastTransactionSent.get();
            try {
                ticks.currentTick = start + 5;
                storage.tickServerView();
                assertEquals(sent, f.player.lastTransactionSent.get());
                assertEquals(remaining, storage.getItem(36).getCount());
                assertEquals(remaining, inventory.serverViewSlot(36).getCount());
            } finally {
                ticks.currentTick = start;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void sendContent(RecordReceiveFixture f, InventoryPackets.Content content) {
        var contentType = (PacketType<InventoryPackets.Content>)
                f.registrar.scanner().runtime().typeForRecord(InventoryPackets.Content.class);
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, contentType, content, false);
        f.player.getInventory().onContainerSetContent(event, f.player, content);
    }

    private static void writeClickItem(ByteBuf output, SimItemStack item) {
        output.writeBoolean(!item.isEmpty());
        if (item.isEmpty()) return;
        Wire.writeVarInt(
                output,
                ac.cult.cultac.network.codec.ModelRegistryNamesState.defaults().id("minecraft:item", item.itemKey()));
        Wire.writeVarInt(output, item.count());
        Wire.writeVarInt(output, 0); // Added component hashes.
        Wire.writeVarInt(output, 0); // Removed components.
    }

    private static void serverOpen(RecordReceiveFixture f, int id) {
        serverOpen(f, id, "minecraft:generic_9x1", MenuType.GENERIC_9x1);
    }

    private static void serverOpen(RecordReceiveFixture f, int id, String menuType, MenuType type) {
        if (f.user.getPlayer() == null) f.user.bind(mock(PlatformPlayer.class));
        var packet = new ClientboundOpenScreen(id, menuType);
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
        f.player.openWindow.onServerWindow(event, id, type);
    }

    @Test
    void aDialogOpenedFromALecternBookRunsItsCommandWithTheLecternStillOpen() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            serverOpen(f, 1, "minecraft:lectern", MenuType.LECTERN);
            acknowledge(f, 2);
            assertTrue(f.player.openWindow.mustBeOpen());
            f.player.setFlagArbiter((flagged, verbose, violations, outcome) -> true);
            var check = spy(new ChatE(f.player));
            doReturn(true).when(check).shouldModifyPackets();
            var command = new ServerboundChatCommand("list");
            var commandEvent =
                    new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command);
            check.onCommand(commandEvent, f.player, command);
            assertFalse(commandEvent.isCancelled());
            var chat = new ServerboundChat("list");
            var chatEvent = new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT, chat);
            check.onChat(chatEvent, f.player, chat);
            assertTrue(chatEvent.isCancelled());

            serverOpen(f, 2);
            acknowledge(f, 4);
            var chestCommandEvent =
                    new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command);
            check.onCommand(chestCommandEvent, f.player, command);
            assertTrue(chestCommandEvent.isCancelled());
        }
    }

    @Test
    void aServerDialogOverAnOpenChestRunsItsCommandUntilTheChestScreenIsBackOnTop() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            serverOpen(f, 1);
            acknowledge(f, 2);
            f.player.setFlagArbiter((flagged, verbose, violations, outcome) -> true);
            var check = spy(new ChatE(f.player));
            doReturn(true).when(check).shouldModifyPackets();
            assertTrue(sendCommand(f, check));

            showDialog(f);
            assertFalse(sendCommand(f, check));
            // The client sent this click before it handled the dialog.
            clickChest(f);
            assertFalse(sendCommand(f, check));

            assertEquals(
                    3, f.player.createTrackedTransactionPacketForDeferredSend().transaction());
            acknowledge(f, 3);
            clickChest(f);
            assertTrue(sendCommand(f, check));

            showDialog(f);
            assertFalse(sendCommand(f, check));
            assertEquals(1, clearDialog(f).getWritesAfterSend().size());
            acknowledge(f, 4);
            assertTrue(sendCommand(f, check));
        }
    }

    @Test
    void aDialogCoversAContainerScreenOnlyWhenOneMayBeShown() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            f.user.bind(mock(PlatformPlayer.class));
            var idle = showDialog(f);
            var idleClear = clearDialog(f);
            assertTrue(idle.getWritesBeforeSend().isEmpty());
            assertTrue(idle.getWritesAfterSend().isEmpty());
            assertTrue(idle.getTasksAfterSend().isEmpty());
            assertTrue(idleClear.getWritesAfterSend().isEmpty());
            assertFalse(f.player.openWindow.mayShowServerDialog());

            serverOpen(f, 1);
            showDialog(f);
            acknowledge(f, 2);
            assertTrue(f.player.openWindow.mustBeOpen());
            f.player.setFlagArbiter((flagged, verbose, violations, outcome) -> true);
            var check = spy(new ChatE(f.player));
            doReturn(true).when(check).shouldModifyPackets();
            assertFalse(sendCommand(f, check));
        }
    }

    private static PacketSendEvent<ClientboundShowDialog> showDialog(RecordReceiveFixture f) {
        var packet = ClientboundShowDialog.inline(new byte[] {10, 0});
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, ClientboundPackets.SHOW_DIALOG, packet, false);
        new PacketPlayerWindow().onShowDialog(event, f.player, packet);
        return event;
    }

    private static PacketSendEvent<Opaque> clearDialog(RecordReceiveFixture f) {
        var packet = ClientboundPackets.CLEAR_DIALOG.opaqueValue();
        var event = new PacketSendEvent<>(f.user, ConnectionPhase.PLAY, ClientboundPackets.CLEAR_DIALOG, packet, false);
        new PacketPlayerWindow().onClearDialog(event, f.player, packet);
        return event;
    }

    private static void clickChest(RecordReceiveFixture f) {
        var click = click(1, 0, WindowClickType.PICKUP);
        new PacketPlayerWindow().onContainerClick(clickEvent(f, click), f.player, click);
    }

    @Test
    void aCommandTheConfiguredRegexMatchesPassesAnOpenChestOrHiddenChatWhileAnotherIsCancelled() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            serverOpen(f, 1);
            acknowledge(f, 2);
            f.player.setFlagArbiter((flagged, verbose, violations, outcome) -> true);
            var check = spy(new ChatE(f.player));
            doReturn(true).when(check).shouldModifyPackets();
            check.reload(StampedConfig.of(Map.of("ChatE.exempt-regex", "/pl")));
            assertFalse(sendCommand(f, check, "pl"));
            assertTrue(sendCommand(f, check, "pl 2"));
            assertTrue(sendCommand(f, check));

            var hidden = spy(new ChatD(f.player));
            doReturn(true).when(hidden).shouldModifyPackets();
            hidden.reload(StampedConfig.of(Map.of("ChatD.exempt-regex", "/pl")));
            hidden.observe(new ClientInformation(
                    "en_us", 2, ChatVisibility.HIDDEN, true, 0, MainHand.RIGHT, false, false, ParticleStatus.ALL));
            assertFalse(sendCommand(f, hidden, "pl"));
            assertTrue(sendCommand(f, hidden, "pl 2"));
        }
    }

    /** Whether ChatE cancels a command over the open window. */
    private static boolean sendCommand(RecordReceiveFixture f, ChatE check) {
        return sendCommand(f, check, "shop buy");
    }

    private static boolean sendCommand(RecordReceiveFixture f, ChatE check, String text) {
        var command = new ServerboundChatCommand(text);
        var event = new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command);
        check.onCommand(event, f.player, command);
        return event.isCancelled();
    }

    private static boolean sendCommand(RecordReceiveFixture f, ChatD check, String text) {
        var command = new ServerboundChatCommand(text);
        var event = new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command);
        check.onChatCommand(event, f.player, command);
        return event.isCancelled();
    }

    @Test
    void aCarriedItemReleasedWithAGlfwMouseButtonIsAValidClick() throws Exception {
        assertCarriedClickFlags(ProtocolVersion.V26_1, 3, false);
        assertCarriedClickFlags(ProtocolVersion.V26_1, 4, false);
        assertCarriedClickFlags(ProtocolVersion.V26_1, 7, false);
        assertCarriedClickFlags(ProtocolVersion.V26_1, 8, true);
    }

    @Test
    void aCarriedItemReleasedWithAnSdlMouseButtonIsAValidClick() throws Exception {
        assertCarriedClickFlags(ProtocolVersion.V26_3, 4, false);
        assertCarriedClickFlags(ProtocolVersion.V26_3, 5, false);
        assertCarriedClickFlags(ProtocolVersion.V26_3, -1, false);
        assertCarriedClickFlags(ProtocolVersion.V26_3, 127, false);
        assertCarriedClickFlags(ProtocolVersion.V26_3, -128, false);
        assertCarriedClickFlags(ProtocolVersion.V26_3, 3, true);
    }

    private static void assertCarriedClickFlags(ProtocolVersion version, int button, boolean flags) throws Exception {
        VerboseCodecs.ensureRegistered();
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(version)) {
            when(f.connection.platform().getClientProtocol()).thenReturn(version);
            f.player.setExperimentalChecks(true);
            var check = spy(new BadPacketsP(f.player));
            doReturn(true).when(check).alert(any(Supplier.class));
            doReturn(true).when(check).shouldModifyPackets();
            var click = new InventoryClick(0, 0, 36, button, WindowClickType.PICKUP, Map.of(), SimItemStack.EMPTY);
            var event = clickEvent(f, click);
            check.onContainerClick(event, f.player, click);
            assertEquals(flags, event.isCancelled(), version + " button " + button);
        }
    }

    private static void acknowledge(RecordReceiveFixture f, int transaction) {
        f.player.lastTransactionReceived.set(transaction);
        f.player.latencyUtils.handleNettySyncTransaction(transaction);
    }

    private static InventoryClick click(int window, int slot, WindowClickType type) {
        return new InventoryClick(window, 0, slot, 0, type, Map.of(), SimItemStack.EMPTY);
    }

    @SuppressWarnings("unchecked")
    private static PacketReceiveEvent<InventoryClick> clickEvent(RecordReceiveFixture f, InventoryClick click) {
        PacketType<InventoryClick> type =
                (PacketType<InventoryClick>) f.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
        return new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, type, click);
    }
}
