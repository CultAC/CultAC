package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.latency.CompensatedCooldown;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Two stacks of golden apples in the inventory screen, one with a use_cooldown group of its own that is on cooldown.
 * AbstractContainerMenu#doClick's PICKUP exchanges the clicked slot's stack with the cursor's where their components
 * differ. From 1.21.5 a click's changed slots carry component hashes only, so both stacks read alike in the claim.
 */
class JavaCursorExchangeClickTest {
    private static final String GROUP = "test:apple";
    private static final int GROUPED_SLOT = 13;
    private static final int PLAIN_SLOT = 14;
    private static final int LAST_HOTBAR_SLOT = 44;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void theClickMovesEachStackWithItsComponents() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            exchange(f);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            assertEquals("minecraft:golden_apple", CompensatedCooldown.group(storage.getItem(GROUPED_SLOT)));
            assertEquals(4, storage.getItem(GROUPED_SLOT).count());
            assertEquals(GROUP, CompensatedCooldown.group(storage.getItem(PLAIN_SLOT)));
            assertEquals(2, storage.getItem(PLAIN_SLOT).count());
        }
    }

    /** The plain apples are on no cooldown, so LocalPlayer#modifyInput slows the client from the tick that eats one. */
    @Test
    void eatingTheExchangedStackSlowsTheClientAtOnce() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            exchange(f);
            f.player.getInventory()
                    .applyContainerClick(click(
                            GROUPED_SLOT,
                            WindowClickType.QUICK_MOVE,
                            Map.of(GROUPED_SLOT, SimItemStack.EMPTY, LAST_HOTBAR_SLOT, apples(4)),
                            SimItemStack.EMPTY));
            walkEating(f, true);
        }
    }

    /** The other stack's group is on cooldown, so its use starts nothing and a slowed walk is not the client's. */
    @Test
    void aSlowedWalkWithTheStackOnCooldownStillFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            exchange(f);
            f.player.getInventory()
                    .applyContainerClick(click(
                            PLAIN_SLOT,
                            WindowClickType.QUICK_MOVE,
                            Map.of(PLAIN_SLOT, SimItemStack.EMPTY, LAST_HOTBAR_SLOT, apples(2)),
                            SimItemStack.EMPTY));
            walkEating(f, false);
        }
    }

    /** Selects the last hotbar slot, uses it and walks two ticks slowed as LocalPlayer#modifyInput slows a use. */
    private static void walkEating(JavaTickFixture f, boolean vanilla) {
        Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
        f.place(position, new Vec3(0.0, RESTING_Y, 0.0));
        f.input(FORWARD);
        f.selectHotbarSlot(8);
        f.useItem(Hand.MAIN_HAND, 0.0F, 0.0F);
        double velocity = 0.0;
        boolean flagged = false;
        for (int tick = 0; tick < 2; tick++) {
            velocity += ClientMoveInput.of(f, FORWARD, 0.2F, 0.1F, 0.0F).z;
            position = position.add(0.0, 0.0, velocity);
            PredictionResult result = f.tick(position, true);
            if (vanilla) assertTrue(exact(result), "tick " + tick + " " + describe(result));
            flagged |= !result.getFlags().isEmpty();
            velocity *= 0.6F * 0.91F;
        }
        assertEquals(!vanilla, flagged);
    }

    /** Takes the plain stack, exchanges it with the grouped one and puts that one down in the plain one's slot. */
    private static void exchange(JavaTickFixture f) {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        SimItemStack grouped = apples(2);
        grouped.setComponent(
                "minecraft:use_cooldown", CanonicalSnbt.parse("{seconds:10.0f,cooldown_group:'" + GROUP + "'}"));
        storage.setItem(GROUPED_SLOT, grouped);
        storage.setItem(PLAIN_SLOT, apples(4));
        f.player.checkManager.getCompensatedCooldown().addCooldown(GROUP, 200, 0);
        var inventory = f.player.getInventory();
        assertFalse(f.player.checkManager.getCompensatedCooldown().hasItem(storage.getItem(PLAIN_SLOT)));
        assertTrue(f.player.checkManager.getCompensatedCooldown().hasItem(storage.getItem(GROUPED_SLOT)));
        assertTrue(inventory.applyContainerClick(
                click(PLAIN_SLOT, WindowClickType.PICKUP, Map.of(PLAIN_SLOT, SimItemStack.EMPTY), apples(4))));
        assertTrue(inventory.applyContainerClick(
                click(GROUPED_SLOT, WindowClickType.PICKUP, Map.of(GROUPED_SLOT, apples(4)), apples(2))));
        assertTrue(inventory.applyContainerClick(
                click(PLAIN_SLOT, WindowClickType.PICKUP, Map.of(PLAIN_SLOT, apples(2)), SimItemStack.EMPTY)));
    }

    private static InventoryClick click(
            int slot, WindowClickType type, Map<Integer, SimItemStack> changed, SimItemStack carried) {
        return new InventoryClick(0, 1, slot, 0, type, changed, carried);
    }

    /** A plain stack, and what a hashed click claim holds: item and count, no components. */
    private static SimItemStack apples(int count) {
        SimItemStack apples = OfflineCultTestBootstrap.item("minecraft:golden_apple");
        apples.setCount(count);
        return apples;
    }
}
