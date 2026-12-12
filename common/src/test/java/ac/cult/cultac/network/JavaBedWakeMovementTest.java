package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAnimate;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JavaBedWakeMovementTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final BlockPos HEAD = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockPos FOOT = new BlockPos(0, FLOOR_Y, -1);
    private static final int SLEEPER = 101;

    @Test
    void holdingForwardThroughTheWakeUpIsPredictedExactly() throws Exception {
        try (var f = new JavaTickFixture()) {
            var registry = DataTables.defaults().registry();
            int bed = registry.with(registry.block("minecraft:red_bed").defaultState(), "facing", "south");
            f.player.compensatedWorld.updateBlock(HEAD, registry.with(bed, "part", "head"));
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, -1), bed);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 standUp = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(standUp, Vec3.ZERO);
            f.tick(standUp, true);
            Vec3 sleepPosition = new Vec3(0.5, FLOOR_Y + 0.6875, 0.5);
            f.teleport(sleepPosition, new RelativeFlag(0));
            sleepingPos(f, Optional.of(HEAD));
            f.input(NONE);
            command(f, PlayerCommandAction.STOP_SPRINTING);
            sleepTick(f, sleepPosition, false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.60909999847412, 0.5), false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.5625, 0.5), true);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.6150560409655, 0.5), false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.58816096058824, 0.5), false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.5625, 0.5), true);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.57505219488203, 0.5), false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.5625, 0.5), true);
            assertTrue(f.player.isInBed);

            command(f, PlayerCommandAction.STOP_SLEEPING);
            wakeUp(f);
            f.teleport(f.player.sendTrailingTransaction(), standUp, new RelativeFlag(0), 0, -90.0F);
            assertFalse(f.player.isInBed);
            f.input(FORWARD_SPRINT);
            command(f, PlayerCommandAction.START_SPRINTING);
            PredictionResult result =
                    f.tick(standUp.add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.13F, -90.0F)), false);

            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * LivingEntity#stopSleeping runs AbstractBedBlock#onStopSleeping before it stands the sleeper up. No client holds
     * a straw bed rule, so StrawBedBlock#destroyOnLeave removes the head; Block#updateOrDestroy leaves the foot to the
     * server.
     */
    @Test
    void aStrawBedSleeperWakesInTheWorldItsBedLeaves() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
                placeBed(f, "minecraft:straw_bed");
                int foot = f.player.compensatedWorld.getBlockStateIdAt(FOOT);
                Vec3 position = new Vec3(-0.5, FLOOR_Y, 0.5);
                f.place(position, Vec3.ZERO);
                f.tick(position, true);
                sleepingPos(f, Optional.of(HEAD));
                assertTrue(f.player.isInBed, client.toString());

                wakeUp(f);
                assertFalse(f.player.isInBed, client.toString());
                assertEquals(0, f.player.compensatedWorld.getBlockStateIdAt(HEAD), client + " head");
                assertEquals(foot, f.player.compensatedWorld.getBlockStateIdAt(FOOT), client + " foot");
            }
        }
    }

    /** Before 26.3 LivingEntity#stopSleeping takes only a BedBlock: any other block there is left with its sleeper. */
    @Test
    void aClientBefore26_3LeavesABlockThatIsNoBedBlock() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            placeBed(f, "minecraft:straw_bed");
            int head = f.player.compensatedWorld.getBlockStateIdAt(HEAD);
            int foot = f.player.compensatedWorld.getBlockStateIdAt(FOOT);
            Vec3 position = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            f.tick(position, true);
            sleepingPos(f, Optional.of(HEAD));

            wakeUp(f);
            assertEquals(head, f.player.compensatedWorld.getBlockStateIdAt(HEAD));
            assertEquals(foot, f.player.compensatedWorld.getBlockStateIdAt(FOOT));
        }
    }

    /**
     * ClientPacketListener#handleAnimate runs Player#stopSleepInBed on whichever player the WAKE_UP names, so another
     * player leaving its straw bed removes the head from the client's world before the server's block updates
     * arrive, and a player standing on the head falls.
     */
    @Test
    void anotherPlayerLeavingItsStrawBedDropsThePlayerStandingOnItsHead() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
                placeBed(f, "minecraft:straw_bed");
                int foot = f.player.compensatedWorld.getBlockStateIdAt(FOOT);
                Vec3 onHead = new Vec3(0.5, FLOOR_Y + 0.3125, 0.5);
                f.place(onHead, Vec3.ZERO);
                f.input(NONE);
                f.tick(onHead, true);
                PredictionResult resting = f.tick(onHead, true);
                assertTrue(exact(resting), client + ": " + describe(resting));
                addSleeper(f, Optional.of(HEAD));

                wakeUp(f, SLEEPER);
                assertEquals(0, f.player.compensatedWorld.getBlockStateIdAt(HEAD), client + " head");
                assertEquals(foot, f.player.compensatedWorld.getBlockStateIdAt(FOOT), client + " foot");
                PredictionResult result = f.tick(onHead.add(0, -0.08D * (double) 0.98F, 0), false);

                assertTrue(exact(result), client + ": " + describe(result));
            }
        }
    }

    /**
     * LivingEntity#stopSleeping sets another player it wakes at the bed's stand-up position, so the stepped path the
     * server's position sync starts afterwards begins there, not at the bed. Standing on the head of its straw bed, the
     * player falls past the stander's west side without a push. Live 12-05: a stander on the head was flagged up to
     * 0.029 for the push from the bed a waker lerping out of it would give.
     */
    @Test
    void anotherPlayerWakingFromItsStrawBedStandsUpBesideThePlayerOnItsHead() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
                placeBed(f, "minecraft:straw_bed");
                Vec3 onHead = new Vec3(0.5, FLOOR_Y + 0.3125, 0.5);
                f.place(onHead, Vec3.ZERO);
                f.input(NONE);
                f.tick(onHead, true);
                Vec3 inBed = new Vec3(0.5, FLOOR_Y + 0.375, 0.5);
                f.addRemotePlayer(SLEEPER, inBed, GameMode.SURVIVAL);
                f.player.compensatedEntities.serverPositionsMap.put(
                        SLEEPER,
                        new TrackerData(
                                inBed.x,
                                inBed.y,
                                inBed.z,
                                -90,
                                0,
                                EntityTypeIds.PLAYER,
                                f.player.lastTransactionSent.get()));
                f.player.compensatedEntities.updateEntityMetadata(
                        SLEEPER,
                        List.of(new EntityMetadata.Entry(
                                WatchableIndexUtil.ENTITY_POSE, EntityPose.SLEEPING, ByteBuffer.allocate(0))));
                sleepingPos(f, SLEEPER, Optional.of(HEAD));
                PredictionResult resting = f.tick(onHead, true);
                assertTrue(exact(resting), client + ": " + describe(resting));

                wakeUp(f, SLEEPER);
                Vec3 standUp = new Vec3(-0.5, FLOOR_Y, 0.5);
                var sync = new ClientboundEntityPositionSync(
                        SLEEPER,
                        new PositionPath.Stepped(
                                List.of(new PositionPath.Step(new Vec3d(standUp.x, standUp.y, standUp.z), 2)), false),
                        -90,
                        0,
                        false);
                var event = new PacketSendEvent<>(
                        f.player.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
                f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
                event.tasksAfter().forEach(Runnable::run);
                f.pongThrough(f.player.lastTransactionSent.get());
                f.player.compensatedEntities.updateEntityMetadata(
                        SLEEPER,
                        List.of(new EntityMetadata.Entry(
                                WatchableIndexUtil.ENTITY_POSE, EntityPose.STANDING, ByteBuffer.allocate(0))));
                sleepingPos(f, SLEEPER, Optional.empty());

                double first = -0.08D * (double) 0.98F;
                Vec3 falling = onHead.add(0, first, 0);
                PredictionResult fell = f.tick(falling, false);
                assertTrue(exact(fell), client + " first: " + describe(fell));
                falling = falling.add(0, (first - 0.08D) * (double) 0.98F, 0);
                fell = f.tick(falling, false);
                assertTrue(exact(fell), client + " second: " + describe(fell));
                PredictionResult landed = f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true);
                assertTrue(exact(landed), client + " landing: " + describe(landed));
            }
        }
    }

    /**
     * LivingEntity#stopSleeping ends in setPose(Pose.STANDING) whether or not it finds a bed, and the server's pose
     * data follows the WAKE_UP. A sleeper 0.5 away lies 0.2 wide, out of the player's reach, and stands 0.6 wide,
     * which pushes the player.
     */
    @ParameterizedTest
    @CsvSource({"V_26_4, true", "V_26_4, false", "V_26_3, true", "V_1_21_11, false"})
    void anotherPlayersWakeUpStandsItUpBeforeItsPoseData(ClientVersion client, boolean sleepingPosition)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(NONE);
            f.tick(at, true);
            Vec3 beside = at.add(0.5, 0, 0);
            f.addRemotePlayer(SLEEPER, beside, GameMode.SURVIVAL);
            f.player.compensatedEntities.serverPositionsMap.put(
                    SLEEPER,
                    new TrackerData(
                            beside.x,
                            beside.y,
                            beside.z,
                            0,
                            0,
                            EntityTypeIds.PLAYER,
                            f.player.lastTransactionSent.get()));
            PacketEntity sleeper = f.player.compensatedEntities.getEntity(SLEEPER);
            sleeper.onPose(EntityPose.SLEEPING, 0);
            sleeper.onSizeHandled(0);
            // A sleeping position with no bed left at it, as after the bed's removal.
            if (sleepingPosition) sleepingPos(f, SLEEPER, Optional.of(new BlockPos(6, FLOOR_Y, 6)));
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult resting = f.tick(at, true);
                assertTrue(exact(resting), client + " resting " + tick + ": " + describe(resting));
            }

            wakeUp(f, SLEEPER);
            assertEquals(EntityPose.STANDING, sleeper.actionPose, client.toString());
            // The sleeper ticks after the player, so its LivingEntity#pushEntities reaches the player's next travel.
            PredictionResult before = f.tick(at, true);
            assertTrue(exact(before), client + " before: " + describe(before));
            // Entity#push from 0.5 along X.
            PredictionResult pushed = f.tick(at.add(-(0.5 / Math.sqrt(0.5)) * 0.05F, 0, 0), true);
            assertTrue(exact(pushed), client + ": " + describe(pushed));
        }
    }

    /**
     * LivingEntity#stopSleeping reads the sleeping position the player's synced data holds as the WAKE_UP is handled:
     * one already cleared leaves the bed, as does gameplay/bed_rule's default for a BedBlock.
     */
    @Test
    void anotherPlayersWakeUpLeavesABedItNoLongerSleepsInAndABedBlock() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            placeBed(f, "minecraft:straw_bed");
            int head = f.player.compensatedWorld.getBlockStateIdAt(HEAD);
            addSleeper(f, Optional.of(HEAD));
            sleepingPos(f, SLEEPER, Optional.empty());
            wakeUp(f, SLEEPER);
            assertEquals(head, f.player.compensatedWorld.getBlockStateIdAt(HEAD));
        }
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            placeBed(f, "minecraft:red_bed");
            int head = f.player.compensatedWorld.getBlockStateIdAt(HEAD);
            addSleeper(f, Optional.of(HEAD));
            wakeUp(f, SLEEPER);
            assertEquals(head, f.player.compensatedWorld.getBlockStateIdAt(HEAD));
        }
    }

    /**
     * LivingEntity#onSyncedDataUpdated moves the sleeper to its bed in the task that handles the entity data, and the
     * client may tick before it handles a packet outside that task: the ping that proves the move follows the data in
     * its bundle, and the tick after that ping's answer sleeps in the bed.
     */
    @Test
    void aSleepingPositionIsProvenByAPingBundledWithIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            placeBed(f, "minecraft:red_bed");
            Vec3 standing = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(standing, Vec3.ZERO);
            f.input(NONE);
            f.tick(standing, true);
            var packet = new EntityMetadata(
                    f.player.entityID,
                    List.of(new EntityMetadata.Entry(
                            WatchableIndexUtil.LIVING_SLEEPING_POS, Optional.of(HEAD), ByteBuffer.allocate(0))));
            var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
            new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
            assertFalse(event.getWritesAfterSend().isEmpty(), "the proof must follow the sleeping position");
            assertTrue(event.isBundleRequested());
            event.tasksAfter().forEach(Runnable::run);
            assertFalse(f.player.isInBed);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertTrue(f.player.isInBed);
            assertEquals(new Vec3(0.5, FLOOR_Y + 0.6875, 0.5), f.player.bedPosition);
        }
    }

    private static void placeBed(JavaTickFixture f, String block) {
        var registry = DataTables.defaults().registry();
        int bed = registry.with(registry.block(block).defaultState(), "facing", "south");
        f.player.compensatedWorld.updateBlock(HEAD, registry.with(bed, "part", "head"));
        f.player.compensatedWorld.updateBlock(FOOT, bed);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void sleepTick(JavaTickFixture f, Vec3 at, boolean onGround) {
        f.move(at, onGround);
        f.tickEnd();
    }

    private static void command(JavaTickFixture f, PlayerCommandAction action) {
        var command = new ServerboundPlayerCommand(f.player.entityID, action, 0);
        new PacketEntityAction()
                .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, command), f.player, command);
    }

    /** Another player the server tracks, away from the bed, whose synced sleeping position is {@code bed}. */
    private static void addSleeper(JavaTickFixture f, Optional<BlockPos> bed) {
        Vec3 at = new Vec3(8.5, FLOOR_Y, 8.5);
        f.addRemotePlayer(SLEEPER, at, GameMode.SURVIVAL);
        f.player.compensatedEntities.serverPositionsMap.put(
                SLEEPER,
                new TrackerData(at.x, at.y, at.z, 0, 0, EntityTypeIds.PLAYER, f.player.lastTransactionSent.get()));
        sleepingPos(f, SLEEPER, bed);
    }

    private static void wakeUp(JavaTickFixture f) {
        wakeUp(f, f.player.entityID);
    }

    private static void wakeUp(JavaTickFixture f, int entityId) {
        var packet = new ClientboundAnimate(entityId, 0);
        var event =
                new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, ClientboundPackets.ANIMATE, packet, false);
        new PacketSelfMetadataListener().onAnimate(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void sleepingPos(JavaTickFixture f, Optional<BlockPos> bed) {
        sleepingPos(f, f.player.entityID, bed);
    }

    private static void sleepingPos(JavaTickFixture f, int entityId, Optional<BlockPos> bed) {
        var packet = new EntityMetadata(
                entityId,
                List.of(new EntityMetadata.Entry(WatchableIndexUtil.LIVING_SLEEPING_POS, bed, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
