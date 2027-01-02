package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.badpackets.BadPacketsO;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsQ;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundKeepAlive;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import org.junit.jupiter.api.Test;

/**
 * Until the client handles a LOGIN it ticks on in the level before: its commands name the entity id of the player it
 * had there, and its keepalive replies answer the server it came from.
 */
class LoginInFlightTest {
    /** {@link ItemUseTestSupport#login}'s own entity id. */
    private static final int NEW_ID = 8;

    private static final int OLD_ID = 7;

    @Test
    void aCommandOfThePlayerBeforeTheLoginIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.entityID = OLD_ID;
            var check = f.player.checkManager.getCheck(BadPacketsQ.class);
            int login = ItemUseTestSupport.login(f.player, GameMode.SURVIVAL);
            command(f, check, OLD_ID, 0);
            command(f, check, NEW_ID, 0);
            assertEquals(0, check.getViolations());
            command(f, check, OLD_ID, 5);
            assertEquals(1, check.getViolations(), "a boost on a command that has none");

            f.pongThrough(login + 1);
            command(f, check, NEW_ID, 0);
            assertEquals(1, check.getViolations());
            command(f, check, OLD_ID, 0);
            assertEquals(2, check.getViolations());
        }
    }

    @Test
    void aKeepAliveReplyOfTheServerBeforeTheLoginIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            var check = f.player.checkManager.getCheck(BadPacketsO.class);
            keepAlive(f, check);
            assertEquals(1, check.getViolations());

            int login = ItemUseTestSupport.login(f.player, GameMode.SURVIVAL);
            keepAlive(f, check);
            assertEquals(1, check.getViolations());

            f.pongThrough(login + 1);
            keepAlive(f, check);
            assertEquals(2, check.getViolations());
        }
    }

    private static void command(JavaTickFixture f, BadPacketsQ check, int entity, int data) {
        var packet = new ServerboundPlayerCommand(entity, PlayerCommandAction.STOP_SPRINTING, data);
        check.onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, packet), f.player, packet);
    }

    private static void keepAlive(JavaTickFixture f, BadPacketsO check) {
        var packet = new ServerboundKeepAlive(27037472926L);
        check.onKeepAlive(f.event(ServerboundPackets.KEEP_ALIVE, packet), f.player, packet);
    }
}
