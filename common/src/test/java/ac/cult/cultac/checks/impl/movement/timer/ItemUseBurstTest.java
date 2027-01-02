package ac.cult.cultac.checks.impl.movement.timer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseAnalyzer;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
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
    void aShieldStillOnTheClientsCooldownOwesTheTicksFromTheFlag() {
        run(f -> {
            pressesOnAClearedCooldown(f, false, false, 5);
            assertTrue(f.check.violations > 0);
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
    void aStandingFlagTheClientLongLeftOwesNothingOnceItsItemIsReplaced() {
        run(f -> {
            f.serverSlot(f.sword(null));
            f.ticks(10);
            int proof = f.original.lastTransactionSent.get() + 1;
            f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(proof, null));
            f.check.acknowledge(proof);
            f.unslowedTicks(40);
            f.serverSlot(SimItemStack.EMPTY);
            f.serverSlot(f.sword(null));
            f.check.acknowledge(f.original.lastTransactionSent.get() + 1);
            f.unslowedTicks(40);
            assertEquals(0, f.check.violations);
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
    void anUnslowedClientOwesAUseTheServersFlagsKeepRestarting() {
        run(f -> {
            flagRestarts(f, 20, () -> f.unslowedTicks(1));
            assertTrue(f.check.violations > 0);
        });
    }

    /**
     * A hand swap and a use of the off hand in one client tick. The server swaps {@code main} in and uses it. The client
     * still holds {@code off} there, which starts no use, until the slot behind the server's use flag reaches it a round
     * trip after the press. Returns whether the use flags go out again behind that slot.
     */
    private static boolean swapAndUse(Fixture f, int i, SimItemStack main, SimItemStack off, SimItemStack sent) {
        return swapAndUse(f, i, main, off, sent, false);
    }

    private static boolean swapAndUse(
            Fixture f, int i, SimItemStack main, SimItemStack off, SimItemStack sent, boolean ackFirst) {
        f.heldServerSlot(HOTBAR_0, main);
        f.heldServerSlot(Inventory.SLOT_OFFHAND, off);
        var storage = f.inventory().inventory.getInventoryStorage();
        storage.setItem(HOTBAR_0, main);
        storage.setItem(Inventory.SLOT_OFFHAND, off);
        f.check.onPlayerAction(
                null,
                f.player,
                new ServerboundPlayerAction(
                        PlayerAction.SWAP_ITEM_WITH_OFFHAND, new BlockPos(0, 0, 0), Direction.DOWN, 0));
        f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.OFF_HAND, i + 1, 0, 0));
        f.now.addAndGet(20_000_000L);
        if (ackFirst) f.check.serverAck(i + 1);
        f.check.serverFlags(USING_OFF_HAND, new CultPlayer.TrackedTransaction(1000 + 2 * i, null));
        boolean restarts = false;
        if (sent != null) {
            var event = f.heldServerSlot(Inventory.SLOT_OFFHAND, sent);
            restarts = !event.getTasksAfterSend().isEmpty();
            event.getTasksAfterSend().forEach(Runnable::run);
            if (restarts) f.check.flagsResent(new CultPlayer.TrackedTransaction(1001 + 2 * i, null));
        }
        f.unslowedTicks(3);
        f.check.acknowledge(1000 + 2 * i);
        f.check.acknowledge(1001 + 2 * i);
        return restarts;
    }

    private static SimItemStack stack(String item) {
        return ItemUtil.modelItems().stack(item, 1);
    }

    @Test
    void aSwappedStackUsedInItsTickStartsAtTheFlagsResentBehindItsSlot() {
        for (boolean ackFirst : new boolean[] {false, true})
            for (String main : List.of("minecraft:shield", "minecraft:golden_apple"))
                for (String off : List.of("minecraft:diamond_boots", "minecraft:splash_potion"))
                    run(f -> {
                        for (int i = 0; i < 20; i++) {
                            assertTrue(swapAndUse(f, i, stack(main), stack(off), stack(main), ackFirst), main);
                            f.ticks(6);
                            f.check.onPlayerAction(null, f.player, f.release());
                            f.check.serverFlags((byte) 0, null);
                            f.ticks(3);
                        }
                        verify(f.player, times(20)).restartItemUse();
                        assertEquals(0, f.check.violations);
                    });
    }

    @Test
    void aClientThatRunsOnAfterTheResentFlagsOfASwappedStackIsFlagged() {
        run(f -> {
            SimItemStack shield = stack("minecraft:shield");
            assertTrue(swapAndUse(f, 0, shield, stack("minecraft:diamond_boots"), shield));
            f.unslowedTicks(15);
            finish(f);
            assertEquals(1, f.check.violations);
        });
    }

    @Test
    void aUseOfTheHandsOwnStackBehindASwapAPluginCancelledIsJudgedAsBefore() {
        for (String main : List.of("minecraft:diamond_sword", "minecraft:iron_spear", "minecraft:bread"))
            run(f -> {
                assertFalse(swapAndUse(f, 0, stack(main), stack("minecraft:shield"), null));
                f.unslowedTicks(15);
                finish(f);
                assertEquals(1, f.check.violations, main);
            });
    }

    /** Consumable#canConsume: a client that is full starts no meal, and its server may already be hungry. */
    private static double mealsPressedAt(int clientFood) {
        double[] violations = new double[1];
        run(f -> {
            SimItemStack bread = stack("minecraft:bread");
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, bread);
            f.player.food = clientFood;
            for (int i = 0; i < 20; i++) {
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, i + 1, 0, 0));
                f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100 + i, null));
                f.unslowedTicks(3);
                f.check.acknowledge(100 + i);
                f.ticks(4);
                f.check.onPlayerAction(null, f.player, f.release());
                f.check.serverFlags((byte) 0, null);
                f.ticks(5);
            }
            violations[0] = f.check.violations;
        });
        return violations[0];
    }

    @Test
    void aMealTheFullClientRefusesStartsAtTheServersFlag() {
        assertEquals(0, mealsPressedAt(20));
        assertTrue(mealsPressedAt(19) > 0);
    }

    /** InteractionResult#consumesAction of a shield ends Minecraft#startUseItem ahead of the off hand. */
    @Test
    void anOffHandPressBehindAShieldDoesNotHideItsUnslowedTicks() {
        run(f -> {
            f.inventory().inventory.getInventoryStorage().setItem(HOTBAR_0, stack("minecraft:shield"));
            for (int i = 0; i < 6; i++) {
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.MAIN_HAND, 2 * i + 1, 0, 0));
                f.check.onUseItem(null, f.player, new ServerboundUseItem(Hand.OFF_HAND, 2 * i + 2, 0, 0));
                f.check.serverFlags(USING_MAIN_HAND, new CultPlayer.TrackedTransaction(100 + i, null));
                f.unslowedTicks(8);
                f.check.acknowledge(100 + i);
                f.ticks(2);
                f.check.onPlayerAction(null, f.player, f.release());
                f.check.serverFlags((byte) 0, null);
                f.ticks(5);
            }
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

    private static void finish(Fixture f) {
        f.check.serverComplete(null);
        f.check.serverFlags((byte) 0, null);
        f.ticks(5);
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

        /** A server write into {@code slot} of the player's menu whose proof the client has not acknowledged. */
        PacketSendEvent<InventoryPackets.Slot> heldServerSlot(int slot, SimItemStack item) {
            var packet = new InventoryPackets.Slot(0, 1, slot, item);
            var event = send(packet);
            event.receiptProof(90);
            inventory().onContainerSetSlot(event, original, packet);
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
