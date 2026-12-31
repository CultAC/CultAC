package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsH;
import ac.cult.cultac.checks.impl.scaffolding.AirLiquidPlace;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.*;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VisibilityRejectionRollbackTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 2);

    @Test
    void rejectedPlaceSendsBlockInventoryAndAckCorrectionsWithoutApplyingOrTrackingIt() throws Exception {
        try (var setup = new Setup()) {
            setup.held("stone", 3);
            setup.fixture.user.write(
                    new InventoryPackets.Slot(0, 7, 36, ItemUtil.modelItems().stack("minecraft:stone", 3)));
            setup.confirm(setup.output());
            setup.reject(place(TARGET, Direction.NORTH, 1));
            var player = setup.player;
            assertEquals(state("air"), player.compensatedWorld.getBlockStateIdAt(TARGET.north()));
            assertEquals(2, player.getInventory().getHeldItem().count(), "ItemStack#useOn shrank the client's");
            assertTrue(player.compensatedWorld.pendingPredictionSnapshot().isEmpty());
            assertTrue(player.getGhostBlockMitigator().unknownStuff.isEmpty());
            var packets = setup.output();
            assertEquals(1, ack(packets));
            assertEquals(state("air"), update(packets, TARGET.north()).state());
            var slot = packets.stream()
                    .filter(InventoryPackets.Slot.class::isInstance)
                    .map(InventoryPackets.Slot.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertEquals(36, slot.slot());
            assertEquals(3, slot.item().count());
            assertTrue(packets.indexOf(slot) < packets.indexOf(new ClientboundBlockChangedAck(1)));
            setup.confirm(packets);
            assertEquals(3, player.getInventory().getHeldItem().count());
        }
    }

    @Test
    void rejectedInstantStartAndCompletedDigKeepTheBlockAndSendAnAck() throws Exception {
        for (PlayerAction action : List.of(PlayerAction.START_DESTROY_BLOCK, PlayerAction.STOP_DESTROY_BLOCK)) {
            try (var setup = new Setup()) {
                setup.player.gamemode = GameMode.CREATIVE;
                setup.player.canInstabuild = true;
                setup.reject(new ServerboundPlayerAction(action, TARGET, Direction.NORTH, 1));
                assertEquals(state("stone"), setup.player.compensatedWorld.getBlockStateIdAt(TARGET));
                assertTrue(setup.player
                        .compensatedWorld
                        .pendingPredictionSnapshot()
                        .isEmpty());
                assertTrue(setup.player.getGhostBlockMitigator().unknownStuff.isEmpty());
                var packets = setup.output();
                assertEquals(1, ack(packets));
                assertEquals(state("stone"), update(packets, TARGET).state());
                setup.confirm(packets);
                assertEquals(state("stone"), setup.player.compensatedWorld.getBlockStateIdAt(TARGET));
            }
        }
    }

    @Test
    void rejectedDoorPlacementCorrectsBothHalvesWithoutInstallingEither() throws Exception {
        try (var setup = new Setup()) {
            setup.held("oak_door", 3);
            BlockPos support = TARGET.below();
            setup.block(support, "stone");
            setup.block(TARGET, "air");
            setup.reject(place(support, Direction.UP, 1));
            var packets = setup.output();
            assertEquals(state("air"), update(packets, TARGET).state());
            assertEquals(state("air"), update(packets, TARGET.above()).state());
            assertEquals(state("air"), setup.player.compensatedWorld.getBlockStateIdAt(TARGET.above()));
            assertEquals(2, setup.player.getInventory().getHeldItem().count());
            assertTrue(setup.player.getGhostBlockMitigator().unknownStuff.isEmpty());
        }
    }

    @Test
    void rejectedActionWaitsForEarlierBackendAckAndUsesItsInventoryCorrection() throws Exception {
        try (var setup = new Setup()) {
            setup.held("stone", 3);
            BlockPos support = new BlockPos(2, 63, 0);
            setup.block(support, "stone");
            setup.fixture.forward(setup.encode(place(support, Direction.UP, 1)));
            assertEquals(state("stone"), setup.player.compensatedWorld.getBlockStateIdAt(support.above()));
            assertEquals(2, setup.player.getInventory().getHeldItem().count());
            setup.output();
            setup.reject(place(TARGET, Direction.NORTH, 2));
            assertTrue(setup.output().isEmpty(), "Rejected sequence 2 cannot acknowledge pending sequence 1");

            setup.fixture.user.write(new BlockUpdate(support.above(), state("stone")));
            setup.fixture.user.write(
                    new InventoryPackets.Slot(0, 9, 36, ItemUtil.modelItems().stack("minecraft:stone", 2)));
            setup.fixture.user.write(new ClientboundBlockChangedAck(1));
            var backend = setup.output();
            var correction = behind(backend, 1);
            assertEquals(2, ack(correction));
            var slot = correction.stream()
                    .filter(InventoryPackets.Slot.class::isInstance)
                    .map(InventoryPackets.Slot.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertEquals(2, slot.item().count());
            assertEquals(9, slot.stateId());
            setup.confirm(backend);
            assertEquals(state("stone"), setup.player.compensatedWorld.getBlockStateIdAt(support.above()));
            assertEquals(state("air"), setup.player.compensatedWorld.getBlockStateIdAt(TARGET.north()));
            assertTrue(setup.player.compensatedWorld.pendingPredictionSnapshot().isEmpty());
        }
    }

    @Test
    void cancelledActionsStillAdvanceTheLocalPredictionCounter() throws Exception {
        try (var setup = new Setup()) {
            setup.held("stone", 3);
            setup.reject(place(TARGET, Direction.NORTH, 1));
            setup.confirm(setup.output());
            setup.block(new BlockPos(2, 63, 0), "stone");
            setup.fixture.forward(setup.encode(place(new BlockPos(2, 63, 0), Direction.UP, 2)));
            assertEquals(
                    2,
                    setup.player
                            .compensatedWorld
                            .pendingPredictionSnapshot()
                            .getFirst()
                            .sequence());
        }
    }

    @Test
    void aSequenceIdSpentOnARejectedPlaceIsNotReportedSkipped() throws Exception {
        try (var setup = new Setup()) {
            setup.player.setExperimentalChecks(true);
            BadPacketsH sequences = setup.player.checkManager.getCheck(BadPacketsH.class);
            sequences.setEnabled(true);
            setup.held("stone", 3);
            setup.reject(place(TARGET, Direction.NORTH, 1));
            setup.confirm(setup.output());
            setup.block(new BlockPos(2, 63, 0), "stone");
            setup.fixture.forward(setup.encode(place(new BlockPos(2, 63, 0), Direction.UP, 2)));
            assertEquals(0, sequences.violations);
        }
    }

    @Test
    void rejectedAckDoesNotEndALaterLegalPrediction() throws Exception {
        try (var setup = new Setup()) {
            setup.held("stone", 3);
            BlockPos first = new BlockPos(2, 63, 0);
            BlockPos later = new BlockPos(3, 63, -1);
            setup.block(first, "stone");
            setup.block(later, "stone");
            setup.fixture.forward(setup.encode(place(first, Direction.UP, 1)));
            setup.reject(place(TARGET, Direction.NORTH, 2));
            // A fresh client tick picks the later support; earlier acknowledgements can still be pending.
            setup.fixture.forward(setup.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            setup.fixture.forward(setup.encode(place(later, Direction.UP, 3)));
            assertEquals(
                    state("stone"),
                    setup.player.compensatedWorld.getBlockStateIdAt(later.above()),
                    "The later native placement must actually have predicted a block");
            setup.output();
            setup.fixture.user.write(new BlockUpdate(first.above(), state("stone")));
            setup.fixture.user.write(new ClientboundBlockChangedAck(1));
            var answered = setup.output();
            assertEquals(2, ack(behind(answered, 1)));
            setup.confirm(answered);
            var pending = setup.player.compensatedWorld.pendingPredictionSnapshot();
            assertEquals(1, pending.size());
            assertEquals(3, pending.getFirst().sequence());
            assertEquals(later.above(), pending.getFirst().position());
            assertEquals(state("stone"), setup.player.compensatedWorld.getBlockStateIdAt(later.above()));
        }
    }

    @Test
    void rejectedOffhandPlacementRestoresTheOffhandSlot() throws Exception {
        try (var setup = new Setup()) {
            setup.fixture.user.write(
                    new InventoryPackets.Slot(0, 7, 45, ItemUtil.modelItems().stack("minecraft:stone", 3)));
            setup.confirm(setup.output());
            var base = place(TARGET, Direction.NORTH, 1);
            setup.reject(
                    new ServerboundUseItemOn(Hand.OFF_HAND, TARGET, base.blockFace(), base.cursor(), false, false, 1));
            var packets = setup.output();
            var slots = packets.stream()
                    .filter(InventoryPackets.Slot.class::isInstance)
                    .map(InventoryPackets.Slot.class::cast)
                    .toList();
            assertEquals(1, slots.size());
            assertEquals(45, slots.getFirst().slot());
            assertEquals(3, slots.getFirst().item().count());
            assertEquals(7, slots.getFirst().stateId());
            assertEquals(2, setup.player.getInventory().getOffHand().count());
            setup.confirm(packets);
            assertEquals(3, setup.player.getInventory().getOffHand().count());
        }
    }

    /** The server still places with the stack a withheld use emptied for the client, so the use is judged with it. */
    @Test
    void aUseOnAirWithTheStackAWithheldUseEmptiedStillFlags() throws Exception {
        try (var setup = new Setup()) {
            setup.fixture.user.write(
                    new InventoryPackets.Slot(0, 7, 45, ItemUtil.modelItems().stack("minecraft:stone", 1)));
            setup.confirm(setup.output());
            var base = place(TARGET, Direction.NORTH, 1);
            setup.reject(
                    new ServerboundUseItemOn(Hand.OFF_HAND, TARGET, base.blockFace(), base.cursor(), false, false, 1));
            assertTrue(setup.player.getInventory().getOffHand().isEmpty());
            var visibility = setup.player.checkManager.getCheck(PlaceVisibility.class);
            visibility.setEnabled(false);
            var air = setup.player.checkManager.getCheck(AirLiquidPlace.class);
            air.setEnabled(true);

            assertFalse(setup.use(new BlockPos(1, 65, -3), Direction.UP, new Vec3d(.5, 1, .5), 2));

            assertTrue(air.violations > 0);
        }
    }

    /**
     * Two stones: a withheld use takes one from the client, a legal one the other, and the server still holds one. A
     * third use is the server's placement, whatever the client's hand shows.
     */
    @Test
    void theUseAfterAWithheldAndALegalOneIsJudgedWithTheServersStack() throws Exception {
        try (var setup = new Setup()) {
            setup.serverHeld("stone", 2);
            BlockPos legal = new BlockPos(2, 63, -2);
            setup.block(legal, "stone");
            setup.reject(place(TARGET, Direction.NORTH, 1));
            setup.visibilityOff();
            assertTrue(setup.use(Hand.MAIN_HAND, legal, Direction.UP, new Vec3d(.5, 1, .5), 2));
            assertTrue(setup.player.getInventory().getHeldItem().isEmpty(), "the client's");
            setup.assertAirFlags(3);
        }
    }

    /** The same after the server refused the legal one: only its slot packet says that it is done with the stack. */
    @Test
    void aUseBeforeTheServerAnsweredTheLastBlockIsJudgedWithIt() throws Exception {
        try (var setup = new Setup()) {
            setup.serverHeld("stone", 1);
            BlockPos legal = new BlockPos(2, 63, -2);
            setup.block(legal, "stone");
            assertTrue(setup.use(Hand.MAIN_HAND, legal, Direction.UP, new Vec3d(.5, 1, .5), 1));
            setup.assertAirFlags(2);
        }
    }

    /** SolidBucketItem#useOn leaves the client a bucket, and the server a powder snow bucket. */
    @Test
    void aUseWithTheBucketAWithheldPowderSnowLeftIsJudgedAsThePowderSnow() throws Exception {
        try (var setup = new Setup()) {
            setup.serverHeld("powder_snow_bucket", 1);
            setup.reject(place(TARGET, Direction.NORTH, 1));
            assertEquals("minecraft:bucket", setup.player.getInventory().getHeldItem().itemKey());
            setup.assertAirFlags(2);
        }
    }

    /** Once the client has applied the server's empty slot, a click with the empty hand places nothing. */
    @Test
    void theServersSlotEndsTheJudgementWithTheUsedStack() throws Exception {
        try (var setup = new Setup()) {
            setup.serverHeld("stone", 1);
            setup.reject(place(TARGET, Direction.NORTH, 1));
            setup.confirm(setup.output());
            assertEquals(1, setup.player.getInventory().getHeldItem().count());
            setup.serverHeld("air", 0);
            setup.visibilityOff();
            var air = setup.player.checkManager.getCheck(AirLiquidPlace.class);
            air.setEnabled(true);

            assertTrue(setup.use(Hand.MAIN_HAND, new BlockPos(1, 65, -3), Direction.UP, new Vec3d(.5, 1, .5), 2));
            assertEquals(0, air.violations);
        }
    }

    /** A click moves another stack into the slot of a used one: the server places with what the last use took. */
    @Test
    void aUseWithAStackTakenAfterScaffoldingLeftTheSlotIsJudgedWithThatStack() throws Exception {
        assertTheStackSwappedInIsJudged("scaffolding");
    }

    @Test
    void aUseWithAStackTakenAfterAnotherBlockLeftTheSlotIsJudgedWithThatStack() throws Exception {
        assertTheStackSwappedInIsJudged("stone");
    }

    private static void assertTheStackSwappedInIsJudged(String first) throws Exception {
        try (var setup = new Setup()) {
            var inventory = setup.player.getInventory();
            setup.serverSlot(9, "cobblestone", 1);
            setup.serverHeld(first, 2);
            BlockPos legal = new BlockPos(2, 63, -2);
            BlockPos behind = new BlockPos(3, 63, -2);
            setup.block(legal, "stone");
            setup.block(behind, "stone");
            assertTrue(setup.use(Hand.MAIN_HAND, legal, Direction.UP, new Vec3d(.5, 1, .5), 1));
            var rest = inventory.getHeldItem();
            assertEquals(1, rest.count());
            assertTrue(inventory.applyContainerClick(new InventoryClick(
                    0,
                    7,
                    9,
                    0,
                    WindowClickType.SWAP,
                    Map.of(9, rest, 36, ItemUtil.modelItems().stack("minecraft:cobblestone", 1)),
                    SimItemStack.EMPTY)));
            assertEquals("minecraft:cobblestone", inventory.getHeldItem().itemKey());
            setup.tickEnd();
            setup.reject(place(TARGET, Direction.NORTH, 2));
            assertTrue(inventory.getHeldItem().isEmpty(), "the client's");
            setup.visibilityOff();
            setup.tickEnd();
            var rotation = setup.player.checkManager.getCheck(RotationPlace.class);
            rotation.setEnabled(true);
            double before = rotation.violations;

            setup.use(Hand.MAIN_HAND, behind, Direction.UP, new Vec3d(.5, 1, .5), 3);
            setup.tickEndSettlingHeld();

            assertTrue(rotation.violations > before);
        }
    }

    /** Minecraft#handleKeybinds breaks and uses with one hit result, picked before either. */
    @Test
    void aUseOfTheBlockItsTickBrokeIsAgainstThatBlockWithTheStackAUseEmptied() throws Exception {
        try (var setup = lastBlockUsedThenTorchBroken()) {
            var air = setup.player.checkManager.getCheck(AirLiquidPlace.class);
            assertTrue(setup.use(Hand.MAIN_HAND, TORCH, Direction.UP, new Vec3d(.5, .625, .5), 3));
            assertEquals(0, air.violations);
        }
    }

    /** Minecraft#tick picks again, and the broken block is no longer there to pick. */
    @Test
    void aUseInALaterTickOfTheBlockThatBrokeFlagsWithTheStackAUseEmptied() throws Exception {
        try (var setup = lastBlockUsedThenTorchBroken()) {
            var air = setup.player.checkManager.getCheck(AirLiquidPlace.class);
            setup.tickEnd();
            assertFalse(setup.use(Hand.MAIN_HAND, TORCH, Direction.UP, new Vec3d(.5, .625, .5), 3));
            assertTrue(air.violations > 0);
        }
    }

    private static final BlockPos TORCH = new BlockPos(3, 64, -2);

    private static Setup lastBlockUsedThenTorchBroken() throws Exception {
        var setup = new Setup();
        setup.visibilityOff();
        setup.player.checkManager.getCheck(BreakVisibility.class).setEnabled(false);
        setup.player.checkManager.getCheck(AirLiquidPlace.class).setEnabled(true);
        setup.serverHeld("stone", 1);
        BlockPos legal = new BlockPos(2, 63, -3);
        setup.block(legal, "stone");
        setup.block(TORCH.below(), "stone");
        setup.block(TORCH, "torch");
        assertTrue(setup.use(Hand.MAIN_HAND, legal, Direction.UP, new Vec3d(.5, 1, .5), 1));
        assertTrue(setup.player.getInventory().getHeldItem().isEmpty(), "the client's");
        setup.tickEnd();
        setup.fixture.forward(
                setup.encode(new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, TORCH, Direction.UP, 2)));
        assertEquals(state("air"), setup.player.compensatedWorld.getBlockStateIdAt(TORCH));
        return setup;
    }

    private static final BlockPos SNOW = new BlockPos(2, 64, -3);

    @Test
    void aUseOnAPlankOnlyTheClientHoldsOverServerSnowPredictsInTheClientLevel() throws Exception {
        try (var setup = plankOverServerSnowUsed()) {
            boolean forwarded =
                    setup.use(SNOW.above(), Direction.UP, new Vec3d(0.8625468015670776, 1.0, 0.7425985336303711), 3);
            assertEquals(0, setup.player.checkManager.getCheck(PlaceVisibility.class).violations);
            assertTrue(forwarded);
            var world = setup.player.compensatedWorld;
            assertEquals(state("snow"), world.getBlockStateIdAt(SNOW), "the server's state");
            assertEquals(state("oak_planks"), world.getBlockStateIdAt(SNOW.above()), "placed on the client's plank");
        }
    }

    @Test
    void theHiddenFaceOfABlockPredictedInTheClientLevelStillFlags() throws Exception {
        try (var setup = plankOverServerSnowUsed()) {
            assertFalse(
                    setup.use(SNOW.above(), Direction.DOWN, new Vec3d(0.8625468015670776, 0, 0.7425985336303711), 3));
            assertEquals(1, setup.player.checkManager.getCheck(PlaceVisibility.class).violations);
        }
    }

    private static final BlockPos LAYER = new BlockPos(2, 64, -6);

    @Test
    void aUseOnThatReplacesABlockOnlyTheClientHoldsKeepsTheServersStateForItsAcknowledgement() throws Exception {
        try (var setup = snowLayerOnlyTheClientHolds()) {
            assertTrue(setup.use(Hand.MAIN_HAND, LAYER, Direction.UP, new Vec3d(0.5, 0.25, 0.5), 2));
            var world = setup.player.compensatedWorld;
            assertEquals(snow(3), world.getBlockStateIdAt(LAYER), "a layer on the client's two");
            var pending = world.pendingPredictionSnapshot().stream()
                    .filter(prediction -> prediction.position().equals(LAYER))
                    .findFirst()
                    .orElseThrow();
            assertEquals(snow(1), pending.retained(), "the state the acknowledgement restores");
            setup.fixture.user.write(new ClientboundBlockChangedAck(2));
            setup.confirm(setup.output());
            assertTrue(world.pendingPredictionSnapshot().isEmpty());
            assertEquals(snow(1), world.getBlockStateIdAt(LAYER), "the server's state");
        }
    }

    @Test
    void aWithheldUseOnThatReplacesABlockOnlyTheClientHoldsRestoresTheServersState() throws Exception {
        try (var setup = snowLayerOnlyTheClientHolds()) {
            var hold = setup.fixture.connection.forwardHold();
            hold.gate();
            assertFalse(setup.use(Hand.MAIN_HAND, LAYER, Direction.UP, new Vec3d(0.5, 0.25, 0.5), 2));
            var world = setup.player.compensatedWorld;
            assertEquals(snow(3), world.getBlockStateIdAt(LAYER));
            hold.settle(false);
            assertEquals(snow(1), world.getBlockStateIdAt(LAYER), "the server's state");
            assertTrue(world.holdsClientOnly(), "the client keeps its layers until the acknowledgement");
        }
    }

    /** A snow layer the client adds to the server's one in a use the server does not receive. */
    private static Setup snowLayerOnlyTheClientHolds() throws Exception {
        var setup = new Setup();
        setup.block(LAYER.below(), "stone");
        setup.block(LAYER, "snow");
        setup.held("snow", 4);
        setup.at(new Vec3(2.5, 64, -3.5), 180, 45);
        setup.player.blockActionReconciler.rejectEarly(new ServerboundUseItemOn(
                Hand.MAIN_HAND, LAYER, Direction.UP, new Vec3d(0.5, 0.125, 0.5), false, false, 1));
        assertTrue(setup.player.compensatedWorld.holdsClientOnly(), "the client added a layer");
        assertEquals(snow(1), setup.player.compensatedWorld.getBlockStateIdAt(LAYER));
        setup.output();
        setup.tickEnd();
        return setup;
    }

    private static int snow(int layers) {
        return BlockProps.LAYERS.with(state("snow"), layers);
    }

    /**
     * A plank place on snow the client predicts and the server does not receive, then a place on that plank the
     * server receives, at the recorded positions, rotations and cursors shifted by one block offset.
     */
    private static Setup plankOverServerSnowUsed() throws Exception {
        var setup = new Setup();
        setup.block(SNOW, "snow");
        setup.fixture.user.write(
                new InventoryPackets.Slot(0, 7, 45, ItemUtil.modelItems().stack("minecraft:oak_planks", 40)));
        setup.confirm(setup.output());
        setup.at(new Vec3(2.008419400320652, 66.24918707874468, -2.62221448741114), -79.87358f);
        setup.player.blockActionReconciler.rejectEarly(new ServerboundUseItemOn(
                Hand.OFF_HAND,
                SNOW,
                Direction.UP,
                new Vec3d(0.008419400081038475, 0.125, 0.37778550386428833),
                false,
                false,
                1));
        assertTrue(setup.player.compensatedWorld.holdsClientOnly(), "the client replaced the snow with planks");
        setup.output();
        setup.tickEnd();
        setup.at(new Vec3(2.578466249291825, 66.17675927506424, -2.37273012079302), -78.97355651855469f);
        assertTrue(setup.use(SNOW, Direction.UP, new Vec3d(0.5784662365913391, 1.0, 0.6272698640823364), 2));
        setup.at(new Vec3(2.8625467914716305, 66.02442408821369, -2.25740147216152), -75.82356262207031f);
        setup.tickEnd();
        return setup;
    }

    private static ServerboundUseItemOn place(BlockPos pos, Direction face, int sequence) {
        return new ServerboundUseItemOn(
                Hand.MAIN_HAND,
                pos,
                face,
                new Vec3d(.5, face == Direction.UP ? 1 : .5, face == Direction.NORTH ? 0 : .5),
                false,
                false,
                sequence);
    }

    /** The packets written behind the acknowledgement of {@code sequence}. */
    private static List<Object> behind(List<Object> packets, int sequence) {
        return packets.subList(packets.indexOf(new ClientboundBlockChangedAck(sequence)) + 1, packets.size());
    }

    private static int ack(List<Object> packets) {
        return packets.stream()
                .filter(ClientboundBlockChangedAck.class::isInstance)
                .map(ClientboundBlockChangedAck.class::cast)
                .mapToInt(ClientboundBlockChangedAck::sequence)
                .max()
                .orElseThrow();
    }

    private static BlockUpdate update(List<Object> packets, BlockPos pos) {
        return packets.stream()
                .filter(BlockUpdate.class::isInstance)
                .map(BlockUpdate.class::cast)
                .filter(update -> update.position().equals(pos))
                .findFirst()
                .orElseThrow();
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, false);
        final ac.cult.cultac.player.CultPlayer player;

        Setup() throws Exception {
            services.useNetwork(fixture.manager);
            ac.cult.cultac.CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            assertNotNull(player);
            player.platformPlayer = mock(PlatformPlayer.class);
            var platformWorld = mock(ac.cult.cultac.platform.api.world.PlatformWorld.class);
            when(player.platformPlayer.getWorld()).thenReturn(platformWorld);
            when(platformWorld.getName()).thenReturn("world");
            fixture.user.bind(player.platformPlayer);
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            player.checkManager.getCheck(PlaceVisibility.class).setEnabled(true);
            player.checkManager.getCheck(BreakVisibility.class).setEnabled(true);
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.packetStateData.clientSidePosition = new Vec3(.5, 64, -1.5);
            player.boundingBox = new SimpleCollisionBox(.2, 64, -1.8, .8, 65.8, -1.2);
            player.registryState = new ClientComponentRegistries();
            SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            block(TARGET, "stone");
            block(new BlockPos(0, 64, 0), "stone");
            block(new BlockPos(0, 65, 0), "stone");
            fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
                checks.registerForwardingSendPackets(routes, PacketListenerPriority.LOW);
                routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
                routes.registerSendListener(PacketListenerPriority.HIGH, new BasePacketWorldReader());
            });
        }

        void at(Vec3 position, float yaw) {
            at(position, yaw, 90);
        }

        void at(Vec3 position, float yaw, float pitch) {
            player.x = player.lastX = position.x;
            player.y = player.lastY = position.y;
            player.z = player.lastZ = position.z;
            player.xRot = player.lastTickXRot = yaw;
            player.yRot = player.lastTickYRot = pitch;
            player.packetStateData.clientSidePosition = position;
            player.boundingBox = new SimpleCollisionBox(
                    position.x - .3, position.y, position.z - .3, position.x + .3, position.y + 1.8, position.z + .3);
        }

        /** An offhand use-on; whether it reached the server. */
        boolean use(BlockPos pos, Direction face, Vec3d cursor, int sequence) {
            return use(Hand.OFF_HAND, pos, face, cursor, sequence);
        }

        /** A use-on; whether it reached the server. */
        boolean use(Hand hand, BlockPos pos, Direction face, Vec3d cursor, int sequence) {
            boolean forwarded = fixture.channel.writeInbound(
                    encode(new ServerboundUseItemOn(hand, pos, face, cursor, false, false, sequence)));
            Object frame = fixture.channel.readInbound();
            if (frame instanceof ByteBuf buf) buf.release();
            return forwarded;
        }

        void tickEnd() {
            fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }

        /** Ends a tick whose use-ons a check may hold for the look it sends. */
        void tickEndSettlingHeld() {
            fixture.channel.writeInbound(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            ByteBuf frame;
            while ((frame = fixture.channel.readInbound()) != null) frame.release();
        }

        /** The server sets the selected slot, and the client applies it. */
        void serverHeld(String item, int count) {
            serverSlot(36, item, count);
        }

        void serverSlot(int slot, String item, int count) {
            var stack = count == 0 ? SimItemStack.EMPTY : ItemUtil.modelItems().stack("minecraft:" + item, count);
            fixture.user.write(new InventoryPackets.Slot(0, 7, slot, stack));
            confirm(output());
        }

        void visibilityOff() {
            player.checkManager.getCheck(PlaceVisibility.class).setEnabled(false);
        }

        /** A main hand use on air in a new tick is judged as a placement and stays from the server. */
        void assertAirFlags(int sequence) {
            visibilityOff();
            tickEnd();
            var air = player.checkManager.getCheck(AirLiquidPlace.class);
            air.setEnabled(true);
            assertFalse(use(Hand.MAIN_HAND, new BlockPos(1, 65, -3), Direction.UP, new Vec3d(.5, 1, .5), sequence));
            assertTrue(air.violations > 0);
        }

        void held(String item, int count) {
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:" + item, count));
        }

        void block(BlockPos pos, String name) {
            player.compensatedWorld.applyBlockChangeRawDANGER(pos.x(), pos.y(), pos.z(), state(name));
        }

        void reject(ServerboundUseItemOn packet) {
            assertFalse(fixture.channel.writeInbound(encode(packet)));
            assertNull(fixture.channel.readInbound());
        }

        void reject(ServerboundPlayerAction packet) {
            assertFalse(fixture.channel.writeInbound(encode(packet)));
            assertNull(fixture.channel.readInbound());
        }

        ByteBuf encode(ServerboundPlayerAction packet) {
            var frame = fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, packet.action().ordinal());
            Wire.writeBlockPos(frame, packet.position());
            frame.writeByte(packet.direction().ordinal());
            Wire.writeVarInt(frame, packet.sequence());
            return frame;
        }

        ByteBuf encode(ServerboundUseItemOn packet) {
            var frame = fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, packet.hand().ordinal());
            Wire.writeBlockPos(frame, packet.blockPosition());
            Wire.writeVarInt(frame, packet.blockFace().ordinal());
            frame.writeFloat((float) packet.cursor().x());
            frame.writeFloat((float) packet.cursor().y());
            frame.writeFloat((float) packet.cursor().z());
            frame.writeBoolean(packet.insideBlock()).writeBoolean(false);
            Wire.writeVarInt(frame, packet.sequence());
            return frame;
        }

        List<Object> output() {
            List<Object> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = fixture.channel.readOutbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    Object packet = fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame);
                    if (packet != null) packets.add(packet);
                } finally {
                    frame.release();
                }
            }
            return packets;
        }

        void confirm(List<Object> packets) {
            packets.stream()
                    .filter(ClientboundPing.class::isInstance)
                    .map(ClientboundPing.class::cast)
                    .forEach(ping -> fixture.channel.writeInbound(
                            fixture.encode(ServerboundPackets.PONG, new ServerboundPong(ping.id()))));
        }

        @Override
        public void close() throws Exception {
            try {
                fixture.close();
            } finally {
                services.close();
            }
        }
    }
}
