package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.latency.CompensatedCooldown;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * From 26.4 MultiPlayerGameMode#interact sends the interaction and skips Player#interactOn while the held stack is on
 * cooldown, and Player#interactOn passes on its own for the server, so nobody milks the cow and no slot packet tells
 * the client otherwise. Before 26.4 neither tests the cooldown.
 */
class JavaEntityBucketCooldownTest {
    private static final int COW = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    @ParameterizedTest
    @CsvSource({"V_26_4, minecraft:bucket", "V_26_3, minecraft:milk_bucket"})
    void aBucketOnCooldownIsLeftEmptyFrom26_4(ClientVersion client, String held) throws Exception {
        try (var f = beside(client)) {
            SimItemStack bucket = hold(f);
            cooldowns(f).addCooldown(CompensatedCooldown.group(bucket), 20, f.player.lastTransactionReceived.get());
            interact(f);
            assertEquals(
                    held, f.player.getInventory().getHandItem(Hand.MAIN_HAND).itemKey());
        }
    }

    @Test
    void aBucketOffCooldownIsFilled() throws Exception {
        try (var f = beside(ClientVersion.V_26_4)) {
            hold(f);
            interact(f);
            assertEquals(
                    "minecraft:milk_bucket",
                    f.player.getInventory().getHandItem(Hand.MAIN_HAND).itemKey());
        }
    }

    /** ItemCooldowns#tick ends the cooldown, and the next interaction milks. */
    @Test
    void aBucketWhoseCooldownRanOutIsFilled() throws Exception {
        try (var f = beside(ClientVersion.V_26_4)) {
            SimItemStack bucket = hold(f);
            cooldowns(f).addCooldown(CompensatedCooldown.group(bucket), 2, f.player.lastTransactionReceived.get());
            f.tick(AT, true);
            interact(f);
            assertEquals(
                    "minecraft:bucket",
                    f.player.getInventory().getHandItem(Hand.MAIN_HAND).itemKey());
            f.tick(AT, true);
            assertFalse(cooldowns(f).hasItem(bucket));
            interact(f);
            assertEquals(
                    "minecraft:milk_bucket",
                    f.player.getInventory().getHandItem(Hand.MAIN_HAND).itemKey());
        }
    }

    /**
     * A cooldown only some client realities started leaves both: the model fills the bucket, and the client may
     * still hold the empty one in that slot.
     */
    @Test
    void aBucketOnAPossibleCooldownMayStayEmpty() throws Exception {
        try (var f = beside(ClientVersion.V_26_4)) {
            SimItemStack bucket = hold(f);
            cooldowns(f).addPossibleCooldown(CompensatedCooldown.group(bucket), 20);
            interact(f);
            SimItemStack held = f.player.getInventory().getHandItem(Hand.MAIN_HAND);
            assertEquals("minecraft:milk_bucket", held.itemKey());
            assertTrue(f.player.clientItemUse.possiblyEmpty(held));
        }
        try (var f = beside(ClientVersion.V_26_4)) {
            hold(f);
            interact(f);
            assertFalse(
                    f.player.clientItemUse.possiblyEmpty(f.player.getInventory().getHandItem(Hand.MAIN_HAND)));
        }
    }

    private static JavaTickFixture beside(ClientVersion client) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        f.place(AT, Vec3.ZERO);
        f.tick(AT, true);
        f.player.compensatedEntities.addEntity(COW, EntityTypeIds.COW, AT.add(1.5, 0, 0), 0, 0, 0);
        return f;
    }

    private static SimItemStack hold(JavaTickFixture f) {
        SimItemStack bucket = OfflineCultTestBootstrap.item("minecraft:bucket", 1);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET + f.player.packetStateData.lastSlotSelected, bucket);
        return bucket;
    }

    private static CompensatedCooldown cooldowns(JavaTickFixture f) {
        return f.player.checkManager.getCompensatedCooldown();
    }

    private static void interact(JavaTickFixture f) {
        var packet = new ServerboundInteract(COW, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
        f.player.getInventory().onInteract(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
    }
}
