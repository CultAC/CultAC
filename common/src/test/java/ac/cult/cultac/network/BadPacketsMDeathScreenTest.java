package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundClientCommand;
import ac.cult.cultac.protocol.value.ClientCommandAction;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The death screen a lethal DATA_HEALTH_ID opens, and the respawn its button sends once health is back. */
class BadPacketsMDeathScreenTest {

    @Test
    void respawnFromTheDeathScreenALethalMetadataHealthOpenedIsAccepted() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.pongThrough(metadataHealth(f, 0.0F));
            f.pongThrough(setHealth(f, 20.0F));
            respawn(f);
            assertEquals(0, flags(f));
        }
    }

    @Test
    void respawnWhileAliveStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.pongThrough(metadataHealth(f, 20.0F));
            respawn(f);
            assertEquals(1, flags(f));
        }
    }

    /** The respawn button leaves the screen up; "Title Screen" then "Respawn" sends the one that closes it. */
    @Test
    void aSecondRespawnFromTheSameDeathScreenIsAccepted() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.pongThrough(metadataHealth(f, 0.0F));
            f.pongThrough(setHealth(f, 20.0F));
            respawn(f);
            respawn(f);
            assertEquals(0, flags(f));
        }
    }

    @Test
    void respawnAfterTheServerRespawnClosedTheDeathScreenFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.pongThrough(metadataHealth(f, 0.0F));
            f.pongThrough(setHealth(f, 20.0F));
            respawn(f);
            DeadPlayerSetbackTest.respawn(
                    f, 0, f.player.compensatedWorld.getLastClientboundDimension().dimension());
            f.pongThrough(f.player.lastTransactionSent.get());
            respawn(f);
            assertEquals(1, flags(f));
        }
    }

    /** An immediate respawn leaves no death screen: the client respawns in every tick its health is not above 0. */
    @Test
    void respawnInTheTicksALethalMetadataHealthLastsIsAccepted() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.packetStateData.showsDeathScreen = false;
            f.pongThrough(f.player.lastTransactionSent.get());
            metadataHealth(f, 0.0F);
            // The client has handled the health, not yet the ping after it.
            respawn(f);
            setHealth(f, 20.0F);
            f.pongThrough(f.player.lastTransactionSent.get());
            respawn(f);
            assertEquals(0, flags(f));

            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            respawn(f);
            assertEquals(1, flags(f));
        }
    }

    /** The health above 0 before a death doesn't end it. */
    @Test
    void respawnInTheTicksOfASecondDeathIsAccepted() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.packetStateData.showsDeathScreen = false;
            metadataHealth(f, 0.0F);
            setHealth(f, 20.0F);
            metadataHealth(f, 0.0F);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            respawn(f);
            assertEquals(0, flags(f));
        }
    }

    private static int metadataHealth(JavaTickFixture f, float health) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(EntityMetadata.Entry.health(
                        WatchableIndexUtil.LIVING_HEALTH, f.fixture.data.version(), health)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.checkManager.getListener(BadPacketsM.class).onSetEntityData(event, f.player, packet);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static int setHealth(JavaTickFixture f, float health) {
        var packet = new ClientboundSetHealth(health, 20, 5.0F);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_HEALTH, packet, false);
        f.player.checkManager.getListener(BadPacketsM.class).onSetHealth(event, f.player, packet);
        new PacketPlayerRespawn().onSetHealth(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static void respawn(JavaTickFixture f) {
        var packet = new ServerboundClientCommand(ClientCommandAction.PERFORM_RESPAWN);
        f.player.checkManager
                .getListener(BadPacketsM.class)
                .onClientCommand(f.event(ServerboundPackets.CLIENT_COMMAND, packet), f.player, packet);
    }

    private static double flags(JavaTickFixture f) {
        return f.player.checkManager.getListener(BadPacketsM.class).violations;
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
