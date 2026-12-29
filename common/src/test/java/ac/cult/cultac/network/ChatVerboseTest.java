package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.chat.ChatB;
import ac.cult.cultac.checks.impl.chat.ChatD;
import ac.cult.cultac.checks.impl.chat.ChatE;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommandSigned;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.value.ChatVisibility;
import ac.cult.cultac.protocol.value.ClientInformation;
import ac.cult.cultac.protocol.value.MainHand;
import ac.cult.cultac.protocol.value.ParticleStatus;
import ac.grim.grimac.api.event.events.FlagEvent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The checks that judge a chat message or command show it in their verbose. */
class ChatVerboseTest {
    @Test
    void everyChatCheckShowsTheMessageOrCommandWithoutItsPassword() {
        List<String> verboses = new ArrayList<>();
        FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
        FlagEvent.SupplierHandler record = (user, check, verbose, cancelled) -> {
            verboses.add(check.getClass().getSimpleName() + " " + verbose.get());
            return true;
        };
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), record, 0, false);
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var message = new ServerboundChat("a\nb ");
            var command = new ServerboundChatCommand("login hunter2 ");
            var signed = new ServerboundChatCommandSigned("msg Steve hi ");
            var chatEvent = event(f, ServerboundPackets.CHAT, message);
            var commandEvent = event(f, ServerboundPackets.CHAT_COMMAND, command);
            var signedEvent = event(f, ServerboundPackets.CHAT_COMMAND_SIGNED, signed);

            var b = new ChatB(f.player);
            b.onChatMessage(chatEvent, f.player, message);
            b.onChatCommandUnsigned(commandEvent, f.player, command);
            b.onChatCommand(signedEvent, f.player, signed);
            var d = new ChatD(f.player);
            d.observe(new ClientInformation(
                    "en_us", 2, ChatVisibility.HIDDEN, true, 0, MainHand.RIGHT, false, false, ParticleStatus.ALL));
            d.onChatMessage(chatEvent, f.player, message);
            d.onChatCommand(commandEvent, f.player, command);
            d.onChatCommandUnsigned(signedEvent, f.player, signed);
            var e = new ChatE(f.player);
            e.onChat(chatEvent, f.player, message);
            e.onCommand(commandEvent, f.player, command);
            e.onSignedCommand(signedEvent, f.player, signed);
        } finally {
            flags.unsubscribe(record);
        }
        List<String> expected = new ArrayList<>();
        for (String check : List.of("ChatB", "ChatD", "ChatE")) {
            expected.add(check + " message=a\\nb ");
            expected.add(check + " command=/login ***");
            expected.add(check + " command=/msg Steve hi ");
        }
        assertEquals(expected, verboses);
    }

    private static <T extends ServerboundPacket> PacketReceiveEvent<T> event(
            RecordReceiveFixture f, PacketType<T> type, T packet) {
        return new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, type, packet);
    }
}
