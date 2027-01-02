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
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.RegistryTags;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerCombatKill;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundShowDialog;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.ChatVisibility;
import ac.cult.cultac.protocol.value.ClientInformation;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MainHand;
import ac.cult.cultac.protocol.value.ParticleStatus;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.MenuType;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import io.netty.buffer.ByteBuf;
import com.google.gson.JsonParser;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class InventoryWindowChecksTest {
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

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_2", "V_1_21_9", "V_26_4_1"})
    void onlyAnAcknowledgedSignEditorCanReplaceTheContainer(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            openScreen(f, 21, "minecraft:generic_9x1");
            var screen = f.player.openWindow;
            var packet = ClientboundPackets.OPEN_SIGN_EDITOR.opaqueValue();
            var event = new PacketSendEvent<>(
                    f.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SIGN_EDITOR, packet, false);
            var listener = new PacketPlayerWindow();
            listener.onOpenSignEditor(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            screen.onClientSignUpdate();
            assertTrue(screen.mustBeOpen());
            acknowledge(f, f.player.lastTransactionSent.get());
            assertTrue(screen.mustBeOpen());
            screen.onClientSignUpdate();
            assertFalse(screen.mustBeOpen());
            screen.onClientOpenOrCloseWindow(true);
            screen.onClientSignUpdate();
            assertTrue(screen.mustBeOpen());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_2", "V_1_21_11", "V_26_4_1"})
    void respawnFromATitleConfirmationCanLeaveThePlayerWithoutAContainer(ClientVersion version) throws Exception {
        try (var f = client(version, ProtocolVersion.MODEL)) {
            openScreen(f, 21, "minecraft:generic_9x1");
            f.registrar.register(routes ->
                    routes.registerReceiveListener(PacketListenerPriority.LOW, new PacketPlayerWindow()));
            var screen = f.player.openWindow;
            combatKill(f, f.player.entityID + 1);
            requestRespawn(f);
            assertTrue(screen.mustBeOpen());
            f.player.packetStateData.showsDeathScreen = false;
            combatKill(f, f.player.entityID);
            requestRespawn(f);
            assertTrue(screen.mustBeOpen());
            f.player.packetStateData.showsDeathScreen = true;
            sendCombatKill(f, f.player.entityID);
            requestRespawn(f);
            assertTrue(screen.mustBeOpen());
            acknowledge(f, f.player.lastTransactionSent.get());
            f.forward(f.id(ServerboundPackets.CLIENT_COMMAND, "client_command").writeByte(1));
            assertTrue(screen.mustBeOpen());
            requestRespawn(f);
            assertFalse(screen.mustBeOpen());
            screen.onClientOpenOrCloseWindow(true);
            requestRespawn(f);
            assertTrue(screen.mustBeOpen());
        }
    }

    private static void combatKill(RecordReceiveFixture f, int id) {
        sendCombatKill(f, id);
        acknowledge(f, f.player.lastTransactionSent.get());
    }

    private static void sendCombatKill(RecordReceiveFixture f, int id) {
        var packet = new ClientboundPlayerCombatKill(id);
        var event = new PacketSendEvent<>(
                f.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_COMBAT_KILL, packet, false);
        new PacketPlayerRespawn().onPlayerCombatKill(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void requestRespawn(RecordReceiveFixture f) {
        f.forward(f.id(ServerboundPackets.CLIENT_COMMAND, "client_command").writeByte(0));
    }

    private static InventoryClick enchantmentSwap() {
        return new InventoryClick(
                21, 0, 0, 0, WindowClickType.SWAP,
                Map.of(0, ItemUtil.of(ItemTypes.END_CRYSTAL, 1), 29, ItemUtil.of(ItemTypes.END_CRYSTAL, 63)),
                SimItemStack.EMPTY);
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_2,enchantment,0,29,lapis_lazuli,iron_pickaxe",
        "V_1_21_9,enchantment,0,29,lapis_lazuli,iron_pickaxe",
        "V_1_21_11,furnace,1,30,bucket,coal",
        "V_26_1,blast_furnace,1,30,bucket,coal",
        "V_26_2,smoker,1,30,bucket,coal",
        "V_1_21_11,brewing_stand,0,32,glass_bottle,potion",
        "V_26_2,brewing_stand,2,32,glass_bottle,potion",
        "V_26_1,beacon,0,28,diamond,emerald",
        "V_26_3,furnace,1,30,bucket,coal",
        "V_26_4_1,brewing_stand,2,32,glass_bottle,potion"
    })
    void aOneItemSlotDropsItsOldStackOnlyWhenItCannotFit(
            ClientVersion version, String type, int slot, int hotbar, String item, String displaced) throws Exception {
        // The dispatcher owns model registry values even when the client is on an older protocol.
        try (var f = client(version, ProtocolVersion.MODEL)) {
            openScreen(f, 21, "minecraft:" + type);
            fillMainInventory(f);
            var menu = f.player.getInventory().menu;
            var stack = ItemUtil.modelItems().stack("minecraft:" + item, 4);
            var old = ItemUtil.modelItems().stack("minecraft:" + displaced, 1);
            menu.getSlot(hotbar).set(stack);
            menu.getSlot(slot).set(old);
            var claims = Map.of(slot, stack.copyWithCount(1), hotbar, stack.copyWithCount(3));
            var click = new InventoryClick(21, 0, slot, 0, WindowClickType.SWAP, claims, SimItemStack.EMPTY);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            if (version.isNewerThanOrEquals(ClientVersion.V_26_3)) {
                verify(check).flag();
                return;
            }
            verify(check, never()).flag();

            if (!type.equals("enchantment")) {
                var dirt = ItemUtil.modelItems().stack("minecraft:dirt", 4);
                menu.getSlot(hotbar).set(dirt);
                var wrongItem = new InventoryClick(21, 0, slot, 0, WindowClickType.SWAP,
                        Map.of(slot, dirt.copyWithCount(1), hotbar, dirt.copyWithCount(3)), SimItemStack.EMPTY);
                check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(clickEvent(f, wrongItem));
                verify(check).flag();
                clearInvocations(check);
                menu.getSlot(hotbar).set(stack);
            }
            menu.getSlot(hotbar + 1).set(SimItemStack.EMPTY);
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, click));
            verify(check).flag();
            if (type.equals("beacon")) {
                fillMainInventory(f);
                menu.getSlot(hotbar).set(stack);
                f.player.registryState().appendTags(new RegistryTags(Map.of("minecraft:item",
                        new RegistryTags.Payload(Map.of("minecraft:beacon_payment_items", List.of())))));
                check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(clickEvent(f, click));
                verify(check, times(2)).flag();
            }
        }
    }

    @Test
    void aFuelSwapDropsOnlyThePartThatDoesNotMerge() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:furnace");
            fillMainInventory(f);
            var menu = f.player.getInventory().menu;
            var bucket = ItemUtil.modelItems().stack("minecraft:bucket", 4);
            var fuel = ItemUtil.modelItems().stack("minecraft:coal", 8);
            menu.getSlot(30).set(bucket);
            menu.getSlot(1).set(fuel);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            menu.getSlot(31).set(fuel.copyWithCount(59));
            var missingMerge = new InventoryClick(21, 0, 1, 0, WindowClickType.SWAP,
                    Map.of(1, bucket.copyWithCount(1), 30, bucket.copyWithCount(3)), SimItemStack.EMPTY);
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, missingMerge));
            verify(check).flag();
            clearInvocations(check);
            for (int before : new int[] {59, 56}) {
                menu.getSlot(31).set(fuel.copyWithCount(before));
                var click = new InventoryClick(21, 0, 1, 0, WindowClickType.SWAP,
                        Map.of(1, bucket.copyWithCount(1), 30, bucket.copyWithCount(3), 31, fuel.copyWithCount(64)),
                        SimItemStack.EMPTY);
                check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(clickEvent(f, click));
                verify(check, times(before == 59 ? 0 : 1)).flag();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_2", "V_1_21_5", "V_1_21_9", "V_1_21_11"})
    void shiftClickingAPartialResultDropsOnlyTheRemainder(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            openScreen(f, 21, "minecraft:crafting");
            fillMainInventory(f);
            setResult(f, 0);
            var menu = f.player.getInventory().menu;
            menu.getSlot(1).set(ItemUtil.modelItems().stack("minecraft:blaze_powder", 1));
            menu.getSlot(2).set(ItemUtil.modelItems().stack("minecraft:coal", 1));
            menu.getSlot(3).set(ItemUtil.modelItems().stack("minecraft:gunpowder", 1));
            menu.getSlot(45).set(result().copyWithCount(63));
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            for (int left : new int[] {2, 1}) {
                var click = new InventoryClick(21, 0, 0, 0, WindowClickType.QUICK_MOVE,
                        Map.of(0, result().copyWithCount(left), 1, SimItemStack.EMPTY, 2, SimItemStack.EMPTY,
                                3, SimItemStack.EMPTY, 45, result().copyWithCount(64)), SimItemStack.EMPTY);
                check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(clickEvent(f, click));
                verify(check, times(left == 2 ? 0 : 1)).flag();
            }
        }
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

    /** ServerboundContainerClickPacket names a changed stack's item and count, and hashes its components. */
    @Test
    void splitSwapOfAStackWithComponentsMatchesItsHashedClaim() throws Exception {
        try (var f = client1_21_11()) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            fillMainInventory(f);
            var menu = f.player.getInventory().menu;
            var plain = ItemUtil.modelItems().stack("minecraft:white_bed", 4);
            var bed = plain.copy();
            bed.components(bed.components().with("minecraft:custom_data", JsonParser.parseString("{\"kit\":1}")));
            menu.getSlot(39).set(bed);
            menu.getSlot(29).set(ItemUtil.modelItems().stack("minecraft:iron_helmet", 1));
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(0, 0, 29, 3, WindowClickType.SWAP,
                    Map.of(29, plain.copyWithCount(1), 39, plain.copyWithCount(3)), SimItemStack.EMPTY)));
            verify(check, never()).flag();

            check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, new InventoryClick(0, 0, 29, 3, WindowClickType.SWAP,
                    Map.of(29, plain.copyWithCount(1), 39, plain.copyWithCount(2)), SimItemStack.EMPTY)));
            verify(check).flag();
        }
    }

    /** AbstractContainerMenu#doClick throws the result again for as long as the client refills its slot. */
    @ParameterizedTest
    @CsvSource({"merchant,2", "loom,3"})
    void throwingARefilledResultSwingsForEveryStack(String type, int result) throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:" + type);
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            var paid = Map.of(0, SimItemStack.EMPTY);
            for (int swings : new int[] {1, 2, 7, 12}) {
                for (int i = 0; i < swings; i++) check.onDecodedPacketReceive(swing(f));
                check.onDecodedPacketReceive(clickEvent(f, throwClick(21, result, 1, paid)));
            }
            verify(check, never()).flag();

            for (int i = 0; i < 7; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, result, 0, paid)));
            verify(check, times(7)).flag();
            for (int i = 0; i < 2; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, 0, 1, paid)));
            verify(check, times(9)).flag();
            for (int i = 0; i < 7; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY,
                    ServerboundPackets.SWING, new ServerboundSwing(Hand.OFF_HAND, SwingKind.PUNCH)));
            verify(check, times(16)).flag();
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, 0, 0, paid)));
            for (int i = 0; i < 7; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, result, 1, Map.of())));
            verify(check, times(23)).flag();
            for (int i = 0; i < 100; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, result, 1, paid)));
            verify(check, times(123)).flag();
        }
    }

    @Test
    void throwingACraftedResultSwingsOnce() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            var check = spy(new MultiActionsS(f.player));
            doReturn(true).when(check).flag();
            for (int i = 0; i < 2; i++) check.onDecodedPacketReceive(swing(f));
            check.onDecodedPacketReceive(clickEvent(f, throwClick(21, 0, 1, Map.of())));
            verify(check).flag();
        }
    }

    private static InventoryClick throwClick(int window, int slot, int button, Map<Integer, SimItemStack> changed) {
        return new InventoryClick(window, 0, slot, button, WindowClickType.THROW, changed, SimItemStack.EMPTY);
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
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_2", "V_1_21_9", "V_1_21_11", "V_26_2"})
    void craftingIntoAnEmptyOffhandCanDropTheBottle(ClientVersion version) throws Exception {
        try (var f = client(version)) {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var claims = honeyRecipe(f, false);
            var slots = f.player.getInventory().menu.getSlots();
            claims.put(45, ItemUtil.of(ItemTypes.SUGAR, 3));
            checkCraftSwap(f, claims, 40, 1, true);
            checkCraftSwap(f, claims, 40, 2, false);
            claims.remove(45);
            checkCraftSwap(f, claims, 40, 1, false);
            claims.put(45, ItemUtil.of(ItemTypes.SUGAR, 3));
            slots.get(45).set(ItemUtil.of(ItemTypes.SUGAR, 1));
            checkCraftSwap(f, claims, 40, 1, false);
            slots.get(45).set(SimItemStack.EMPTY);
            slots.get(36).set(SimItemStack.EMPTY);
            checkCraftSwap(f, claims, 40, 1, false);
        }
    }

    @Test
    void tableSwapDoesNotIncludeTheOffhandInTheChangedSlots() throws Exception {
        try (var f = client1_21_11()) {
            openScreen(f, 21, "minecraft:crafting");
            var claims = honeyRecipe(f, false);
            checkCraftSwap(f, claims, 40, 1, true);
            claims.put(45, ItemUtil.of(ItemTypes.SUGAR, 3));
            checkCraftSwap(f, claims, 40, 1, false);
        }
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

    private static void fillMainInventory(RecordReceiveFixture f) {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        for (int slot = Inventory.ITEMS_START; slot < Inventory.ITEMS_END; slot++) {
            storage.setItem(slot, ItemUtil.of(ItemTypes.END_CRYSTAL, 64));
        }
    }

    private static RecordReceiveFixture client1_21_11() throws Exception {
        return client(ClientVersion.V_1_21_11);
    }

    private static RecordReceiveFixture client(ClientVersion clientVersion) throws Exception {
        return client(clientVersion, ProtocolVersion.V1_21_11);
    }

    private static RecordReceiveFixture client(ClientVersion clientVersion, ProtocolVersion dispatcher) throws Exception {
        var f = new RecordReceiveFixture(dispatcher);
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
