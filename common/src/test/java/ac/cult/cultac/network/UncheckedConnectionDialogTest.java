package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.dialog.Dialog;
import ac.cult.cultac.dialog.DialogClickListener;
import ac.cult.cultac.dialog.DialogViewer;
import ac.cult.cultac.dialog.Dialogs;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomClickAction;
import ac.cult.cultac.protocol.value.ByteArray;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

/**
 * A staff member CultAC does not check (exempt) keeps a connection with CultAC's handlers and no player; dialogs are
 * drawn on that connection and their clicks are taken back out of it.
 */
class UncheckedConnectionDialogTest {
    private static final Pattern CLICK = Pattern.compile("cultac:dialog/[0-9a-f]+/\\d+/");

    @Test
    void aConnectionWithoutAPlayerIsShownTheDialogAndItsClickRunsTheButtonUnseenByTheServer() {
        List<String> clicked = new ArrayList<>();
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3, false)) {
            assertNull(f.user.getCultPlayer());
            assertTrue(Dialogs.canShow(f.user));
            DialogViewer viewer = Dialogs.viewer(f.user);
            assertTrue(viewer.online());

            viewer.show(dialog(clicked));
            String prefix = shownClickPrefix(f);

            PacketReceiveEvent<ServerboundCustomClickAction> event = click(f, prefix + "0");
            DialogClickListener.onUncheckedClick(event, event.getPacket());
            assertTrue(event.isCancelled());
            assertEquals(List.of("cheating"), clicked);
        }
    }

    @Test
    void anExemptStaffMembersDialogOpensOnTheirConnectionAndTheClickIsTakenOutOfTheStream() throws Exception {
        List<String> clicked = new ArrayList<>();
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(ProtocolVersion.V26_3, true)) {
            f.registrar.registerOwn(PacketManager::registerListeners);
            services.useNetwork(f.manager);
            current(f);
            var players = CultAPI.INSTANCE.getPlayerDataManager();
            players.exemptUser(f.user);
            players.remove(f.user);
            assertNull(players.getPlayer(f.user.getUUID()));

            User staff = Dialogs.connection(f.user.getUUID());
            assertSame(f.user, staff);
            assertTrue(Dialogs.canShow(staff));
            Dialogs.viewer(staff).show(dialog(clicked));
            String id = shownClickPrefix(f) + "0";

            ByteBuf frame = f.id(ServerboundPackets.CUSTOM_CLICK_ACTION, "custom_click_action");
            byte[] name = id.getBytes(StandardCharsets.UTF_8);
            Wire.writeVarInt(frame, name.length);
            frame.writeBytes(name);
            Wire.writeVarInt(frame, 1);
            frame.writeByte(0);
            f.channel.writeInbound(frame);
            f.channel.runPendingTasks();
            Object passed = f.channel.readInbound();
            assertNull(passed, "the click reached the server");
            assertEquals(List.of("cheating"), clicked);
        }
    }

    @Test
    void aRejoinUnderTheSameAccountIsNotAnsweredByTheOldConnectionsDialog() throws Exception {
        List<String> clicked = new ArrayList<>();
        try (var shownOn = new RecordReceiveFixture(ProtocolVersion.V26_3, false);
                var rejoined = new RecordReceiveFixture(ProtocolVersion.V26_3, false)) {
            Field profile = User.class.getDeclaredField("profile");
            profile.setAccessible(true);
            profile.set(rejoined.user, new User.Profile(shownOn.user.getUUID(), shownOn.user.getName()));

            Dialogs.viewer(shownOn.user).show(dialog(clicked));
            PacketReceiveEvent<ServerboundCustomClickAction> event = click(rejoined, shownClickPrefix(shownOn) + "0");
            DialogClickListener.onUncheckedClick(event, event.getPacket());
            assertTrue(event.isCancelled());
            assertEquals(List.of(), clicked);
        }
    }

    /** Makes the fixture's connection the one its manager finds for the account, as a completed login does. */
    private static void current(RecordReceiveFixture f) throws ReflectiveOperationException {
        Field field = CultNetworkManager.class.getDeclaredField("connections");
        field.setAccessible(true);
        PacketConnections connections = (PacketConnections) field.get(f.manager);
        Method promote = PacketConnections.class.getDeclaredMethod("promote", User.class);
        promote.setAccessible(true);
        promote.invoke(connections, f.user);
    }

    @Test
    void aCheckedPlayersClickIsLeftToTheirListener() {
        List<String> clicked = new ArrayList<>();
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_3, true)) {
            assertNotNull(f.user.getCultPlayer());
            Dialogs.viewer(f.user).show(dialog(clicked));
            PacketReceiveEvent<ServerboundCustomClickAction> event = click(f, shownClickPrefix(f) + "0");
            DialogClickListener.onUncheckedClick(event, event.getPacket());
            assertFalse(event.isCancelled());
            assertEquals(List.of(), clicked);
        }
    }

    private static Dialog dialog(List<String> clicked) {
        return Dialog.titled(Component.text("Label"))
                .button(Component.text("Cheating"), Dialog.DEFAULT_WIDTH, click -> clicked.add("cheating"))
                .exit(Component.text("Cancel"), Dialog.DEFAULT_WIDTH, click -> clicked.add("cancel"))
                .build();
    }

    /** The click id prefix of the dialog the fixture's connection wrote, up to the button index. */
    private static String shownClickPrefix(RecordReceiveFixture f) {
        f.channel.runPendingTasks();
        StringBuilder written = new StringBuilder();
        for (Object out; (out = f.channel.readOutbound()) != null; ) {
            if (out instanceof ByteBuf frame) {
                written.append(frame.toString(StandardCharsets.ISO_8859_1));
                frame.release();
            } else {
                written.append(out);
            }
        }
        Matcher click = CLICK.matcher(written);
        assertTrue(click.find(), "no dialog written: " + written);
        return click.group();
    }

    private static PacketReceiveEvent<ServerboundCustomClickAction> click(RecordReceiveFixture f, String id) {
        return new PacketReceiveEvent<>(
                f.user,
                ConnectionPhase.PLAY,
                ServerboundPackets.CUSTOM_CLICK_ACTION,
                new ServerboundCustomClickAction(id, new ByteArray(new byte[] {0})));
    }
}
