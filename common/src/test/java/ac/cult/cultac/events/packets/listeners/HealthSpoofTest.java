package ac.cult.cultac.events.packets.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** spoof-health replaces the health of a living entity and nothing else that shares its data index. */
class HealthSpoofTest {
    private static final int ENTITY = 99;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    @Test
    void aLivingEntitysHealthIsReplaced() {
        PacketSendEvent<EntityMetadata> event = send(EntityTypeIds.ZOMBIE, 20.0F);
        assertTrue(event.isReplaced());
        assertEquals(1.0F, event.getPacket().packedItems().get(0).value());
    }

    @Test
    void anInteractionKeepsItsHeight() {
        PacketSendEvent<EntityMetadata> event = send(EntityTypeIds.INTERACTION, 6.5F);
        assertFalse(event.isReplaced());
        assertEquals(6.5F, event.getPacket().packedItems().get(0).value());
    }

    @Test
    void anEntityTheClientWasNotSentIsLeftAlone() {
        assertFalse(send(null, 20.0F).isReplaced());
    }

    @Test
    void theIndexIsHealthOnEveryLivingType() {
        assertTrue(EntityTypeUtil.isLiving(EntityTypeIds.PLAYER));
        assertTrue(EntityTypeUtil.isLiving(EntityTypeIds.ARMOR_STAND));
        assertTrue(EntityTypeUtil.isLiving(EntityTypeIds.ZOMBIE));
        assertFalse(EntityTypeUtil.isLiving(EntityTypeIds.INTERACTION));
    }

    /** Sends {@code value} at the health index of an entity of {@code type}, or of one the viewer was not sent. */
    private static PacketSendEvent<EntityMetadata> send(Integer type, float value) {
        @SuppressWarnings("unchecked")
        PacketType<EntityMetadata> packetType = (PacketType<EntityMetadata>) OfflineCultTestBootstrap.catalog().stream()
                .filter(packet -> packet.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
        CultPlayer player = mock(CultPlayer.class);
        player.spoofHealth = true;
        player.compensatedEntities = mock(CompensatedEntities.class);
        if (type != null) {
            when(player.compensatedEntities.getTrackedEntity(ENTITY))
                    .thenReturn(new TrackerData(0, 64, 0, 0, 0, type, 0));
        }
        User user = TestUsers.create(new User.Profile(UUID.randomUUID(), "viewer"), new EmbeddedChannel());
        EntityMetadata packet = new EntityMetadata(
                ENTITY,
                List.of(EntityMetadata.Entry.health(
                        WatchableIndexUtil.LIVING_HEALTH,
                        user.getCultConnection().getObservedProtocol(),
                        value)));
        var event = new PacketSendEvent<>(user, ConnectionPhase.PLAY, packetType, packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, player, packet);
        return event;
    }
}
