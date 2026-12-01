package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Player#interactOn of 26.4 applies the held stack's use_cooldown when the entity consumes the interaction. Cult does
 * not simulate the entity's answer, so the cooldown is held as one the client may have started.
 */
class EntityInteractionCooldownTest {
    private static final int TARGET = 77;

    @Test
    void anEntityInteractionMayStartTheHeldStacksCooldownFrom26_4() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = record.player;
            SimItemStack pearl = hold(player, "minecraft:ender_pearl");

            pin(player, ClientVersion.V_26_3);
            interact(record, InteractAction.INTERACT);
            assertFalse(cooldowns(player).possiblyHasItem(pearl));

            pin(player, ClientVersion.V_26_4);
            interact(record, InteractAction.ATTACK);
            assertFalse(cooldowns(player).possiblyHasItem(pearl));
            interact(record, InteractAction.INTERACT);
            assertEquals(true, cooldowns(player).possiblyHasItem(pearl));
            assertFalse(cooldowns(player).hasItem(pearl));
        }
    }

    @Test
    void anInteractionThatCannotStartACooldownLeavesNone() throws Exception {
        try (var services = new RecordConsumerServices();
                var record = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = record.player;
            pin(player, ClientVersion.V_26_4);

            // No use_cooldown component.
            SimItemStack stick = hold(player, "minecraft:stick");
            interact(record, InteractAction.INTERACT);
            assertFalse(cooldowns(player).possiblyHasItem(stick));

            // MultiPlayerGameMode#interact makes no local call while the stack is on cooldown.
            SimItemStack pearl = hold(player, "minecraft:ender_pearl");
            cooldowns(player).addCooldown("minecraft:ender_pearl", 20, player.lastTransactionReceived.get());
            interact(record, InteractAction.INTERACT);
            assertFalse(cooldowns(player).possiblyHasItem(pearl));

            // MultiPlayerGameMode#interact makes no local call for a spectator.
            cooldowns(player).clearForNewLocalPlayer();
            player.gamemode = GameMode.SPECTATOR;
            interact(record, InteractAction.INTERACT);
            assertFalse(cooldowns(player).possiblyHasItem(pearl));

            // A Bedrock session has no Java client.
            player.gamemode = GameMode.SURVIVAL;
            player.movementPlatform = MovementPlatform.BEDROCK;
            interact(record, InteractAction.INTERACT);
            assertFalse(cooldowns(player).possiblyHasItem(pearl));
        }
    }

    private static SimItemStack hold(CultPlayer player, String item) {
        SimItemStack stack = OfflineCultTestBootstrap.item(item);
        player.getInventory().inventory.setHeldItem(stack);
        return stack;
    }

    private static ac.cult.cultac.utils.latency.CompensatedCooldown cooldowns(CultPlayer player) {
        return player.checkManager.getCompensatedCooldown();
    }

    private static void interact(RecordReceiveFixture record, InteractAction action) {
        var packet = new ServerboundInteract(TARGET, action, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack()
                .onInteract(
                        new PacketReceiveEvent<>(
                                record.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet),
                        record.player,
                        packet);
    }

    private static void pin(CultPlayer player, ClientVersion client) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", client);
    }
}
