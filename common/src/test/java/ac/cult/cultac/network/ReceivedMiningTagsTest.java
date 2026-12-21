package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReceivedMiningTagsTest {
    @Test
    void miningUsesReceivedTagMembershipWithoutChangingServerBindings() throws Exception {
        try (var services = new RecordConsumerServices();
                var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            player.packetStateData.packetPlayerOnGround = true;
            var shovel = OfflineCultTestBootstrap.item("minecraft:iron_shovel");
            int stone = BlockIds.STONE.defaultState();
            assertEquals(1.0F / 1.5F / 100, BlockBreakSpeed.getBlockDamage(player, shovel, stone), 1e-8);
            player.registryState = new ClientComponentRegistries();
            player.registryState.appendTags(new RegistryTags(Map.of(
                    "minecraft:block",
                    new RegistryTags.Payload(Map.of(
                            "minecraft:mineable/shovel",
                            List.of(DataTables.defaults().registry().blockIndex(BlockIds.STONE.defaultState())))))));
            assertEquals(6.0F / 1.5F / 30, BlockBreakSpeed.getBlockDamage(player, shovel, stone), 1e-8);
            assertFalse(DataTables.defaults()
                    .tags()
                    .get("block:minecraft:mineable/shovel")
                    .contains("minecraft:stone"));
            player.registryState.appendTags(new RegistryTags(Map.of("minecraft:block", RegistryTags.Payload.EMPTY)));
            assertEquals(1.0F / 1.5F / 100, BlockBreakSpeed.getBlockDamage(player, shovel, stone), 1e-8);
        }
    }
}
