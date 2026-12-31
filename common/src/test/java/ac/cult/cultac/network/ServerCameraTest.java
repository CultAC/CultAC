package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** The server's camera is what it last sent, on the send timeline. */
class ServerCameraTest {
    private static final int CAMERA = 4242;

    @Test
    void aCameraSentAfterARespawnOutlivesTheRespawnsAcknowledgement() {
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            fixture.user.bind(mock(PlatformPlayer.class));
            var player = fixture.player;
            sendRespawn(fixture);
            assertFalse(player.cameraEntity.isServerCamera(7), "ClientPacketListener#handleRespawn resets the camera");
            player.cameraEntity.onSetCamera(7);
            int sent = player.lastTransactionSent.get();
            assertTrue(sent > player.lastTransactionReceived.get(), "The respawn and camera are proven");
            // The client answers the respawn's proofs, then the camera's.
            for (int id = player.lastTransactionReceived.get() + 1; id <= sent; id++) {
                player.lastTransactionReceived.set(id);
                player.latencyUtils.handleNettySyncTransaction(id);
            }
            assertTrue(player.cameraEntity.isServerCamera(7));
        }
    }

    @Test
    void isSelfHoldsOnlyWhileEveryCameraPossibilityIsTheOwnEntity() {
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            fixture.user.bind(mock(PlatformPlayer.class));
            var player = fixture.player;
            player.compensatedEntities.addEntity(CAMERA, EntityTypeIds.PLAYER, new Vec3(3.5, 64, 3.5), 0, 0, 0);
            assertIsSelfMatchesPossibilities(player, "initial");
            for (int camera : new int[] {CAMERA, player.entityID, CAMERA, CAMERA + 1, player.entityID}) {
                player.cameraEntity.onSetCamera(camera);
                answerEachTransaction(player, "camera " + camera);
            }
            player.cameraEntity.onSetCamera(CAMERA);
            answerEachTransaction(player, "camera before respawn");
            sendRespawn(fixture);
            assertIsSelfMatchesPossibilities(player, "respawn sent");
            answerEachTransaction(player, "respawn");
            player.compensatedEntities.setSelf(new PacketEntitySelf(player));
            assertIsSelfMatchesPossibilities(player, "own entity replaced before the camera reset");
            player.cameraEntity.reset();
            assertIsSelfMatchesPossibilities(player, "camera reset");
            player.compensatedEntities.setSelf(new PacketEntitySelf(player));
            assertIsSelfMatchesPossibilities(player, "own entity replaced again");
        }
    }

    private static void answerEachTransaction(CultPlayer player, String where) {
        int sent = player.lastTransactionSent.get();
        for (int id = player.lastTransactionReceived.get() + 1; id <= sent; id++) {
            player.lastTransactionReceived.set(id);
            player.latencyUtils.handleNettySyncTransaction(id);
            assertIsSelfMatchesPossibilities(player, where + " after transaction " + id);
        }
    }

    private static void assertIsSelfMatchesPossibilities(CultPlayer player, String where) {
        PacketEntity self = player.compensatedEntities.getSelf();
        boolean expected = player.cameraEntity.getPossibilities().stream().allMatch(entity -> entity == self);
        assertEquals(expected, player.cameraEntity.isSelf(), where);
    }

    private static void sendRespawn(RecordReceiveFixture fixture) {
        var spawnInfo = new PlayerSpawnInfo(
                ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_end"),
                fixture.player.compensatedWorld.getLastClientboundDimension().dimension(),
                GameMode.SURVIVAL);
        var packet = new ClientboundRespawn(spawnInfo, (byte) 0);
        var event =
                new PacketSendEvent<>(fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
        new PacketPlayerRespawn().onRespawn(event, fixture.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
