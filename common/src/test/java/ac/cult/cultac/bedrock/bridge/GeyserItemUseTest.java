package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.latency.BlockActionReconciler;
import ac.cult.cultac.utils.latency.ServerUseLimit;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.registry.type.GeyserBedrockBlock;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.cache.WorldCache;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

public class GeyserItemUseTest {
    private static Object previousGeyser;

    @BeforeClass
    public static void bootstrap() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var field = GeyserImpl.class.getDeclaredField("instance");
        field.setAccessible(true);
        previousGeyser = field.get(null);
        field.set(null, mock(GeyserImpl.class, RETURNS_DEEP_STUBS));
    }

    @AfterClass
    public static void restoreGeyser() throws Exception {
        var field = GeyserImpl.class.getDeclaredField("instance");
        field.setAccessible(true);
        field.set(null, previousGeyser);
    }

    @Test
    public void airUseCompletesThroughTheBundledSimulator() {
        try (var h = new Harness()) {
            h.player
                    .getInventory()
                    .inventory
                    .setHeldItem(OfflineCultTestBootstrap.item("minecraft:firework_rocket", 3));
            h.session.getWorldCache().nextPredictionSequence();
            var packet = new InventoryTransactionPacket();
            packet.setTransactionType(InventoryTransactionType.ITEM_USE);
            packet.setActionType(1);
            GeyserItemUse.observe(h.session, h.player, packet, 0);
            assertEquals(Hand.MAIN_HAND, h.player.actionManager.getHand());
            assertEquals(3, h.player.getInventory().getHeldItem().getCount());
            assertFalse(h.player.packetStateData.isSlowedByUsingItem());
        }
    }

    @Test
    public void equipmentUseSwapsTheChestSlotExactlyOnce() {
        try (var h = new Harness()) {
            var inventory = h.player.getInventory().inventory;
            inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:elytra"));
            inventory
                    .getInventoryStorage()
                    .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:iron_chestplate"));
            h.session.getWorldCache().nextPredictionSequence();
            var packet = new InventoryTransactionPacket();
            packet.setTransactionType(InventoryTransactionType.ITEM_USE);
            packet.setActionType(1);
            GeyserItemUse.observe(h.session, h.player, packet, 0);
            assertTrue(inventory.getChestplate().is("minecraft:elytra"));
            assertTrue(inventory.getHeldItem().is("minecraft:iron_chestplate"));
        }
    }

    @Test
    public void repeatClickCanPlaceSandWithoutAJavaPredictionSequence() {
        try (var h = new Harness()) {
            // Capture 1790126982861: the failed use at 5.819 s advances Geyser's
            // sequence; the successful repeat at 5.869 s is filtered by Geyser.
            var support = new BlockPos(2369, 64, -41);
            h.seed(support);
            h.player.getInventory().inventory.getSlot(36).set((OfflineCultTestBootstrap.item("minecraft:sand", 61)));
            h.position(2369.6301, 65.75320, -40.47053);
            var click = useOn(support, 1);
            click.setClientInteractPrediction(ItemUseTransaction.PredictedResult.FAILURE);
            GeyserItemUse.observe(h.session, h.player, click, 0);
            assertTrue(DataTables.defaults()
                    .registry()
                    .facts(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .has(StateFacts.AIR));

            h.position(2369.6301, 66.00134, -40.471252);
            click.setClientInteractPrediction(ItemUseTransaction.PredictedResult.SUCCESS);
            GeyserItemUse.observe(h.session, h.player, click, 0);
            assertTrue(DataTables.defaults()
                    .registry()
                    .block(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .key()
                    .equals("minecraft:sand"));

            // A Java acknowledgement alone cannot remove the local prediction.
            h.player.compensatedWorld.handlePredictionConfirmation(0, 5);
            h.player.latencyUtils.handleNettySyncTransaction(5);
            assertTrue(DataTables.defaults()
                    .registry()
                    .block(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .key()
                    .equals("minecraft:sand"));
            h.player.latencyUtils.addRealTimeTask(
                    6,
                    () -> h.player.compensatedWorld.handleServerBlockUpdate(
                            support.above(),
                            DataTables.defaults()
                                    .registry()
                                    .block("minecraft:air")
                                    .defaultState(),
                            6));
            assertTrue(DataTables.defaults()
                    .registry()
                    .block(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .key()
                    .equals("minecraft:sand"));
            h.player.latencyUtils.handleNettySyncTransaction(6);
            assertTrue(DataTables.defaults()
                    .registry()
                    .facts(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .has(StateFacts.AIR));
        }
    }

    @Test
    public void useTheClientReportsAsFailedChangesNothing() {
        try (var h = new Harness()) {
            // The same click that places sand once the client reports it placed.
            var support = new BlockPos(2369, 64, -41);
            h.seed(support);
            h.player.getInventory().inventory.getSlot(36).set((OfflineCultTestBootstrap.item("minecraft:sand", 61)));
            h.position(2369.6301, 66.00134, -40.471252);
            var click = useOn(support, 1);
            click.setClientInteractPrediction(ItemUseTransaction.PredictedResult.FAILURE);
            GeyserItemUse.observe(h.session, h.player, click, 0);
            assertTrue(DataTables.defaults()
                    .registry()
                    .facts(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .has(StateFacts.AIR));
            assertFalse(h.player.compensatedWorld.isBedrockClientWritten(
                    support.getX(), support.getY() + 1, support.getZ()));
            assertEquals(
                    61, h.player.getInventory().inventory.getSlot(36).getItem().getCount());

            click.setClientInteractPrediction(ItemUseTransaction.PredictedResult.SUCCESS);
            GeyserItemUse.observe(h.session, h.player, click, 0);
            assertEquals(
                    "minecraft:sand",
                    DataTables.defaults()
                            .registry()
                            .block(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                            .key());
        }
    }

    @Test
    public void repeatDoorUseTogglesBothHalvesEvenWhenGeyserFiltersIt() {
        try (var h = new Harness()) {
            var support = new BlockPos(2363, 63, -34);
            h.seed(support);
            var lower = support.above();
            var door =
                    DataTables.defaults().registry().block("minecraft:oak_door").defaultState();
            h.player.compensatedWorld.updateBlock(lower.getX(), lower.getY(), lower.getZ(), door);
            h.player.compensatedWorld.updateBlock(
                    lower.getX(),
                    lower.getY() + 1,
                    lower.getZ(),
                    DataTables.defaults().registry().with(door, "half", "upper"));
            h.position(2363.5, 64, -35);
            for (int i = 0; i < 2; i++) {
                GeyserItemUse.observe(h.session, h.player, useOn(lower, 2), 0);
                assertEquals(i == 0, BlockProps.OPEN.booleanValue(h.player.compensatedWorld.getBlockStateIdAt(lower)));
                assertEquals(
                        i == 0,
                        BlockProps.OPEN.booleanValue(h.player.compensatedWorld.getBlockStateIdAt(lower.above())));
            }
        }
    }

    @Test
    public void placementUsesCurrentPositionInsteadOfStaleMovementBox() {
        for (var item : new String[] {"minecraft:sand", "minecraft:dirt"}) {
            try (var h = new Harness()) {
                var support = new BlockPos(2292, 62, -84);
                h.seed(support);
                h.player.getInventory().inventory.getSlot(36).set((OfflineCultTestBootstrap.item(item, 22)));
                // Capture 1790130256806, tick 4842: the next block overlaps the
                // current player, even if the movement box still trails behind.
                h.position(2292.6438, 63, -82.84734);
                var staleBox = GetBoundingBox.getCollisionBoxForPlayer(h.player, 2292.5, 63, -82.5);
                h.player.boundingBox = staleBox;
                GeyserItemUse.observe(h.session, h.player, useOn(support, 1), 0);
                assertTrue(DataTables.defaults()
                        .registry()
                        .facts(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                        .has(StateFacts.AIR));
                assertSame(staleBox, h.player.boundingBox);

                // Conversely, a stale overlapping box must not reject a legal placement.
                h.position(2292.5, 63, -82.5);
                staleBox = GetBoundingBox.getCollisionBoxForPlayer(h.player, 2292.6438, 63, -82.84734);
                h.player.boundingBox = staleBox;
                GeyserItemUse.observe(h.session, h.player, useOn(support, 1), 0);
                assertTrue(DataTables.defaults()
                        .registry()
                        .block(h.player.compensatedWorld.getBlockStateIdAt(support.above()))
                        .key()
                        .equals(item));
                assertSame(staleBox, h.player.boundingBox);
            }
        }
    }

    @Test
    public void placementGeyserRestoresLeavesNoBlockOnceTheClientHasTheRestore() throws Exception {
        try (var h = new Harness()) {
            // A held use that predicted success, with its click point 1.15 blocks from the clicked block's centre:
            // Geyser's BedrockInventoryTransactionTranslator restores air and never asks Java. The server's block stays
            // air, so no Java update follows; only the restore, bracketed around Geyser's translation, clears it.
            var wall = new BlockPos(5011, 200, 4996);
            h.seed(wall);
            h.player.getInventory().inventory.getSlot(36).set(OfflineCultTestBootstrap.item("minecraft:stone", 64));
            h.position(5010.5, 200, 4997.69557);
            var click = useOn(wall, 4);
            click.setClickPosition(Vector3f.from(0f, 1.1946716f, 1.6517868f));
            var placed = new BlockPos(5010, 200, 4996);
            GeyserItemUse.observe(h.session, h.player, click, 0);
            assertEquals(
                    "minecraft:stone",
                    DataTables.defaults()
                            .registry()
                            .block(h.player.compensatedWorld.getBlockStateIdAt(placed))
                            .key());
            assertTrue(h.player.compensatedWorld.isBedrockClientWritten(placed.getX(), placed.getY(), placed.getZ()));

            var corrections = new GeyserBlockUpdates();
            List<Consumer<CultPlayer>> receipts = new ArrayList<>();
            var palette =
                    new GeyserBlockStateMappings.Tables(Map.of(99, BlockIds.AIR.defaultState()), new int[] {0});
            corrections.begin();
            for (int layer = 0; layer < 2; layer++) {
                var restore = new UpdateBlockPacket();
                restore.setBlockPosition(Vector3i.from(placed.getX(), placed.getY(), placed.getZ()));
                restore.setDataLayer(layer);
                restore.setDefinition(new GeyserBedrockBlock(99, NbtMap.EMPTY));
                corrections.capture(restore, BedrockCoordinateFrame.IDENTITY, palette);
            }
            corrections.end(h.player, receipts::add);
            // The client keeps its own block until it has applied the restore.
            assertEquals(
                    "minecraft:stone",
                    DataTables.defaults()
                            .registry()
                            .block(h.player.compensatedWorld.getBlockStateIdAt(placed))
                            .key());
            assertEquals(1, receipts.size());
            receipts.removeFirst().accept(h.player);
            assertEquals(BlockIds.AIR.defaultState(), h.player.compensatedWorld.getBlockStateIdAt(placed));
            assertFalse(h.player.compensatedWorld.isBedrockClientWritten(placed.getX(), placed.getY(), placed.getZ()));
        }
    }

    @Test
    public void aUseOnABlockWaitsUntilThePlacementIsAccepted() {
        try (var h = new Harness()) {
            var support = new BlockPos(0, 64, 0);
            h.seed(support);
            h.player.lastTransactionReceived.set(10);
            h.position(.5, 65, 1.5);
            // A dropped use restores the client's view of the block through the world manager.
            when(h.session.getGeyser().getWorldManager().blockAt(any(), eq(0), eq(64), eq(0)))
                    .thenThrow(new IllegalStateException("restored"));
            var restored = assertThrows(
                    IllegalStateException.class,
                    () -> GeyserItemUse.allow(h.session, h.player, useOn(support, 1)));
            assertEquals("restored", restored.getMessage());
            SetbackFixtures.setLoaded(h.player.getSetbackTeleportUtil(), true);
            assertTrue(GeyserItemUse.allow(h.session, h.player, useOn(support, 1)));
        }
    }

    @Test
    public void aUseOnABlockPastTheNinthOfTheServersWindowIsWithheldBeforeGeyserWritesIt() throws Exception {
        try (var h = new Harness()) {
            var support = new BlockPos(0, 64, 0);
            h.seed(support);
            h.position(.5, 65, 1.5);
            SetbackFixtures.setLoaded(h.player.getSetbackTeleportUtil(), true);
            long[] nanos = h.clock();
            for (int use = 1; use <= 9; use++) {
                assertTrue("use " + use, GeyserItemUse.allow(h.session, h.player, useOn(support, 1)));
                h.session.getWorldCache().nextPredictionSequence();
                GeyserItemUse.observe(h.session, h.player, useOn(support, 1), use - 1);
            }
            when(h.session.getGeyser().getWorldManager().blockAt(any(), eq(0), eq(64), eq(0)))
                    .thenThrow(new IllegalStateException("restored"));
            var restored = assertThrows(
                    IllegalStateException.class,
                    () -> GeyserItemUse.allow(h.session, h.player, useOn(support, 1)));
            assertEquals("restored", restored.getMessage());

            reset(h.session.getGeyser().getWorldManager());
            nanos[0] += 350_000_000L;
            assertTrue(GeyserItemUse.allow(h.session, h.player, useOn(support, 1)));
        }
    }

    @Test
    public void aUsePastTheNinthOfTheWindowIsWithheldWhereTheProxyAppliesTheLimitAlone() throws Exception {
        try (var h = new Harness()) {
            SetbackFixtures.setLoaded(h.player.getSetbackTeleportUtil(), true);
            h.player.blockActionReconciler.serverUseThreshold(300, true);
            long[] nanos = h.clock();
            var use = new InventoryTransactionPacket();
            use.setTransactionType(InventoryTransactionType.ITEM_USE);
            use.setActionType(1);
            for (int handled = 1; handled <= 9; handled++) {
                assertTrue("use " + handled, GeyserItemUse.allow(h.session, h.player, use));
            }
            assertFalse(GeyserItemUse.allow(h.session, h.player, use));

            nanos[0] += 300_000_000L;
            assertTrue(GeyserItemUse.allow(h.session, h.player, use));
        }
    }

    private static InventoryTransactionPacket useOn(BlockPos pos, int face) {
        var packet = new InventoryTransactionPacket();
        packet.setTransactionType(InventoryTransactionType.ITEM_USE);
        packet.setActionType(0);
        packet.setBlockPosition(Vector3i.from(pos.getX(), pos.getY(), pos.getZ()));
        packet.setBlockFace(face);
        packet.setClickPosition(Vector3f.from(.63f, 1, .53f));
        // The client reports that its use succeeded. Deliberately do not supply an item: what the
        // use changes derives from the compensated inventory, world and player collision box.
        packet.setClientInteractPrediction(ItemUseTransaction.PredictedResult.SUCCESS);
        return packet;
    }

    private static final class Harness implements AutoCloseable {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final GeyserSession session = mock(GeyserSession.class, RETURNS_DEEP_STUBS);
        final CultPlayer player;

        Harness() {
            UUID uuid = UUID.randomUUID();
            var connection = new CultConnection(
                    OfflineCultTestBootstrap.platformConnection(),
                    channel,
                    CultAPI.INSTANCE.getNetworkManager().dispatcher(),
                    ignored -> null);
            for (var direction : PacketDirection.values()) {
                connection.phase(direction, ConnectionPhase.PLAY);
            }
            player = new CultPlayer(
                    new User(new User.Profile(uuid, ".Placement_Replay"), connection),
                    MovementPlatform.BEDROCK,
                    new BedrockPlayerState(uuid));
            player.gamemode = GameMode.SURVIVAL;
            var cache = new WorldCache(session);
            when(session.getWorldCache()).thenReturn(cache);
        }

        /** The clock of the player's use limits, stopped; advance it through the returned cell. */
        long[] clock() throws Exception {
            long[] nanos = {1L << 40};
            for (String limit : new String[] {"useLimit", "bridgeUseLimit"}) {
                var field = BlockActionReconciler.class.getDeclaredField(limit);
                field.setAccessible(true);
                var clock = ServerUseLimit.class.getDeclaredField("clock");
                clock.setAccessible(true);
                clock.set(field.get(player.blockActionReconciler), (LongSupplier) () -> nanos[0]);
            }
            return nanos;
        }

        void seed(BlockPos pos) {
            player.compensatedWorld.ensureValidationChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
            player.compensatedWorld.updateBlock(
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    DataTables.defaults().registry().block("minecraft:sand").defaultState());
        }

        void position(double x, double y, double z) {
            player.x = x;
            player.y = y;
            player.z = z;
            player.packetStateData.clientSidePosition = new Vec3(x, y, z);
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, x, y, z);
        }

        @Override
        public void close() {
            player.onRemove();
            channel.runPendingTasks();
            channel.runScheduledPendingTasks();
            channel.close();
        }
    }
}
