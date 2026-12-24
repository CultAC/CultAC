package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A main-hand use whose slowdown is not provable is corrected by the ItemUseDesync policy. The rejected movement is a
 * client tick, so each correction advances the anchor by one tick and a player who keeps moving unslowed still falls.
 */
class ItemUseDesyncSetbackTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final float AIR_SPEED = 0.02F;

    @Test
    void eachCorrectionOfAnUnslowedMainHandUseLetsAFallingPlayerFall() throws Exception {
        try (var f = new JavaTickFixture()) {
            // The correction's motion reaches KnockbackHandler through the send routes, as PacketManager registers them.
            f.fixture.registrar.register(
                    routes -> f.listener.registerForwardingSendPackets(routes, PacketListenerPriority.LOW));
            f.player.nettyScheduler.removeScheduler();
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            var shield = ItemUtil.modelItems().stack("minecraft:shield", 1);
            f.player.getInventory().inventory.setHeldItem(shield);
            Vec3 position = new Vec3(0.5, FLOOR_Y + 20, 0.5);
            Vec3 velocity = new Vec3(0, -0.5, 0);
            f.place(position, velocity);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            assertFalse(teleports.insideUnloadedChunk());
            f.input(NONE);
            position = position.add(velocity);
            assertTrue(JavaTickFixture.exact(f.tick(position, false)));
            velocity = new Vec3(0, (velocity.y - 0.08) * 0.98F, 0);

            f.player.clientItemUse.start(Hand.MAIN_HAND, shield, ClientItemUseState.duration(shield), true);
            f.input(FORWARD);
            double anchorY = position.y;
            for (int cycle = 0; cycle < 3; cycle++) {
                Vec3 unslowed = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, f.player.yRot));
                f.tick(position.add(unslowed), false);
                SetBackData setback = teleports.getRequiredSetBack();
                assertNotNull(setback, "cycle " + cycle + ": no correction");
                assertFalse(setback.isComplete(), "cycle " + cycle + ": no correction");
                position = setback.getTeleportData().getLocation();
                velocity = setback.getVelocity();
                assertTrue(
                        position.y < anchorY,
                        "cycle " + cycle + ": setback at y " + position.y + " did not fall below " + anchorY);
                anchorY = position.y;
                acceptInOrder(f);
            }
        }
    }

    /**
     * A server that puts another item in the used hand ends its use there (LivingEntity#updatingUsingItem), and so
     * does the client at its next tick, without a release or a living-flags update. The unslowed client is not
     * corrected.
     */
    @Test
    void aUseEndsWhenItsHandHoldsAnotherItem() throws Exception {
        try (var f = new JavaTickFixture()) {
            useBow(f, Hand.MAIN_HAND, ItemUtil.modelItems().stack("minecraft:bow", 1));
            serverSlots(f, Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:blaze_rod", 1));
            assertEquals(-1, firstCorrection(f, true));
            assertFalse(f.player.clientItemUse.hasObligation());
        }
    }

    /** The hand holds the used item again at the client's next tick, so LivingEntity#updatingUsingItem keeps the use. */
    @Test
    void aUseOutlivesAnotherItemReplacedBeforeTheNextTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            useBow(f, Hand.MAIN_HAND, ItemUtil.modelItems().stack("minecraft:bow", 1));
            serverSlots(
                    f,
                    Inventory.HOTBAR_OFFSET,
                    ItemUtil.modelItems().stack("minecraft:blaze_rod", 1),
                    ItemUtil.modelItems().stack("minecraft:bow", 1));
            assertTrue(firstCorrection(f, false) >= 0, "no correction");
            assertTrue(f.player.clientItemUse.hasObligation());
        }
    }

    /** ItemStack#isSameItem compares the item alone, so other components keep the use. */
    @Test
    void aUseOutlivesTheSameItemWithOtherComponents() throws Exception {
        try (var f = new JavaTickFixture()) {
            useBow(f, Hand.MAIN_HAND, ItemUtil.modelItems().stack("minecraft:bow", 1));
            var modelled = ItemUtil.modelItems().stack("minecraft:bow", 1);
            modelled.setComponent("minecraft:custom_model_data", CanonicalSnbt.parse("{floats:[7.0f]}"));
            serverSlots(f, Inventory.HOTBAR_OFFSET, modelled);
            assertTrue(firstCorrection(f, false) >= 0, "no correction");
            assertTrue(f.player.clientItemUse.hasObligation());
        }
    }

    /** An airborne player holding {@code bow} in {@code hand} whose use the client has certainly started. */
    private static void useBow(JavaTickFixture f, Hand hand, SimItemStack bow) {
        f.player.nettyScheduler.removeScheduler();
        if (hand == Hand.MAIN_HAND) f.player.getInventory().inventory.setHeldItem(bow);
        else f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, bow);
        f.place(new Vec3(0.5, FLOOR_Y + 200, 0.5), Vec3.ZERO);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.clientItemUse.start(hand, bow, ClientItemUseState.duration(bow), true);
    }

    /** The server sets {@code storageSlot} to each of {@code items}; the client handles all before its next tick. */
    private static void serverSlots(JavaTickFixture f, int storageSlot, SimItemStack... items) {
        int menuSlot = f.player.getInventory().inventory.menuSlotForStorage(storageSlot);
        for (SimItemStack item : items) {
            var slot = new InventoryPackets.Slot(0, 1, menuSlot, item);
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, slotType(), slot, false);
            f.player.getInventory().onContainerSetSlot(event, f.player, slot);
            event.tasksAfter().forEach(Runnable::run);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The first of 40 unslowed forward ticks that is corrected, or -1. */
    private static int firstCorrection(JavaTickFixture f, boolean requireExact) {
        SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
        Vec3 position = new Vec3(f.player.x, f.player.y, f.player.z);
        Vec3 velocity = Vec3.ZERO;
        f.input(FORWARD);
        for (int tick = 0; tick < 40; tick++) {
            Vec3 move = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, f.player.yRot));
            position = position.add(move);
            PredictionResult result = f.tick(position, false);
            SetBackData setback = teleports.getRequiredSetBack();
            if (setback != null && !setback.isComplete()) return tick;
            if (requireExact)
                assertTrue(JavaTickFixture.exact(result), "tick " + tick + ": " + JavaTickFixture.describe(result));
            velocity = new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private static PacketType<InventoryPackets.Slot> slotType() {
        return (PacketType<InventoryPackets.Slot>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == InventoryPackets.Slot.class)
                .findFirst()
                .orElseThrow();
    }

    /** A use the server does not hold and the client is not in: the client walks unslowed and sends no release. */
    @Test
    void aNoSlowSetbackEndsAUseTheServerDoesNotHold() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertFalse(walkUnslowed(f, (byte) 0), "still using");
            double violations = noSlow(f).getViolations();
            Vec3 position = f.player.getSetbackTeleportUtil()
                    .getRequiredSetBack()
                    .getTeleportData()
                    .getLocation();
            Vec3 velocity =
                    f.player.getSetbackTeleportUtil().getRequiredSetBack().getVelocity();
            Vec3 unslowed = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, f.player.yRot));
            var result = f.tick(position.add(unslowed), false);
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
            assertTrue(noSlow(f).getViolations() <= violations);
        }
    }

    @Test
    void aNoSlowSetbackLeavesAUseTheServerHolds() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertTrue(walkUnslowed(f, (byte) 3), "the use ended");
            double violations = noSlow(f).getViolations();
            Vec3 position = f.player.getSetbackTeleportUtil()
                    .getRequiredSetBack()
                    .getTeleportData()
                    .getLocation();
            Vec3 velocity =
                    f.player.getSetbackTeleportUtil().getRequiredSetBack().getVelocity();
            Vec3 unslowed = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, f.player.yRot));
            f.tick(position.add(unslowed), false);
            assertTrue(noSlow(f).getViolations() > violations);
        }
    }

    /** Falls forward at full input with an off-hand shield raised until NoSlow set back; whether it is still raised. */
    private static boolean walkUnslowed(JavaTickFixture f, byte serverFlags) {
        f.fixture.registrar.register(
                routes -> f.listener.registerForwardingSendPackets(routes, PacketListenerPriority.LOW));
        f.fixture.registrar.register(routes ->
                routes.registerSendListener(PacketListenerPriority.HIGH, new PacketSelfMetadataListener()));
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        noSlow(f).setEnabled(true);
        var shield = ItemUtil.modelItems().stack("minecraft:shield", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, shield);
        f.player.serverSentSelfLivingFlags =
                EntityMetadata.Entry.byteValue(WatchableIndexUtil.LIVING_ENTITY_FLAGS, serverFlags);
        Vec3 position = new Vec3(0.5, FLOOR_Y + 60, 0.5);
        Vec3 velocity = new Vec3(0, -0.5, 0);
        f.place(position, velocity);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
        position = position.add(velocity);
        assertTrue(JavaTickFixture.exact(f.tick(position, false)));
        velocity = new Vec3(0, (velocity.y - 0.08) * 0.98F, 0);
        f.player.clientItemUse.start(Hand.OFF_HAND, shield, ClientItemUseState.duration(shield), true);
        f.input(FORWARD);
        SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
        for (int tick = 0; tick < 20; tick++) {
            Vec3 moved = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, AIR_SPEED, f.player.yRot));
            position = position.add(moved);
            f.tick(position, false);
            SetBackData setback = teleports.getRequiredSetBack();
            if (setback != null && !setback.isComplete()) {
                acceptInOrder(f);
                return f.player.clientItemUse.definitelyUsing();
            }
            velocity = new Vec3(moved.x * 0.91F, (moved.y - 0.08) * 0.98F, moved.z * 0.91F);
        }
        throw new AssertionError("no setback, violations " + noSlow(f).getViolations());
    }

    private static NoSlow noSlow(JavaTickFixture f) {
        return f.player.checkManager.getListener(NoSlow.class);
    }

    /** The client handles every sent packet in order, accepting each teleport where it puts it. */
    private static void acceptInOrder(JavaTickFixture f) {
        SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
        TeleportData pending;
        while ((pending = teleports.pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 target = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(), new Vec3d(target.x, target.y, target.z), 0, 0);
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(teleports.pendingTeleports.peek() != pending, "not accepted: " + target);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(teleports.getRequiredSetBack().isComplete());
    }
}
