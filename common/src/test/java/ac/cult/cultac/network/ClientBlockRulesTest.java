package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import org.junit.jupiter.api.Test;

/** The client whose block rules a connection is simulated with, and the geometry that follows it. */
class ClientBlockRulesTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);

    @Test
    void aJavaClientIsSimulatedWithItsOwnBlockRules() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            pin(record.player, ClientVersion.V_1_21);
            assertEquals(BlockSimClientVersion.V1_21_2, ClientBlockActions.rules(record.player));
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

    /** HoneyBlock#getBlockSupportShape is a full cube from 26.4; before, its inset collision shape decided. */
    @Test
    void honeyIsSturdyBelowOnlyForA26_4Client() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = record.player;
            int honey = BlockIds.HONEY_BLOCK.defaultState();
            pin(player, ClientVersion.V_1_21);
            assertEquals(false, player.compensatedWorld.geometry().isFaceSturdy(honey, POS, Direction.DOWN));
            pin(player, ClientVersion.V_26_3);
            assertEquals(false, player.compensatedWorld.geometry().isFaceSturdy(honey, POS, Direction.DOWN));
            pin(player, ClientVersion.V_26_4);
            assertEquals(true, player.compensatedWorld.geometry().isFaceSturdy(honey, POS, Direction.DOWN));
            pin(player, ClientVersion.V_26_3);
            assertEquals(false, player.compensatedWorld.geometry().isFaceSturdy(honey, POS, Direction.DOWN));
            player.movementPlatform = MovementPlatform.BEDROCK;
            pin(player, ClientVersion.V_26_4);
            assertEquals(false, player.compensatedWorld.geometry().isFaceSturdy(honey, POS, Direction.DOWN));
        }
    }

    private static void pin(CultPlayer player, ClientVersion client) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", client);
    }
}
