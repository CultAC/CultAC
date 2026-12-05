package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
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
import ac.cult.cultac.utils.enums.Pose;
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
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final BlockPos HEAD = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockPos FOOT = new BlockPos(0, FLOOR_Y, -1);
    private static final int VEHICLE = 100;
    private static final int SLEEPER = 101;

    @Test
    void holdingForwardThroughTheWakeUpIsPredictedExactly() throws Exception {
        holdsForwardThroughTheWakeUp(false);
    }

    /**
     * A ceiling two blocks above the floor leaves no room to stand or crouch at the bed's height, but
     * LivingEntity#stopSleeping still sets STANDING, so the first travel after the wake-up does not crawl.
     */
    @Test
    void holdingForwardThroughTheWakeUpUnderALowCeilingIsPredictedExactly() throws Exception {
        holdsForwardThroughTheWakeUp(true);
    }

    private static void holdsForwardThroughTheWakeUp(boolean lowCeiling) throws Exception {
        try (var f = new JavaTickFixture()) {
            var registry = DataTables.defaults().registry();
            int bed = registry.with(registry.block("minecraft:red_bed").defaultState(), "facing", "south");
            f.player.compensatedWorld.updateBlock(HEAD, registry.with(bed, "part", "head"));
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, -1), bed);
            if (lowCeiling) {
                int stone = registry.block("minecraft:stone").defaultState();
                for (int x = -2; x <= 1; x++)
                    for (int z = -2; z <= 1; z++)
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 2, z), stone);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();

            Vec3 standUp = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(standUp, Vec3.ZERO);
            f.tick(standUp, true);
            Vec3 sleepPosition = new Vec3(0.5, FLOOR_Y + 0.6875, 0.5);
            f.teleport(sleepPosition, new RelativeFlag(0));
            sleepingPos(f, Optional.of(HEAD));
            // The stripped pose metadata leaves the pose to Player#updatePlayerPose after the next aiStep.
            assertEquals(Pose.STANDING, f.player.pose);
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
            assertEquals(Pose.SLEEPING, f.player.pose);

            command(f, PlayerCommandAction.STOP_SLEEPING);
            wakeUp(f);
            assertEquals(Pose.STANDING, f.player.pose);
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
     * ServerPlayer#stopSleepInBed sends the WAKE_UP animation before its teleport, and the client can tick between
     * them: Player#stopSleepInBed has already stood it at BedBlock#findStandUpPosition. That tries the side
     * Direction#isFacingAngle picks first, then walks round the bed, taking the first block DismountHelper finds safe.
     */
    @Test
    void aTickBetweenTheWakeUpAndItsTeleportStartsWhereTheSleeperStoodUp() throws Exception {
        wakesUpBeforeTheTeleport(false, new Vec3(-0.5, FLOOR_Y, 0.5));
        wakesUpBeforeTheTeleport(true, new Vec3(-0.5, FLOOR_Y, -0.5));
    }

    private static void wakesUpBeforeTheTeleport(boolean sideBlocked, Vec3 standUp) throws Exception {
        try (var f = new JavaTickFixture()) {
            placeBed(f, "minecraft:red_bed");
            if (sideBlocked) {
                int stone = DataTables.defaults()
                        .registry()
                        .block("minecraft:stone")
                        .defaultState();
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, 0), stone);
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y + 1, 0), stone);
            }
            Vec3 start = new Vec3(1.5, FLOOR_Y, 0.5);
            f.place(start, Vec3.ZERO);
            f.tick(start, true);
            Vec3 sleepPosition = new Vec3(0.5, FLOOR_Y + 0.6875, 0.5);
            f.teleport(sleepPosition, new RelativeFlag(0));
            sleepingPos(f, Optional.of(HEAD));
            f.input(NONE);
            sleepTick(f, sleepPosition, false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.60909999847412, 0.5), false);
            sleepTick(f, new Vec3(0.5, FLOOR_Y + 0.5625, 0.5), true);
            assertTrue(f.player.isInBed);

            wakeUp(f);
            assertEquals(standUp, new Vec3(f.player.x, f.player.y, f.player.z), "blocked " + sideBlocked);
            // Entity#setPos keeps the bounce BedBlock#updateEntityMovementAfterFallOn gave the last landing.
            PredictionResult result = f.tick(standUp.add(0, 0.6150560409655 - 0.5625, 0), false);

            assertTrue(exact(result), "blocked " + sideBlocked + ": " + describe(result));
        }
    }

    /**
     * LivingEntity#stopSleeping runs AbstractBedBlock#onStopSleeping before it looks for the stand-up position. No
     * client holds a straw bed rule, so StrawBedBlock#destroyOnLeave removes the head; Block#updateOrDestroy leaves
     * the foot to the server. Walled in, the sleeper stands where the head was, on the floor the bed lay on.
     */
    @Test
    void aStrawBedSleeperStandsUpInTheWorldItsBedLeaves() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_3, ClientVersion.V_26_4)) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
                placeBed(f, "minecraft:straw_bed");
                int foot = f.player.compensatedWorld.getBlockStateIdAt(FOOT);
                int stone = DataTables.defaults()
                        .registry()
                        .block("minecraft:stone")
                        .defaultState();
                for (int x = -1; x <= 1; x++)
                    for (int z = -2; z <= 1; z++)
                        if (x != 0 || z < -1 || z > 0)
                            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), stone);
                Vec3 pillow = new Vec3(0.5, FLOOR_Y + 0.3125, 0.5);
                f.place(pillow, Vec3.ZERO);
                f.tick(pillow, true);
                Vec3 sleepPosition = new Vec3(0.5, FLOOR_Y + 0.375, 0.5);
                f.teleport(sleepPosition, new RelativeFlag(0));
                sleepingPos(f, Optional.of(HEAD));
                f.input(NONE);
                sleepTick(f, sleepPosition, false);
                sleepTick(f, pillow, true);
                assertTrue(f.player.isInBed, client.toString());

                wakeUp(f);
                assertEquals(0, f.player.compensatedWorld.getBlockStateIdAt(HEAD), client + " head");
                assertEquals(foot, f.player.compensatedWorld.getBlockStateIdAt(FOOT), client + " foot");
                Vec3 standUp = new Vec3(0.5, FLOOR_Y, 0.5);
                assertEquals(standUp, new Vec3(f.player.x, f.player.y, f.player.z), client.toString());
                PredictionResult result = f.tick(standUp, true);

                assertTrue(exact(result), client + ": " + describe(result));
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
            Vec3 sleeping = new Vec3(f.player.x, f.player.y, f.player.z);

            wakeUp(f);
            assertEquals(head, f.player.compensatedWorld.getBlockStateIdAt(HEAD));
            assertEquals(foot, f.player.compensatedWorld.getBlockStateIdAt(FOOT));
            assertEquals(sleeping, new Vec3(f.player.x, f.player.y, f.player.z));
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

                assertEquals(standUp, f.player.compensatedEntities.getEntity(SLEEPER).clientPhysicalPosition);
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

    @Test
    void aSleeperStillMovingWhenItsBedArrivesTravelsOnFromTheBed() throws Exception {
        travelsOnFromTheBed("minecraft:red_bed", 0.6875, 0.5625);
    }

    @Test
    void aStrawBedSleeperTravelsOnFromTheTopOfItsFoot() throws Exception {
        // StrawBedBlock#getSleepHeight measures the head's foot, whose shape tops out at 4/16, under the pillow's
        // 5/16; LivingEntity#setPosToBed adds 0.125. The sleeper then lands on the head's pillow.
        travelsOnFromTheBed("minecraft:straw_bed", 0.375, 0.3125);
    }

    /** StrawBedBlock#getSleepHeight is empty for a head without its foot, so LivingEntity#setPosToBed leaves it. */
    @Test
    void aStrawBedHeadWithoutItsFootLeavesTheSleeper() throws Exception {
        try (var f = new JavaTickFixture()) {
            var registry = DataTables.defaults().registry();
            int bed = registry.with(registry.block("minecraft:straw_bed").defaultState(), "facing", "south");
            f.player.compensatedWorld.updateBlock(HEAD, registry.with(bed, "part", "head"));
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();

            Vec3 position = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            f.tick(position, true);
            sleepingPos(f, Optional.of(HEAD));
            assertTrue(f.player.isInBed);
            assertEquals(position, new Vec3(f.player.x, f.player.y, f.player.z));
        }
    }

    /**
     * The sleep teleport and the sleeping position arrive in different server ticks. The client travels one tick
     * before it handles the metadata, then LivingEntity#setPosToBed puts it back on the bed while Entity#setPos keeps
     * the deltaMovement that tick left, so its next travel starts from the bed and stops on its top at
     * {@code restHeight}.
     */
    private static void travelsOnFromTheBed(String block, double sleepHeight, double restHeight) throws Exception {
        try (var f = new JavaTickFixture()) {
            placeBed(f, block);

            Vec3 standUp = new Vec3(-0.5, FLOOR_Y, 0.5);
            f.place(standUp, Vec3.ZERO);
            f.tick(standUp, true);
            Vec3 sleepPosition = new Vec3(0.5, FLOOR_Y + sleepHeight, 0.5);
            f.teleport(sleepPosition, new RelativeFlag(0));
            f.input(FORWARD);
            // The teleport leaves onGround as the floor set it, so this travel adds the walking input and takes the
            // friction of the bed under it; with no vertical velocity Entity#move then clears onGround.
            Vec3 groundInput = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 0.0F);
            Vec3 beforeBed = sleepPosition.add(groundInput);
            PredictionResult travel = f.tick(beforeBed, false);
            assertTrue(exact(travel), describe(travel));

            sleepingPos(f, Optional.of(HEAD));
            assertEquals(sleepPosition, new Vec3(f.player.x, f.player.y, f.player.z));
            f.input(NONE);
            double friction = 0.6F * 0.91F;
            Vec3 carried = new Vec3(groundInput.x * friction, -0.08D * (double) 0.98F, groundInput.z * friction);
            Vec3 travelled = sleepPosition.add(carried);
            boolean lands = travelled.y < FLOOR_Y + restHeight;
            if (lands) travelled = new Vec3(travelled.x, FLOOR_Y + restHeight, travelled.z);
            PredictionResult result = f.tick(travelled, lands);

            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * LivingEntity#onSyncedDataUpdated has no passenger exception, so a sleeping position reaching a client that still
     * rides an armor stand moves it to the bed. A dismount before its next tick leaves it there, since Entity#stopRiding
     * moves nothing on the client, with the delta movement its last Entity#rideTick's travel left: gravity from zero.
     */
    @Test
    void aPassengerGivenItsSleepingPositionIsDismountedOnTheBed() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observeOnly()) {
            placeBed(f, "minecraft:red_bed");
            mountArmorStand(f);
            f.rideTick();
            f.rideTick();

            sleepingPos(f, Optional.of(HEAD));
            dismountArmorStand(f);
            Vec3 fallen = new Vec3(0.5, FLOOR_Y + 0.6875 - 0.08D * (double) 0.98F, 0.5);
            PredictionResult result = f.tick(fallen, false);

            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * Before its first Entity#rideTick the passenger is still where Entity#startRiding found it, so the sleeping
     * position moves it to the bed all the same. Entity#startRiding leaves the delta movement alone, so the dismount
     * keeps the one it mounted with: the gravity LivingEntity#travel left it standing on the floor.
     */
    @Test
    void aPassengerThatHasNotRiddenYetIsDismountedOnTheBed() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observeOnly()) {
            placeBed(f, "minecraft:red_bed");
            mountArmorStand(f);

            sleepingPos(f, Optional.of(HEAD));
            dismountArmorStand(f);
            PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y + 0.6875 + JavaTickFixture.RESTING_Y, 0.5), false);

            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * The sleeping position moves only the LocalPlayer, which the boat's next Entity#positionRider seats again, so the
     * boat its passenger drives stays where its own tick leaves it.
     */
    @Test
    void aSleepingPositionLeavesTheBoatItsPassengerDrives() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observeOnly()) {
            placeBed(f, "minecraft:red_bed");
            Vec3 boat = new Vec3(-2.5, FLOOR_Y, 0.5);
            f.place(boat, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.OAK_BOAT, boat, 0, 0, 0);
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(NONE);
            PredictionResult before = f.rideTick(boat, true);
            assertTrue(exact(before), describe(before));

            sleepingPos(f, Optional.of(HEAD));
            PredictionResult result = f.rideTick(boat, true);

            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * A remote LivingEntity#pushEntities reaches only the LocalPlayer, through player.push(pusher), which
     * LivingEntity#push(Entity) skips while the player isSleeping. With no bed at the sleeping position, 26.3's
     * LivingEntity#setPosToBed leaves the sleeper standing beside the pusher, as after a pig ride into a bed.
     */
    @Test
    void aSleeperBesideALivingEntityIsNotPushed() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.tick(position, true);
            sleepingPos(f, Optional.of(new BlockPos(0, FLOOR_Y, 3)));
            assertTrue(f.player.isInBed);
            assertEquals(position, new Vec3(f.player.x, f.player.y, f.player.z));
            f.addRemotePlayer(100, position.add(0.2, 0, 0.1), GameMode.SURVIVAL);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult result = f.tick(position, true);
                assertTrue(exact(result), describe(result));
            }
        }
    }

    /**
     * LivingEntity#onSyncedDataUpdated moves the sleeper to its bed in the task that handles the entity data, and the
     * client may tick before it handles a packet outside that task: the ping that proves the move follows the data in
     * its bundle, and the tick after that ping's answer starts on the bed.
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
            assertEquals(new Vec3(0.5, FLOOR_Y + 0.6875, 0.5), new Vec3(f.player.x, f.player.y, f.player.z));
        }
    }

    /** Stands still beside the bed and is seated on an armor stand there, holding no keys. */
    private static void mountArmorStand(JavaTickFixture f) {
        Vec3 stand = new Vec3(-2.5, FLOOR_Y, 0.5);
        f.place(stand, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, stand, 0, 0, 0);
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.input(NONE);
    }

    /** Observe-only, the set_passengers that empties the armor stand carries no resync teleport. */
    private static void dismountArmorStand(JavaTickFixture f) {
        f.setPassengers(VEHICLE, List.of());
        f.pongThrough(f.player.lastTransactionSent.get());
        assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
    }

    /** A south-facing bed of {@code block} with its head at {@link #HEAD} and its foot north of it. */
    private static void placeBed(JavaTickFixture f, String block) {
        var registry = DataTables.defaults().registry();
        int bed = registry.with(registry.block(block).defaultState(), "facing", "south");
        f.player.compensatedWorld.updateBlock(HEAD, registry.with(bed, "part", "head"));
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, -1), bed);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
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
