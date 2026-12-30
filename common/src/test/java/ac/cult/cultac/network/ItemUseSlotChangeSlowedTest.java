package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsB;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/** A client that LocalPlayer#modifyInput still slows after a slot change stopped its use on the server. */
class ItemUseSlotChangeSlowedTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;
    private static final int IN_FLIGHT = 6;
    // ClientItemUseState keeps an ended use's multiplier this long.
    private static final int ENDED = 11;
    /** Item#getUseDuration of a golden apple. */
    private static final int MEAL = 32;
    // And waits this long for the server's clear.
    private static final int STOPPED = 100;

    private double z;
    private double velocity;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void slowedTicksAfterTheSlotChangeAreAllowedUntilTheEndedUseRunsOut(ClientVersion version) throws Exception {
        try (var f = using(version, "iron_sword")) {
            press(f);
            for (int i = 0; i < 10; i++) tick(f);
            f.selectHotbarSlot(1);
            for (int i = 0; i < IN_FLIGHT; i++) {
                tick(f);
                assertAllowed(f, "before the clear, tick " + i);
            }
            ItemUseInventory.metadata(f.player, (byte) 0);
            assertRunsOut(f);
        }
    }

    /** LivingEntity#updatingUsingItem goes on with the same item in another slot until the client handles the clear. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theSameItemInTheNewSlotIsUsedOnUntilTheClear(ClientVersion version) throws Exception {
        try (var f = using(version, "golden_apple")) {
            press(f);
            for (int i = 0; i < 10; i++) tick(f);
            f.selectHotbarSlot(1);
            for (int i = 0; i < 40; i++) {
                tick(f);
                assertAllowed(f, "tick " + i);
            }
            ItemUseInventory.metadata(f.player, (byte) 0);
            assertRunsOut(f);
        }
    }

    /** LocalPlayer#onSyncedDataUpdated starts a use of the item now in the hand at a flag sent before the change. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aStartFlagInFlightStartsTheNewSlotsItem(ClientVersion version) throws Exception {
        try (var f = using(version, "iron_sword")) {
            f.useItem(Hand.MAIN_HAND, 0, 0);
            tick(f);
            f.selectHotbarSlot(1);
            ItemUseInventory.metadata(f.player, (byte) 1);
            for (int i = 0; i < IN_FLIGHT; i++) {
                tick(f);
                assertAllowed(f, "tick " + i);
            }
            ItemUseInventory.metadata(f.player, (byte) 0);
            assertRunsOut(f);
        }
    }

    /** A use the server never started has no clear: the stopped use ends on its own, and digging is no use. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aUseTheServerSendsNoFlagsForEnds(ClientVersion version) throws Exception {
        try (var f = using(version, "iron_sword")) {
            f.useItem(Hand.MAIN_HAND, 0, 0);
            int use = f.player.compensatedWorld.clientWireSequence();
            tick(f);
            answer(f, use);
            for (int i = 0; i < 3; i++) tick(f);
            f.selectHotbarSlot(1);
            // An apple left in the hotbar stays a use candidate of its own.
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET, SimItemStack.EMPTY);
            for (int i = 0; i < STOPPED / 2; i++) {
                tick(f);
                assertAllowed(f, "tick " + i);
            }
            f.dig(PlayerAction.START_DESTROY_BLOCK, new BlockPos(0, FLOOR_Y - 1, (int) Math.floor(z)), Direction.UP);
            assertEquals(0, f.player.checkManager.getListener(MultiActionsB.class).violations);
            answer(f, f.player.compensatedWorld.clientWireSequence());
            for (int i = STOPPED / 2; i < STOPPED - 1; i++) {
                tick(f);
                assertAllowed(f, "tick " + i);
            }
            assertRunsOut(f);
        }
    }

    private static void answer(JavaTickFixture f, int sequence) {
        var packet = new ClientboundBlockChangedAck(sequence);
        var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.BLOCK_CHANGED_ACK, packet);
        new BasePacketWorldReader().onBlockChangedAck(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private void assertRunsOut(JavaTickFixture f) {
        for (int i = 0; i < ENDED; i++) {
            tick(f);
            assertAllowed(f, "after the clear, tick " + i);
        }
        // A meal's slowdown ends with its own timer.
        for (int i = ENDED; i < MEAL + 3; i++) tick(f);
        assertTrue(inputKeys(f) > 0);
    }

    private static void assertAllowed(JavaTickFixture f, String tick) {
        assertEquals(0, inputKeys(f), tick);
        var setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
        assertFalse(setback != null && !setback.isComplete(), tick);
    }

    private static double inputKeys(JavaTickFixture f) {
        return f.player.checkManager.getListener(InputKeys.class).violations;
    }

    private JavaTickFixture using(ClientVersion version, String other) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.fixture.registrar.register(
                routes -> f.listener.registerForwardingSendPackets(routes, PacketListenerPriority.LOW));
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:golden_apple", 1));
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:" + other, 1));
        // The ticks run faster than the wall clock DumbTimer reads.
        var timer = f.player.checkManager.getListener(DumbTimer.class);
        JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", -1L);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", -1e18);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(FORWARD);
        return f;
    }

    private static void press(JavaTickFixture f) {
        f.useItem(Hand.MAIN_HAND, 0, 0);
        ItemUseInventory.metadata(f.player, (byte) 1);
    }

    private void tick(JavaTickFixture f) {
        z += velocity + SLOWED;
        velocity = (velocity + SLOWED) * FRICTION;
        f.tick(new Vec3(0.5, FLOOR_Y, z), true);
    }
}
