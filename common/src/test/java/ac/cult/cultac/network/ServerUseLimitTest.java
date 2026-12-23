package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.ClientClocks;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.scaffolding.AirLiquidPlace;
import ac.cult.cultac.checks.impl.scaffolding.FabricatedPlace;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.manager.player.setback.SetbackReason;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.BlockActionReconciler;
import ac.cult.cultac.utils.latency.ClientEnvironment;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.ServerUseLimit;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * ServerGamePacketListenerImpl#checkLimit: a use_item or use_item_on opens a window of incoming-packet-threshold
 * milliseconds at its decode time; the server handles that packet and the next eight of the window, and returns from
 * every later one without acknowledging its sequence.
 */
class ServerUseLimitTest {
    private static final long TICK_NANOS = 50_000_000L;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final int AIR = state("air");
    private static final int STONE = state("stone");
    private static final int WATER = state("water");
    private static final int LAVA = state("lava");
    private static final BlockPos SUPPORT = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final BlockPos PLACED = SUPPORT.relative(Direction.UP);
    private static final BlockPos BESIDE = SUPPORT.relative(Direction.EAST);
    private static final BlockPos PLACED_BESIDE = BESIDE.relative(Direction.UP);
    /** From the eyes over {@link #START} to the middle of the top face of {@link #BESIDE}. */
    private static final float PITCH_AT_BESIDE = 58.3F;

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos LAST_FLOOR = new BlockPos(8, FLOOR_Y - 1, 0);
    private static final BlockPos PAST_FLOOR = LAST_FLOOR.relative(Direction.EAST);
    /** Past the floor's last block, the feet still on it. */
    private static final Vec3 EDGE = new Vec3(9.2, FLOOR_Y, 0.5);
    /** From the eyes over {@link #EDGE} to the middle of the east face of {@link #LAST_FLOOR}. */
    private static final float PITCH_AT_EDGE = (float) Math.toDegrees(Math.atan2(2.12, 0.2));

    private static final float WEST = 90F;
    private static final Vec3 RESTING = new Vec3(0, JavaTickFixture.RESTING_Y, 0);
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);

    @ParameterizedTest
    @ValueSource(ints = {2, 6, 12})
    void placementsTheServerDoesNotHandleRaiseNoPositionItReceives(int pongDelayTicks) throws Exception {
        try (var s = new Session(pongDelayTicks)) {
            s.tower(6, 9);

            assertEquals(0, s.placesHandled, "no placement reaches the server");
            assertEquals(START.y, s.highest, "no stand on a placement reaches the server");
            assertTrue(s.setbacks > 0, "the first landing is set back: " + s.flags);
            assertFalse(s.placedInWorld, "no placement enters the world");
        }
    }

    @Test
    void aTowerOnHandledPlacementsClimbs() throws Exception {
        try (var s = new Session(12)) {
            s.tower(6, 0);

            assertEquals(6, s.placesHandled);
            assertEquals(START.y + 6, s.highest, s.flags.toString());
            assertEquals(0, s.setbacks, s.flags.toString());
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 6, 12})
    void aStepOntoAPlacementTheServerDoesNotHandleIsNotPassedOn(int pongDelayTicks) throws Exception {
        try (var s = new Session(pongDelayTicks, EDGE, WEST, PITCH_AT_EDGE)) {
            s.walkOntoPlacement(9);

            assertEquals(0, s.placesHandled, "the placement does not reach the server");
            assertEquals(AIR, s.world(PAST_FLOOR));
            assertTrue(s.setbacks > 0, "the walk past the floor is set back: " + s.flags);
            assertEquals(List.of(), s.groundPast(LAST_FLOOR.getX() + 1.3, EDGE.y));
        }
    }

    @Test
    void aWalkOntoAHandledPlacementIsCarried() throws Exception {
        try (var s = new Session(12, EDGE, WEST, PITCH_AT_EDGE)) {
            s.walkOntoPlacement(0);

            assertEquals(1, s.placesHandled);
            assertEquals(STONE, s.world(PAST_FLOOR));
            assertEquals(0, s.setbacks, s.flags.toString());
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aPlayerWhoseWithheldPlacementIsGoneBeforeTheLandingIsNotFlagged() throws Exception {
        try (var s = new Session(2)) {
            s.settle();
            s.jump(SUPPORT, START.y, 9, false);
            for (int standing = 0; standing < 20; standing++) s.endTick();

            assertEquals(0, s.placesHandled);
            assertEquals(0, s.setbacks, s.flags.toString());
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aPlayerAtRestOnAPlacementTheServerDoesNotHandleIsReturnedWithoutAFlag() throws Exception {
        try (var s = new Session(40)) {
            s.settle();
            s.jump(SUPPORT, START.y, 9, true);
            for (int standing = 0; standing < 20; standing++) s.endTick();

            assertEquals(0, s.placesHandled);
            assertEquals(START.y, s.highest, "no stand on the placement reaches the server");
            assertTrue(s.setbacks > 0, "the client is returned");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aWithheldPlacementNeverEntersTheWorldAndItsClientIsCorrected() throws Exception {
        try (var s = new Session(2)) {
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            s.sent();
            int placement = s.place(BESIDE, Direction.UP);
            assertEquals(0, s.placesHandled);
            assertEquals(AIR, s.world(PLACED_BESIDE));

            for (int tick = 0; tick < 3; tick++) s.endTick();
            List<Object> sent = s.sent();
            assertTrue(sent.contains(new BlockUpdate(BESIDE, STONE)), sent.toString());
            assertTrue(sent.contains(new BlockUpdate(PLACED_BESIDE, AIR)), sent.toString());
            assertTrue(sent.contains(new ClientboundBlockChangedAck(placement)), sent.toString());
            assertEquals(64, s.f.player.getInventory().getHeldItem().count(), "the stack is the server's");
            assertTrue(s.f.player.compensatedWorld.pendingPredictionSnapshot().isEmpty());
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aPlacementOnABlockOnlyTheClientHoldsIsWithheldWithoutAFlag() throws Exception {
        assertClientOnlySupportWithheld(false);
    }

    @Test
    void aPlacementOnABlockTheClientHoldsOverTheServersLavaIsWithheldWithoutAFlag() throws Exception {
        assertClientOnlySupportWithheld(true);
    }

    private void assertClientOnlySupportWithheld(boolean serverHoldsLava) throws Exception {
        BlockPos onClients = PLACED_BESIDE.relative(Direction.UP);
        try (var s = new Session(12)) {
            if (serverHoldsLava) s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, LAVA);
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            s.place(BESIDE, Direction.UP);
            if (serverHoldsLava) assertEquals(LAVA, s.world(PLACED_BESIDE));
            s.endTick();
            s.sent();
            int placement = s.place(PLACED_BESIDE, Direction.UP);
            assertEquals(0, s.placesHandled);
            assertEquals(AIR, s.world(onClients));

            for (int tick = 0; tick < 3; tick++) s.endTick();
            List<Object> sent = s.sent();
            assertTrue(sent.contains(new BlockUpdate(onClients, AIR)), sent.toString());
            assertTrue(sent.contains(new ClientboundBlockChangedAck(placement)), sent.toString());
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aPlacementOnTheServersLavaIsFlagged() throws Exception {
        try (var s = new Session(12)) {
            s.f.player.checkManager.getCheck(AirLiquidPlace.class).setEnabled(true);
            s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, LAVA);
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            int before = s.f.player.cancelledPackets.get();
            s.place(PLACED_BESIDE, Direction.UP);
            assertEquals(before + 1, s.f.player.cancelledPackets.get());
            s.endTick();
            assertTrue(s.flags.containsKey("AirLiquidPlace"), s.flags.toString());
        }
    }

    @Test
    void aClickOnTheBlockOfAFlaggedPlacementOnLavaIsWithheld() throws Exception {
        try (var s = new Session(12)) {
            s.f.player.checkManager.getCheck(AirLiquidPlace.class).setEnabled(true);
            s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, LAVA);
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            s.place(PLACED_BESIDE, Direction.UP);
            assertEquals(Integer.valueOf(1), s.flags.get("AirLiquidPlace"), s.flags.toString());
            assertTrue(s.f.player.compensatedWorld.holdsSupportServerLacks(PLACED_BESIDE));
            s.place(PLACED_BESIDE, Direction.UP);
            s.endTick();
            assertEquals(0, s.placesHandled, "neither use reaches the server");
            assertEquals(Integer.valueOf(1), s.flags.get("AirLiquidPlace"), s.flags.toString());
            assertEquals(LAVA, s.world(PLACED_BESIDE));
        }
    }

    @Test
    void onlyASolidBlockTheClientHoldsOverTheServersLavaIsASupportTheServerLacks() throws Exception {
        try (var s = new Session(12)) {
            var world = s.f.player.compensatedWorld;
            world.updateBlock(PLACED_BESIDE, LAVA);
            world.holdClientOnly(PLACED_BESIDE, AIR, 1);
            assertFalse(world.holdsSupportServerLacks(PLACED_BESIDE));
            world.holdClientOnly(PLACED_BESIDE, STONE, 2);
            assertTrue(world.holdsSupportServerLacks(PLACED_BESIDE));
            assertFalse(world.holdsBlockServerLacks(PLACED_BESIDE), "the server holds a block there");
        }
    }

    @Test
    void theCorrectionFollowsTheServersAnswerToThePlacementBeforeItWithoutWaitingForTheClient() throws Exception {
        try (var s = new Session(12)) {
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 8; use++) s.use();
            s.place(BESIDE, Direction.UP);
            s.sent();
            int withheld = s.place(PLACED_BESIDE, Direction.UP);
            assertEquals(1, s.placesHandled);
            assertFalse(s.sent().contains(new ClientboundBlockChangedAck(withheld)), "the server has not answered");

            s.endTick();
            List<Object> sent = s.sent();
            assertTrue(sent.contains(new ClientboundBlockChangedAck(withheld)), sent.toString());
            assertTrue(sent.contains(new BlockUpdate(PLACED_BESIDE, STONE)), "the handled placement stays: " + sent);
            assertTrue(sent.contains(new BlockUpdate(PLACED_BESIDE.relative(Direction.UP), AIR)), sent.toString());
        }
    }

    @Test
    void aPlacementWithheldBetweenTwoTheServerHandlesInOneTickLeavesBothStanding() throws Exception {
        BlockPos far = BESIDE.relative(Direction.EAST);
        BlockPos onFar = far.relative(Direction.UP);
        try (var s = new Session(2)) {
            s.settle();
            s.move(START, true);
            s.endTick();
            s.f.player.yRot = pitchAt(2.0, 1.62);
            s.place(far, Direction.UP);
            var setbacks = s.f.player.getSetbackTeleportUtil();
            setbacks.executeForceResync("probe");
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.sent();
            int withheld = s.place(BESIDE, Direction.UP);
            assertEquals(AIR, s.world(PLACED_BESIDE));
            setbacks.getRequiredSetBack().setComplete(true);
            s.f.player.yRot = pitchAt(2.0, 0.62);
            s.place(onFar, Direction.UP);
            assertEquals(2, s.placesHandled);

            for (int tick = 0; tick < 3; tick++) s.endTick();
            List<Object> sent = s.sent();
            assertTrue(sent.contains(new ClientboundBlockChangedAck(withheld)), sent.toString());
            assertTrue(sent.contains(new BlockUpdate(PLACED_BESIDE, AIR)), sent.toString());
            assertFalse(sent.contains(new BlockUpdate(onFar, AIR)), sent.toString());
            assertFalse(sent.contains(new BlockUpdate(onFar.relative(Direction.UP), AIR)), sent.toString());
            assertEquals(STONE, s.world(onFar));
            assertEquals(STONE, s.world(onFar.relative(Direction.UP)));
            assertEquals(AIR, s.world(PLACED_BESIDE));
            assertTrue(s.f.player.compensatedWorld.pendingPredictionSnapshot().isEmpty());
        }
    }

    /** The pitch from the eyes to a point {@code east} of them and {@code below} them. */
    private static float pitchAt(double east, double below) {
        return (float) Math.toDegrees(Math.atan2(below, east));
    }

    @Test
    void aWithheldBucketLeavesTheWorldAsTheServerHasItAndEmptiesTheHand() throws Exception {
        try (var s = new Session(2)) {
            s.plains();
            s.settle();
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            s.f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:water_bucket", 1));
            s.sent();
            int emptied = s.use();

            assertEquals(9, s.usesHandled);
            assertEquals(AIR, s.world(PLACED));
            assertEquals("minecraft:bucket", s.f.player.getInventory().getHeldItem().itemKey());
            for (int tick = 0; tick < 3; tick++) s.endTick();
            List<Object> sent = s.sent();
            assertTrue(sent.contains(new BlockUpdate(PLACED, AIR)), sent.toString());
            assertTrue(sent.contains(new ClientboundBlockChangedAck(emptied)), sent.toString());
        }
    }

    @Test
    void aWithheldPickupOfTheWaterOnlyTheClientHoldsEndsIt() throws Exception {
        try (var s = new Session(2)) {
            s.plains();
            s.settle();
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            s.f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:water_bucket", 1));
            s.use();
            assertEquals(WATER, s.clientLevel(PLACED));
            s.use();

            assertEquals(9, s.usesHandled);
            assertEquals(AIR, s.world(PLACED));
            assertEquals(AIR, s.clientLevel(PLACED));
            assertEquals("minecraft:water_bucket", s.f.player.getInventory().getHeldItem().itemKey());
        }
    }

    @Test
    void aHandledBucketIsPredicted() throws Exception {
        try (var s = new Session(2)) {
            s.plains();
            s.settle();
            s.move(START, true);
            s.endTick();
            s.f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:water_bucket", 1));
            s.use();

            assertEquals(1, s.usesHandled);
            assertEquals(WATER, s.world(PLACED));
        }
    }

    @Test
    void usesWithheldWhileMovementIsWithheldLeaveTheLimitUntouched() throws Exception {
        try (var s = new Session(2)) {
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            var setbacks = s.f.player.getSetbackTeleportUtil();
            setbacks.executeForceResync("probe");
            assertTrue(setbacks.isPendingSetback());
            for (int place = 0; place < 9; place++) s.place(BESIDE, Direction.UP);
            setbacks.getRequiredSetBack().setComplete(true);
            assertEquals(0, s.placesHandled);

            for (int use = 0; use < 10; use++) s.use();
            assertEquals(9, s.usesHandled);
        }
    }

    @Test
    void aUseBehindNineStillHeldForTheirTicksLookIsWithheld() throws Exception {
        try (var s = new Session(2)) {
            s.f.player.checkManager.getListener(BadPacketsJ.class).setEnabled(true);
            s.settle();
            for (int use = 0; use < 10; use++) s.use();
            assertEquals(0, s.usesHandled, "the uses wait for their tick's look");
            s.endTick();
            assertEquals(9, s.usesHandled);
        }
    }

    // Minecraft#tick keeps running while the connection stalls, and the uses its ticks queued reach the server within
    // one of its windows. KeyMapping#click counts every key repeat of a held use key.
    @Test
    void aStalledClientsHeldUsePastTheLimitIsNoInvalidPacket() throws Exception {
        try (var s = new Session(2)) {
            s.settle();
            int before = s.f.player.cancelledPackets.get();
            for (int tick = 0; tick < 156; tick++) {
                s.use();
                s.queuedTickEnd();
            }

            assertEquals(9, s.usesHandled);
            assertEquals(before, s.f.player.cancelledPackets.get());
        }
    }

    // The first withheld placement leaves its block in the client's world. The look the client holds then hits its side,
    // where a block would be in the player's own way, and MultiPlayerGameMode#useItemOn sends each click there.
    @Test
    void aStalledClientsHeldPlacementPastTheLimitIsNoInvalidPacket() throws Exception {
        for (int servers : new int[] {AIR, LAVA}) {
            try (var s = new Session(2)) {
                s.f.player.checkManager.getCheck(AirLiquidPlace.class).setEnabled(true);
                s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, servers);
                s.settle();
                s.f.player.yRot = PITCH_AT_BESIDE;
                s.move(START, true);
                s.endTick();
                for (int use = 0; use < 9; use++) s.use();
                s.queuedTickEnd();
                int before = s.f.player.cancelledPackets.get();
                s.place(BESIDE, Direction.UP);
                s.queuedTickEnd();
                for (int tick = 0; tick < 156; tick++) {
                    assertTrue(s.f.player.compensatedWorld.holdsSupportServerLacks(PLACED_BESIDE));
                    s.place(PLACED_BESIDE, Direction.WEST);
                    s.queuedTickEnd();
                }

                assertEquals(0, s.placesHandled);
                assertEquals(before, s.f.player.cancelledPackets.get());
                assertTrue(s.flags.isEmpty(), s.flags.toString());
            }
        }
    }

    @Test
    void aRejectedPlacementOnABlockOnlyTheClientHoldsStillCounts() throws Exception {
        try (var s = new Session(2)) {
            s.f.player.checkManager.getCheck(AirLiquidPlace.class).setEnabled(true);
            s.f.player.checkManager.getCheck(FabricatedPlace.class).setEnabled(true);
            s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, LAVA);
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.place(BESIDE, Direction.UP);
            assertTrue(s.f.player.compensatedWorld.holdsSupportServerLacks(PLACED_BESIDE));
            int before = s.f.player.cancelledPackets.get();
            s.place(PLACED_BESIDE, Direction.WEST);
            assertEquals(before, s.f.player.cancelledPackets.get());
            for (int place = 0; place < 10; place++) s.place(PLACED_BESIDE, Direction.WEST, 3);
            assertEquals(Integer.valueOf(10), s.flags.get("FabricatedPlace"), s.flags.toString());
            assertTrue(s.f.player.cancelledPackets.get() > before);
        }
    }

    // Minecraft#startUseItem sends at most one use_item and one use_item_on for each hand per click.
    @Test
    void usesWithheldPastATicksClicksCountAsCancelledPackets() throws Exception {
        try (var s = new Session(2)) {
            s.settle();
            s.f.player.yRot = PITCH_AT_BESIDE;
            int before = s.f.player.cancelledPackets.get();
            for (int use = 0; use < 40; use++) s.use();
            assertEquals(9, s.usesHandled);
            assertEquals(before + 40 - 2 * ReachCheck.ATTACKS_PER_TICK, s.f.player.cancelledPackets.get());

            before = s.f.player.cancelledPackets.get();
            for (int place = 0; place < 40; place++) s.place(BESIDE, Direction.UP);
            assertEquals(0, s.placesHandled);
            assertEquals(before + 40 - 2 * ReachCheck.ATTACKS_PER_TICK, s.f.player.cancelledPackets.get());
        }
    }

    @Test
    void everyUseThatLeavesIsHandledWhereverTheServersWindowOpens() throws Exception {
        Random random = new Random(1203);
        for (int run = 0; run < 300; run++) {
            long[] nanos = {1L << 40};
            ServerUseLimit limit = limitAt(nanos);
            ServerWindow server = new ServerWindow();
            long arrival = 0;
            for (int use = 0; use < 400; use++) {
                int pace = random.nextInt(10);
                nanos[0] += random.nextInt(pace < 6 ? 5_000_000 : pace < 9 ? 80_000_000 : 400_000_000);
                if (!limit.handles(0)) continue;
                limit.left();
                // The server decodes the packets in the order they left.
                arrival = Math.max(arrival, nanos[0] + random.nextInt((int) TICK_NANOS - 1_000_000));
                assertTrue(server.handles(arrival / 1_000_000), "run " + run + " use " + use);
            }
        }
    }

    @Test
    void fourUsesEveryFourTicksAllLeave() throws Exception {
        long[] nanos = {1L << 40};
        ServerUseLimit limit = limitAt(nanos);
        for (int click = 0; click < 50; click++) {
            for (int use = 0; use < 4; use++) {
                assertTrue(limit.handles(0), "click " + click + " use " + use);
                limit.left();
            }
            nanos[0] += 4 * TICK_NANOS;
        }
    }

    @Test
    void aDisabledThresholdLimitsNothing() throws Exception {
        ServerUseLimit limit = limitAt(new long[] {1L << 40});
        limit.threshold(-1);
        for (int use = 0; use < 100; use++) {
            assertTrue(limit.handles(0));
            limit.left();
        }
    }

    @Test
    void aReloadAppliesTheConfiguredThreshold() throws Exception {
        ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
        try (var s = new Session(2)) {
            Mockito.when(config.getIntElse("incoming-packet-threshold", 300)).thenReturn(-1);
            s.f.player.onReload();
            s.server.threshold = -1;
            s.settle();
            for (int use = 0; use < 30; use++) s.use();

            assertEquals(30, s.usesHandled);
        } finally {
            Mockito.when(config.getIntElse("incoming-packet-threshold", 300)).thenReturn(300);
        }
    }

    @Test
    void aReloadAppliesTheThresholdInPlaceOfServersThatHaveNone() throws Exception {
        ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
        try (var s = new Session(2)) {
            Mockito.when(config.getBooleanElse("enforce-incoming-packet-threshold", false))
                    .thenReturn(true);
            s.f.player.onReload();
            s.server.threshold = -1;
            s.settle();
            for (int use = 0; use < 10; use++) s.use();
            assertEquals(9, s.usesHandled, "the tenth of the window");

            for (int tick = 0; tick < 5; tick++) s.endTick();
            s.use();
            assertEquals(9, s.usesHandled, "250 ms into the window");
            s.endTick();
            s.use();
            assertEquals(10, s.usesHandled, "the window is over at 300 ms");
        } finally {
            Mockito.when(config.getBooleanElse("enforce-incoming-packet-threshold", false))
                    .thenReturn(false);
        }
    }

    @Test
    void appliedInTheServersPlaceTheLimitHandlesWhatTheServersWindowWould() throws Exception {
        Random random = new Random(1204);
        for (int run = 0; run < 300; run++) {
            long[] nanos = {1L << 40};
            ServerUseLimit limit = limitAt(nanos);
            limit.alone(true);
            ServerWindow server = new ServerWindow();
            for (int use = 0; use < 400; use++) {
                int pace = random.nextInt(10);
                nanos[0] += random.nextInt(pace < 6 ? 5_000_000 : pace < 9 ? 80_000_000 : 400_000_000);
                assertEquals(server.handles(nanos[0] / 1_000_000), limit.handles(0), "run " + run + " use " + use);
            }
        }
    }

    /** The player's uses leave for the server at {@code nanos[0]}. */
    static void clock(CultPlayer player, long[] nanos) throws Exception {
        Field limit = BlockActionReconciler.class.getDeclaredField("useLimit");
        limit.setAccessible(true);
        JavaTickFixture.setField(
                ServerUseLimit.class, limit.get(player.blockActionReconciler), "clock", (LongSupplier) () -> nanos[0]);
    }

    private static ServerUseLimit limitAt(long[] nanos) throws Exception {
        ServerUseLimit limit = new ServerUseLimit();
        JavaTickFixture.setField(ServerUseLimit.class, limit, "clock", (LongSupplier) () -> nanos[0]);
        return limit;
    }

    /** ServerGamePacketListenerImpl#checkLimit. */
    private static final class ServerWindow {
        /** spam-limiter.incoming-packet-threshold; not positive when it is disabled. */
        int threshold = 300;

        private long opened = -1;
        private int counted;

        boolean handles(long millis) {
            if (threshold <= 0) return true;
            if (opened != -1 && millis - opened < threshold && counted++ >= 8) return false;
            if (opened == -1 || millis - opened >= threshold) {
                opened = millis;
                counted = 0;
            }
            return true;
        }
    }

    /**
     * A client whose packets pass the decoder to a server that acknowledges the uses it handles at its tick's end. The
     * client answers every ping {@code pongDelayTicks} ticks after it was written.
     */
    static final class Session implements AutoCloseable {
        final JavaTickFixture f = new JavaTickFixture();
        /** Flags by check name. */
        final TreeMap<String, Integer> flags = new TreeMap<>();
        private final int pongDelayTicks;
        private final long[] nanos = {1L << 40};
        private final ServerWindow server = new ServerWindow();
        private final List<int[]> pongs = new ArrayList<>();
        private final List<Answer> answers = new ArrayList<>();
        private final List<BlockPos> placedByClient = new ArrayList<>();
        private final List<ServerboundMovePlayer> moves = new ArrayList<>();
        private final Vec3 start;
        private int tick;
        private int sequence;
        private SetBackData taken;
        private Vec3 sentLast;
        /**
         * Whether the client takes each teleport as it answers the ping written before it, as late as it answers
         * pings.
         */
        boolean readsTeleports;
        /** The state the server leaves where a use-on places, and the ticks it takes to answer a use. */
        int placement = STONE;

        int answerLate;
        int usesHandled;
        int placesHandled;
        int setbacks;
        /** The highest and the easternmost position on the ground that the server received. */
        double highest;

        double furthestEast;
        /** Whether a placement the server did not handle was in the world at a tick's end. */
        boolean placedInWorld;

        Session(int pongDelayTicks) throws Exception {
            this(pongDelayTicks, START, -90F, 90F);
        }

        Session(int pongDelayTicks, Vec3 start, float yaw, float pitch) throws Exception {
            this.pongDelayTicks = pongDelayTicks;
            this.start = start;
            highest = start.y;
            furthestEast = start.x;
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            clock(f.player, nanos);
            f.player.observer = new PlayerObserver() {
                @Override
                public void flagged(Check check, double violations) {
                    flags.merge(check.getCheckName(), 1, Integer::sum);
                }

                @Override
                public void setbackSent(SetbackReason reason, String cause, Check check) {
                    setbacks++;
                }
            };
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.place(start, RESTING);
            f.player.xRot = yaw;
            f.player.yRot = pitch;
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(start, RESTING));
        }

        int world(BlockPos pos) {
            return f.player.compensatedWorld.getBlockStateIdAt(pos);
        }

        int clientLevel(BlockPos pos) {
            f.player.compensatedWorld.setClientOnlyView(true);
            try {
                return f.player.compensatedWorld.getBlockStateIdAt(pos);
            } finally {
                f.player.compensatedWorld.setClientOnlyView(false);
            }
        }

        /** Plains in the column of {@link #START}: BucketItem#emptyContents reads the biome's environment. */
        void plains() throws Exception {
            var world = f.player.compensatedWorld;
            int[][] palettes = new int[world.getLastClientboundSectionCount()][64];
            int plains = ModelRegistryNamesState.defaults().id("minecraft:worldgen/biome", "minecraft:plains");
            for (int[] palette : palettes) Arrays.fill(palette, plains);
            world.applyClientBiomes(world.getVisibleDimension(), 0, 0, palettes);
            Field environment = CompensatedWorld.class.getDeclaredField("clientEnvironment");
            Field clocks = CompensatedWorld.class.getDeclaredField("clientClocks");
            environment.setAccessible(true);
            clocks.setAccessible(true);
            ((ClientEnvironment) environment.get(world))
                    .configure(
                            f.player
                                    .getWorldRegistries()
                                    .dimension("minecraft:overworld")
                                    .environment()
                                    .get(),
                            (ClientClocks) clocks.get(world));
        }

        /**
         * The on-ground positions the server received at or east of {@code end} that no tick from the floor at
         * {@code y} reaches. Entity#collide resolves the fall before the walk, so the tick that leaves the floor still
         * ends on the ground.
         */
        List<Vec3> groundPast(double end, double y) {
            List<Vec3> past = new ArrayList<>();
            Vec3 before = start;
            for (ServerboundMovePlayer move : moves) {
                Vec3 at = new Vec3(move.xOr(before.x), move.yOr(before.y), move.zOr(before.z));
                boolean leavesFloor = before.x < end && before.y == y && at.y == y;
                if (move.onGround() && at.x >= end && !leavesFloor) past.add(at);
                before = at;
            }
            return past;
        }

        /**
         * ClientPacketListener#handleMovePlayer for every teleport written to the client: it has answered the pings
         * before each and answers with the position it took. The correction the client was waiting on, or null.
         */
        SetBackData accept() {
            return accept(Integer.MAX_VALUE);
        }

        /** {@link #accept()} for the teleports written up to the ping {@code through}. */
        private SetBackData accept(int through) {
            var teleports = f.player.getSetbackTeleportUtil();
            SetBackData correction = teleports.isPendingSetback() ? teleports.getRequiredSetBack() : null;
            for (TeleportData teleport : List.copyOf(teleports.pendingTeleports)) {
                if (teleport.getTransaction() > through) break;
                f.pongThrough(teleport.getTransaction());
                Vec3 at = teleport.getLocation();
                var packet = new ServerboundAcceptTeleportation(
                        teleport.getTeleportId(),
                        new Vec3d(at.x, at.y, at.z),
                        teleport.getFinalYaw(),
                        teleport.getFinalPitch());
                var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
                new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
                f.listener.onAcceptTeleportation(event, f.player, packet);
            }
            return correction == null || correction.getTeleportData().getTransaction() > through ? null : correction;
        }

        /** The correction the client took at a tick's end since the last call, or null. */
        SetBackData taken() {
            SetBackData correction = taken;
            taken = null;
            return correction;
        }

        /** Three ticks at rest, flags forgotten. */
        void settle() {
            for (int i = 0; i < 3; i++) endTick();
            flags.clear();
            setbacks = 0;
        }

        /** {@code levels} jumps, each onto a placement made on the block the jump before it placed. */
        void tower(int levels, int uses) {
            settle();
            BlockPos support = SUPPORT;
            for (int level = 0; level < levels; level++) {
                jump(support, START.y + level, uses, true);
                for (int standing = 0; standing < 3; standing++) endTick();
                accept();
                support = support.relative(Direction.UP);
            }
            for (int standing = 0; standing < 20; standing++) endTick();
        }

        /**
         * One jump from {@code support}, feet at {@code base}, with {@code uses} use_item and then a use-on on the top
         * of {@code support} once the feet are above the block over it. The jump ends on that block when
         * {@code placementStands}, else on {@code support}.
         */
        void jump(BlockPos support, double base, int uses, boolean placementStands) {
            Vec3 at = new Vec3(START.x, base, START.z);
            double top = base + 1.0;
            double velocity = 0.42F;
            boolean clicked = false;
            boolean placed = false;
            f.input(JUMP);
            for (int moved = 0; moved < 30; moved++) {
                if (!clicked && at.y < top && at.y + velocity >= top) {
                    clicked = true;
                    for (int use = 0; use < uses; use++) use();
                }
                if (!placed && at.y >= top) {
                    placed = true;
                    place(support, Direction.UP);
                }
                double floor = placementStands ? top : base;
                boolean landed = placed && at.y + velocity <= floor;
                at = new Vec3(at.x, landed ? floor : at.y + velocity, at.z);
                move(at, landed);
                endTick();
                if (moved == 0) f.input(NO_KEYS);
                velocity = (velocity - 0.08) * (double) 0.98F;
                if (landed) break;
            }
        }

        /**
         * From the floor's edge: {@code uses} use_item, a use-on on the outer face of the floor's last block a tick
         * later, then five ticks walking backwards.
         */
        void walkOntoPlacement(int uses) {
            settle();
            move(EDGE, true);
            endTick();
            for (int use = 0; use < uses; use++) use();
            endTick();
            place(LAST_FLOOR, Direction.EAST);
            f.input(BACK);
            Vec3 at = EDGE;
            Vec3 velocity = Vec3.ZERO;
            for (int walked = 0; walked < 5; walked++) {
                Vec3 delta = velocity.add(ClientMoveInput.of(f, BACK, 1.0F, 0.1F, WEST));
                at = at.add(delta.x, 0.0, delta.z);
                velocity = new Vec3(delta.x * FRICTION, 0.0, delta.z * FRICTION);
                move(at, true);
                endTick();
            }
        }

        /** A click with the look the tick's movement carries; its sequence. */
        int use() {
            ByteBuf frame = f.fixture.id(ServerboundPackets.USE_ITEM, "use_item");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeVarInt(frame, ++sequence);
            frame.writeFloat(f.player.xRot).writeFloat(f.player.yRot);
            receive(frame);
            return sequence;
        }

        /** A click on the middle of {@code face} of {@code support}; its sequence. */
        int place(BlockPos support, Direction face) {
            return place(support, face, 0);
        }

        /** {@link #place(BlockPos, Direction)}, the clicked point {@code above} blocks higher. */
        int place(BlockPos support, Direction face, float above) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeBlockPos(frame, support);
            Wire.writeVarInt(frame, face.ordinal());
            frame.writeFloat(0.5F + 0.5F * face.getStepX())
                    .writeFloat(0.5F + 0.5F * face.getStepY() + above)
                    .writeFloat(0.5F + 0.5F * face.getStepZ());
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, ++sequence);
            placedByClient.add(support.relative(face));
            receive(frame);
            return sequence;
        }

        /** The position the client sent last, LocalPlayer#xLast. */
        Vec3 sentLast() {
            return sentLast;
        }

        void move(Vec3 to, boolean onGround) {
            sentLast = to;
            receive(f.fixture.encode(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(
                            to.x, to.y, to.z, f.player.xRot, f.player.yRot, onGround, false, true, false)));
        }

        /** JavaTickFixture#resetTimerBalances, for a session of more ticks than it gives. */
        private void aheadOfTheClock() {
            try {
                f.resetTimerBalances();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** The end of a client tick whose packets reach the server together with the next tick's. */
        void queuedTickEnd() {
            aheadOfTheClock();
            f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            serverReads();
        }

        /** The client's tick end, then the server's: its block updates and acknowledgement, and the pings now due. */
        void endTick() {
            if (tick % 100 == 0) aheadOfTheClock();
            f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            serverReads();
            int acknowledge = -1;
            boolean updated = false;
            for (Iterator<Answer> due = answers.iterator(); due.hasNext(); ) {
                Answer answer = due.next();
                if (answer.due() > tick) continue;
                due.remove();
                acknowledge = Math.max(acknowledge, answer.sequence());
                BlockPos pos = answer.placed();
                if (pos == null) continue;
                if (!updated) f.player.sendTransaction();
                updated = true;
                f.player.compensatedWorld.queueServerBlockUpdate(
                        pos.getX(), pos.getY(), pos.getZ(), answer.state(), f.player.lastTransactionSent.get());
                placedByClient.remove(pos);
            }
            if (acknowledge >= 0) {
                var ack = new ClientboundBlockChangedAck(acknowledge);
                var event = new PacketSendEvent<>(
                        f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
                new BasePacketWorldReader().onBlockChangedAck(event, f.player, ack);
                event.getTasksAfterSend().forEach(Runnable::run);
            }
            pongs.add(new int[] {tick + pongDelayTicks, f.player.lastTransactionSent.get()});
            while (!pongs.isEmpty() && pongs.get(0)[0] <= tick) {
                int through = pongs.remove(0)[1];
                SetBackData correction = readsTeleports ? accept(through) : null;
                if (correction != null) taken = correction;
                f.pongThrough(through);
            }
            for (BlockPos pos : placedByClient) placedInWorld |= world(pos) != AIR;
            tick++;
            nanos[0] += TICK_NANOS;
        }

        /** The packets written to the client since the last call. */
        List<Object> sent() {
            List<Object> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = f.fixture.channel.readOutbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    Object packet = f.fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame);
                    if (packet != null) packets.add(packet);
                } finally {
                    frame.release();
                }
            }
            return packets;
        }

        private void receive(ByteBuf frame) {
            f.fixture.channel.writeInbound(frame);
            serverReads();
        }

        /** The server decodes what the decoder passed on and handles each use its limit lets through. */
        private void serverReads() {
            ByteBuf frame;
            while ((frame = f.fixture.channel.readInbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    Object packet = f.fixture.codec.read(PacketDirection.SERVERBOUND, id, frame);
                    if (packet instanceof ServerboundMovePlayer move && move.hasPosition()) {
                        moves.add(move);
                        if (move.onGround()) {
                            highest = Math.max(highest, move.yOr(0));
                            furthestEast = Math.max(furthestEast, move.xOr(0));
                        }
                    } else if (packet instanceof ServerboundUseItem use) handle(use.sequence(), null);
                    else if (packet instanceof ServerboundUseItemOn place) {
                        handle(place.sequence(), place.blockPosition().relative(place.blockFace()));
                    }
                } finally {
                    frame.release();
                }
            }
        }

        private void handle(int useSequence, BlockPos placed) {
            assertTrue(server.handles(nanos[0] / 1_000_000), "the server handles every use it receives");
            answers.add(new Answer(tick + answerLate, useSequence, placed, placement));
            if (placed != null) placesHandled++;
            else usesHandled++;
        }

        /** The server's block update, when the use placed, and acknowledgement at the end of tick {@code due}. */
        private record Answer(int due, int sequence, BlockPos placed, int state) {}

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
