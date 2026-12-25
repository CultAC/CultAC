package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SprintingAttacker.TARGET;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import org.junit.jupiter.api.Test;

/**
 * The wheel leaves the weapon's slot between two ticks and a number key of the next Minecraft#handleKeybinds returns to
 * it: Player#tick never sees the other item, and the slot packet back opens the tick after. The hit in that tick is a
 * charged sprint hit and multiplies X/Z by 0.6.
 */
class SwappedBackAttackDampingTest {
    private static PredictionResult hitAfterSwapBack(SprintingAttacker s, PlayerAction inTheSwapTick) throws Exception {
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:diamond_sword", 1));
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:oak_planks", 2));
        for (int tick = 0; tick < 8; tick++) assertTrue(exact(s.move(1.0D)));
        carry(s, 1);
        if (inTheSwapTick != null) {
            var action = new ServerboundPlayerAction(inTheSwapTick, BlockPos.ZERO, Direction.DOWN, 0);
            new PacketPlayerAttack()
                    .onPlayerAction(s.f.event(ServerboundPackets.PLAYER_ACTION, action), s.f.player, action);
        }
        assertTrue(exact(s.move(1.0D)));
        carry(s, 0);
        s.attack(TARGET);
        return s.move(0.6D);
    }

    private static void carry(SprintingAttacker s, int slot) {
        var packet = new ServerboundSetCarriedItem(slot);
        s.f.player
                .getInventory()
                .onSetCarriedItem(s.f.event(ServerboundPackets.SET_CARRIED_ITEM, packet), s.f.player, packet);
    }

    @Test
    void theDampingOfAChargeTheSwapNeverResetIsExact() throws Exception {
        for (PlayerAction unsent : new PlayerAction[] {null, PlayerAction.SWAP_ITEM_WITH_OFFHAND}) {
            try (var s = new SprintingAttacker(false)) {
                PredictionResult r = hitAfterSwapBack(s, unsent);
                assertTrue(exact(r), unsent + " " + describe(r));
            }
        }
    }

    @Test
    void theDampingFlagsWhenAnActionSentTheOtherSlot() throws Exception {
        for (PlayerAction action : new PlayerAction[] {PlayerAction.RELEASE_USE_ITEM, PlayerAction.STAB}) {
            try (var s = new SprintingAttacker(false)) {
                PredictionResult r = hitAfterSwapBack(s, action);
                assertFalse(exact(r), action + " " + describe(r));
            }
        }
    }
}
