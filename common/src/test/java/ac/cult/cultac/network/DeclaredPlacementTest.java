package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.latency.ClientPlacedBlock;
import ac.cult.cultac.utils.latency.DeclaredPlacements;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A network's client mod writes moss where BlockItem#placeBlock writes the bedrock the item stands for. The client digs
 * that moss before it applies the server's answer to the use: a hoe takes it at once, with no ABORT before the next
 * START, and a hand with a STOP after three ticks. An unmodified client holds bedrock no dig breaks.
 */
class DeclaredPlacementTest {
    private static final int LATE = 40;
    private static final int AIR = state("air");
    private static final int DIRT = state("dirt");
    private static final int BEDROCK = state("bedrock");
    private static final int MOSS = state("moss_block");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** At the client's eyes, east of {@link #START}, and the block behind it. */
    private static final BlockPos AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);

    private static final BlockPos BEHIND = AT_EYES.relative(Direction.EAST);
    private static final BlockPos AT_FEET = AT_EYES.relative(Direction.DOWN);
    /** The top of the cell {@link #AT_FEET}. */
    private static final Vec3 ON_TOP = new Vec3(1.5, FLOOR_Y + 1, 0.5);

    private static final int ENTITY = 7;
    private static final int HOE_SLOT = 1;
    private static final int STICK_SLOT = 2;
    private static final int HAND_TICKS = 3;
    private static final ServerboundPlayerInput EAST =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;

    private List<ClientPlacedBlock> entries = placedAs("minecraft:moss_block");

    @Test
    void theListedBlockBrokenAtOnceShowsTheBlockBehindIt() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            assertEquals(BEDROCK, s.world(AT_EYES));

            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgements");
        }
    }

    /** The answer to the use puts the listed block in the world while the START on it is still unanswered. */
    @Test
    void aStartAppliesAfterTheAnswerToTheUse() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            s.endTick();
            client.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
            client.swing();
            for (int tick = 0; tick < 5; tick++) s.endTick();
            assertEquals(MOSS, s.world(AT_EYES), "the client applied the answer to its use");

            client.receive(PlayerAction.START_DESTROY_BLOCK, BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    /** The answer to the use ends the choice between the two blocks, also for a START sent before it. */
    @Test
    void anOpenStartBreaksNoOwnBlockAfterTheAnswer() throws Exception {
        for (boolean dig : new boolean[] {true, false}) {
            try (var s = new Session(4)) {
                var client = setUp(s, listedItem(), HOE_SLOT);
                s.placement = BEDROCK;
                client.place(BEHIND);
                s.endTick();
                s.endTick();
                client.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
                client.swing();
                for (int tick = 0; tick < 5; tick++) s.endTick();
                assertEquals(ClientPlacedBlock.NONE, client.listedAt(AT_EYES), "the client applied the answer");
                assertTrue(s.flags.isEmpty(), s.flags.toString());

                if (dig) {
                    client.receive(PlayerAction.START_DESTROY_BLOCK, BEHIND);
                    assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
                } else client.use();
                assertEquals(BEDROCK, s.world(AT_EYES));
            }
        }
    }

    @Test
    void theServersBlockStandsOnceTheClientAppliesTheAnswer() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            for (int tick = 0; tick < 6; tick++) s.endTick();
            assertEquals(MOSS, s.world(AT_EYES), "the server kept its block");

            s.flags.clear();
            client.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void theSamePacketsWithAnUnlistedItemFlag() throws Exception {
        for (SimItemStack item : List.of(
                OfflineCultTestBootstrap.item("minecraft:bedrock", 4), tagged("minecraft:bedrock", "another_block"))) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, item, HOE_SLOT);
                client.place(BEHIND);
                s.endTick();
                client.start(AT_EYES);
                s.endTick();
                client.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
                assertEquals(BEDROCK, s.world(AT_EYES));
            }
        }
    }

    @Test
    void theSamePacketsFlagWithNothingListed() throws Exception {
        entries = List.of();
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aDigBehindAListedBlockTheHeldItemLeavesStandingFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), STICK_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** MultiPlayerGameMode#startDestroyBlock sends START ahead of the slot a hotbar key chose in its tick. */
    @Test
    void theSlotOfTheDiggingItemMayFollowTheStart() throws Exception {
        for (boolean nextTick : new boolean[] {false, true}) {
            for (boolean uses : new boolean[] {false, true}) {
                try (var s = new Session(LATE)) {
                    var client = setUp(s, listedItem(), STICK_SLOT);
                    client.place(BEHIND);
                    s.endTick();
                    client.start(AT_EYES);
                    if (nextTick) s.endTick();
                    client.select(HOE_SLOT);
                    if (!nextTick) s.endTick();
                    if (uses) client.place(BEHIND);
                    else client.start(BEHIND);
                    assertTrue(s.flags.isEmpty(), nextTick + " " + uses + " " + s.flags);
                }
            }
        }
    }

    /** Minecraft#startUseItem sends the slot ahead of a use, which nothing stops once the START broke its block. */
    @Test
    void aUseInTheTickOfTheStartIsJudgedWithTheSlotAheadOfIt() throws Exception {
        for (boolean breaks : new boolean[] {true, false}) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, listedItem(), STICK_SLOT);
                client.place(BEHIND);
                s.endTick();
                client.start(AT_EYES);
                client.select(breaks ? HOE_SLOT : 0);
                client.place(AT_EYES);
                assertEquals(breaks ? Map.of() : Map.of("PacketOrderI", 1), s.flags);
            }
        }
    }

    @Test
    void aSlotThatLeavesTheListedBlockStandingOrComesTwoTicksLaterProvesNoBreak() throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, listedItem(), STICK_SLOT);
                client.place(BEHIND);
                s.endTick();
                client.start(AT_EYES);
                s.endTick();
                if (late) s.endTick();
                else client.select(0);
                client.select(HOE_SLOT);
                client.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), late + " " + s.flags);
            }
        }
    }

    @Test
    void aDigBehindAnUntouchedOrAbortedListedBlockFlags() throws Exception {
        for (boolean aborted : new boolean[] {false, true}) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, listedItem(), HOE_SLOT);
                client.place(BEHIND);
                s.endTick();
                if (aborted) {
                    client.start(AT_EYES);
                    s.endTick();
                    client.send(PlayerAction.ABORT_DESTROY_BLOCK, AT_EYES);
                }
                client.start(BEHIND);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
            }
        }
    }

    /** Minecraft#startUseItem does nothing while a block is being destroyed. */
    @Test
    void aUseThroughTheBrokenListedBlockIsVisible() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.place(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(BEDROCK, s.world(AT_EYES), "the second use fills the cell again");
        }
    }

    /** Minecraft#handleKeybinds attacks and then uses with the one pick of its tick. */
    @Test
    void aUseInTheTickOfTheStartClicksThePickedBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            client.place(AT_EYES);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aUseBehindTheListedBlockInTheTickOfTheStartFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            client.place(BEHIND);
            assertEquals(1, s.flags.getOrDefault("PlaceVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aUseOfAnItemProvesTheBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            assertEquals(BEDROCK, s.world(AT_EYES));
            client.use();
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    @Test
    void anUnlistedItemInTheCellOfABrokenListedBlockIsItsOwnBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            holdOffHand(s, tagged("minecraft:bedrock", "another_block"));
            client.place(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());

            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aReloadLeavesAnOpenPlacementAndEndsTheNext() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            configure(List.of());
            client.start(AT_EYES);
            s.endTick();
            client.place(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());

            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aUseThroughAnUntouchedListedBlockFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.place(BEHIND);
            assertEquals(1, s.flags.getOrDefault("PlaceVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void theListedBlockMinedByHandCompletes() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), STICK_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.mine(AT_EYES, HAND_TICKS);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    @Test
    void bedrockMinedByHandFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, OfflineCultTestBootstrap.item("minecraft:bedrock", 4), STICK_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.mine(AT_EYES, HAND_TICKS);
            assertEquals(1, s.flags.getOrDefault("AirLiquidBreak", 0), s.flags.toString());
        }
    }

    /** The server kept the item's own block, and the client applied that before its dig ended. */
    @Test
    void aStopAfterTheAnswerCompletesNoOwnBlock() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), STICK_SLOT);
            s.placement = BEDROCK;
            client.place(BEHIND);
            s.endTick();
            s.endTick();
            client.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
            client.swing();
            for (int tick = 0; tick < 5; tick++) s.endTick();
            assertEquals(ClientPlacedBlock.NONE, client.listedAt(AT_EYES), "the client applied the answer");
            assertTrue(s.flags.isEmpty(), s.flags.toString());

            client.receive(PlayerAction.STOP_DESTROY_BLOCK, AT_EYES);
            assertEquals(1, s.flags.getOrDefault("AirLiquidBreak", 0), s.flags.toString());
        }
    }

    @Test
    void theListedBlockMinedFasterThanItsHardnessFlags() throws Exception {
        entries = placedAs("minecraft:obsidian");
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), STICK_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.mine(AT_EYES, 6);
            assertEquals(1, s.flags.getOrDefault("FastBreak", 0), s.flags.toString());
        }
    }

    @Test
    void theClientWalksIntoTheCellOfTheBrokenListedBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(AT_FEET.relative(Direction.EAST));
            s.endTick();
            client.receive(PlayerAction.START_DESTROY_BLOCK, AT_FEET);
            client.serverBreaks(AT_FEET);
            client.swing();
            client.walkEast(4, false);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(AIR, s.world(AT_FEET));
        }
    }

    /** A client pressed against the block walks into its cell in the START's own tick, and sends the slot in the next. */
    @Test
    void theClientWalksIntoTheCellAheadOfTheSlotThatBrokeIt() throws Exception {
        for (boolean carriesHoe : new boolean[] {true, false}) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, listedItem(), STICK_SLOT);
                if (!carriesHoe)
                    s.f.player
                            .getInventory()
                            .inventory
                            .getInventoryStorage()
                            .setItem(Inventory.HOTBAR_OFFSET + HOE_SLOT, SimItemStack.EMPTY);
                client.place(AT_FEET.relative(Direction.EAST));
                s.endTick();
                client.walkEast(4, true);
                client.receive(PlayerAction.START_DESTROY_BLOCK, AT_FEET);
                client.swing();
                double step = ClientMoveInput.of(s.f, EAST, 1.0F, 0.1F, -90F).x;
                Vec3 at = new Vec3(AT_FEET.getX() - (double) 0.3F + step, START.y, START.z);
                s.move(at, true);
                s.endTick();
                if (carriesHoe) {
                    client.select(HOE_SLOT);
                    s.move(new Vec3(at.x + step * FRICTION + step, at.y, at.z), true);
                    s.endTick();
                    assertTrue(s.flags.isEmpty(), s.flags.toString());
                    assertEquals(0, s.setbacks);
                } else assertTakenBack(s);
            }
        }
    }

    /** A walk that fits only without a predicted block is taken back, listed or not. */
    @Test
    void aWalkIntoAListedBlockTheClientLeftStandingIsTakenBack() throws Exception {
        for (boolean listed : new boolean[] {true, false}) {
            entries = listed ? placedAs("minecraft:moss_block") : List.of();
            for (int slot : new int[] {HOE_SLOT, STICK_SLOT}) {
                try (var s = new Session(LATE)) {
                    var client = setUp(s, listedItem(), slot);
                    client.place(AT_FEET.relative(Direction.EAST));
                    s.endTick();
                    if (slot == STICK_SLOT) client.start(AT_FEET);
                    client.walkEast(4, false);
                    assertTakenBack(s);
                }
            }
        }
    }

    @Test
    void aWalkThroughTheAnsweredBlockFlags() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(AT_FEET.relative(Direction.EAST));
            for (int tick = 0; tick < 6; tick++) s.endTick();
            assertEquals(MOSS, s.world(AT_FEET));
            client.walkEast(4, false);
            assertTrue(s.flags.getOrDefault("Phase", 0) > 0, s.flags.toString());
        }
    }

    /** An unmodified client aborts the bedrock it can't break, and its movement stops at it. */
    @Test
    void anUnmodifiedClientDigsTheBedrockItSees() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(AT_FEET.relative(Direction.EAST));
            s.endTick();
            client.start(AT_FEET);
            client.walkEast(4, true);
            assertEquals(0, s.setbacks);
            assertEquals(BEDROCK, s.world(AT_FEET));
            client.send(PlayerAction.ABORT_DESTROY_BLOCK, AT_FEET);
            client.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(BEDROCK, s.world(AT_FEET));

            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(MOSS, s.world(AT_FEET), "the client applied the answer");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    /** Minecraft#startAttack attacks the entity in front of bedrock it still digs with no ABORT ahead of it. */
    @Test
    void anAttackProvesNoBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.attack();
            assertEquals(BEDROCK, s.world(AT_EYES), "an unmodified client holds the bedrock");
        }
    }

    /** Minecraft#startUseItem interacts with an entity only while no block is being destroyed. */
    @Test
    void anInteractionProvesTheBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            s.endTick();
            client.interact();
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    /** ClientPacketListener#handleMovePlayer moves an unmodified client into the bedrock it holds. */
    @Test
    void aTeleportIntoTheCellProvesNoBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            s.answerLate = LATE;
            client.place(AT_FEET.relative(Direction.EAST));
            client.receive(PlayerAction.START_DESTROY_BLOCK, AT_FEET);
            client.swing();
            s.endTick();
            assertEquals(MOSS, s.f.player.compensatedWorld.declaredPlacements().listedAt(AT_FEET));
            s.f.teleport(new Vec3(AT_FEET.getX() + 0.5, FLOOR_Y, 0.5), new RelativeFlag(0));
            assertEquals(AT_FEET.getX() + 0.5, s.f.player.x);
            assertEquals(BEDROCK, s.world(AT_FEET), "an unmodified client holds the bedrock");
        }
    }

    /** The answer to a refused use takes the listed block away, also from a START sent before it. */
    @Test
    void aRefusedPlacementLeavesNoListedBlock() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            s.placement = AIR;
            client.place(BEHIND);
            s.endTick();
            client.receive(PlayerAction.START_DESTROY_BLOCK, AT_EYES);
            client.swing();
            assertEquals(MOSS, s.f.player.compensatedWorld.declaredPlacements().listedAt(AT_EYES));
            for (int tick = 0; tick < 6; tick++) s.endTick();
            assertEquals(
                    ClientPlacedBlock.NONE,
                    s.f.player.compensatedWorld.declaredPlacements().listedAt(AT_EYES));
            client.receive(PlayerAction.START_DESTROY_BLOCK, BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    /** ClientPacketListener#handleRespawn starts a level of its own. */
    @Test
    void aNewLevelHoldsNoListedBlock() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            client.start(AT_EYES);
            var world = s.f.player.compensatedWorld;
            assertEquals(MOSS, world.declaredPlacements().listedAt(AT_EYES));
            world.resetClientPredictions();
            world.updateBlock(AT_EYES, BEDROCK);
            assertEquals(ClientPlacedBlock.NONE, world.declaredPlacements().listedAt(AT_EYES));
            client.receive(PlayerAction.START_DESTROY_BLOCK, BEHIND);
            assertEquals(BEDROCK, s.world(AT_EYES));
        }
    }

    @Test
    void theLastItemOfTheStackCounts() throws Exception {
        try (var s = new Session(LATE)) {
            var last = listedItem();
            last.setCount(1);
            var client = setUp(s, last, HOE_SLOT);
            client.place(BEHIND);
            s.endTick();
            assertTrue(s.f.player.getInventory().getOffHand().isEmpty());
            client.start(AT_EYES);
            s.endTick();
            client.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    /** Both blocks fill the cell, so only a client that did not break it stands on its top. */
    @Test
    void standingOverTheCellOfABrokenListedBlockFlags() throws Exception {
        for (boolean broken : new boolean[] {false, true}) {
            try (var s = new Session(LATE)) {
                var client = setUp(s, listedItem(), HOE_SLOT);
                client.place(AT_FEET.relative(Direction.EAST));
                s.endTick();
                if (broken) {
                    client.start(AT_FEET);
                    s.endTick();
                    client.start(AT_FEET.relative(Direction.EAST));
                    s.endTick();
                    assertEquals(AIR, s.world(AT_FEET));
                }
                assertTrue(s.flags.isEmpty(), s.flags.toString());
                client.standAt(ON_TOP, 1);
                if (broken) assertEquals(1, s.flags.getOrDefault("GroundSpoof", 0), s.flags.toString());
                else assertTrue(s.flags.isEmpty(), s.flags.toString());
            }
        }
    }

    /** Neither block has a surface halfway up the cell. */
    @Test
    void standingInsideTheListedBlockFlags() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            client.place(AT_FEET.relative(Direction.EAST));
            s.endTick();
            client.standAt(ON_TOP, 1);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            s.move(new Vec3(ON_TOP.x, ON_TOP.y - 0.5, ON_TOP.z), true);
            s.endTick();
            assertTrue(s.flags.getOrDefault("Simulation", 0) > 0, s.flags.toString());
        }
    }

    /** The server answers with the item's own block, which no dig breaks. */
    @Test
    void aDigAfterTheAnswerIsJudgedByTheServersBlock() throws Exception {
        for (boolean mined : new boolean[] {false, true}) {
            try (var s = new Session(4)) {
                var client = setUp(s, listedItem(), mined ? STICK_SLOT : HOE_SLOT);
                s.placement = BEDROCK;
                client.place(BEHIND);
                for (int tick = 0; tick < 6; tick++) s.endTick();
                assertEquals(BEDROCK, s.world(AT_EYES));
                assertTrue(s.flags.isEmpty(), s.flags.toString());
                if (mined) {
                    client.mine(AT_EYES, HAND_TICKS);
                    assertEquals(1, s.flags.getOrDefault("AirLiquidBreak", 0), s.flags.toString());
                } else {
                    client.start(AT_EYES);
                    s.endTick();
                    client.start(BEHIND);
                    assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
                }
            }
        }
    }

    /** The second dig of a cell needs a second block there, the second placement an empty cell. */
    @Test
    void theAnsweredCellTakesNoSecondDigOrPlacement() throws Exception {
        for (boolean place : new boolean[] {false, true}) {
            try (var s = new Session(4)) {
                var client = setUp(s, listedItem(), STICK_SLOT);
                client.place(BEHIND);
                for (int tick = 0; tick < 6; tick++) s.endTick();
                assertEquals(MOSS, s.world(AT_EYES));
                if (place) {
                    client.place(BEHIND);
                    assertEquals(1, s.flags.getOrDefault("PlaceVisibility", 0), s.flags.toString());
                    continue;
                }
                client.mine(AT_EYES, HAND_TICKS);
                assertTrue(s.flags.isEmpty(), s.flags.toString());
                assertEquals(AIR, s.world(AT_EYES));
                s.endTick();
                client.send(PlayerAction.STOP_DESTROY_BLOCK, AT_EYES);
                assertEquals(1, s.flags.getOrDefault("AirLiquidBreak", 0), s.flags.toString());
            }
        }
    }

    /** Each refusal gives the cell back, so neither blocks nor held cells add up. */
    @Test
    void refusedPlacementsLeaveNothingHoweverOftenTheyRepeat() throws Exception {
        try (var s = new Session(4)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            s.placement = AIR;
            for (int round = 0; round < 60; round++) {
                // The server's slot update that comes with each refusal.
                holdOffHand(s, listedItem());
                client.place(AT_FEET.relative(Direction.EAST));
                assertEquals(BEDROCK, s.world(AT_FEET));
                assertEquals(1, held(s));
                s.endTick();
                if (round % 2 == 0) client.start(AT_FEET);
                for (int tick = 0; tick < 6; tick++) s.endTick();
                assertEquals(AIR, s.world(AT_FEET));
                assertEquals(0, held(s));
                assertEquals(ClientPlacedBlock.NONE, client.listedAt(AT_FEET));
                assertTrue(s.flags.isEmpty(), "round " + round + " " + s.flags);
            }
            assertFalse(s.f.player.compensatedWorld.hasPendingBlockPredictions());
            client.standAt(ON_TOP, 3);
            assertTrue(s.flags.getOrDefault("Simulation", 0) > 0, s.flags.toString());
        }
    }

    @Test
    void aWalkThroughAPlacementTheServerRefusesIsTakenBack() throws Exception {
        try (var s = new Session(LATE)) {
            var client = setUp(s, listedItem(), HOE_SLOT);
            s.placement = AIR;
            client.place(AT_FEET.relative(Direction.EAST));
            s.endTick();
            client.walkEast(4, false);
            assertTakenBack(s);
        }
    }

    /** A client that answers no ping holds a bounded number of cells. */
    @Test
    void unansweredPlacementsAreBounded() throws Exception {
        try (var s = new Session(LATE)) {
            setUp(s, listedItem(), HOE_SLOT);
            var world = s.f.player.compensatedWorld;
            for (int cell = 0; cell < 1000; cell++)
                world.declaredPlacements().placed(new BlockPos(cell, FLOOR_Y + 5, 0), listedItem());
            assertEquals(256, held(s));
        }
    }

    /** The configuration is shared by every test class of the JVM. */
    @AfterEach
    void listNothing() throws Exception {
        configure(List.of());
    }

    private static void configure(List<ClientPlacedBlock> listed) throws Exception {
        JavaTickFixture.setField(
                BaseConfigManager.class, CultAPI.INSTANCE.getConfigManager(), "clientPlacedBlocks", listed);
    }

    private Client setUp(Session s, SimItemStack placed, int slot) throws Exception {
        configure(entries);
        s.f.fixture.registrar.register(
                routes -> routes.registerReceiveListener(PacketListenerPriority.LOWEST, new PacketPlayerDigging()));
        var world = s.f.player.compensatedWorld;
        world.updateBlock(BEHIND, DIRT);
        world.updateBlock(AT_FEET.relative(Direction.EAST), DIRT);
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET + HOE_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_hoe"));
        storage.setItem(Inventory.HOTBAR_OFFSET + STICK_SLOT, OfflineCultTestBootstrap.item("minecraft:stick"));
        storage.setItem(Inventory.SLOT_OFFHAND, placed);
        s.readsTeleports = true;
        s.placement = MOSS;
        s.move(START, true);
        s.endTick();
        s.settle();
        var client = new Client(s);
        client.select(slot);
        s.endTick();
        return client;
    }

    private static void holdOffHand(Session s, SimItemStack item) {
        s.f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, item);
    }

    /** One setback and no flag, and the client stands outside the cell {@link #AT_FEET} it walked into. */
    private static void assertTakenBack(Session s) {
        assertTrue(s.flags.isEmpty(), s.flags.toString());
        assertEquals(1, s.setbacks);
        assertEquals(BEDROCK, s.world(AT_FEET));
        assertTrue(s.accept() != null, "the client is sent back");
        assertTrue(s.f.player.x + 0.3F <= AT_FEET.getX() + 1.0E-6, "x " + s.f.player.x);
        assertEquals(FLOOR_Y, s.f.player.y);
    }

    /** How many cells {@code s} holds as either block. */
    private static int held(Session s) throws Exception {
        Field placed = DeclaredPlacements.class.getDeclaredField("placed");
        placed.setAccessible(true);
        return ((Map<?, ?>) placed.get(s.f.player.compensatedWorld.declaredPlacements())).size();
    }

    private static SimItemStack listedItem() {
        return tagged("minecraft:bedrock", "listed_block");
    }

    private static SimItemStack tagged(String key, String id) {
        var item = OfflineCultTestBootstrap.item(key, 4);
        item.setComponent("minecraft:custom_data", CanonicalSnbt.parse("{Values:{\"network:id\":\"" + id + "\"}}"));
        return item;
    }

    private static List<ClientPlacedBlock> placedAs(String block) {
        var id = Map.of("minecraft:custom_data", Map.of("Values", Map.of("network:id", "listed_block")));
        return ClientPlacedBlock.read(
                List.of(Map.of("item", "minecraft:bedrock", "components", id, "placed-as", block)), warning -> {
                    throw new AssertionError(warning);
                });
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /** MultiPlayerGameMode's packets by hand, each on the middle of a west face with the look from the eyes. */
    private static final class Client {
        private final Session s;
        private int sequence;

        Client(Session s) {
            this.s = s;
        }

        void select(int slot) {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.SET_CARRIED_ITEM, "set_carried_item");
            frame.writeShort(slot);
            s.f.fixture.channel.writeInbound(frame);
        }

        /** An off-hand use on the west face of {@code support}, which the session's server answers at the tick's end. */
        void place(BlockPos support) {
            look(support);
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, Hand.OFF_HAND.ordinal());
            Wire.writeBlockPos(frame, support);
            Wire.writeVarInt(frame, Direction.WEST.ordinal());
            frame.writeFloat(0F).writeFloat(0.5F).writeFloat(0.5F);
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, ++sequence);
            s.f.fixture.channel.writeInbound(frame);
        }

        void start(BlockPos pos) {
            send(PlayerAction.START_DESTROY_BLOCK, pos);
            swing();
        }

        int listedAt(BlockPos pos) {
            return s.f.player.compensatedWorld.declaredPlacements().listedAt(pos);
        }

        /** {@code ticks} ticks that report {@code at} on the ground, from a client put there. */
        void standAt(Vec3 at, int ticks) {
            s.f.place(at, Vec3.ZERO);
            s.f.player.onGround = s.f.player.lastOnGround = true;
            for (int tick = 0; tick < ticks; tick++) {
                s.move(at, true);
                s.endTick();
            }
        }

        void use() {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM, "use_item");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeVarInt(frame, ++sequence);
            frame.writeFloat(s.f.player.xRot).writeFloat(s.f.player.yRot);
            s.f.fixture.channel.writeInbound(frame);
        }

        void attack() {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.INTERACT, "attack");
            Wire.writeVarInt(frame, ENTITY);
            s.f.fixture.channel.writeInbound(frame);
        }

        void interact() {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.INTERACT, "interact");
            Wire.writeVarInt(frame, ENTITY);
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeLpVec3(frame, new Vec3d(0, 1, 0));
            frame.writeBoolean(false);
            s.f.fixture.channel.writeInbound(frame);
        }

        /** START, a swing in each tick, and the STOP of the tick that completes {@code ticks} of progress. */
        void mine(BlockPos pos, int ticks) {
            start(pos);
            for (int tick = 0; tick < ticks; tick++) {
                s.endTick();
                if (tick == ticks - 1) send(PlayerAction.STOP_DESTROY_BLOCK, pos);
                swing();
            }
        }

        void send(PlayerAction action, BlockPos pos) {
            receive(action, pos);
            acknowledge();
        }

        /** ServerPlayerGameMode#destroyBlock's update of {@code pos} and the acknowledgement of the last action. */
        void serverBreaks(BlockPos pos) {
            s.f.player.sendTransaction();
            s.f.player.compensatedWorld.queueServerBlockUpdate(
                    pos.getX(), pos.getY(), pos.getZ(), AIR, s.f.player.lastTransactionSent.get());
            acknowledge();
        }

        private void acknowledge() {
            var ack = new ClientboundBlockChangedAck(sequence);
            var event = new PacketSendEvent<>(
                    s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
            new BasePacketWorldReader().onBlockChangedAck(event, s.f.player, ack);
            event.getTasksAfterSend().forEach(Runnable::run);
        }

        void receive(PlayerAction action, BlockPos pos) {
            look(pos);
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, action.ordinal());
            Wire.writeBlockPos(frame, pos);
            frame.writeByte(Direction.WEST.ordinal());
            Wire.writeVarInt(frame, action == PlayerAction.ABORT_DESTROY_BLOCK ? 0 : ++sequence);
            s.f.fixture.channel.writeInbound(frame);
        }

        /** {@code ticks} ticks of walking east, up to the block at {@link #AT_FEET} when that is {@code solid}. */
        void walkEast(int ticks, boolean solid) {
            s.f.player.xRot = -90F;
            s.f.input(EAST);
            Vec3 at = START;
            double velocity = 0;
            for (int tick = 0; tick < ticks; tick++) {
                double delta = velocity + ClientMoveInput.of(s.f, EAST, 1.0F, 0.1F, -90F).x;
                double free = AT_FEET.getX() - (double) 0.3F - at.x;
                boolean stopped = solid && delta > free;
                at = new Vec3(at.x + (stopped ? free : delta), at.y, at.z);
                velocity = stopped ? 0 : delta * FRICTION;
                if (!stopped || free > 0) s.move(at, true);
                s.endTick();
            }
        }

        private void swing() {
            s.f.fixture.channel.writeInbound(s.f.fixture.id(ServerboundPackets.SWING, "punch"));
        }

        private void look(BlockPos pos) {
            double x = pos.getX() - START.x;
            double y = pos.getY() + 0.5 - (START.y + 1.62F);
            double z = pos.getZ() + 0.5 - START.z;
            s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
            s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
        }
    }
}
