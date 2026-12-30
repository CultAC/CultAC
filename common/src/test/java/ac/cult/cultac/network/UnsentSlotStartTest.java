package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#handleKeybinds selects a hotbar key's slot before Minecraft#startAttack, and
 * MultiPlayerGameMode#startDestroyBlock sends START before MultiPlayerGameMode#tick sends that slot in the next tick.
 * The START is dug with the new item and the mining efficiency the client last received, here the old item's, so the
 * client breaks dirt at once with a shovel while the server, which judges the START with the pickaxe, keeps it. The
 * client then digs the block behind it before it applies the acknowledgement.
 */
class UnsentSlotStartTest {
    private static final int LATE = 40;
    private static final ClientVersion[] MODELED = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3, ClientVersion.V_26_4
    };
    private static final int AIR = state("air");
    private static final int DIRT = state("dirt");
    private static final int LEAVES = state("oak_leaves");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** At the client's eyes, east of {@link #START}, and the block behind it. */
    private static final BlockPos AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);

    private static final BlockPos BEHIND = AT_EYES.relative(Direction.EAST);
    private static final int PICKAXE_SLOT = 1;
    private static final int SHOVEL_SLOT = 8;
    private static final int STICK_SLOT = 2;
    private static final int SHEARS_SLOT = 3;
    private static final int SWORD_SLOT = 5;
    /** Efficiency IV's mining_efficiency, which the client holds from the pickaxe. */
    private static final double PICKAXE_EFFICIENCY = 17;

    /** A sword mines leaves at 1.5. Instant damage needs 0.2 * 30, so the synced bonus must reach 4.5. */
    @Test
    void useBehindLeavesProvesThePreviousTicksHotbarBreak() throws Exception {
        for (double efficiency : new double[] {4.5, 4.49}) {
            try (var s = Session.withBreakChecks(LATE)) {
                var digs = swordOnLeaves(s, efficiency);
                digs.start(AT_EYES);
                s.swing();
                s.endTick();
                digs.select(SWORD_SLOT);
                useBehind(s);

                if (efficiency == 4.5) {
                    assertTrue(s.flags.isEmpty(), s.flags.toString());
                    assertEquals(AIR, s.world(AT_EYES));
                    for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
                    assertEquals(LEAVES, s.world(AT_EYES));
                } else {
                    assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
                    assertEquals(LEAVES, s.world(AT_EYES));
                }
            }
        }
    }

    @Test
    void useCannotSeeThroughLeavesInTheDigTickOrAfterAcknowledgement() throws Exception {
        for (boolean sameTick : new boolean[] {true, false}) {
            try (var s = Session.withBreakChecks(0)) {
                var digs = swordOnLeaves(s, PICKAXE_EFFICIENCY);
                digs.start(AT_EYES);
                s.swing();
                if (!sameTick) s.endTick();
                digs.select(SWORD_SLOT);
                useBehind(s);
                assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
                assertEquals(LEAVES, s.world(AT_EYES));
            }
        }
    }

    /** An instant replacement leaves the old dig active until continueAttack(false) stops it. */
    @Test
    void stoppingTheOldDigDoesNotUndoAnInstantReplacement() throws Exception {
        for (var version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            try (var s = Session.withBreakChecks(LATE)) {
                var digs = swordOnLeaves(s, 4.5);
                JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
                replaceDig(s, digs);
                digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES, Direction.DOWN);
                s.endTick();
                digs.select(SWORD_SLOT);
                useBehind(s, 3);
                assertTrue(s.flags.isEmpty(), s.flags.toString());
                assertEquals(AIR, s.world(AT_EYES));
                for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
                assertEquals(LEAVES, s.world(AT_EYES));
            }
        }
    }

    @Test
    void stoppingASlowOrAcknowledgedReplacementLeavesTheBlockInTheWay() throws Exception {
        for (int delay : new int[] {LATE, 0}) {
            try (var s = Session.withBreakChecks(delay)) {
                var digs = swordOnLeaves(s, delay == LATE ? 4.49 : 4.5);
                replaceDig(s, digs);
                digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES, Direction.DOWN);
                s.endTick();
                digs.select(SWORD_SLOT);
                useBehind(s, 3);
                assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
                assertEquals(LEAVES, s.world(AT_EYES));
            }
        }
    }

    @Test
    void onlyTheImmediateStopOfTheOldTargetCanLeaveAReplacementBreak() throws Exception {
        for (boolean interrupted : new boolean[] {true, false}) {
            try (var s = Session.withBreakChecks(LATE)) {
                var digs = swordOnLeaves(s, 4.5);
                replaceDig(s, digs);
                if (interrupted) s.swing();
                digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, interrupted ? AT_EYES : BEHIND, Direction.DOWN);
                s.endTick();
                digs.select(SWORD_SLOT);
                useBehind(s, 3);
                assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
                assertEquals(LEAVES, s.world(AT_EYES));
            }
        }
    }

    @Test
    void pickingTheAbortedBlockAgainKeepsItInTheLevel() throws Exception {
        try (var s = Session.withBreakChecks(LATE)) {
            var digs = swordOnLeaves(s, 4.5);
            replaceDig(s, digs);
            digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES, Direction.DOWN);
            s.endTick();
            digs.select(SWORD_SLOT);
            s.f.player.xRot = -90F;
            s.f.player.yRot = 0F;
            s.recordedUses(AT_EYES, Direction.WEST, new Vec3d(0, START.y + 1.62F - AT_EYES.getY(), 0.5), 3);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(LEAVES, s.world(AT_EYES));
        }
    }

    @Test
    void releasingAnOrdinaryDigBeforeScrollingDoesNotBreakTheBlock() throws Exception {
        try (var s = Session.withBreakChecks(LATE)) {
            var digs = swordOnLeaves(s, 4.5);
            digs.start(AT_EYES);
            s.swing();
            digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES, Direction.DOWN);
            s.endTick();
            digs.select(SWORD_SLOT);
            useBehind(s);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertEquals(LEAVES, s.world(AT_EYES));
        }
    }

    private static void replaceDig(Session s, Digs digs) {
        digs.start(AT_EYES);
        s.swing();
        s.swing();
        s.endTick();
        digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES);
        digs.start(AT_EYES);
        s.swing();
    }

    @Test
    void abortBeforeUseLeavesTheBlockInTheWay() throws Exception {
        try (var s = Session.withBreakChecks(LATE)) {
            var digs = swordOnLeaves(s, PICKAXE_EFFICIENCY);
            digs.start(AT_EYES);
            s.swing();
            s.endTick();
            digs.select(SWORD_SLOT);
            digs.receive(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES);
            useBehind(s);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertEquals(LEAVES, s.world(AT_EYES));
        }
    }

    private static Digs swordOnLeaves(Session s, double efficiency) throws Exception {
        var digs = setUp(s, efficiency, LEAVES);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", ClientVersion.V_26_3);
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET + SWORD_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_sword"));
        return digs;
    }

    private static void useBehind(Session s) {
        useBehind(s, 2);
    }

    private static void useBehind(Session s, int sequence) {
        // Session answers every use-on with a placement. Observe the dig acknowledgement before those answers.
        s.answerLate = LATE + 3;
        s.f.player.xRot = -90F;
        s.f.player.yRot = 0F;
        s.recordedUses(BEHIND, Direction.WEST, new Vec3d(0, START.y + 1.62F - BEHIND.getY(), 0.5), sequence);
    }

    @Test
    void aStartDugWithTheSlotTheNextTickSendsBreaksItsBlockInTheClientsLevel() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgement");

            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(DIRT, s.world(AT_EYES), "the client applied the acknowledgement");
        }
    }

    /** Shears take leaves in one tick by their own tool rule, an empty hand does not. */
    @Test
    void leavesDugWithShearsTheNextTickSendsLeaveTheBlockAboveVisible() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, 0, LEAVES);
            var storage = s.f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET + PICKAXE_SLOT, null);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(SHEARS_SLOT);
            digs.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgement");
        }
    }

    @Test
    void aStartAcknowledgedAfterTheNextDigBreaksItsBlockUntilThatAcknowledgement() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.receive(PlayerAction.START_DESTROY_BLOCK, BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES));

            digs.acknowledge();
            s.endTick();
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgement");
            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(DIRT, s.world(AT_EYES), "the client applied the acknowledgement");
        }
    }

    /** MouseHandler#onScroll after the START: MultiPlayerGameMode#startDestroyBlock aborts the block it destroys. */
    @Test
    void anAbortAfterTheSlotKeepsTheBlockAndFlagsADigThroughIt() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.send(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES);
            assertEquals(DIRT, s.world(AT_EYES));
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aDigThroughTheBlockWithNoSlotSentFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.start(AT_EYES);
            s.endTick();
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
            assertEquals(DIRT, s.world(AT_EYES));
        }
    }

    @Test
    void aSlotWhoseItemLeavesTheBlockStandingFlagsADigThroughIt() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(STICK_SLOT);
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** The client holds the shovel's own efficiency: an iron shovel takes dirt in more than one tick. */
    @Test
    void aShovelWithoutTheStaleEfficiencyFlagsADigThroughTheBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, 0);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** MultiPlayerGameMode#tick sends the slot first in the tick after the START, never later. */
    @Test
    void aSlotSentTwoTicksAfterTheStartFlagsADigThroughTheBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);

            digs.start(AT_EYES);
            s.endTick();
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /**
     * A recorded 26.2 dig: a stem the client just placed, the START of a hotbar key's axe with an empty slot sent, that
     * slot in the next tick, and a START on the block the stem hid two ticks later, once an earlier break's
     * MultiPlayerGameMode#destroyDelay ran out, with no ABORT between.
     */
    @Test
    void aRecordedAxeStartOfEachModeledVersionBreaksTheStemInTheClientsLevel() throws Exception {
        for (ClientVersion version : MODELED) {
            try (var s = new Session(LATE)) {
                var digs = axeOnStem(s, version);

                digs.start(AT_EYES);
                s.endTick();
                digs.select(SHOVEL_SLOT);
                s.endTick();
                s.endTick();
                digs.start(BEHIND);
                assertTrue(s.flags.isEmpty(), version + " " + s.flags);
                assertEquals(AIR, s.world(AT_EYES), version.toString());
            }
        }
    }

    /** The acknowledgement puts the stem back in the ClientLevel. */
    @Test
    void aStemDugThroughOnceTheClientTookTheAcknowledgementFlags() throws Exception {
        for (ClientVersion version : MODELED) {
            try (var s = new Session(0)) {
                var digs = axeOnStem(s, version);

                digs.start(AT_EYES);
                s.endTick();
                digs.select(SHOVEL_SLOT);
                s.endTick();
                s.endTick();
                digs.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    @Test
    void anAbortTicksAfterTheSlotKeepsTheStemInEachModeledVersion() throws Exception {
        for (ClientVersion version : MODELED) {
            try (var s = new Session(LATE)) {
                var digs = axeOnStem(s, version);

                digs.start(AT_EYES);
                s.endTick();
                digs.select(SHOVEL_SLOT);
                s.endTick();
                s.endTick();
                digs.send(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES);
                digs.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    @Test
    void aStemDugThroughWithNoSlotSentFlagsInEachModeledVersion() throws Exception {
        for (ClientVersion version : MODELED) {
            try (var s = new Session(LATE)) {
                var digs = axeOnStem(s, version);

                digs.start(AT_EYES);
                s.endTick();
                s.endTick();
                s.endTick();
                digs.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    @Test
    void aClientVersionOutsideTheModeledOnesKeepsTheBlockAndFlagsADigThroughIt() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, PICKAXE_EFFICIENCY);
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", ClientVersion.V_26_1);

            digs.start(AT_EYES);
            s.endTick();
            digs.select(SHOVEL_SLOT);
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** The hotbar key's slot follows the START in its tick when its item leaves the block standing. */
    @Test
    void aBlockTheSlotOfTheStartsTickDigsSlowlyStandsUntilItsStop() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, 0, LEAVES);
            digs.select(SHEARS_SLOT);
            s.endTick();

            digs.start(AT_EYES);
            assertEquals(AIR, s.world(AT_EYES), "the shears break the leaves at once");
            digs.select(STICK_SLOT);
            assertEquals(LEAVES, s.world(AT_EYES));
            for (int tick = 0; tick < 5; tick++) s.endTick();
            digs.send(PlayerAction.STOP_DESTROY_BLOCK, AT_EYES);
            assertEquals(AIR, s.world(AT_EYES));
            s.endTick();
            digs.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aDigThroughTheBlockTheSlotOfTheStartsTickLeavesFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s, 0, LEAVES);
            digs.select(SHEARS_SLOT);
            s.endTick();

            digs.start(AT_EYES);
            digs.select(STICK_SLOT);
            s.endTick();
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    private static Digs axeOnStem(Session s, ClientVersion version) throws Exception {
        var digs = setUp(s, 0, state("mushroom_stem"));
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET + PICKAXE_SLOT, null);
        storage.setItem(Inventory.HOTBAR_OFFSET + SHOVEL_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_axe"));
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        return digs;
    }

    /** Entity#move falls in the START's tick through the block the shovel broke, ahead of the shovel's slot. */
    @Test
    void theClientFallsThroughTheBlockUnderItBeforeTheSlotFollows() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = standingOnDirt(s, PICKAXE_EFFICIENCY);

            digs.receive(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            s.move(FALLEN, false);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly());
            s.endTick();
            digs.select(SHOVEL_SLOT);
            double velocity = (JavaTickFixture.RESTING_Y - 0.08) * (double) 0.98F;
            s.move(FALLEN.add(0.0, velocity, 0.0), false);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly(), "the acknowledgement ends the client's break");

            digs.acknowledge();
            s.f.pongThrough(s.f.player.lastTransactionSent.get());
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly());
            assertEquals(DIRT, s.world(UNDER));
        }
    }

    @Test
    void aFallThroughTheBlockNoHotbarItemBreaksAtOnceFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = standingOnDirt(s, 0);

            digs.receive(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            s.move(FALLEN, false);
            assertTrue(s.flags.containsKey("Simulation"), s.flags.toString());
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly());
        }
    }

    @Test
    void aFallWithNoStartFlags() throws Exception {
        try (var s = new Session(LATE)) {
            standingOnDirt(s, PICKAXE_EFFICIENCY);

            s.move(FALLEN, false);
            assertTrue(s.flags.containsKey("Simulation"), s.flags.toString());
        }
    }

    @Test
    void aFallTheNextSlotCannotExplainKeepsNoBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = standingOnDirt(s, PICKAXE_EFFICIENCY);
            digs.receive(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            s.move(FALLEN, false);
            s.endTick();
            digs.select(STICK_SLOT);
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly());
        }
        try (var s = new Session(LATE)) {
            var digs = standingOnDirt(s, PICKAXE_EFFICIENCY);
            digs.receive(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            s.move(FALLEN, false);
            s.endTick();
            s.endTick();
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly(), "no slot followed");
        }
    }

    /**
     * A walk against the dirt ends on its face, and the tick that breaks it goes on by the key input alone: the engine
     * takes a stop on that face for as likely, so only Phase reads the block.
     */
    @Test
    void theClientWalksIntoTheBlockItBrokeBeforeTheSlotFollows() throws Exception {
        for (ClientVersion version : MODELED) {
            try (var s = new Session(LATE)) {
                var digs = walkingAgainstDirt(s, version, PICKAXE_EFFICIENCY);

                digs.receive(PlayerAction.START_DESTROY_BLOCK, AT_FEET);
                s.move(INSIDE, true);
                assertTrue(s.flags.isEmpty(), version + " " + s.flags);
                assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
                s.endTick();
                digs.select(SHOVEL_SLOT);
                assertTrue(s.f.player.compensatedWorld.holdsClientOnly(), "the slot keeps the break");
            }
        }
    }

    @Test
    void aWalkIntoTheBlockNoHotbarItemBreaksAtOnceFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = walkingAgainstDirt(s, ClientVersion.V_1_21_11, 0);

            digs.receive(PlayerAction.START_DESTROY_BLOCK, AT_FEET);
            s.move(INSIDE, true);
            assertEquals(1, s.flags.getOrDefault("Phase", 0), s.flags.toString());
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly());
        }
    }

    @Test
    void aWalkIntoTheBlockWithNoStartFlags() throws Exception {
        try (var s = new Session(LATE)) {
            walkingAgainstDirt(s, ClientVersion.V_1_21_11, PICKAXE_EFFICIENCY);

            s.move(INSIDE, true);
            assertEquals(1, s.flags.getOrDefault("Phase", 0), s.flags.toString());
        }
    }

    @Test
    void aWalkIntoAnotherBlockThanTheOneTheStartBrokeFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = walkingAgainstDirt(s, ClientVersion.V_1_21_11, PICKAXE_EFFICIENCY);

            digs.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
            s.move(INSIDE, true);
            assertEquals(1, s.flags.getOrDefault("Phase", 0), s.flags.toString());
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly());
        }
    }

    private static final BlockPos AT_FEET = new BlockPos(1, FLOOR_Y, 0);
    private static final Vec3 AGAINST = new Vec3(1.0 - (double) (0.6F / 2.0F), FLOOR_Y, 0.5);
    /** One tick's forward input past {@link #AGAINST}. */
    private static final Vec3 INSIDE = AGAINST.add(0.98F * 0.1F, 0.0, 0.0);

    private static Digs walkingAgainstDirt(Session s, ClientVersion version, double efficiency) throws Exception {
        var digs = setUp(s, efficiency);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        s.f.player.compensatedWorld.updateBlock(AT_FEET, DIRT);
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        s.f.player.xRot = -90F;
        s.f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        s.move(START.add(0.098, 0.0, 0.0), true);
        s.endTick();
        s.move(AGAINST, true);
        s.endTick();
        assertTrue(s.flags.isEmpty(), s.flags.toString());
        return digs;
    }

    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final Vec3 FALLEN = START.add(0.0, JavaTickFixture.RESTING_Y, 0.0);

    private static Digs standingOnDirt(Session s, double efficiency) throws Exception {
        s.f.player.compensatedWorld.updateBlock(UNDER, DIRT);
        return setUp(s, efficiency);
    }

    private static Digs setUp(Session s, double efficiency) {
        return setUp(s, efficiency, DIRT);
    }

    private static Digs setUp(Session s, double efficiency, int block) {
        var world = s.f.player.compensatedWorld;
        world.updateBlock(AT_EYES, block);
        world.updateBlock(BEHIND, block);
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(
                Inventory.HOTBAR_OFFSET + PICKAXE_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_pickaxe"));
        storage.setItem(Inventory.HOTBAR_OFFSET + SHOVEL_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_shovel"));
        storage.setItem(Inventory.HOTBAR_OFFSET + STICK_SLOT, OfflineCultTestBootstrap.item("minecraft:stick"));
        storage.setItem(Inventory.HOTBAR_OFFSET + SHEARS_SLOT, OfflineCultTestBootstrap.item("minecraft:shears"));
        s.readsTeleports = true;
        s.move(START, true);
        s.endTick();
        s.settle();
        var digs = new Digs(s);
        digs.select(PICKAXE_SLOT);
        s.endTick();
        s.f.player.compensatedEntities.getSelf().miningEfficiency = efficiency;
        return digs;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /**
     * MultiPlayerGameMode#startDestroyBlock by hand, sent with the look from the eyes at {@link #START} on the middle of
     * the west face. ServerGamePacketListenerImpl#handlePlayerAction acknowledges each in the tick it arrives.
     */
    private static final class Digs {
        private final Session s;
        private int sequence;

        Digs(Session s) {
            this.s = s;
        }

        void start(BlockPos pos) {
            send(PlayerAction.START_DESTROY_BLOCK, pos);
        }

        void send(PlayerAction action, BlockPos pos) {
            receive(action, pos);
            acknowledge();
        }

        void select(int slot) {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.SET_CARRIED_ITEM, "set_carried_item");
            frame.writeShort(slot);
            s.f.fixture.channel.writeInbound(frame);
        }

        void receive(PlayerAction action, BlockPos pos) {
            receive(action, pos, Direction.WEST);
        }

        void receive(PlayerAction action, BlockPos pos, Direction face) {
            double x = pos.getX() + 0.5 + 0.5 * face.getStepX() - START.x;
            double y = pos.getY() + 0.5 + 0.5 * face.getStepY() - (START.y + 1.62F);
            double z = pos.getZ() + 0.5 - START.z;
            s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
            s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, action.ordinal());
            Wire.writeBlockPos(frame, pos);
            frame.writeByte(face.ordinal());
            Wire.writeVarInt(frame, action == PlayerAction.ABORT_DESTROY_BLOCK ? 0 : ++sequence);
            s.f.fixture.channel.writeInbound(frame);
        }

        void acknowledge() {
            var ack = new ClientboundBlockChangedAck(sequence);
            var event = new PacketSendEvent<>(
                    s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
            new BasePacketWorldReader().onBlockChangedAck(event, s.f.player, ack);
            event.getTasksAfterSend().forEach(Runnable::run);
        }
    }
}
