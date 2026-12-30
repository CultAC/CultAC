package ac.cult.cultac.events.packets.listeners;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.checks.impl.chat.ChatA;
import ac.cult.cultac.checks.impl.chat.ChatB;
import ac.cult.cultac.checks.impl.chat.ChatD;
import ac.cult.cultac.checks.impl.crash.CrashA;
import ac.cult.cultac.checks.impl.crash.CrashC;
import ac.cult.cultac.checks.impl.crash.CrashD;
import ac.cult.cultac.checks.impl.crash.CrashE;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.crash.CrashG;
import ac.cult.cultac.checks.impl.crash.CrashH;
import ac.cult.cultac.checks.impl.crash.CrashI;
import ac.cult.cultac.checks.impl.exploit.ExploitA;
import ac.cult.cultac.checks.impl.exploit.ExploitB;
import ac.cult.cultac.checks.impl.misc.BrandSpoofA;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.LobbyMode;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.*;
import ac.cult.cultac.utils.inventory.InventoryClick;

/**
 * Hands a player's packets on a lobby server ({@link LobbyMode}) to the {@link RunsInLobby} checks against crash and
 * exploit packets and to what reads the client's brand, plugin channels and settings. Nothing here reads the model.
 */
public final class LobbyListener {
    private static <T extends Check> T check(CultPlayer player, Class<T> type) {
        return player.checkManager.getCheck(type);
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        check(player, CrashC.class).onMovePlayer(event, player, packet);
        if (event.isCancelled()) return;
        check(player, CrashA.class).onMovePlayer(event, player, packet);
        check(player, BrandSpoofA.class).onMove(event, player, packet);
    }

    @CultPacketHandler
    public void onMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event, CultPlayer player, ServerboundMoveVehicle packet) {
        check(player, CrashC.class).rejectMoveVehicle(event, packet);
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        check(player, CrashG.class).rejectNegative(event, packet.sequence());
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        check(player, CrashG.class).rejectNegative(event, packet.sequence());
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        check(player, CrashG.class).rejectNegative(event, packet.sequence());
    }

    @CultPacketHandler
    public void onOpenScreen(
            PacketSendEvent<ClientboundOpenScreen> event, CultPlayer player, ClientboundOpenScreen packet) {
        check(player, CrashD.class).onOpenScreen(event, player, packet);
    }

    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        check(player, CrashD.class).onContainerClick(event, player, packet);
        if (event.isCancelled()) return;
        check(player, CrashF.class).onContainerClick(event, player, packet);
    }

    @CultPacketHandler
    public void onSelectBundleItem(
            PacketReceiveEvent<ServerboundSelectBundleItem> event,
            CultPlayer player,
            ServerboundSelectBundleItem packet) {
        check(player, CrashI.class).onSelectBundleItem(event, player, packet);
    }

    @CultPacketHandler
    public void onRenameItem(
            PacketReceiveEvent<ServerboundRenameItem> event, CultPlayer player, ServerboundRenameItem packet) {
        check(player, ExploitA.class).onRenameItem(event, player, packet);
    }

    @CultPacketHandler
    public void onEditBook(
            PacketReceiveEvent<ServerboundEditBook> event, CultPlayer player, ServerboundEditBook packet) {
        check(player, ExploitB.class).checkText(event, packet);
    }

    @CultPacketHandler
    public void onCommandSuggestion(
            PacketReceiveEvent<ServerboundCommandSuggestion> event,
            CultPlayer player,
            ServerboundCommandSuggestion packet) {
        check(player, ChatA.class).onCommandSuggestion(event, player, packet);
        if (event.isCancelled()) return;
        check(player, CrashH.class).onCommandSuggestion(event, player, packet);
    }

    @CultPacketHandler
    public void onChat(PacketReceiveEvent<ServerboundChat> event, CultPlayer player, ServerboundChat packet) {
        check(player, ChatB.class).onChatMessage(event, player, packet);
        if (event.isCancelled()) return;
        check(player, ChatD.class).onChatMessage(event, player, packet);
    }

    @CultPacketHandler
    public void onCommand(
            PacketReceiveEvent<ServerboundChatCommand> event, CultPlayer player, ServerboundChatCommand packet) {
        check(player, ChatB.class).onChatCommandUnsigned(event, player, packet);
        if (event.isCancelled()) return;
        check(player, ChatD.class).onChatCommand(event, player, packet);
    }

    @CultPacketHandler
    public void onSignedCommand(
            PacketReceiveEvent<ServerboundChatCommandSigned> event,
            CultPlayer player,
            ServerboundChatCommandSigned packet) {
        check(player, ChatB.class).onChatCommand(event, player, packet);
        if (event.isCancelled()) return;
        check(player, ChatD.class).onChatCommandUnsigned(event, player, packet);
    }

    @CultPacketHandler
    public void onClientInformation(
            PacketReceiveEvent<ServerboundClientInformation> event,
            CultPlayer player,
            ServerboundClientInformation packet) {
        check(player, CrashE.class).onClientInformation(event, player, packet);
        check(player, ChatD.class).onClientInformation(event, player, packet);
    }

    @CultPacketHandler
    public void onCustomPayload(
            PacketReceiveEvent<ServerboundCustomPayload> event, CultPlayer player, ServerboundCustomPayload packet) {
        if (event.isCancelled()) return;
        player.checkManager.getListener(ClientBrand.class).onCustomPayload(event, player, packet);
        player.pluginChannelManager.onCustomPayload(event, player, packet);
    }
}
