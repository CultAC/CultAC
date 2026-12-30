package ac.cult.cultac.checks.impl.movement.timer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollisionTest;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseAnalyzer;
import ac.cult.cultac.events.packets.listeners.PacketPlayerCooldown;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundCooldown;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.CollideAxisData.CollideResult;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import ac.cult.cultac.utils.math.Vec3;
import com.google.gson.JsonParser;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ItemUseBurstTest {
    private static final long TICK = 50_000_000L;
    private static final byte USING_MAIN_HAND = 1;
    private static final byte USING_OFF_HAND = 3;
    private static final int HOTBAR_0 = Inventory.HOTBAR_OFFSET;

    @Test
    void tickPeriodMatchesTheClientRateClampAndFloatRounding() {
        assertEquals(1_000_000_000L, ItemUseBurst.periodNanos(0, false));
        assertEquals(1_000_000_000L, ItemUseBurst.periodNanos(-10, false));
        assertEquals(50_000_000L, ItemUseBurst.periodNanos(200, false));
        assertEquals(50_000_000L, ItemUseBurst.periodNanos(5, true));
        long nativeNanos = (long) (1_000_000_000D / 6.0F);
        assertEquals((long) (((float) nativeNanos / 1_000_000F) * 1_000_000D), ItemUseBurst.periodNanos(6, false));
    }

    @Test
    void slowedTicksForTheWholeConsumptionAreNotFlagged() {
        run(f -> {
            f.start();
            f.ticks(32);
            f.check.serverComplete(null);
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void consumingWithoutClaimingTheServersUseTicksIsFlaggedAndSetBack() {
        run(f -> {
            f.start();
            f.now.addAndGet(32 * TICK);
            f.check.serverComplete(null);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aClickTheServerAcceptsEndsTheUseAfterTheLastHeldTick() {
        run(f -> {
            f.start();
            f.ticks(5);
            f.clickAppleOut();
            // A forwarded click is only a claim the server accepted silently; it proves nothing.
            f.inventory().onClickForwarded(f.click());
            f.ticks(1);
            f.now.addAndGet(40 * TICK);
            // The server's own clear confirms the local stop.
            f.check.serverFlags((byte) 0, null);
            assertEquals(0, f.check.violations);
            assertFalse(f.check.tracking());
        });
    }

    @Test
    void theServerSendingTheItemBackKeepsTheUseCharged() {
        run(f -> {
            f.start();
            f.ticks(5);
            f.clickAppleOut();
            f.ticks(1);
            // ServerGamePacketListenerImpl#handleContainerClick corrects a rejected claim.
            var slot = new InventoryPackets.Slot(0, 1, HOTBAR_0, f.apple.copy());
            f.inventory().onContainerSetSlot(f.send(slot), f.original, slot);
            f.now.addAndGet(40 * TICK);
            // A later stop (another click) cannot confirm the refuted one.
            f.check.serverFlags((byte) 0, null);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aClickCultCancelledKeepsTheUseCharged() {
        run(f -> {
            f.start();
            f.ticks(5);
            f.clickAppleOut();
            f.ticks(1);
            // The server never saw the click, so a later clear cannot confirm it.
            f.inventory().resyncCancelledClick(f.click());
            f.now.addAndGet(40 * TICK);
            f.check.serverFlags((byte) 0, null);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void releasingUsesTheServerStartedNeverAddsUpToAFlag() {
        // The release of an unheld server-started use arrives 145 ms after its flag with two tick ends between: it
        // is sent at the client's next tick.
        run(f -> {
            f.inventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, f.apple.copy());
            for (int i = 0; i < 40; i++) {
                long flag = f.now.get();
                f.check.serverFlags(USING_OFF_HAND, null);
                f.now.set(flag + 45_000_000L);
                f.check.onPlayerTickEnd(null);
                f.now.set(flag + 95_000_000L);
                f.check.onPlayerTickEnd(null);
                f.now.set(flag + 145_000_000L);
                f.check.onPlayerAction(null, f.player, f.release());
                f.check.serverFlags((byte) 2, null);
                f.ticks(20);
            }
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void theServerRefillingAHandItEmptiedResendsItsUseFlagsBehindTheRefill() {
        run(f -> {
            f.start();
            f.ticks(2);
            // A kit reload empties and refills the used hand between two server entity
            // ticks. The refill is sent before the client's empty-handed tick reaches the server.
            f.serverSlot(SimItemStack.EMPTY);
            var refill = f.serverSlot(f.apple.copy());
            // The flags restart the use only once the client holds the item again.
            verify(f.player, never()).resyncItemUse();
            refill.getTasksAfterSend().forEach(Runnable::run);
            verify(f.player).resyncItemUse();
            // LivingEntity#updatingUsingItem stopped the client on the emptied hand.
            f.clickAppleOut();
            f.ticks(1);
            // It restarts on the flags and Minecraft#handleKeybinds releases an unheld use on its next tick.
            f.check.onPlayerAction(null, f.player, f.release());
            f.ticks(30);
            assertEquals(0, f.check.violations);
            assertFalse(f.check.tracking());
        });
    }

    @Test
    void aUseTheServerStartedIsFlaggedWhenItsTicksAreNeverClaimed() {
        run(f -> {
            f.inventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, f.apple.copy());
            f.check.serverFlags(USING_OFF_HAND, null);
            f.now.addAndGet(32 * TICK);
            f.check.serverComplete(null);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aClientThatIgnoresTheResentUseFlagsStillOwesTheUse() {
        run(f -> {
            f.start();
            f.ticks(2);
            f.serverSlot(SimItemStack.EMPTY);
            f.serverSlot(f.apple.copy()).getTasksAfterSend().forEach(Runnable::run);
            verify(f.player).resyncItemUse();
            f.clickAppleOut();
            f.now.addAndGet(30 * TICK);
            f.check.serverComplete(null);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aSlotRepeatingTheHeldItemResendsNoUseFlags() {
        run(f -> {
            f.start();
            f.ticks(2);
            f.serverSlot(f.apple.copy()).getTasksAfterSend().forEach(Runnable::run);
            verify(f.player, never()).resyncItemUse();
        });
    }

    @Test
    void theServerCorrectingARefusedClickResendsItsUseFlags() {
        run(f -> {
            f.start();
            f.ticks(2);
            // No tick end has shown the emptied hand yet.
            f.clickAppleOut();
            f.serverSlot(f.apple.copy()).getTasksAfterSend().forEach(Runnable::run);
            verify(f.player).resyncItemUse();
        });
    }

    /**
     * Taps of a stack in the main hand: each press arrives, the server's use flag is sent a millisecond later at
     * proof {@code 100 + i}, the client acknowledges it one round trip after the press and then claims four slowed
     * ticks before its release.
     */
    private static void roundTripTaps(Fixture f, SimItemStack stack, int taps) {
        f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, stack);
        for (int i = 0; i < taps; i++) roundTripTap(f, i);
    }

    private static void roundTripTap(Fixture f, int i) {
        long press = f.now.get();
        f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, i + 1, 0, 0));
        f.now.set(press + 1_000_000L);
        f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100 + i, null));
        f.now.set(press + 3 * TICK);
        f.check.acknowledge(100 + i);
        f.ticks(4);
        f.check.onPlayerAction(null, f.player, f.release());
        f.check.serverFlags((byte) 0, null);
        f.ticks(10);
    }

    /**
     * {@link #roundTripTap}s, each pressed after a click Cult cancelled left {@code left} in the client-view hand;
     * the server's hand keeps the apple.
     */
    private static void cancelledClickTaps(Fixture f, SimItemStack left, int taps) {
        for (int i = 0; i < taps; i++) {
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, left.copy());
            f.inventory()
                    .resyncCancelledClick(new InventoryClick(
                            0, 0, HOTBAR_0, 0, WindowClickType.PICKUP, Map.of(HOTBAR_0, left.copy()), f.apple.copy()));
            roundTripTap(f, i);
        }
    }

    @Test
    void pressesWithAHandViewACancelledClickEmptiedOweTheRoundTrip() {
        // Minecraft#startUseItem sends ServerboundUseItem only for a non-empty hand.
        run(f -> {
            cancelledClickTaps(f, SimItemStack.EMPTY, 20);
            assertTrue(f.check.violations > 0);
        });
    }

    @Test
    void pressesOfAStackThatStartsNoUseStartAtTheFlag() {
        // A stick starts no use on the client until the flag.
        run(f -> {
            cancelledClickTaps(f, ItemUtil.modelItems().stack("minecraft:stick", 1), 20);
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void tapsOfAStackTheServerMakesUsableOnUseAreChargedFromTheirProof() {
        run(f -> {
            roundTripTaps(f, ItemUtil.modelItems().stack("minecraft:stone_sword", 1), 20);
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void tapsOfAStackThatStartsAtThePressStillOweTheRoundTrip() {
        run(f -> {
            roundTripTaps(f, f.apple.copy(), 20);
            assertTrue(f.check.violations > 0);
        });
    }

    /**
     * Presses of an off hand shield whose cooldown the server cleared about 100 ms earlier: the client's answer to the
     * clear arrives 20 ms after the press when it had not answered yet, and the use flag, sent 45 ms after the press, is
     * answered one round trip of 130 ms later. The client claims a slowed tick for each that ends after that answer if
     * {@code slows}, and releases.
     */
    private static void pressesOnAClearedCooldown(Fixture f, boolean answered, boolean slows, int presses) {
        SimItemStack shield = ItemUtil.modelItems().stack("minecraft:shield", 1);
        f.inventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, shield);
        var cooldowns = f.player.checkManager.getCompensatedCooldown();
        for (int i = 0; i < presses; i++) {
            cooldowns.addCooldown("minecraft:shield", 100, 0);
            if (answered) cooldowns.addCooldown("minecraft:shield", 0, 0);
            long press = f.now.get();
            f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.OFF_HAND, i + 1, 0, 0));
            f.now.set(press + 20_000_000L);
            cooldowns.addCooldown("minecraft:shield", 0, 0);
            f.now.set(press + 45_000_000L);
            f.check.serverFlags(USING_OFF_HAND, new CultPlayer.TrackedTransaction(100 + i, null));
            f.unslowedTicks(2);
            f.now.set(press + 175_000_000L);
            f.check.acknowledge(100 + i);
            if (slows) f.ticks(6);
            else f.unslowedTicks(6);
            f.check.onPlayerAction(null, f.player, f.release());
            f.check.serverFlags((byte) 0, null);
            f.ticks(10);
        }
    }

    @Test
    void aShieldStillOnTheClientsCooldownAtThePressStartsAtTheFlag() {
        run(f -> {
            pressesOnAClearedCooldown(f, false, true, 20);
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void aShieldTheClientKnowsIsOffCooldownOwesTheTicksFromThePress() {
        run(f -> {
            pressesOnAClearedCooldown(f, true, true, 20);
            assertTrue(f.check.violations > 0);
        });
    }

    @Test
    void aShieldStillOnTheClientsCooldownOwesTheTicksFromTheFlag() {
        run(f -> {
            pressesOnAClearedCooldown(f, false, false, 5);
            assertTrue(f.check.violations > 0);
        });
    }

    /** ClientboundCooldown for the shield, which the client handles with its answer to {@code proof}. */
    private static void sendCooldown(Fixture f, int ticks, int proof) {
        var packet = new ClientboundCooldown("minecraft:shield", ticks);
        var event = new PacketSendEvent<>(
                f.original.user, ConnectionPhase.PLAY, ClientboundPackets.COOLDOWN, packet, false);
        doReturn(new CultPlayer.TrackedTransaction(proof, null)).when(f.player).appendTrailingProofTransaction(event);
        new PacketPlayerCooldown().onCooldown(event, f.player, packet);
    }

    private static void answer(Fixture f, int proof) {
        f.player.lastTransactionReceived.set(proof);
        f.player.latencyUtils.handleNettySyncTransaction(proof);
        f.check.acknowledge(proof);
    }

    @Test
    void theAnswerToTheServersClearEndsTheClientsCooldown() {
        for (boolean answersFirst : new boolean[] {false, true}) {
            run(f -> {
                f.inventory()
                        .inventory
                        .getInventoryStorage()
                        .setItem(Inventory.SLOT_OFFHAND, ItemUtil.modelItems().stack("minecraft:shield", 1));
                for (int i = 0; i < 20; i++) {
                    int proof = 1 + 3 * i;
                    sendCooldown(f, 100, proof);
                    answer(f, proof);
                    sendCooldown(f, 0, proof + 1);
                    if (answersFirst) answer(f, proof + 1);
                    long press = f.now.get();
                    f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.OFF_HAND, i + 1, 0, 0));
                    if (!answersFirst) answer(f, proof + 1);
                    f.check.serverFlags(USING_OFF_HAND, new CultPlayer.TrackedTransaction(proof + 2, null));
                    f.now.set(press + 3 * TICK);
                    answer(f, proof + 2);
                    f.ticks(6);
                    f.check.onPlayerAction(null, f.player, f.release());
                    f.check.serverFlags((byte) 0, null);
                    f.ticks(10);
                }
                assertEquals(answersFirst, f.check.violations > 0);
            });
        }
    }

    @Test
    void aUseOnACooldownNobodyClearedIsChargedInFull() {
        run(f -> {
            f.player.checkManager.getCompensatedCooldown().addCooldown("minecraft:golden_apple", 100, 0);
            consumedBeforeTheStartIsAcknowledged(f);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    /** LivingEntity#onEquippedItemBroken's entity event for the main hand. */
    private static void mainHandBreaks(Fixture f) {
        var packet = new ClientboundEntityEvent(f.original.entityID, (byte) 47);
        f.original.packetEntityReplication.onEntityEvent(
                new PacketSendEvent<>(
                        f.original.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false),
                f.original,
                packet);
    }

    /**
     * A blocking sword that breaks after ten slowed ticks. The client loses it with the hand's empty slot a round trip
     * later and moves unslowed; the server's use flag stays set until a release, long after.
     */
    private static void blockUntilTheSwordBreaks(Fixture f, Runnable beforeTheBreak) {
        f.blockingUse(f.sword(null));
        f.serverSlot(f.sword(null));
        f.ticks(10);
        beforeTheBreak.run();
        mainHandBreaks(f);
        f.serverSlot(SimItemStack.EMPTY);
        int proof = f.original.lastTransactionSent.get() + 1;
        f.ticks(2);
        f.clickAppleOut();
        f.check.acknowledge(proof);
        f.unslowedTicks(40);
    }

    @Test
    void aUseWhoseItemBrokeEndsAtTheBreakThoughTheServersFlagStays() {
        run(f -> {
            blockUntilTheSwordBreaks(f, () -> {});
            // Repeated self data carries the flag that stayed set.
            for (int i = 0; i < 20; i++) {
                f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(500 + i, null));
                f.check.acknowledge(500 + i);
                f.unslowedTicks(1);
            }
            f.check.onPlayerAction(null, f.player, f.release());
            f.check.serverFlags((byte) 0, null);
            f.ticks(2);
            assertEquals(0, f.check.violations);
        });
    }

    @Test
    void aUseAfterTheBrokenOnesFlagClearedOwesItsTime() {
        run(f -> {
            blockUntilTheSwordBreaks(f, () -> {});
            f.check.onPlayerAction(null, f.player, f.release());
            f.check.serverFlags((byte) 0, null);
            f.serverSlot(f.sword(null));
            f.blockingUse(f.sword(null));
            f.unslowedTicks(20);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aBreakAfterAContainerClickLeavesTheUseOwed() {
        run(f -> {
            blockUntilTheSwordBreaks(f, () -> f.inventory().onClickForwarded(f.click()));
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aBreakOfAnItemPickedIntoTheSelectedSlotLeavesTheUseOwed() {
        run(f -> {
            f.check.serverHeldSlot(0);
            f.ticks(1);
            f.blockingUse(f.sword(null));
            f.serverSlot(f.sword(null));
            f.ticks(10);
            // Inventory#pickSlot swaps into the selected slot; each pick sends that slot number and the changed slots.
            f.check.serverHeldSlot(0);
            f.serverSlot(f.sword(null));
            mainHandBreaks(f);
            f.check.serverHeldSlot(0);
            f.serverSlot(SimItemStack.EMPTY);
            f.check.serverHeldSlot(0);
            f.serverSlot(f.sword(null));
            f.check.acknowledge(f.original.lastTransactionSent.get() + 1);
            f.unslowedTicks(40);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
        });
    }

    /** A plugin uses the item in the hand for the player and takes it, before or behind the server's use flag. */
    private static void pluginTakesTheUsedItem(Fixture f, boolean flagFirst) {
        f.serverSlot(f.sword(null));
        f.ticks(10);
        int proof = f.original.lastTransactionSent.get() + 1;
        if (!flagFirst) f.serverSlot(SimItemStack.EMPTY);
        f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(proof, null));
        if (flagFirst) f.serverSlot(SimItemStack.EMPTY);
        f.unslowedTicks(2);
        f.clickAppleOut();
        f.check.acknowledge(proof + 1);
        f.unslowedTicks(40);
    }

    @Test
    void aUseThePluginThatStartedItLeftWithoutAnItemOwesNothing() {
        for (boolean flagFirst : new boolean[] {false, true}) {
            run(f -> {
                pluginTakesTheUsedItem(f, flagFirst);
                f.check.onPlayerAction(null, f.player, f.release());
                f.check.serverFlags((byte) 0, null);
                f.ticks(2);
                assertEquals(0, f.check.violations, "flag first " + flagFirst);
            });
        }
    }

    @Test
    void aPressedUseAfterAPluginTookTheItemOwesItsTime() {
        for (boolean flagFirst : new boolean[] {false, true}) {
            run(f -> {
                pluginTakesTheUsedItem(f, flagFirst);
                f.serverSlot(f.sword(null));
                f.check.serverFlags((byte) 0, null);
                f.blockingUse(f.sword(null));
                f.unslowedTicks(20);
                f.check.onPlayerAction(null, f.player, f.release());
                assertEquals(1, f.check.violations, "flag first " + flagFirst);
            });
        }
    }

    @Test
    void aUseThatGoesOnWithTheItemPutBackOwesItsTime() {
        run(f -> {
            f.serverSlot(f.sword(null));
            f.ticks(10);
            f.check.serverFlags(
                    USING_MAIN_HAND, new CultPlayer.TrackedTransaction(f.original.lastTransactionSent.get() + 1, null));
            f.serverSlot(SimItemStack.EMPTY);
            f.serverSlot(f.sword(null));
            f.check.acknowledge(f.original.lastTransactionSent.get() + 1);
            f.unslowedTicks(40);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void anEmptySlotWithoutABreakOrABreakWithoutAnEmptySlotLeavesTheUseOwed() {
        for (boolean breaks : new boolean[] {false, true}) {
            run(f -> {
                f.blockingUse(f.sword(null));
                f.serverSlot(f.sword(null));
                f.ticks(10);
                if (breaks) mainHandBreaks(f);
                else f.serverSlot(SimItemStack.EMPTY);
                f.check.acknowledge(f.original.lastTransactionSent.get() + 1);
                f.unslowedTicks(40);
                f.check.onPlayerAction(null, f.player, f.release());
                assertEquals(1, f.check.violations);
            });
        }
    }

    @Test
    void aBreakWhileAnItemWithoutDurabilityIsUsedLeavesTheUseOwed() {
        run(f -> {
            f.serverSlot(f.apple.copy());
            f.start();
            f.ticks(10);
            mainHandBreaks(f);
            f.serverSlot(SimItemStack.EMPTY);
            f.check.acknowledge(f.original.lastTransactionSent.get() + 1);
            f.unslowedTicks(22);
            f.check.serverComplete(null);
            assertEquals(1, f.check.violations);
        });
    }

    /**
     * Two short uses and then a held one, all pressed within one round trip of ten ticks. Their flags reach the client
     * during the held use: a clear stops it (LocalPlayer#onSyncedDataUpdated) and the next start restarts it.
     */
    private static void heldUseUnderStaleFlags(Fixture f, boolean obeysTheStarts) {
        // The tick each packet of the server is sent in, and whether it starts a use; the client handles it ten later.
        int[] ticks = {0, 3, 4, 6, 8, 10};
        boolean[] starts = {false, true, false, true, false, true};
        int[] presses = {2, 5, 9};
        int[] releases = {3, 7};
        boolean using = false;
        for (int tick = 0; tick < 30; tick++) {
            for (int i = 0; i < ticks.length; i++) {
                if (ticks[i] + 10 == tick) {
                    f.check.acknowledge(700 + i);
                    using = starts[i] && obeysTheStarts;
                }
            }
            for (int i = 0; i < presses.length; i++) {
                if (presses[i] != tick) continue;
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, i + 1, 0, 0));
                using = true;
            }
            for (int release : releases) {
                if (release != tick) continue;
                f.check.onPlayerAction(null, f.player, f.release());
                using = false;
            }
            for (int i = 0; i < ticks.length; i++)
                if (ticks[i] == tick)
                    f.check.serverFlags(
                            starts[i] ? USING_MAIN_HAND : (byte) 0,
                            new CultPlayer.TrackedTransaction(700 + i, null));
            if (using) f.ticks(1);
            else f.unslowedTicks(1);
        }
        f.check.onPlayerAction(null, f.player, f.release());
        f.check.serverFlags((byte) 0, null);
        f.ticks(1);
    }

    @Test
    void everyStaleFlagOfAnEarlierUseStopsOrRestartsTheHeldOne() {
        run(f -> {
            for (int i = 0; i < 8; i++) heldUseUnderStaleFlags(f, true);
            assertEquals(0, f.check.violations);
        });
    }

    @Test
    void aClientThatStaysUnslowedPastTheStaleStartsOwesTheUse() {
        run(f -> {
            for (int i = 0; i < 2; i++) heldUseUnderStaleFlags(f, false);
            assertTrue(f.check.violations > 0);
        });
    }

    /**
     * A server that ends and restarts the use with its flags every six ticks, one round trip, for the press the client
     * sends each time it processed them: the client is slowed throughout.
     */
    private static void flagRestarts(Fixture f, int restarts, Runnable tick) {
        f.serverSlot(f.apple.copy());
        for (int i = 0; i < restarts; i++) {
            f.check.serverFlags((byte) 0, new CultPlayer.TrackedTransaction(1000 + 2 * i, null));
            f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(1001 + 2 * i, null));
            for (int j = 0; j < 5; j++) tick.run();
            f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, i + 1, 0, 0));
            tick.run();
            f.check.acknowledge(1000 + 2 * i);
            f.check.acknowledge(1001 + 2 * i);
        }
    }

    @Test
    void aSlowedClientOwesNothingForAUseTheServersFlagsKeepRestarting() {
        run(f -> {
            flagRestarts(f, 20, () -> f.ticks(1));
            assertEquals(0, f.check.violations);
        });
    }

    @Test
    void anUnslowedClientOwesAUseTheServersFlagsKeepRestarting() {
        run(f -> {
            flagRestarts(f, 20, () -> f.unslowedTicks(1));
            assertTrue(f.check.violations > 0);
        });
    }

    private static final int ROUND_TRIP = 5;

    /**
     * A finished first use whose event 9 is under way when the client presses its last apple. The client answers the
     * event {@code answerAfter} ticks later and its hand is then empty (LivingEntity#completeUsingItem). The server's
     * flag for the new use is sent one tick after the press.
     */
    private static void eventFinishesTheNextUse(Fixture f, int answerAfter) {
        f.serverSlot(f.apple.copy());
        f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, f.apple.copy());
        f.start();
        f.ticks(32);
        f.check.serverComplete(new CultPlayer.TrackedTransaction(200, null));
        f.check.serverFlags((byte) 0, null);
        f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2, 0, 0));
        f.ticks(1);
        if (answerAfter > 1) f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(201, null));
        f.ticks(answerAfter - 1);
        f.check.acknowledge(200);
        f.clickAppleOut();
        f.check.clientCompleted(f.apple, SimItemStack.EMPTY);
        if (answerAfter > 1) f.check.flagsResent(new CultPlayer.TrackedTransaction(202, null));
        else f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(202, null));
    }

    /** The client handles the returned item and the flag behind it. */
    private static void itemReturns(Fixture f) {
        f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, f.apple.copy());
        f.check.acknowledge(201);
        f.check.acknowledge(202);
    }

    private static void finish(Fixture f) {
        f.check.serverComplete(null);
        f.check.serverFlags((byte) 0, null);
        f.ticks(5);
    }

    @Test
    void theNextUseRestartsWhenItsItemReturns() {
        for (int answerAfter : new int[] {1, ROUND_TRIP}) {
            run(f -> {
                for (int i = 1; i <= 10; i++) {
                    eventFinishesTheNextUse(f, answerAfter);
                    verify(f.player, times(i)).resyncItemUse();
                    f.unslowedTicks(answerAfter);
                    itemReturns(f);
                    f.ticks(32 - 2 * answerAfter);
                    finish(f);
                }
                assertEquals(0, f.check.violations);
            });
        }
    }

    /**
     * The client's packets stall on their way right behind the press. It finishes the new use at the event meanwhile and
     * walks on with an empty hand, so its answer arrives late and its ticks with it.
     */
    private static void eventFinishesTheNextUseOnAStalledConnection(Fixture f, int stall) {
        f.serverSlot(f.apple.copy());
        f.start();
        f.ticks(32);
        f.check.serverComplete(new CultPlayer.TrackedTransaction(200, null));
        f.check.serverFlags((byte) 0, null);
        f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2, 0, 0));
        f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(201, null));
        f.now.addAndGet(stall * TICK);
        f.check.acknowledge(200);
        f.clickAppleOut();
        f.check.clientCompleted(f.apple, SimItemStack.EMPTY);
        f.check.flagsResent(new CultPlayer.TrackedTransaction(202, null));
        for (int i = 0; i < stall; i++) {
            f.now.addAndGet(-TICK);
            f.unslowedTicks(1);
        }
    }

    @Test
    void anItemLostOnAStalledConnectionReturns() {
        run(f -> {
            for (int i = 0; i < 5; i++) {
                eventFinishesTheNextUseOnAStalledConnection(f, 20);
                f.unslowedTicks(1);
                itemReturns(f);
                f.ticks(11);
                finish(f);
            }
            assertEquals(0, f.check.violations);
        });
    }

    @Test
    void ticksPastTheAnswerToTheReturnedItemOnAStalledConnectionAreFlagged() {
        run(f -> {
            eventFinishesTheNextUseOnAStalledConnection(f, 12);
            itemReturns(f);
            f.unslowedTicks(20);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void unslowedTicksAfterTheItemReturnedAreFlagged() {
        run(f -> {
            eventFinishesTheNextUse(f, ROUND_TRIP);
            f.unslowedTicks(ROUND_TRIP);
            itemReturns(f);
            f.unslowedTicks(32 - 2 * ROUND_TRIP);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aClientThatNeverAnswersTheReturnedItemIsFlagged() {
        run(f -> {
            eventFinishesTheNextUse(f, ROUND_TRIP);
            f.unslowedTicks(32 - ROUND_TRIP);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void unslowedTicksBeforeTheClientAnswersTheEventAreFlagged() {
        run(f -> {
            f.serverSlot(f.apple.copy());
            f.start();
            f.ticks(32);
            f.check.serverComplete(new CultPlayer.TrackedTransaction(200, null));
            f.check.serverFlags((byte) 0, null);
            f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2, 0, 0));
            f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(201, null));
            f.unslowedTicks(16);
            f.check.acknowledge(200);
            f.clickAppleOut();
            f.check.clientCompleted(f.apple, SimItemStack.EMPTY);
            f.unslowedTicks(16);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void anEventThatLeavesTheUsedItemInTheHandReturnsNothing() {
        run(f -> {
            var apples = ItemUtil.modelItems().stack("minecraft:golden_apple", 2);
            f.serverSlot(apples);
            f.start();
            f.ticks(32);
            f.check.serverComplete(new CultPlayer.TrackedTransaction(200, null));
            f.check.serverFlags((byte) 0, null);
            f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2, 0, 0));
            f.check.acknowledge(200);
            f.check.clientCompleted(apples, SimItemStack.EMPTY);
            verify(f.player, never()).resyncItemUse();
        });
    }

    @Test
    void aHandTheClientEmptiedItselfBeforeTheEventOwesTheUse() {
        run(f -> {
            f.serverSlot(f.apple.copy());
            f.start();
            f.ticks(32);
            f.check.serverComplete(new CultPlayer.TrackedTransaction(200, null));
            f.check.serverFlags((byte) 0, null);
            f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2, 0, 0));
            f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(201, null));
            f.clickAppleOut();
            f.check.acknowledge(200);
            f.check.clientCompleted(SimItemStack.EMPTY, SimItemStack.EMPTY);
            verify(f.player, never()).resyncItemUse();
            f.now.addAndGet(32 * TICK);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void theFirstSlotChangeOfTheConnectionEndsTheUse() {
        run(f -> {
            f.start();
            f.ticks(10);
            // PacketPlayerDigging takes the claimed slot ahead of the checks.
            f.player.packetStateData.lastSlotSelected = 1;
            f.check.onSetCarriedItem(null, f.player, new ServerboundSetCarriedItem(1));
            f.unslowedTicks(40);
            f.check.serverFlags((byte) 0, null);
            assertEquals(0, f.check.violations);
        });
    }

    @Test
    void theSameSlotAgainLeavesTheUseOwed() {
        run(f -> {
            f.start();
            f.ticks(10);
            f.check.onSetCarriedItem(null, f.player, new ServerboundSetCarriedItem(0));
            f.unslowedTicks(40);
            f.check.serverFlags((byte) 0, null);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void theRepressOfACrossbowTheClientStillSawChargedPaysFromItsPress() {
        run(f -> {
            var crossbow = ItemUtil.modelItems().stack("minecraft:crossbow", 1);
            var charged = crossbow.copy();
            charged.components(charged.components()
                    .with("minecraft:charged_projectiles", JsonParser.parseString("[{\"id\":\"minecraft:arrow\"}]")));
            for (int i = 0; i < 10; i++) {
                f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, charged.copy());
                long press = f.now.get();
                // The client shoots its charged crossbow; the server, already uncharged, starts charging.
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2 * i + 1, 0, 0));
                f.now.set(press + 1_000_000L);
                f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100 + i, null));
                // The uncharged slot reaches the client, whose next press starts charging there.
                f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, crossbow.copy());
                f.now.set(press + 4 * TICK);
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2 * i + 2, 0, 0));
                f.check.acknowledge(100 + i);
                f.ticks(25);
                f.check.onPlayerAction(null, f.player, f.release());
                f.check.serverFlags((byte) 0, null);
                f.ticks(10);
            }
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    /**
     * A press of the main hand, confirmed by the flag at proof 100; the client claims no tick while the server
     * completes the use with proof 101, and acknowledges both proofs only afterwards.
     */
    private static void consumedBeforeTheStartIsAcknowledged(Fixture f) {
        long press = f.now.get();
        f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 1, 0, 0));
        f.now.set(press + 1_000_000L);
        f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100, null));
        f.now.set(press + 32 * TICK);
        f.check.serverComplete(new CultPlayer.TrackedTransaction(101, null));
        f.check.acknowledge(100);
        f.check.acknowledge(101);
    }

    @Test
    void aHandViewHeldStaleByAnUnacknowledgedSlotStillOwesTheUse() {
        run(f -> {
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, SimItemStack.EMPTY);
            // The server fills the hand; the client view takes it only at the slot's proof, which is held.
            f.heldServerSlot(f.apple.copy());
            consumedBeforeTheStartIsAcknowledged(f);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aHandViewEmptiedByACancelledClickStillOwesTheUse() {
        run(f -> {
            // The click is mirrored at once; its correction waits on the client's acknowledgement.
            f.clickAppleOut();
            f.inventory().resyncCancelledClick(f.click());
            consumedBeforeTheStartIsAcknowledged(f);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aHandViewThatStartsAtThePressOwesTheSameUse() {
        run(f -> {
            consumedBeforeTheStartIsAcknowledged(f);
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aClientThatStartsAtTheFlagAndStaysSlowedOwesNothing() {
        run(f -> {
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, SimItemStack.EMPTY);
            f.heldServerSlot(f.apple.copy());
            for (int i = 0; i < 10; i++) {
                long press = f.now.get();
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, i + 1, 0, 0));
                f.now.set(press + 1_000_000L);
                f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100 + 2 * i, null));
                f.now.set(press + 3 * TICK);
                f.check.acknowledge(100 + 2 * i);
                f.ticks(29);
                f.check.serverComplete(new CultPlayer.TrackedTransaction(101 + 2 * i, null));
                f.ticks(3);
                f.check.acknowledge(101 + 2 * i);
                f.check.serverFlags((byte) 0, null);
                f.ticks(10);
            }
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void slowedDiagonalTicksAgainstAWallOweNothing() {
        run(f -> {
            f.start();
            for (int i = 0; i < 24; i++) {
                f.check.onPredictionComplete(wallMove(f.player, WALL_MOVE_TARGET_X));
                f.ticks(1);
            }
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void unslowedTicksAlongAWallAreStillFlagged() {
        run(f -> {
            f.start();
            for (int i = 0; i < 24; i++) {
                // LocalPlayer#modifyInput without the 0.2 use scale: a full 0.98 strafe at speed 0.1.
                f.check.onPredictionComplete(wallMove(f.player, WALL_MOVE_START_X - 0.98 * 0.1));
                f.ticks(1);
            }
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aUseContinuedWithTheSameItemThatAllowsSprintingOwesNothingForItsUnslowedTicks() {
        // The server resends the used sword mid-use with use effects that allow sprinting, and the client sprints.
        run(f -> {
            f.blockingUse(f.sword(null));
            f.ticks(26);
            f.serverSlot(f.sword(SPRINTING_USE));
            f.unslowedTicks(34);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(0, f.check.violations);
            verify(f.setbacks, never()).executeNonSimulatingSetback();
        });
    }

    @Test
    void unslowedTicksBeforeTheClientProcessesTheResentItemAreStillFlagged() {
        run(f -> {
            f.blockingUse(f.sword(null));
            f.ticks(26);
            var slot = new InventoryPackets.Slot(0, 1, HOTBAR_0, f.sword(SPRINTING_USE));
            var event = f.send(slot);
            event.receiptProof(90);
            f.inventory().onContainerSetSlot(event, f.original, slot);
            f.unslowedTicks(34);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aSameItemThatAllowsSprintingOnlyTheClientHoldsIsStillFlagged() {
        run(f -> {
            f.blockingUse(f.sword(null));
            f.ticks(26);
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, f.sword(SPRINTING_USE));
            f.unslowedTicks(34);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(1, f.check.violations);
            verify(f.setbacks).executeNonSimulatingSetback();
        });
    }

    @Test
    void aUseStartedWithoutSlowdownStaysUnjudgedAfterTheServerSendsASlowingStack() {
        run(f -> {
            f.blockingUse(f.sword(SPRINTING_USE));
            f.ticks(26);
            f.serverSlot(f.sword(null));
            f.unslowedTicks(34);
            f.check.onPlayerAction(null, f.player, f.release());
            assertEquals(0, f.check.violations);
        });
    }

    private static final String SPRINTING_USE =
            "{\"can_sprint\":true,\"interact_vibrations\":false,\"speed_multiplier\":1.0}";

    // A 26.3 ground move along X flush against a +Z wall, yaw 195, speed 0.1: the previous move times the ground
    // friction, plus the X part of the back-left keys' input at Consumable's 0.2 use multiplier.
    private static final double WALL_MOVE_START_X = -0.06 * (double) (0.6F * 0.91F);
    private static final double WALL_MOVE_TARGET_X = WALL_MOVE_START_X
            + ClientHorizontalCollisionTest.input(195, 1, -1, (double) (0.98F * 0.2F) * Math.sqrt(2) * 0.1).x;

    private static PredictionComplete wallMove(CultPlayer player, double targetX) {
        var context = mock(SimulationContext.class);
        when(context.getItemUse()).thenReturn(ClientItemUseState.Snapshot.NONE);
        when(context.isServerUseTracked()).thenReturn(true);
        when(context.getVersion()).thenReturn(ClientVersion.V_26_3);
        when(context.getXRot()).thenReturn(195.0F);
        when(context.getMaxSprintInputSpeed(any(), any())).thenReturn(0.1);
        var realities = new ArrayList<PredictionResult>();
        var result = new PredictionResult(
                player,
                new PredVector(new Vec3(WALL_MOVE_START_X, -0.0784000015258789, 0)),
                context,
                new Vec3(targetX, 0, 0),
                null,
                realities,
                realities);
        result.setProfilePredictionVector(new Vec3(WALL_MOVE_START_X, 0, 0));
        result.setCollideAxisData(new CollideAxisData(
                new CollideResult(false, targetX, 0),
                new CollideResult(false, 0),
                new CollideResult(true, 0),
                new CollideResult(true, 0, 1),
                List.of()));
        realities.add(result);
        new ItemUseAnalyzer().handleResult(player, result, null);
        return new PredictionComplete(result);
    }

    private static final class Fixture {
        CultPlayer original;
        CultPlayer player;
        ItemUseBurst check;
        SetbackTeleportUtil setbacks;
        final SimItemStack apple = ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
        final AtomicLong now = new AtomicLong(10_000_000_000L);

        CompensatedInventory inventory() {
            return original.getInventory();
        }

        void start() {
            check.onUseItem(null, player, new ServerboundUseItem(Hand.MAIN_HAND, 1, 0, 0));
            check.serverFlags(USING_MAIN_HAND, null);
        }

        /** A diamond sword that blocks attacks, with {@code useEffects} as its use effects when not null. */
        SimItemStack sword(String useEffects) {
            var sword = ItemUtil.modelItems().stack("minecraft:diamond_sword", 1);
            var components = sword.components().with("minecraft:blocks_attacks", JsonParser.parseString("{}"));
            if (useEffects != null)
                components = components.with("minecraft:use_effects", JsonParser.parseString(useEffects));
            sword.components(components);
            return sword;
        }

        /** A 1.21.11 client starts blocking with {@code sword} in the main hand. */
        void blockingUse(SimItemStack sword) {
            doReturn(ClientVersion.V_1_21_11).when(player).getClientVersion();
            inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, sword);
            start();
        }

        /** Ticks moving along a wall with LocalPlayer#modifyInput's full 0.98 input. */
        void unslowedTicks(int count) {
            for (int i = 0; i < count; i++) {
                check.onPredictionComplete(wallMove(player, WALL_MOVE_START_X - 0.98 * 0.1));
                ticks(1);
            }
        }

        void ticks(int count) {
            for (int i = 0; i < count; i++) {
                now.addAndGet(TICK);
                check.onPlayerTickEnd(null);
            }
        }

        /** MultiPlayerGameMode#handleContainerInput applies the click locally before sending it. */
        void clickAppleOut() {
            inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, SimItemStack.EMPTY);
        }

        /** A player-inventory slot of the used hand as the server sends it. */
        PacketSendEvent<InventoryPackets.Slot> serverSlot(SimItemStack item) {
            var slot = new InventoryPackets.Slot(0, 1, HOTBAR_0, item);
            var event = send(slot);
            inventory().onContainerSetSlot(event, original, slot);
            return event;
        }

        /** A server write into the used hand whose proof the client has not acknowledged. */
        void heldServerSlot(SimItemStack item) {
            var slot = new InventoryPackets.Slot(0, 1, HOTBAR_0, item);
            var event = send(slot);
            event.receiptProof(90);
            inventory().onContainerSetSlot(event, original, slot);
            assertTrue(inventory().getHeldItem().isEmpty());
        }

        ServerboundPlayerAction release() {
            return new ServerboundPlayerAction(PlayerAction.RELEASE_USE_ITEM, new BlockPos(0, 0, 0), Direction.DOWN, 0);
        }

        InventoryClick click() {
            return new InventoryClick(
                    0, 0, HOTBAR_0, 0, WindowClickType.PICKUP, Map.of(HOTBAR_0, SimItemStack.EMPTY), apple.copy());
        }

        @SuppressWarnings("unchecked")
        PacketSendEvent<InventoryPackets.Slot> send(InventoryPackets.Slot slot) {
            var type = (PacketType<InventoryPackets.Slot>) CultAPI.INSTANCE
                    .getNetworkManager()
                    .dispatcher()
                    .scanner()
                    .runtime()
                    .typeForRecord(InventoryPackets.Slot.class);
            return new PacketSendEvent<>(original.user, ConnectionPhase.PLAY, type, slot, false);
        }
    }

    private static void run(Consumer<Fixture> body) {
        OfflineCultTestBootstrap.installConfig();
        var channel = new EmbeddedChannel();
        var user = TestUsers.create(new User.Profile(UUID.randomUUID(), ".ItemUse_Burst_Test"), channel);
        var original = new CultPlayer(user);
        try {
            var f = new Fixture();
            f.original = original;
            f.player = spy(original);
            f.setbacks = mock(SetbackTeleportUtil.class);
            doReturn(f.setbacks).when(f.player).getSetbackTeleportUtil();
            doReturn(true).when(f.player).usesModernJavaItemUse();
            doNothing().when(f.player).resyncItemUse();
            // No transaction is acknowledged, so no client time is proven while using.
            doReturn(0L).when(f.player).playerClockAtLeast();
            f.player.packetStateData.lastSlotSelected = 0;
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, f.apple.copy());
            f.check = new ItemUseBurst(f.player, f.now::get);
            f.check.setEnabled(true);
            // Route the inventory's own hooks to the check under test.
            var field = CultPlayer.class.getDeclaredField("itemUseBurst");
            field.setAccessible(true);
            field.set(original, f.check);
            body.accept(f);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        } finally {
            original.onRemove();
            channel.finishAndReleaseAll();
        }
    }
}
