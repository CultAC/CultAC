package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHeldSlot;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * ServerGamePacketListenerImpl#handleSetCarriedItem stops a main-hand use when the slot differs from the server's own.
 * LivingEntity#updatingUsingItem stops it on the client in the tick of the change, and the client walks on unslowed.
 */
class ItemUseSlotChangeTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;
    private static final int MEAL = 31;
    private static final int IN_FLIGHT = 8;

    private double z;
    private double velocity;

    @Test
    void anotherSlotEndsTheMainHandUse() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            f.selectHotbarSlot(1);
            assertFalse(f.player.clientItemUse.hasObligation());
        }
    }

    @Test
    void walkingOnWithAnotherItemIsNotCorrected() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            for (int meal = 0; meal < 3; meal++) {
                f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
                for (int i = 0; i < MEAL; i++) tick(f, SLOWED);
                int end = sendCompletion(f);
                // Minecraft#handleKeybinds selects the slot; the next tick's ensureHasSentCarriedItem sends it.
                tick(f, WALK);
                f.selectHotbarSlot(1);
                for (int i = 0; i < IN_FLIGHT; i++) tick(f, WALK);
                assertFalse(corrected(f), "meal " + meal);
                assertTrue(f.player.addTransactionResponse(end));
                f.selectHotbarSlot(0);
                tick(f, WALK);
                press(f, Hand.MAIN_HAND);
            }
        }
    }

    @Test
    void walkingUnslowedWithoutASlotChangeIsCorrected() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            assertCorrectedWalkingOn(f);
        }
    }

    @Test
    void theSlotTheServerHoldsAlreadyLeavesTheUse() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            f.selectHotbarSlot(0);
            assertCorrectedWalkingOn(f);
        }
        try (var f = using(Hand.MAIN_HAND)) {
            // The server chose slot 1 itself, which stops nothing in handleSetCarriedItem.
            var held = new ClientboundSetHeldSlot(1);
            f.player.actionManager.onSetHeldSlot(
                    ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.SET_HELD_SLOT, held), f.player, held);
            f.selectHotbarSlot(1);
            assertTrue(f.player.clientItemUse.hasObligation());
        }
    }

    @Test
    void anOffhandUseGoesOnThroughASlotChange() throws Exception {
        try (var f = using(Hand.OFF_HAND)) {
            f.selectHotbarSlot(1);
            assertCorrectedWalkingOn(f);
        }
    }

    @Test
    void aWithheldSlotChangeLeavesTheUse() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            withheldSlot(f, 1);
            assertTrue(f.player.clientItemUse.hasObligation());
            // The server still holds slot 0, so this one changes nothing there.
            f.selectHotbarSlot(0);
            assertCorrectedWalkingOn(f);
        }
    }

    @Test
    void aUseAfterAChangeThereAndBackIsANewOne() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            f.selectHotbarSlot(1);
            f.selectHotbarSlot(0);
            assertFalse(f.player.clientItemUse.hasObligation());
            tick(f, WALK);
            press(f, Hand.MAIN_HAND);
            assertCorrectedWalkingOn(f);
        }
    }

    @Test
    void aUseAfterAChangeThereAndBackInOneTickIsANewOne() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            for (int i = 0; i < IN_FLIGHT; i++) tick(f, SLOWED);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            f.selectHotbarSlot(1);
            f.selectHotbarSlot(0);
            // The server's flags for this use are still under way.
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertCorrectedWalkingOn(f);
        }
    }

    @Test
    void theNewUseSlowsTheClientWithoutAFlag() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            for (int i = 0; i < IN_FLIGHT; i++) tick(f, SLOWED);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            f.selectHotbarSlot(1);
            f.selectHotbarSlot(0);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            for (int i = 0; i < MEAL; i++) {
                tick(f, SLOWED);
                assertUntouched(f, "tick " + i);
            }
        }
    }

    @Test
    void walkingOnAfterAChangeThereAndBackIsNotCorrected() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            for (int i = 0; i < IN_FLIGHT; i++) tick(f, SLOWED);
            tick(f, WALK);
            f.selectHotbarSlot(1);
            tick(f, WALK);
            f.selectHotbarSlot(0);
            assertWalksFreely(f, MEAL);
        }
    }

    /** Minecraft#handleKeybinds uses the item of each new slot while the key stays down. */
    @Test
    void theKeyHeldThroughAChangeThereAndBackStartsANewUse() throws Exception {
        try (var f = using(Hand.MAIN_HAND)) {
            for (int i = 0; i < IN_FLIGHT; i++) tick(f, SLOWED);
            f.selectHotbarSlot(1);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertWalksFreely(f, 4);
            f.selectHotbarSlot(0);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertTrue(f.player.clientItemUse.hasObligation());
            for (int i = 0; i < IN_FLIGHT; i++) {
                tick(f, SLOWED);
                assertUntouched(f, "use tick " + i);
            }
        }
    }

    private void assertWalksFreely(JavaTickFixture f, int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick(f, WALK);
            assertUntouched(f, "tick " + i);
        }
    }

    private static void assertUntouched(JavaTickFixture f, String tick) {
        assertFalse(corrected(f), tick);
        assertEquals(0, f.player.checkManager.getNoSlow().violations, tick);
        assertEquals(0, f.player.checkManager.getListener(InputKeys.class).violations, tick);
    }

    private void assertCorrectedWalkingOn(JavaTickFixture f) {
        assertTrue(f.player.clientItemUse.hasObligation());
        for (int i = 0; i < MEAL && !corrected(f); i++) tick(f, WALK);
        assertTrue(corrected(f) || f.player.checkManager.getNoSlow().violations > 0);
    }

    private static boolean corrected(JavaTickFixture f) {
        var setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
        return setback != null && !setback.isComplete();
    }

    private static void withheldSlot(JavaTickFixture f, int slot) {
        var packet = new ServerboundSetCarriedItem(slot);
        var event = f.event(ServerboundPackets.SET_CARRIED_ITEM, packet);
        new PacketPlayerDigging().onSetCarriedItem(event, f.player, packet);
        event.setCancelled(true);
        f.listener.onSetCarriedItem(event, f.player, packet);
    }

    private JavaTickFixture using(Hand hand) throws Exception {
        var f = new JavaTickFixture();
        f.fixture.registrar.register(
                routes -> f.listener.registerForwardingSendPackets(routes, PacketListenerPriority.LOW));
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        int slot = hand == Hand.OFF_HAND ? Inventory.SLOT_OFFHAND : Inventory.HOTBAR_OFFSET;
        storage.setItem(slot, ItemUtil.modelItems().stack("minecraft:golden_apple", 64));
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:iron_sword", 1));
        // The ticks run faster than the wall clock DumbTimer reads.
        var timer = f.player.checkManager.getListener(DumbTimer.class);
        JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", -1L);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", -1e18);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(FORWARD);
        press(f, hand);
        return f;
    }

    private static void press(JavaTickFixture f, Hand hand) {
        f.useItem(hand, 0, 0);
        ItemUseInventory.metadata(f.player, (byte) (hand == Hand.OFF_HAND ? 3 : 1));
    }

    /** Entity event 9 and its ping, unanswered. */
    private static int sendCompletion(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(f.player.entityID, (byte) 9);
        var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.ENTITY_EVENT, packet);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        var ping = (ClientboundPing) event.writesAfter().getLast().packet();
        event.tasksAfter().forEach(Runnable::run);
        return ping.id();
    }

    private void tick(JavaTickFixture f, double input) {
        z += velocity + input;
        velocity = (velocity + input) * FRICTION;
        f.tick(new Vec3(0.5, FLOOR_Y, z), true);
    }
}
