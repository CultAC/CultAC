package ac.cult.cultac.network;

import static ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item;
import static ac.cult.cultac.network.ItemUseTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import org.junit.jupiter.api.Test;

/**
 * Game-mode, respawn and hunger transitions refuse item-use starts until the client has provably
 * handled them; a ping written before the packet proves nothing about it.
 */
class UseLegalityTransitionTest {
    @Test
    void aCreativeGrantDoesNotStartFullHungerFoodBeforeItsProof() {
        try (var fixture = fixture()) {
            var player = survival(fixture, item("minecraft:bread", 2));
            var sent = gameMode(player, 1);
            ackPrecedingPing(player, sent);
            assertEquals(GameMode.CREATIVE, player.gamemode);
            assertFalse(player.isInvulnerable);
            assertOffhandRefused(player, 1);

            ackTrailingProof(player, sent);
            assertTrue(player.isInvulnerable);
            assertTrue(player.canInstabuild);
            useOffhand(player, 2);
            assertTrue(player.isClientUsingItem());
            assertTrue(walkingFlagsNoSlow(player));
        }
    }

    @Test
    void aCreativeRevocationAppliesAtItsBundledProof() {
        try (var fixture = fixture()) {
            var player = creative(fixture);
            var sent = gameMode(player, 0);
            ackPrecedingPing(player, sent);
            assertTrue(player.isInvulnerable);
            assertTrue(player.canInstabuild);

            ackTrailingProof(player, sent);
            assertFalse(player.isInvulnerable);
            assertFalse(player.canInstabuild);
            assertOffhandRefused(player, 1);
        }
    }

    @Test
    void withNoTransactionARevocationRefusesStartsAtOnce() {
        try (var fixture = fixture()) {
            var player = creative(fixture);
            int sent = player.lastTransactionSent.get();
            withoutTransactions(fixture, () -> gameMode(player, 0));
            acknowledge(player, sent);
            assertFalse(player.isInvulnerable);
            assertFalse(player.canInstabuild);
            assertOffhandRefused(player, 1);
        }
    }

    private static CultPlayer survival(RecordReceiveFixture fixture, SimItemStack offhand) {
        var player = fixture.player;
        player.gamemode = GameMode.SURVIVAL;
        player.canInstabuild = false;
        player.isInvulnerable = false;
        player.food = 20;
        player.entityID = 7;
        setOffhand(player, offhand);
        return player;
    }

    private static CultPlayer creative(RecordReceiveFixture fixture) {
        var player = survival(fixture, item("minecraft:bread", 2));
        player.gamemode = GameMode.CREATIVE;
        player.canInstabuild = true;
        player.isInvulnerable = true;
        return player;
    }

    private static Sent gameMode(CultPlayer player, int mode) {
        var packet = new ClientboundGameEvent(GameEventType.CHANGE_GAME_MODE, mode);
        var event = sendEvent(player, ClientboundPackets.GAME_EVENT, packet);
        int start = player.lastTransactionSent.get();
        new PacketChangeGameState(player).onGameEvent(event, player, packet);
        return Sent.of(player, event, start);
    }

    /** CultPlayer writes no ping while the encoder is outside PLAY and CONFIGURATION. */
    private static void withoutTransactions(RecordReceiveFixture fixture, Runnable sends) {
        fixture.connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.LOGIN);
        try {
            sends.run();
        } finally {
            fixture.connection.phase(PacketDirection.CLIENTBOUND, ConnectionPhase.PLAY);
        }
    }

    private static void assertOffhandRefused(CultPlayer player, int sequence) {
        useOffhand(player, sequence);
        assertFalse(player.isClientUsingItem());
        assertFalse(walkingFlagsNoSlow(player));
    }
}
