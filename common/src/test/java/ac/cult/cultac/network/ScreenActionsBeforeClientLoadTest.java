package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.chat.ChatC;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsC;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommandSigned;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.event.events.FlagEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A KEEP_ENTITY_DATA respawn keeps the sprint, and from 1.21.6 the last sent input. Minecraft#handleKeybinds opens the
 * chat and the inventory, which release every key, before ClientPacketListener#hasClientLoaded, and LocalPlayer sends
 * the released input and sprint only after it.
 */
class ScreenActionsBeforeClientLoadTest {
    private static final Vec3 STANDING = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_2", "V_26_3"})
    void chatAndClicksBeforeTheClientLoadedDoNotFlag(ClientVersion version) throws Exception {
        try (var f = respawnedWithForwardSprintKept(version)) {
            sendChat(f);
            sendCommand(f);
            click(f);
            assertEquals(0, chatViolations(f));
            assertEquals(0, clickViolations(f));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_2", "V_26_3"})
    void chatAndClicksWithTheKeysHeldAfterPlayerLoadedFlag(ClientVersion version) throws Exception {
        try (var f = respawnedWithForwardSprintKept(version)) {
            f.listener.onPlayerLoaded(
                    f.event(ServerboundPackets.PLAYER_LOADED, ServerboundPackets.PLAYER_LOADED.opaqueValue()),
                    f.player,
                    ServerboundPackets.PLAYER_LOADED.opaqueValue());
            f.tickEnd();
            sendChat(f);
            sendCommand(f);
            click(f);
            assertEquals(2, chatViolations(f));
            assertEquals(1, clickViolations(f));
        }
    }

    /** Movement proves that LocalPlayer ticked, so a client that walks without player_loaded is judged. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_2", "V_26_3"})
    void chatAndClicksAfterMovingWithoutPlayerLoadedFlag(ClientVersion version) throws Exception {
        try (var f = respawnedWithForwardSprintKept(version)) {
            f.tick(STANDING, true);
            sendChat(f);
            click(f);
            assertEquals(1, chatViolations(f));
            assertEquals(1, clickViolations(f));
        }
    }

    /** LocalPlayer#tick has no condition in 1.21.2 and 1.21.3. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2"})
    void chatAndClicksOfAClientWithoutPlayerLoadedFlag(ClientVersion version) throws Exception {
        try (var f = respawnedWithForwardSprintKept(version)) {
            sendChat(f);
            click(f);
            assertEquals(1, chatViolations(f));
            assertEquals(1, clickViolations(f));
        }
    }

    @Test
    void theVerboseShowsTheMessageOrCommandSent() throws Exception {
        List<String> verboses = new ArrayList<>();
        FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
        FlagEvent.SupplierHandler record = (user, check, verbose, cancelled) -> {
            if (check instanceof ChatC) verboses.add(verbose.get());
            return cancelled;
        };
        flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), record, 0, false);
        try (var f = respawnedWithForwardSprintKept(ClientVersion.V_26_3)) {
            f.tick(STANDING, true);
            sendChat(f, "gg <red>&c%player%\n");
            sendCommand(f, "msg Steve hi");
            sendCommand(f, "login hunter2");
            var signed = new ServerboundChatCommandSigned("register hunter2 hunter2");
            f.player
                    .checkManager
                    .getListener(ChatC.class)
                    .onChatCommandUnsigned(f.event(ServerboundPackets.CHAT_COMMAND_SIGNED, signed), f.player, signed);
            // A packet at the size limit still flags.
            sendCommand(f, "\0".repeat(32767));
            assertEquals(5, chatViolations(f));
        } finally {
            flags.unsubscribe(record);
        }
        String state = "sprinting=true, sneaking=false, input=true, ";
        assertEquals(
                List.of(
                        state + "message=gg <red>&c%player%\\n",
                        state + "command=/msg Steve hi",
                        state + "command=/login ***",
                        state + "command=/register ***"),
                verboses.subList(0, 4));
        // What a backend is sent of a verbose at most.
        assertTrue(verboses.get(4).length() <= 8191 && verboses.get(4).endsWith("…"));
    }

    private static JavaTickFixture respawnedWithForwardSprintKept(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.setExperimentalChecks(true);
        f.player.checkManager.getListener(ChatC.class).setEnabled(true);
        f.player.checkManager.getListener(MultiActionsC.class).setEnabled(true);
        f.place(STANDING, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
        f.command(PlayerCommandAction.START_SPRINTING);
        f.tick(STANDING, true);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        DeadPlayerSetbackTest.respawn(
                f,
                ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS | ClientboundRespawn.KEEP_ENTITY_DATA,
                f.player.compensatedWorld.getLastClientboundDimension().dimension());
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 5; tick++) f.tickEnd();
        assertTrue(f.player.isClientSprinting());
        assertEquals(
                version.isNewerThanOrEquals(ClientVersion.V_1_21_6),
                f.player.packetStateData.knownInput.movingNoJump());
        return f;
    }

    private static void sendChat(JavaTickFixture f) {
        sendChat(f, "hello");
    }

    private static void sendChat(JavaTickFixture f, String message) {
        var chat = new ServerboundChat(message);
        f.player
                .checkManager
                .getListener(ChatC.class)
                .onChatMessage(f.event(ServerboundPackets.CHAT, chat), f.player, chat);
    }

    private static void sendCommand(JavaTickFixture f) {
        sendCommand(f, "hello");
    }

    private static void sendCommand(JavaTickFixture f, String text) {
        var command = new ServerboundChatCommand(text);
        f.player
                .checkManager
                .getListener(ChatC.class)
                .onChatCommand(f.event(ServerboundPackets.CHAT_COMMAND, command), f.player, command);
    }

    @SuppressWarnings("unchecked")
    private static void click(JavaTickFixture f) {
        var click = new InventoryClick(0, 0, 10, 0, WindowClickType.PICKUP, Map.of(), SimItemStack.EMPTY);
        var type = (PacketType<InventoryClick>)
                f.fixture.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
        f.player.checkManager.getListener(MultiActionsC.class).onContainerClick(f.event(type, click), f.player, click);
    }

    private static double chatViolations(JavaTickFixture f) {
        return f.player.checkManager.getListener(ChatC.class).getViolations();
    }

    private static double clickViolations(JavaTickFixture f) {
        return f.player.checkManager.getListener(MultiActionsC.class).getViolations();
    }
}
