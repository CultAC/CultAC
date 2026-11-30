package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsF;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** LocalPlayer#setSprinting sends START_SPRINTING and STOP_SPRINTING only when the sprint state changes. */
class SprintCommandResumeTest {
    @Test
    void aSprintCheckThatRunsAgainDoesNotJudgeTheSprintItMissed() throws Exception {
        try (var services = new RecordConsumerServices()) {
            OfflinePlayers.installConfig();
            User user = TestUsers.create(new User.Profile(UUID.randomUUID(), "Sprint_Test"), new EmbeddedChannel());
            CultPlayer player = new CultPlayer(user);
            try {
                BadPacketsF check = player.checkManager.getCheck(BadPacketsF.class);
                player.checkManager.skipUnheld(true);
                check.hold(true, true);
                sprint(player, PlayerCommandAction.START_SPRINTING);
                sprint(player, PlayerCommandAction.START_SPRINTING);
                sprint(player, PlayerCommandAction.START_SPRINTING);
                assertEquals(1, check.getViolations());

                check.hold(false, true);
                sprint(player, PlayerCommandAction.STOP_SPRINTING);
                check.hold(true, true);
                sprint(player, PlayerCommandAction.START_SPRINTING);
                assertEquals(1, check.getViolations(), "judged against a stop sprinting the check missed");
                sprint(player, PlayerCommandAction.START_SPRINTING);
                assertEquals(2, check.getViolations());
            } finally {
                OfflinePlayers.close(player);
            }
        }
    }

    private static void sprint(CultPlayer player, PlayerCommandAction action) {
        var event = new PacketReceiveEvent<>(
                player.user,
                ConnectionPhase.PLAY,
                ServerboundPackets.PLAYER_COMMAND,
                new ServerboundPlayerCommand(player.entityID, action, 0));
        player.checkManager.dispatchEarlyReceive(event);
        player.checkManager.dispatchPrePredictionReceive(event);
        player.checkManager.dispatchReceiveHandlers(event);
    }
}
