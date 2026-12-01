package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import org.junit.jupiter.api.Test;

/** The client whose block rules a connection is simulated with. */
class ClientBlockRulesTest {
    @Test
    void aJavaClientIsSimulatedWithItsOwnBlockRules() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            pin(record.player, ClientVersion.V_1_21_2);
            assertEquals(BlockSimClientVersion.V1_21_2, ClientBlockActions.rules(record.player));
            pin(record.player, ClientVersion.V_26_3);
            assertEquals(BlockSimClientVersion.V26_3, ClientBlockActions.rules(record.player));
            pin(record.player, ClientVersion.V_26_4);
            assertEquals(BlockSimClientVersion.V26_4, ClientBlockActions.rules(record.player));
        }
    }

    @Test
    void aBedrockSessionKeepsTheBlockRulesOfThe26_3Model() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            record.player.movementPlatform = MovementPlatform.BEDROCK;
            assertEquals(BlockSimClientVersion.V26_3, ClientBlockActions.rules(record.player));
        }
    }

    private static void pin(CultPlayer player, ClientVersion client) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", client);
    }
}
