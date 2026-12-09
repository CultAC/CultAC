package ac.cult.cultac.bedrock.replay.offline;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportOperation;
import ac.cult.cultac.bedrock.protocol.BedrockTeleportProvenance;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.Test;

/**
 * Geyser blanks the client's chunks at start_configuration and places its actor again only with the position teleport
 * that follows the next login. Captured on 1.26.52 behind Velocity 4.3.1: the client fell from the tick after the blank
 * chunks until that placement, and the falling ticks sent between finish_configuration and the placement were flagged.
 */
public final class BedrockLevelLeftTest {
    @Test
    public void configurationLeavesNoLevelUntilGeyserPlacesTheActor() {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = OfflineBedrockReplayRunnerTest.offlinePlayer();
        try {
            var teleports = player.getSetbackTeleportUtil().bedrockTeleports();
            assertFalse(teleports.awaitsLevel());

            player.getSetbackTeleportUtil().levelLeft();
            assertTrue(teleports.awaitsLevel());

            // An origin shift moves the frame, not the actor into a level.
            teleports.addImmediateBedrockTransportTeleport(
                    new Vec3(0.5D, 64.0D, 0.5D),
                    false,
                    BedrockCoordinateFrame.IDENTITY,
                    null,
                    new BedrockTeleportOperation(1, BedrockTeleportProvenance.GFP_REBASE, null),
                    0);
            assertTrue(teleports.awaitsLevel());

            teleports.addImmediateBedrockTransportTeleport(new Vec3(6.5D, 66.0D, 10.5D), true);
            assertFalse(teleports.awaitsLevel());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }
}
