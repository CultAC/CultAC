package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.SwapOffhandHandsTest.setSlot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.ClientClocks;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsH;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.impl.breaking.AirLiquidBreak;
import ac.cult.cultac.checks.impl.breaking.FastBreak;
import ac.cult.cultac.checks.impl.breaking.PositionBreakA;
import ac.cult.cultac.checks.impl.breaking.WrongBreak;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsL;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.scaffolding.AirLiquidPlace;
import ac.cult.cultac.checks.impl.scaffolding.FabricatedPlace;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.manager.player.setback.SetbackReason;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.Inventory;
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
    private static final int NETHERRACK = state("netherrack");
    /** Hardness 0.4 without the tool its drops need: 1 / 0.4 / 100 of the block each tick. */
    private static final int NETHERRACK_BY_HAND_TICKS = 40;

    private static final int SHORT_GRASS = state("short_grass");
    private static final int LIGHT = state("light");
    private static final Vec3 FALLING_FROM = START.add(0, 2.5, 0);
    /** The recorded session: the block the first placement is made on, and where the two placements go. */
    private static final BlockPos RECORDED_SUPPORT = new BlockPos(8, 69, 14);

    private static final BlockPos RECORDED_FIRST = new BlockPos(8, 69, 13);
    private static final BlockPos RECORDED_SECOND = new BlockPos(9, 69, 13);
    /** The positions the two ticks' uses were sent from, those of the ticks before them. */
    private static final Vec3 RECORDED_FIRST_USES_AT = new Vec3(9.69999998807907, 68.0, 12.96314309198414);

    private static final Vec3 RECORDED_SECOND_USES_AT = new Vec3(9.69385238707927, 68.0, 12.463668438710336);
    /** The recorded blocks around the two placements, by y, z and x, before the first. */
    private static final String[][][] RECORDED_BLOCKS = {
        {
            {"polished_blackstone_bricks", "polished_blackstone_bricks", "basalt", "basalt"},
            {"polished_blackstone_bricks", "polished_blackstone_bricks", "basalt", "basalt"},
            {"netherrack", "netherrack", "netherrack", "netherrack"}
        },
        {
            {"cracked_polished_blackstone_bricks", "polished_blackstone_bricks", "air", "netherrack"},
            {"polished_blackstone_bricks", "polished_blackstone_bricks", "air", "netherrack"},
            {"netherrack", "netherrack", "netherrack", "netherrack"}
        },
        {
            {"cracked_polished_blackstone_bricks", "air", "air", "netherrack"},
            {"air", "air", "air", "netherrack"},
            {"netherrack", "netherrack", "netherrack", "netherrack"}
        },
        {
            {"cracked_polished_blackstone_bricks", "air", "netherrack", "netherrack"},
            {"air", "air", "air", "air"},
            {"netherrack", "netherrack", "netherrack", "netherrack"}
        }
    };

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
            setSlot(s.f.player, Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:stone", 64));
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

    /** Minecraft#startAttack digs the block the ClientLevel holds, the prediction of a use the server never handled. */
    @Test
    void aDigOfTheBlockAWithheldPlacementLeftIsNotFlagged() throws Exception {
        try (var s = Session.withBreakChecks(12)) {
            s.f.player.checkManager.getCheck(AirLiquidBreak.class).setEnabled(true);
            s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
            withholdPlacementBeside(s);
            assertEquals(STONE, s.clientLevel(PLACED_BESIDE));
            assertEquals(AIR, s.world(PLACED_BESIDE));
            s.dig(PLACED_BESIDE, Direction.UP);
            s.endTick();
            assertFalse(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    @Test
    void aDigOfAirBesideTheWithheldPlacementIsFlagged() throws Exception {
        try (var s = Session.withBreakChecks(12)) {
            s.f.player.checkManager.getCheck(AirLiquidBreak.class).setEnabled(true);
            s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
            withholdPlacementBeside(s);
            s.dig(PLACED_BESIDE.relative(Direction.EAST), Direction.UP);
            s.endTick();
            assertTrue(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    @Test
    void aDigOfTheWithheldPlacementAfterTheClientTookItsCorrectionIsFlagged() throws Exception {
        try (var s = Session.withBreakChecks(2)) {
            s.f.player.checkManager.getCheck(AirLiquidBreak.class).setEnabled(true);
            s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
            withholdPlacementBeside(s);
            for (int tick = 0; tick < 6; tick++) s.endTick();
            assertEquals(AIR, s.clientLevel(PLACED_BESIDE));
            s.dig(PLACED_BESIDE, Direction.UP);
            s.endTick();
            assertTrue(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    /** FastBreak times a dig of the block a withheld placement left by that block's own progress. */
    @Test
    void aStopOneTickAfterTheStartOnTheBlockAWithheldPlacementLeftIsFlagged() throws Exception {
        try (var s = Session.withBreakChecks(12)) {
            s.f.player.checkManager.getCheck(FastBreak.class).setEnabled(true);
            s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
            withholdPlacementBeside(s);
            assertEquals(STONE, s.clientLevel(PLACED_BESIDE));
            s.dig(PLACED_BESIDE, Direction.UP);
            s.swing();
            s.endTick();
            s.dig(PLACED_BESIDE, Direction.UP, PlayerAction.STOP_DESTROY_BLOCK);
            s.swing();
            s.endTick();
            assertTrue(s.flags.containsKey("FastBreak"), s.flags.toString());
        }
    }

    /** MultiPlayerGameMode#continueDestroyBlock takes the block a withheld placement left through its own progress. */
    @Test
    void aFullDigOfABlockHeldOverAirIsNotFlagged() throws Exception {
        assertFullDigNotFlagged(AIR);
    }

    @Test
    void aFullDigOfABlockHeldOverShortGrassIsNotFlagged() throws Exception {
        assertFullDigNotFlagged(SHORT_GRASS);
    }

    /** The light block has no destroy progress of its own. */
    @Test
    void aFullDigOfABlockHeldOverALightIsNotFlagged() throws Exception {
        assertFullDigNotFlagged(LIGHT);
    }

    @Test
    void aFullDigOfABlockHeldOverAFluidIsNotFlagged() throws Exception {
        assertFullDigNotFlagged(WATER);
        assertFullDigNotFlagged(state("lava"));
    }

    private static void assertFullDigNotFlagged(int server) throws Exception {
        try (var s = heldNetherrack(80, server)) {
            digOut(s);
            assertNoDigFlags(s);
        }
    }

    /** The block under a held one the client dug out is in its sight. */
    @Test
    void aDigThroughTheSpaceOfADugOutBlockHeldOverAirIsNotFlagged() throws Exception {
        assertDigThroughDugOutNotFlagged(AIR);
    }

    @Test
    void aDigThroughTheSpaceOfADugOutBlockHeldOverShortGrassIsNotFlagged() throws Exception {
        assertDigThroughDugOutNotFlagged(SHORT_GRASS);
    }

    @Test
    void aDigThroughTheSpaceOfADugOutBlockHeldOverALightIsNotFlagged() throws Exception {
        assertDigThroughDugOutNotFlagged(LIGHT);
    }

    private static void assertDigThroughDugOutNotFlagged(int server) throws Exception {
        try (var s = heldNetherrack(80, server)) {
            digOut(s);
            s.flags.clear();
            for (int tick = 0; tick < 6; tick++) s.endTick();
            s.dig(BESIDE, Direction.UP);
            s.swing();
            s.endTick();
            assertNoDigFlags(s);
        }
    }

    /** The client aborts the dig of a held block the correction turns to air. */
    @Test
    void aDigOfAHeldBlockTheCorrectionTurnsToAirIsNotFlagged() throws Exception {
        assertInterruptedDigNotFlagged(AIR, PlayerAction.ABORT_DESTROY_BLOCK);
    }

    /** The next tick's progress finishes the dig of a held block the correction turns to grass. */
    @Test
    void aDigOfAHeldBlockTheCorrectionTurnsToShortGrassIsNotFlagged() throws Exception {
        assertInterruptedDigNotFlagged(SHORT_GRASS, PlayerAction.STOP_DESTROY_BLOCK);
    }

    private static void assertInterruptedDigNotFlagged(int server, PlayerAction last) throws Exception {
        try (var s = heldNetherrack(12, server)) {
            s.dig(PLACED_BESIDE, Direction.UP);
            s.swing();
            s.endTick();
            int ticks = 1;
            for (; s.clientLevel(PLACED_BESIDE) == NETHERRACK; ticks++) {
                s.swing();
                s.endTick();
            }
            assertTrue(ticks > 2 && ticks < NETHERRACK_BY_HAND_TICKS, "the correction arrives mid-dig: " + ticks);
            assertEquals(server, s.clientLevel(PLACED_BESIDE));
            s.dig(PLACED_BESIDE, Direction.UP, last);
            s.swing();
            s.endTick();
            assertNoDigFlags(s);
        }
    }

    /**
     * A START with the block in hand, then the slot of a hotbar key pressed in the START's tick: the golden shovel
     * takes the held snow block at once, so the block under it is in the client's sight.
     */
    @Test
    void aHeldBlockTheUnsentSlotBreaksAtOnceLeavesTheBlockUnderItVisible() throws Exception {
        try (var s = heldSnowBlock(40, "minecraft:golden_shovel")) {
            startThenSlotThenStartUnder(s);
            assertNoDigFlags(s);
            assertEquals(AIR, s.clientLevel(PLACED_BESIDE));
        }
    }

    @Test
    void aHeldBlockTheUnsentSlotLeavesStandingHidesTheBlockUnderIt() throws Exception {
        try (var s = heldSnowBlock(40, "minecraft:stick")) {
            startThenSlotThenStartUnder(s);
            assertTrue(s.flags.containsKey("BreakVisibility"), s.flags.toString());
        }
    }

    @Test
    void aStartOnTheAirTheCorrectionLeftIsFlaggedWhateverSlotFollows() throws Exception {
        try (var s = heldSnowBlock(2, "minecraft:golden_shovel")) {
            for (int tick = 0; tick < 6; tick++) s.endTick();
            assertEquals(AIR, s.clientLevel(PLACED_BESIDE));
            startThenSlotThenStartUnder(s);
            assertTrue(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    private static Session heldSnowBlock(int pongDelayTicks, String nextSlot) throws Exception {
        var s = held("snow_block", pongDelayTicks, AIR);
        s.f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET + 1, OfflineCultTestBootstrap.item(nextSlot));
        return s;
    }

    private static void startThenSlotThenStartUnder(Session s) {
        s.dig(PLACED_BESIDE, Direction.UP);
        s.swing();
        s.endTick();
        s.select(1);
        s.dig(BESIDE, Direction.UP);
        s.swing();
        s.endTick();
    }

    /**
     * Minecraft#startUseItem waits only for a block still being destroyed: slime breaks at its START. The use clicks
     * the block the tick's pick hit.
     */
    @Test
    void aUseAfterAStartThatBreaksAHeldBlockAtOnceIsNotFlagged() throws Exception {
        try (var s = held("slime_block", 12, WATER)) {
            s.dig(PLACED_BESIDE, Direction.UP);
            s.place(PLACED_BESIDE, Direction.UP);
            assertFalse(s.flags.containsKey("PacketOrderI"), s.flags.toString());
            assertFalse(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    /**
     * Minecraft#startAttack starts no dig on the air that MultiPlayerGameMode#destroyBlock left in the ClientLevel. The
     * client answers no ping here, and its held block still breaks once.
     */
    @Test
    void aSecondStartOnAHeldBlockThatBrokeAtOnceIsFlagged() throws Exception {
        for (int server : new int[] {AIR, WATER, state("lava")}) {
            for (int ticksBetween = 0; ticksBetween < 2; ticksBetween++) {
                try (var s = held("slime_block", 200, server)) {
                    s.dig(PLACED_BESIDE, Direction.UP);
                    assertNoDigFlags(s);
                    assertEquals(AIR, s.clientLevel(PLACED_BESIDE));
                    for (int tick = 0; tick < ticksBetween; tick++) s.endTick();
                    s.dig(PLACED_BESIDE, Direction.UP);
                    assertTrue(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
                }
            }
        }
    }

    @Test
    void aUseDuringTheDigOfAHeldBlockIsFlagged() throws Exception {
        try (var s = held("netherrack", 12, AIR)) {
            s.dig(PLACED_BESIDE, Direction.UP);
            s.place(PLACED_BESIDE, Direction.UP);
            assertTrue(s.flags.containsKey("PacketOrderI"), s.flags.toString());
        }
    }

    /** A connection that stalls mid-dig delivers one swing per tick of the dig at once. */
    @Test
    void theSwingsOfAHeldBlocksDigAreNoClicks() throws Exception {
        try (var s = held("obsidian", 200, AIR)) {
            s.dig(PLACED_BESIDE, Direction.UP);
            for (int tick = 0; tick < 170; tick++) {
                s.swing();
                s.endTick();
            }
            assertFalse(s.flags.containsKey("AutoClickerLimit"), s.flags.toString());
        }
    }

    @Test
    void swingsAfterAHeldBlockBrokeAtItsStartAreClicks() throws Exception {
        try (var s = held("slime_block", 200, WATER)) {
            s.dig(PLACED_BESIDE, Direction.UP);
            for (int tick = 0; tick < 170; tick++) {
                s.swing();
                s.endTick();
            }
            assertTrue(s.flags.containsKey("AutoClickerLimit"), s.flags.toString());
        }
    }

    private static Session heldNetherrack(int pongDelayTicks, int server) throws Exception {
        return held("netherrack", pongDelayTicks, server);
    }

    /** A withheld placement of {@code block} over {@code server} at {@link #PLACED_BESIDE}, with the dig checks on. */
    private static Session held(String block, int pongDelayTicks, int server) throws Exception {
        var s = Session.withBreakChecks(pongDelayTicks);
        s.f.player.checkManager.getCheck(AirLiquidBreak.class).setEnabled(true);
        s.f.player.checkManager.getCheck(FastBreak.class).setEnabled(true);
        s.f.player.compensatedWorld.updateBlock(PLACED_BESIDE, server);
        s.f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:" + block, 64));
        withholdPlacementBeside(s);
        // Minecraft#pick saw the block for the first time in the tick after the use.
        s.endTick();
        assertEquals(state(block), s.clientLevel(PLACED_BESIDE));
        assertEquals(server, s.world(PLACED_BESIDE));
        return s;
    }

    private static void digOut(Session s) {
        s.dig(PLACED_BESIDE, Direction.UP);
        s.swing();
        s.endTick();
        for (int tick = 1; tick < NETHERRACK_BY_HAND_TICKS; tick++) {
            s.swing();
            s.endTick();
        }
        s.dig(PLACED_BESIDE, Direction.UP, PlayerAction.STOP_DESTROY_BLOCK);
        s.swing();
        s.endTick();
    }

    private static void assertNoDigFlags(Session s) {
        for (String check : List.of("AirLiquidBreak", "FastBreak", "BreakVisibility")) {
            assertFalse(s.flags.containsKey(check), s.flags.toString());
        }
    }

    /** WrongBreak takes a dig of the block a withheld placement left as one that lasts until its own STOP. */
    @Test
    void aStopOnAnotherBlockThanTheHeldOneBeingDugIsAWrongBreak() throws Exception {
        for (BlockPos stopped : List.of(PLACED_BESIDE, SUPPORT)) {
            try (var s = Session.withBreakChecks(12)) {
                s.f.player.checkManager.getCheck(WrongBreak.class).setEnabled(true);
                s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
                withholdPlacementBeside(s);
                assertEquals(STONE, s.clientLevel(PLACED_BESIDE));
                s.dig(PLACED_BESIDE, Direction.UP);
                s.endTick();
                s.dig(stopped, Direction.UP, PlayerAction.STOP_DESTROY_BLOCK);
                assertEquals(stopped.equals(SUPPORT), s.flags.containsKey("WrongBreak"), s.flags.toString());
            }
        }
    }

    /** PositionBreakA compares the eye with the outline of the block the client holds: a slab's top lies under it. */
    @Test
    void aDigOnTopOfAHeldBlockIsJudgedByItsOutline() throws Exception {
        BlockPos held = PLACED_BESIDE.relative(Direction.UP);
        for (String block : List.of("stone_slab", "stone")) {
            try (var s = Session.withBreakChecks(12)) {
                s.f.player.checkManager.getCheck(PositionBreakA.class).setEnabled(true);
                s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
                s.settle();
                s.f.player.compensatedWorld.holdClientOnly(held, state(block), 1);
                s.dig(held, Direction.UP);
                assertEquals(block.equals("stone"), s.flags.containsKey("PositionBreakA"), s.flags.toString());
            }
        }
    }

    /** MultiActionsL lets 26.3's Minecraft#pauseGame abort the dig of a held block, and no other dig action. */
    @Test
    void theAbortOfAHeldBlocksDigOverAnOpenContainerIsNotFlaggedAndANewDigIs() throws Exception {
        try (var s = Session.withBreakChecks(12)) {
            MultiActionsL check = s.f.player.checkManager.getCheck(MultiActionsL.class);
            check.setEnabled(true);
            s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
            withholdPlacementBeside(s);
            assertEquals(STONE, s.clientLevel(PLACED_BESIDE));
            s.dig(PLACED_BESIDE, Direction.UP);
            s.endTick();
            s.openChest();
            assertTrue(s.f.player.openWindow.mustBeOpen());
            s.dig(PLACED_BESIDE, Direction.DOWN, PlayerAction.ABORT_DESTROY_BLOCK);
            assertFalse(s.flags.containsKey(check.getCheckName()), s.flags.toString());
            s.dig(SUPPORT, Direction.UP);
            assertTrue(s.flags.containsKey(check.getCheckName()), s.flags.toString());
        }
    }

    /**
     * A recorded session: the server answers an off-hand placement with air, the client places
     * against its own prediction of it before that answer reaches it, then digs the second prediction before its
     * answer arrives.
     */
    @Test
    void theRecordedDigOfAnOffHandPlacementOnAnUnansweredOneIsNotFlagged() throws Exception {
        try (var s = recordedOffHandPlacements()) {
            assertEquals(NETHERRACK, s.clientLevel(RECORDED_SECOND));
            assertEquals(AIR, s.world(RECORDED_SECOND));
            s.receive(s.f.fixture.encode(
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(
                            PlayerAction.START_DESTROY_BLOCK, RECORDED_SECOND, Direction.NORTH, 262)));
            s.endTick();
            assertFalse(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    @Test
    void theRecordedDigOnceTheClientTookTheAnswerIsFlagged() throws Exception {
        try (var s = recordedOffHandPlacements()) {
            for (int tick = 0; tick < 2; tick++) s.endTick();
            assertEquals(AIR, s.clientLevel(RECORDED_SECOND));
            s.receive(s.f.fixture.encode(
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(
                            PlayerAction.START_DESTROY_BLOCK, RECORDED_SECOND, Direction.NORTH, 262)));
            s.endTick();
            assertTrue(s.flags.containsKey("AirLiquidBreak"), s.flags.toString());
        }
    }

    /**
     * The recorded session's packets, with its blocks, hands, sequences, looks and four-tick
     * ping; the player stands where it sent each tick's uses and sends no movement.
     */
    private static Session recordedOffHandPlacements() throws Exception {
        var s = new Session(4, RECORDED_FIRST_USES_AT, 44.17919158935547F, 10.173733711242676F, true);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) s.f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
        for (int y = 0; y < RECORDED_BLOCKS.length; y++) {
            for (int z = 0; z < RECORDED_BLOCKS[y].length; z++) {
                for (int x = 0; x < RECORDED_BLOCKS[y][z].length; x++) {
                    s.f.player.compensatedWorld.updateBlock(
                            new BlockPos(7 + x, 67 + y, 12 + z), state(RECORDED_BLOCKS[y][z][x]));
                }
            }
        }
        s.f.player.getInventory().inventory.setHeldItem(SimItemStack.EMPTY);
        ItemUseTestSupport.setOffhand(s.f.player, ItemUtil.modelItems().stack("minecraft:netherrack", 64));
        JavaTickFixture.setField(
                BadPacketsH.class, s.f.player.checkManager.getCheck(BadPacketsH.class), "lastSequence", 255);
        s.placement = AIR;
        s.f.player.checkManager.getCheck(AirLiquidBreak.class).setEnabled(true);
        s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
        standAt(s, RECORDED_FIRST_USES_AT);
        s.settle();

        s.recordedUses(RECORDED_SUPPORT, Direction.NORTH, new Vec3d(0.6924505829811096, 0.36054834723472595, 0.0), 256);
        assertEquals(2, s.placesHandled, "both use-ons reach the server, which answers with air");
        assertTrue(s.flags.isEmpty(), s.flags.toString());
        for (int tick = 0; tick < 3; tick++) s.endTick();
        standAt(s, RECORDED_SECOND_USES_AT);
        s.f.player.xRot = 37.18346405029297F;
        s.f.player.yRot = 2.9281513690948486F;
        s.recordedUses(RECORDED_FIRST, Direction.EAST, new Vec3d(1.0, 0.5612818598747253, 0.37827450037002563), 259);
        assertEquals(2, s.placesHandled, "the use-ons on the client's own prediction are withheld");
        assertEquals(NETHERRACK, s.clientLevel(RECORDED_FIRST));
        for (int tick = 0; tick < 4; tick++) s.endTick();
        return s;
    }

    /** The player at rest on the ground at {@code at}, sending no movement until it moves. */
    private static void standAt(Session s, Vec3 at) {
        s.f.place(at, RESTING);
        s.f.player.onGround = s.f.player.lastOnGround = true;
        s.f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        s.f.player.checkManager.getSimulationProcessor().seedStartingVelocity(RESTING);
    }

    /** Minecraft#handleKeybinds runs every click of a tick on one pick: the second is made on the block of the first. */
    @Test
    void theSecondWithheldPlacementOfATickOnReplacedGrassStandsOnTheFirst() throws Exception {
        try (var s = offHandClicksOnGrassUnderAFall(2)) {
            assertEquals(0, s.placesHandled);
            assertEquals(STONE, s.clientLevel(PLACED));
            assertEquals(STONE, s.clientLevel(PLACED.relative(Direction.UP)));
            assertEquals(SHORT_GRASS, s.world(PLACED));
            assertEquals(AIR, s.world(PLACED.relative(Direction.UP)));
            landOnTheSecondBlock(s);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aLandingWhereOneWithheldPlacementOnReplacedGrassLeavesAirIsFlagged() throws Exception {
        try (var s = offHandClicksOnGrassUnderAFall(1)) {
            assertEquals(STONE, s.clientLevel(PLACED));
            assertEquals(AIR, s.clientLevel(PLACED.relative(Direction.UP)));
            landOnTheSecondBlock(s);
            assertTrue(s.flags.containsKey("GroundSpoof"), s.flags.toString());
        }
    }

    /** A fall from rest over short grass, the server's window filled, with {@code clicks} off-hand clicks on it. */
    private static Session offHandClicksOnGrassUnderAFall(int clicks) throws Exception {
        var s = new Session(40, FALLING_FROM, -90F, 90F);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
        s.f.player.compensatedWorld.updateBlock(PLACED, SHORT_GRASS);
        s.f.player.getInventory().inventory.setHeldItem(SimItemStack.EMPTY);
        ItemUseTestSupport.setOffhand(s.f.player, ItemUtil.modelItems().stack("minecraft:stone", 64));
        s.f.place(FALLING_FROM, Vec3.ZERO);
        for (int use = 0; use < 9; use++) s.use();
        s.move(FALLING_FROM, false);
        s.endTick();
        s.flags.clear();
        for (int click = 0; click < clicks; click++) {
            s.recordedUses(PLACED, Direction.UP, new Vec3d(0.5, 0.8125, 0.5), s.sequence + 1 + 3 * click);
        }
        return s;
    }

    private static void landOnTheSecondBlock(Session s) {
        Vec3 at = FALLING_FROM;
        double velocity = 0;
        double top = FLOOR_Y + 2;
        while (at.y > top) {
            velocity = (velocity - 0.08) * (double) 0.98F;
            boolean landed = at.y + velocity <= top;
            at = new Vec3(at.x, landed ? top : at.y + velocity, at.z);
            s.move(at, landed);
            s.endTick();
        }
    }

    /** Nine uses fill the server's window, so the placement on {@link #BESIDE} after them is withheld. */
    private static void withholdPlacementBeside(Session s) {
        s.settle();
        s.f.player.yRot = PITCH_AT_BESIDE;
        s.move(START, true);
        s.endTick();
        for (int use = 0; use < 9; use++) s.use();
        s.endTick();
        s.place(BESIDE, Direction.UP);
        assertEquals(0, s.placesHandled);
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
    void aHandledPickupOfTheWaterOnlyTheClientHoldsEndsIt() throws Exception {
        try (var s = new Session(20)) {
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
            for (int tick = 0; tick < 10; tick++) s.endTick();
            assertEquals(WATER, s.clientLevel(PLACED));
            s.use();

            assertEquals(10, s.usesHandled);
            assertEquals(AIR, s.world(PLACED));
            assertEquals(AIR, s.clientLevel(PLACED));
            assertEquals("minecraft:water_bucket", s.f.player.getInventory().getHeldItem().itemKey());
        }
    }

    @Test
    void aHandledPickupOfWaterTheClientAlreadyTookFillsNoBucket() throws Exception {
        try (var s = new Session(20)) {
            s.plains();
            s.f.player.compensatedWorld.updateBlock(PLACED, WATER);
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            s.settle();
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            var hand = s.f.player.getInventory().inventory;
            hand.setHeldItem(ItemUtil.modelItems().stack("minecraft:bucket", 1));
            s.use();
            for (int tick = 0; tick < 10; tick++) s.endTick();
            assertEquals(WATER, s.world(PLACED));
            assertEquals(AIR, s.clientLevel(PLACED));
            hand.setHeldItem(ItemUtil.modelItems().stack("minecraft:bucket", 1));
            s.use();

            assertEquals(10, s.usesHandled);
            assertEquals(WATER, s.world(PLACED));
            assertEquals("minecraft:bucket", s.f.player.getInventory().getHeldItem().itemKey());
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
            this(pongDelayTicks, start, yaw, pitch, false);
        }

        /** A session whose digs reach the break checks. */
        static Session withBreakChecks(int pongDelayTicks) throws Exception {
            return new Session(pongDelayTicks, START, -90F, 90F, true);
        }

        private Session(int pongDelayTicks, Vec3 start, float yaw, float pitch, boolean breakChecks) throws Exception {
            this.pongDelayTicks = pongDelayTicks;
            this.start = start;
            highest = start.y;
            furthestEast = start.x;
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                // PacketManager#registerListeners has the break checks judge a dig before its break is predicted.
                if (breakChecks) routes.registerReceiveListener(PacketListenerPriority.LOW, new PacketPlayerDigging());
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

        /**
         * MultiPlayerGameMode#useItemOn with an empty main hand: the main hand's use-on and use pass, then the off
         * hand's use-on at {@code sequence + 2}.
         */
        void recordedUses(BlockPos support, Direction face, Vec3d cursor, int sequence) {
            recordedUseOn(Hand.MAIN_HAND, support, face, cursor, sequence);
            ByteBuf use = f.fixture.id(ServerboundPackets.USE_ITEM, "use_item");
            Wire.writeVarInt(use, Hand.MAIN_HAND.ordinal());
            Wire.writeVarInt(use, sequence + 1);
            use.writeFloat(f.player.xRot).writeFloat(f.player.yRot);
            receive(use);
            recordedUseOn(Hand.OFF_HAND, support, face, cursor, sequence + 2);
        }

        private void recordedUseOn(Hand hand, BlockPos support, Direction face, Vec3d cursor, int sequence) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, hand.ordinal());
            Wire.writeBlockPos(frame, support);
            Wire.writeVarInt(frame, face.ordinal());
            frame.writeFloat((float) cursor.x()).writeFloat((float) cursor.y()).writeFloat((float) cursor.z());
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, sequence);
            receive(frame);
        }

        /** MultiPlayerGameMode#startDestroyBlock's START on {@code pos}. */
        void dig(BlockPos pos, Direction face) {
            dig(pos, face, PlayerAction.START_DESTROY_BLOCK);
        }

        void dig(BlockPos pos, Direction face, PlayerAction action) {
            receive(f.fixture.encode(
                    ServerboundPackets.PLAYER_ACTION, new ServerboundPlayerAction(action, pos, face, ++sequence)));
        }

        void select(int slot) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.SET_CARRIED_ITEM, "set_carried_item");
            frame.writeShort(slot);
            receive(frame);
        }

        /** LocalPlayer#swing's main-hand punch. */
        void swing() {
            receive(f.fixture.id(ServerboundPackets.SWING, "punch"));
        }

        /** A chest opens and stays open for three ticks. */
        void openChest() {
            var packet = new ClientboundOpenScreen(1, "minecraft:generic_9x3");
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
            new PacketPlayerWindow().onOpenScreen(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) endTick();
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
