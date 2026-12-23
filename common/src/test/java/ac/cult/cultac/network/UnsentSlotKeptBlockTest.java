package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.BlockEntityData;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#handleKeybinds selects a hotbar key's slot before Minecraft#startAttack sends START, and
 * MultiPlayerGameMode#continueDestroyBlock sends that slot in the same tick when the START leaves the block standing.
 * The server judges the START with the shears it still holds and breaks leaves at once; the client digs them with a
 * lava bucket for six ticks and stands on them until its STOP or the server's update.
 */
class UnsentSlotKeptBlockTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final int AIR = state("air");
    private static final int LEAVES = state("birch_leaves");
    private static final int BUCKET_SLOT = 2;
    private static final int OTHER_SHEARS_SLOT = 3;
    private static final int AXE_SLOT = 4;
    private static final int SHOVEL_SLOT = 5;
    private static final int SHEARS_SLOT = 6;

    @Test
    void theClientStandsOnLeavesItDigsWithTheSlotItSendsAfterTheStart() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            select(f, BUCKET_SLOT);
            for (int tick = 0; tick < 3; tick++) f.statusTick(true, false);
            assertEquals(0, noFall(f));
            assertEquals(LEAVES, under(f));
            for (int tick = 0; tick < 2; tick++) f.statusTick(true, false);
            assertEquals(0, noFall(f));

            f.dig(PlayerAction.STOP_DESTROY_BLOCK, UNDER, Direction.UP);
            assertEquals(AIR, under(f));
            PredictionResult fall = f.tick(ORIGIN.add(0, JavaTickFixture.RESTING_Y, 0), false);
            assertEquals(0, fall.getOffset(), 1.0E-5);
            assertEquals(0, noFall(f));
        }
    }

    @Test
    void fallingThroughTheLeavesTheClientOnlyStartedToDigFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            select(f, BUCKET_SLOT);
            JavaTickFixture.assertRejected(
                    f.tick(ORIGIN.add(0, JavaTickFixture.RESTING_Y, 0), false), "VerticalOffset");
        }
    }

    @Test
    void claimingGroundOnceTheServersBreakArrivesFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            select(f, BUCKET_SLOT);
            f.statusTick(true, false);
            assertEquals(0, noFall(f));
            f.player.compensatedWorld.updateBlock(UNDER, AIR);
            assertEquals(AIR, under(f), "no prediction holds the block against the server's update");
            assertGroundClaimFlags(f);
        }
    }

    @Test
    void claimingGroundWithNoSlotSentFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            assertGroundClaimFlags(f);
        }
    }

    /** MouseHandler#onScroll after the START sends its slot from the next tick's MultiPlayerGameMode#tick. */
    @Test
    void claimingGroundWithTheSlotSentInTheNextTickFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            f.tickEnd();
            select(f, BUCKET_SLOT);
            assertEquals(AIR, under(f));
            assertGroundClaimFlags(f);
        }
    }

    /** The client answers pings between its ticks. */
    @Test
    void claimingGroundWithAPongBetweenTheStartAndTheSlotFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            f.pongThrough(f.player.sendTrailingTransaction());
            select(f, BUCKET_SLOT);
            assertEquals(AIR, under(f));
            assertGroundClaimFlags(f);
        }
    }

    @Test
    void claimingGroundWithASlotThatBreaksTheLeavesAtOnceFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            select(f, OTHER_SHEARS_SLOT);
            assertEquals(AIR, under(f));
            assertGroundClaimFlags(f);
        }
    }

    @Test
    void aSecondSlotInTheTickDoesNotReplaceTheFirst() throws Exception {
        try (var f = standingOnLeaves()) {
            start(f);
            select(f, OTHER_SHEARS_SLOT);
            select(f, BUCKET_SLOT);
            assertEquals(AIR, under(f));
            assertGroundClaimFlags(f);
        }
    }

    @Test
    void aClientVersionOutsideTheModeledOnesFlags() throws Exception {
        try (var f = standingOnLeaves()) {
            Field version = CultPlayer.class.getDeclaredField("resolvedClientVersion");
            version.setAccessible(true);
            version.set(f.player, ClientVersion.V_1_21_9);
            start(f);
            select(f, BUCKET_SLOT);
            assertGroundClaimFlags(f);
        }
    }

    /** The client's own placement stays predicted under the START it survives, and ends with its acknowledgement. */
    @Test
    void anEarlierPlacementTheStartDugEndsWithItsOwnAcknowledgement() throws Exception {
        try (var f = standingOnLeaves()) {
            var world = f.player.compensatedWorld;
            world.updateBlock(UNDER, AIR);
            world.advanceClientPredictionSequence(0);
            world.startPredicting();
            world.updateBlock(UNDER, LEAVES);
            world.stopPredicting(0);

            start(f);
            select(f, BUCKET_SLOT);
            assertEquals(LEAVES, under(f));
            assertTrue(world.hasPendingBlockPrediction(UNDER));

            world.handlePredictionConfirmation(0);
            assertEquals(LEAVES, under(f), "the client has not applied the acknowledgement");
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(AIR, under(f), "the server refused the placement");
            assertFalse(world.hasPendingBlockPrediction(UNDER));
        }
    }

    /** A placement the server does not receive leaves its block in the client's level alone. */
    @Test
    void aBlockOnlyTheClientHoldsStaysUnderTheStartItSurvives() throws Exception {
        try (var f = standingOnLeaves()) {
            var world = f.player.compensatedWorld;
            world.updateBlock(UNDER, AIR);
            world.holdClientOnly(UNDER, LEAVES, 0);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            assertFalse(world.holdsClientOnly(), "the shears break the leaves at once");

            select(f, BUCKET_SLOT);
            assertEquals(AIR, under(f), "the server holds no leaves");
            assertFalse(world.hasPendingBlockPrediction(UNDER));
            assertTrue(world.holdsBlockServerLacks(UNDER));
            assertTrue(f.tick(ORIGIN, true).isClientOnlyWorld(), "the client stands on leaves the server lacks");

            world.handlePredictionConfirmation(0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(world.holdsClientOnly(), "the hold ends with its own acknowledgement");
        }
    }

    @Test
    void aBlockEntityTheClientOnlyStartedToDigKeepsItsData() throws Exception {
        try (var f = standingOnLeaves()) {
            var world = f.player.compensatedWorld;
            f.player.compensatedEntities.updateAttributes(
                    f.player.entityID,
                    List.of(new AttributeSnapshot("minecraft:mining_efficiency", 26.0, List.of())));
            world.updateBlock(UNDER, state("oak_sign"));
            BlockEntityData held = world.storedClientBlockEntityData(UNDER);
            assertNotNull(held);

            select(f, AXE_SLOT);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            assertEquals(AIR, under(f), "the axe breaks the sign at once");
            select(f, BUCKET_SLOT);
            assertEquals(state("oak_sign"), under(f));
            assertSame(held, world.storedClientBlockEntityData(UNDER));
        }
    }

    /** The client's sign in the snow leaves its data behind when the server's answer ends it. */
    @Test
    void theDataOfASignTheServerRefusedDoesNotReturnWithTheSnow() throws Exception {
        try (var f = standingOnLeaves()) {
            var world = f.player.compensatedWorld;
            holdReadSign(f, state("snow"));
            world.handlePredictionConfirmation(0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(world.holdsClientOnly());
            assertNotNull(world.storedClientBlockEntityData(UNDER));

            select(f, SHOVEL_SLOT);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            assertEquals(AIR, under(f), "the shovel breaks the snow at once");
            select(f, BUCKET_SLOT);
            assertEquals(state("snow"), under(f));
            assertNull(world.storedClientBlockEntityData(UNDER));
            assertFalse(world.hasPendingBlockPrediction(UNDER));
        }
    }

    /** The client's sign in the snow outlives its START, over the snow the server holds. */
    @Test
    void aSignOnlyTheClientHoldsStaysOverTheSnowTheServerHolds() throws Exception {
        try (var f = standingOnLeaves()) {
            var world = f.player.compensatedWorld;
            f.player.compensatedEntities.updateAttributes(
                    f.player.entityID,
                    List.of(new AttributeSnapshot("minecraft:mining_efficiency", 26.0, List.of())));
            holdReadSign(f, state("snow"));

            select(f, AXE_SLOT);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            assertFalse(world.holdsClientOnly(), "the axe breaks the sign at once");
            select(f, BUCKET_SLOT);
            assertEquals(state("snow"), under(f));
            assertEquals(state("oak_sign"), world.clientLevelStateAt(UNDER));
            assertFalse(world.hasPendingBlockPrediction(UNDER));
        }
    }

    /** A sign only the client holds in the server's {@code state}, whose data a use of the client has read. */
    private static void holdReadSign(JavaTickFixture f, int state) {
        var world = f.player.compensatedWorld;
        world.updateBlock(UNDER, state);
        world.holdClientOnly(UNDER, state("oak_sign"), 0);
        world.setClientOnlyView(true);
        assertNotNull(world.getClientBlockEntityData(UNDER));
        world.setClientOnlyView(false);
        assertEquals(state, under(f));
    }

    private static void start(JavaTickFixture f) {
        f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
        assertEquals(AIR, under(f), "the shears break the leaves at once");
    }

    private static void select(JavaTickFixture f, int slot) {
        var packet = new ServerboundSetCarriedItem(slot);
        f.player.getInventory()
                .onSetCarriedItem(f.event(ServerboundPackets.SET_CARRIED_ITEM, packet), f.player, packet);
    }

    private static void assertGroundClaimFlags(JavaTickFixture f) {
        for (int tick = 0; tick < 2; tick++) f.statusTick(true, false);
        assertTrue(noFall(f) > 0);
    }

    private static double noFall(JavaTickFixture f) {
        return f.player.checkManager.getNoFallPseudo().violations;
    }

    private static int under(JavaTickFixture f) {
        return f.player.compensatedWorld.getBlockStateIdAt(UNDER);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    private static JavaTickFixture standingOnLeaves() throws Exception {
        JavaTickFixture f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.player.compensatedWorld.updateBlock(UNDER, LEAVES);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET + BUCKET_SLOT, OfflineCultTestBootstrap.item("minecraft:lava_bucket"));
        storage.setItem(Inventory.HOTBAR_OFFSET + OTHER_SHEARS_SLOT, OfflineCultTestBootstrap.item("minecraft:shears"));
        storage.setItem(Inventory.HOTBAR_OFFSET + AXE_SLOT, OfflineCultTestBootstrap.item("minecraft:netherite_axe"));
        storage.setItem(Inventory.HOTBAR_OFFSET + SHOVEL_SLOT, OfflineCultTestBootstrap.item("minecraft:iron_shovel"));
        storage.setItem(Inventory.HOTBAR_OFFSET + SHEARS_SLOT, OfflineCultTestBootstrap.item("minecraft:shears"));
        f.place(ORIGIN, Vec3.ZERO);
        select(f, SHEARS_SLOT);
        f.tick(ORIGIN, true);
        return f;
    }
}
