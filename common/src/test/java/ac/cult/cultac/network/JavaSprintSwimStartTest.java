package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.sprint.SprintG;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A client in deep water starts sprinting while its eye is under the surface. Entity#updateSwimming swims it on the next
 * tick, before the server's swimming flag can arrive, and LocalPlayer#shouldStopSwimSprinting keeps the sprint while it
 * stays in water, even once it rises until its standing eye height would clear the surface. Player#updatePlayerPose
 * gives it the swimming box at the end of that tick.
 */
class JavaSprintSwimStartTest {
    private static final ClientVersion[] SWIM_VERSIONS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_3, ClientVersion.V_26_4
    };

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput BACK_SPRINT =
            new ServerboundPlayerInput(false, true, false, false, false, false, true);
    private static final ServerboundPlayerInput BACK_LEFT_SPRINT =
            new ServerboundPlayerInput(false, true, true, false, false, false, true);
    private static final ServerboundPlayerInput SHIFT_BACK_SPRINT =
            new ServerboundPlayerInput(false, true, false, false, false, true, true);
    private static final byte SPRINTING = 0x08;
    private static final byte SWIMMING = 0x10;

    @Test
    void startingAndStoppingToSwimInAnyDirectionIsExact() throws Exception {
        for (float pitch : new float[] {-30.0F, 0.0F, 30.0F}) {
            for (float yaw : new float[] {0.0F, 90.0F, -135.0F}) {
                swim(yaw, pitch);
            }
        }
    }

    private static void swim(float yaw, float pitch) throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            SprintG sprintG = sprintG(f);
            f.player.xRot = yaw;
            f.player.yRot = pitch;
            // Entity#calculateViewVector's y.
            double lookY = -f.player.trigHandler.sin(pitch * ((float) Math.PI / 180F));
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.2, 0.5);
            f.place(position, Vec3.ZERO);
            f.input(FORWARD);

            // Not sprinting: LivingEntity#travelInWater's 0.8 slowDown, then getFluidFallingAdjustedMovement.
            Vec3 delta = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
            position = position.add(delta);
            assertExact(f.tick(position, false), "first tick");
            Vec3 velocity = new Vec3(delta.x * 0.8F, -0.005, delta.z * 0.8F);

            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            boolean eyeCleared = false;
            for (int tick = 1; tick < 10; tick++) {
                // Entity#updateSwimming reads the sprint flag the previous tick's aiStep set.
                double y = swimPitch(f, velocity.y, lookY, position, tick > 1);
                Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw);
                double moved = onFloor(position, y);
                delta = new Vec3(velocity.x + input.x, moved, velocity.z + input.z);
                position = position.add(delta);
                PredictionResult result = f.tick(position, moved != y);
                // EntityFluidInteraction#update: the standing eye over the surface block's 8/9 water.
                eyeCleared |= position.y + 1.62F > FLOOR_Y + 2 + 8.0F / 9.0F;
                String where = "yaw " + yaw + " pitch " + pitch + " sprint tick " + tick;
                assertExact(result, where);
                assertEquals(0, sprintG.violations, where + ": " + describe(result));
                assertEquals(tick > 1 ? Pose.SWIMMING : Pose.STANDING, f.player.pose, where);
                // The sprinting 0.9 slowDown; a sprinter has no fluid gravity.
                velocity = new Vec3(delta.x * 0.9F, (moved != y ? 0.0 : y) * 0.8F, delta.z * 0.9F);
            }
            if (pitch < 0) assertTrue(eyeCleared, "the standing eye never cleared the surface");

            command(f, PlayerCommandAction.STOP_SPRINTING);
            f.input(FORWARD);
            for (int tick = 0; tick < 4; tick++) {
                double y = swimPitch(f, velocity.y, lookY, position, tick == 0);
                Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
                double moved = onFloor(position, y);
                delta = new Vec3(velocity.x + input.x, moved, velocity.z + input.z);
                position = position.add(delta);
                String where = "yaw " + yaw + " pitch " + pitch + " stop tick " + tick;
                assertExact(f.tick(position, moved != y), where);
                assertEquals(tick == 0 ? Pose.SWIMMING : Pose.STANDING, f.player.pose, where);
                velocity = new Vec3(
                        delta.x * 0.8F, fluidFalling(y <= 0.0, (moved != y ? 0.0 : y) * 0.8F), delta.z * 0.8F);
            }
        }
    }

    /**
     * LivingEntity#aiStep's 0.003 cutoff, then Player#travel's swim pitch for a swimmer; the head is in water whenever
     * the look is level or down.
     */
    private static double swimPitch(JavaTickFixture f, double y, double lookY, Vec3 position, boolean swimming) {
        if (Math.abs(y) < 0.003) y = 0.0;
        if (swimming
                && (lookY <= 0.0
                        || f.player.compensatedWorld.getWaterFluidLevelAt(position.x, position.y + 0.9, position.z)
                                > 0)) {
            return y + (lookY - y) * (lookY < -0.2 ? 0.085 : 0.06);
        }
        return y;
    }

    /**
     * Entity#collide's move along Y from {@code position}: a dive stops on the pool's floor, and
     * Block#updateEntityMovementAfterFallOn then zeroes the vertical motion.
     */
    private static double onFloor(Vec3 position, double y) {
        return Math.max(y, FLOOR_Y - position.y);
    }

    /** LivingEntity#getFluidFallingAdjustedMovement for a non-sprinter. */
    private static double fluidFalling(boolean falling, double y) {
        double gravity = 0.08 / 16.0;
        if (falling && Math.abs(y - 0.005) >= 0.003 && Math.abs(y - gravity) < 0.003) return -0.003;
        return y - gravity;
    }

    /**
     * A sprinter whose first tick shoots it out of the water swims on the next one: LocalPlayer#isUnderWater is the eye
     * of the last tick and Entity#updateSwimming's block fluid is that of the feet. Player#travel pulls it toward a
     * level or falling look, and toward a rising one while jump is held.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, 30, false", "V_26_2, 30, false", "V_26_3, 30, false",
        "V_1_21_11, -37, true", "V_26_2, -37, true", "V_26_3, -37, true"
    })
    void aSwimThatStartsOverTheSurfacePullsTowardTheLook(ClientVersion version, float pitch, boolean jump)
            throws Exception {
        PredictionResult pulled = leaveTheWater(version, pitch, jump, true, 1.0);
        assertExact(pulled, version + " pitch " + pitch);
        assertFalse(
                leaveTheWater(version, pitch, jump, true, 1.5).getOffset() < 1.0E-3, "a pull half again as strong");
        assertFalse(leaveTheWater(version, pitch, jump, false, 1.0).getOffset() < 1.0E-3, "a pull without a sprint");
    }

    /** Player#travel leaves a swimmer that looks up alone while no jump is held and its head is out of the water. */
    @Test
    void aRisingLookOverTheSurfaceDoesNotPullWithoutJump() throws Exception {
        assertExact(leaveTheWater(ClientVersion.V_26_3, -37, false, true, 0.0), "no pull");
        assertFalse(leaveTheWater(ClientVersion.V_26_3, -37, false, true, 1.0).getOffset() < 1.0E-3, "a pull");
    }

    /** The tick after a rise out of the water, moved by {@code pull} times Player#travel's pull. */
    private static PredictionResult leaveTheWater(
            ClientVersion version, float pitch, boolean jump, boolean sprints, double pull) throws Exception {
        try (var f = pool(FLOOR_Y + 2, version)) {
            f.player.xRot = 0.0F;
            f.player.yRot = pitch;
            double lookY = -f.player.trigHandler.sin(pitch * ((float) Math.PI / 180F));
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.05, 0.5);
            Vec3 velocity = new Vec3(0.0, 1.9, 0.0);
            f.place(position, velocity);
            if (sprints) command(f, PlayerCommandAction.START_SPRINTING);
            f.input(sprints ? FORWARD_SPRINT : FORWARD);
            Vec3 delta = velocity.add(ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F));
            position = position.add(delta);
            assertExact(f.tick(position, false), "the rise");

            if (sprints) command(f, PlayerCommandAction.STOP_SPRINTING);
            f.input(new ServerboundPlayerInput(true, false, false, false, jump, false, false));
            double y = delta.y * 0.8F - (sprints ? 0.0 : 0.005);
            y += (lookY - y) * (lookY < -0.2 ? 0.085 : 0.06) * pull;
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, y, delta.z * (sprints ? 0.9F : 0.8F) + input.z);
            return f.tick(position, false);
        }
    }

    /**
     * A sprinter on the floor of deep water swims the tick after its sprint starts and takes the 0.6 swimming box at
     * that tick's end, so it fits under a ceiling one block over the floor a round trip before the server's flag.
     */
    @Test
    void aSwimmerFitsUnderALowCeilingBeforeTheServerFlag() throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            for (int x = -8; x <= 8; x++) {
                for (int z = 2; z <= 8; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y + 1, z), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            sprintG(f);
            float yaw = 0.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y, 1.0);
            f.place(position, Vec3.ZERO);
            assertExact(f.tick(position, true), "standing");

            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 1; tick < 12; tick++) {
                // On the floor: Block#updateEntityMovementAfterFallOn zeroes y, and the level look keeps it zero.
                Vec3 delta = velocity.add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw));
                position = position.add(delta.x, 0.0, delta.z);
                String where = "sprint tick " + tick;
                assertExact(f.tick(position, true), where);
                assertEquals(tick > 1 ? Pose.SWIMMING : Pose.STANDING, f.player.pose, where);
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertTrue(position.z + 0.3 > 2.0, "the swimmer never reached the low ceiling: " + position.z);
        }
    }

    /**
     * ClientPacketListener#handleSetEntityData sets the client's swimming flag between ticks. Entity#updateSwimming keeps
     * it only while the sprinter is in water, so a stale flag on dry ground is cleared before Player#updatePlayerPose,
     * one in shallow water latches the swim, and a swimmer that leaves the water cannot latch again on its return.
     */
    @Test
    void theServersSwimFlagLatchesOnlyInWater() throws Exception {
        try (var f = new JavaTickFixture()) {
            SprintG sprintG = sprintG(f);
            float yaw = 0.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            f.place(new Vec3(0.5, FLOOR_Y, -7.0), Vec3.ZERO);
            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3[] state = {new Vec3(0.5, FLOOR_Y, -7.0), Vec3.ZERO};

            groundTick(f, state, yaw);
            sharedFlags(f, (byte) (SPRINTING | SWIMMING));
            assertTrue(f.player.swimState.swimming());
            assertEquals(Pose.STANDING, f.player.pose, "the shared flags changed the pose before the tick ended");
            groundTick(f, state, yaw);
            assertFalse(f.player.swimState.swimming(), "a stale flag outlived a dry tick");
            assertEquals(Pose.STANDING, f.player.pose);

            water(f, true);
            sharedFlags(f, (byte) (SPRINTING | SWIMMING));
            for (int tick = 0; tick < 2; tick++) {
                waterTick(f, state, yaw);
                assertTrue(f.player.swimState.swimming(), "the latched swim ended in water");
                assertEquals(Pose.SWIMMING, f.player.pose);
            }
            assertEquals(0, sprintG.violations, "a latched swimmer is SprintG");

            water(f, false);
            groundTick(f, state, yaw);
            assertFalse(f.player.swimState.swimming(), "the swim outlived leaving the water");
            assertEquals(Pose.STANDING, f.player.pose);

            water(f, true);
            for (int tick = 0; tick < 2; tick++) {
                waterTick(f, state, yaw);
                assertFalse(f.player.swimState.swimming(), "a wader with its eye over the water swam");
            }
            assertTrue(sprintG.violations > 0, "a sprinting wader is not SprintG");
        }
    }

    /**
     * Entity#updateSwimming keeps a swim only while Entity#isInWater holds for the box of the pose the client holds. A
     * swimmer on the floor whose 0.6 swimming box is left dry stops swimming and travels on the ground, then stands up
     * at that tick's end under the water over it. LocalPlayer#isUnderWater is still the dry swimming eye on the next
     * tick, so LocalPlayer#shouldStopRunSprinting stops the sprint in shallow water, and the client may sprint again
     * once its standing eye has been wet for a tick.
     */
    @Test
    void aSwimmerWhoseSwimmingBoxLeavesTheWaterStandsUp() throws Exception {
        for (ClientVersion version :
                new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3, ClientVersion.V_26_4}) {
            swimmingBoxExit(version);
        }
    }

    /**
     * ClientPacketListener#handleRespawn makes a new LocalPlayer, whose Player#wasUnderwater starts false:
     * LocalPlayer#shouldStopRunSprinting ends a sprint kept through it, however deep the replaced player was, and the
     * client swims again on its own eye.
     */
    @Test
    void aNewLocalPlayerDoesNotSwimOnTheReplacedPlayersEye() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            for (boolean stops : new boolean[] {true, false}) {
                try (var f = pool(FLOOR_Y + 2, version)) {
                    SprintG sprintG = sprintG(f);
                    Vec3[] state = startSwim(f, 0.0F);
                    f.player.checkManager.getSimulationProcessor().handleRespawn();
                    f.player.swimState.onClientTick(false, false, false);
                    f.player.pose = Pose.STANDING;
                    f.place(state[0], Vec3.ZERO);
                    state[1] = Vec3.ZERO;
                    if (!stops) {
                        waterTick(f, state, 0.0F);
                        assertFalse(f.player.swimState.swimming(), version + " swam on the replaced player's eye");
                        assertTrue(sprintG.violations > 0, version + ": a sprint kept on a dry eye is not SprintG");
                        continue;
                    }
                    command(f, PlayerCommandAction.STOP_SPRINTING);
                    wadeTick(f, state, 0.0F);
                    command(f, PlayerCommandAction.START_SPRINTING);
                    waterTick(f, state, 0.0F);
                    assertFalse(f.player.swimState.swimming(), version.toString());
                    waterTick(f, state, 0.0F);
                    assertTrue(f.player.swimState.swimming(), version + " did not swim on its own eye");
                    assertEquals(0, sprintG.violations, version.toString());
                }
            }
        }
    }

    private static void swimmingBoxExit(ClientVersion version) throws Exception {
        for (boolean stops : new boolean[] {true, false}) {
            try (var f = pool(FLOOR_Y + 2, version)) {
                SprintG sprintG = sprintG(f);
                float yaw = 0.0F;
                f.player.xRot = yaw;
                f.player.yRot = 0.0F;
                Vec3[] state = {new Vec3(0.5, FLOOR_Y, -7.0), Vec3.ZERO};
                f.place(state[0], Vec3.ZERO);
                assertExact(f.tick(state[0], true), "standing");
                command(f, PlayerCommandAction.START_SPRINTING);
                f.input(FORWARD_SPRINT);
                for (int tick = 1; tick < 4; tick++) waterTick(f, state, yaw);
                assertEquals(Pose.SWIMMING, f.player.pose);

                water(f, false);
                groundTick(f, state, yaw);
                assertFalse(f.player.swimState.swimming(), "the swim outlived its dry swimming box");
                assertEquals(Pose.STANDING, f.player.pose);
                assertEquals(0, sprintG.violations, "a swimmer out of the water is SprintG");

                if (!stops) {
                    // The sprinter walks on into one block of water, where its standing eye stays dry.
                    for (int x = -8; x <= 8; x++) {
                        for (int z = -8; z <= 8; z++) {
                            for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
                                int block = y == FLOOR_Y ? BlockIds.WATER.defaultState() : BlockIds.AIR.defaultState();
                                f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block);
                            }
                        }
                    }
                    for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                    for (int tick = 0; tick < 4; tick++) {
                        Vec3 delta = state[1].add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw));
                        state[0] = state[0].add(delta.x, 0.0, delta.z);
                        f.tick(state[0], true);
                        state[1] = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
                    }
                    assertTrue(sprintG.violations > 0, "a sprinting wader is not SprintG");
                    continue;
                }
                command(f, PlayerCommandAction.STOP_SPRINTING);
                wadeTick(f, state, yaw);
                command(f, PlayerCommandAction.START_SPRINTING);
                waterTick(f, state, yaw);
                waterTick(f, state, yaw);
                assertEquals(0, sprintG.violations, "a sprint restarted with the standing eye wet is SprintG");
            }
        }
    }

    /**
     * BucketItem#use picks up the water in Minecraft#handleKeybinds, before the tick's Entity#baseTick, so the swim
     * ends on the swimming box the client's own pickup leaves dry.
     */
    @Test
    void aSwimmerWhoseOwnPickupDriesItsSwimmingBoxStandsUp() throws Exception {
        for (ClientVersion version : SWIM_VERSIONS) {
            try (var f = pool(FLOOR_Y + 2, version)) {
                SprintG sprintG = sprintG(f);
                float yaw = 0.0F;
                Vec3[] state = startSwim(f, yaw);

                pickUpFloor(f);
                groundTick(f, state, yaw);
                assertFalse(f.player.swimState.swimming(), "the swim outlived the box its own pickup dried");
                assertEquals(Pose.STANDING, f.player.pose);
                assertEquals(0, sprintG.violations, "a swimmer out of the water is SprintG");

                command(f, PlayerCommandAction.STOP_SPRINTING);
                wadeTick(f, state, yaw);
                command(f, PlayerCommandAction.START_SPRINTING);
                waterTick(f, state, yaw);
                waterTick(f, state, yaw);
                assertEquals(0, sprintG.violations, "a sprint restarted with the standing eye wet is SprintG");
            }
        }
    }

    /** The server's confirmation of the client's own pickup leaves the floor dry, then the wader's sprint is SprintG. */
    @Test
    void aSprinterWadingIntoRefilledWaterAfterItsOwnPickupIsSprintG() throws Exception {
        for (ClientVersion version : SWIM_VERSIONS) {
            try (var f = pool(FLOOR_Y + 2, version)) {
                SprintG sprintG = sprintG(f);
                float yaw = 0.0F;
                Vec3[] state = startSwim(f, yaw);

                int sequence = pickUpFloor(f);
                groundTick(f, state, yaw);
                assertFalse(f.player.swimState.swimming(), "the swim outlived the box its own pickup dried");
                assertEquals(Pose.STANDING, f.player.pose);
                assertEquals(0, sprintG.violations, "a swimmer out of the water is SprintG");

                confirmFloor(f, sequence);
                fillFloorLayer(f, FLOOR_Y, BlockIds.WATER.defaultState());
                fillFloorLayer(f, FLOOR_Y + 1, BlockIds.AIR.defaultState());
                fillFloorLayer(f, FLOOR_Y + 2, BlockIds.AIR.defaultState());
                settleRecentChanges(f);
                for (int tick = 0; tick < 4; tick++) waterTick(f, state, yaw);
                assertTrue(sprintG.violations > 0, "a sprinting wader is not SprintG");
            }
        }
    }

    /** A drain the server sends reaches the client at a tick the world does not hold, so the swim stays open. */
    @Test
    void aServerDrainUnderASwimmerKeepsTheSwimOpen() throws Exception {
        try (var f = pool(FLOOR_Y + 2, ClientVersion.V_1_21_11)) {
            float yaw = 0.0F;
            Vec3[] state = startSwim(f, yaw);

            fillFloorLayer(f, FLOOR_Y, BlockIds.AIR.defaultState());
            groundTick(f, state, yaw);
            assertTrue(f.player.swimState.swimming(), "a drain of unknown timing ended the swim");
        }
    }

    /** A sprinter on the pool floor under three ticks of forward swimming, in the swimming pose. */
    private static Vec3[] startSwim(JavaTickFixture f, float yaw) {
        f.player.xRot = yaw;
        f.player.yRot = 0.0F;
        Vec3[] state = {new Vec3(0.5, FLOOR_Y, -7.0), Vec3.ZERO};
        f.place(state[0], Vec3.ZERO);
        assertExact(f.tick(state[0], true), "standing");
        command(f, PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD_SPRINT);
        for (int tick = 1; tick < 4; tick++) waterTick(f, state, yaw);
        assertEquals(Pose.SWIMMING, f.player.pose);
        return state;
    }

    private static void fillFloorLayer(JavaTickFixture f, int y, int blockState) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), blockState);
        }
    }

    private static void settleRecentChanges(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** The client's own use empties the floor layer of the pool in the tick before its movement. */
    private static int pickUpFloor(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        int sequence = world.clientPredictionSequence() + 1;
        world.advanceClientPredictionSequence(sequence);
        world.startPredicting();
        fillFloorLayer(f, FLOOR_Y, BlockIds.AIR.defaultState());
        world.stopPredicting(sequence);
        return sequence;
    }

    /** The server's own air for the floor layer, then the acknowledgement of the client's use. */
    private static void confirmFloor(JavaTickFixture f, int sequence) {
        fillFloorLayer(f, FLOOR_Y, BlockIds.AIR.defaultState());
        f.player.compensatedWorld.handlePredictionConfirmation(sequence, f.player.lastTransactionReceived.get());
    }

    // LivingEntity#travelInWater on the floor without the sprint: speed 0.02F and the 0.8F slowDown.
    private static void wadeTick(JavaTickFixture f, Vec3[] state, float yaw) {
        Vec3 delta = state[1].add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw));
        state[0] = state[0].add(delta.x, 0.0, delta.z);
        assertExact(f.tick(state[0], true), "wade tick");
        state[1] = new Vec3(delta.x * 0.8F, 0.0, delta.z * 0.8F);
    }

    // LivingEntity#travelInAir on stone: the sprinting getSpeed() and 0.6F * 0.91F friction.
    private static void groundTick(JavaTickFixture f, Vec3[] state, float yaw) {
        float sprintSpeed = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
        Vec3 delta = state[1].add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, sprintSpeed, yaw));
        state[0] = state[0].add(delta.x, 0.0, delta.z);
        assertExact(f.tick(state[0], true), "ground tick");
        double friction = 0.6F * 0.91F;
        state[1] = new Vec3(delta.x * friction, 0.0, delta.z * friction);
    }

    // LivingEntity#travelInWater on the floor: speed 0.02F and the sprinting 0.9F slowDown.
    private static void waterTick(JavaTickFixture f, Vec3[] state, float yaw) {
        Vec3 delta = state[1].add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw));
        state[0] = state[0].add(delta.x, 0.0, delta.z);
        assertExact(f.tick(state[0], true), "water tick");
        state[1] = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
    }

    /** The feet of a fall out of a riptide spin into deep water, one row a tick, and each tick's pitch. */
    private static final double[][] SPIN_FALL = {
        {79.67935080078132, 15.329416275024414},
        {78.91818303655614, 13.229419708251953},
        {78.09383861157148, 11.429423332214355},
        {77.25103197452343, 9.329426765441895},
        {76.61000521979062, 6.929429054260254}
    };

    /**
     * From 26.1 to 26.3 LivingEntity#checkFallDamage samples the eye again inside the move of a player that was out of
     * water, with the pose it still holds. The spin's low eye is under the surface there, so Entity#updateSwimming swims
     * the player on its first tick in water, and Player#travel pulls it along its look, though the standing eye the
     * spin's end left it stays dry.
     */
    @Test
    void aSpinThatEndsInAFallIntoWaterSwimsOnTheEyeOfItsOwnMove() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_26_1, ClientVersion.V_26_2, ClientVersion.V_26_3}) {
            try (var f = pool(FLOOR_Y + 14, version)) {
                SprintG sprintG = sprintG(f);
                fall(f, SPIN_FALL, true);
                assertTrue(f.player.swimState.swimming(), version + " never swam");
                assertEquals(0, sprintG.violations, version + " flagged the swimmer");
            }
        }
    }

    /** The same fall into a layer whose surface lies under the spin's eye: no sample finds the eye in water. */
    @Test
    void aSpinThatEndsInWaterBelowItsEyeDoesNotSwim() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_26_1, ClientVersion.V_26_2, ClientVersion.V_26_3}) {
            try (var f = pool(FLOOR_Y + 14, version)) {
                // FlowingFluid#getOwnHeight of level 5: 3/9, under the 0.4 high eye at feet y .0938.
                fillFloorLayer(
                        f,
                        FLOOR_Y + 14,
                        DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "5"));
                settleRecentChanges(f);
                SprintG sprintG = sprintG(f);
                double third = SPIN_FALL[2][0] + (SPIN_FALL[2][0] - SPIN_FALL[1][0] - 0.08) * 0.98F;
                double fourth = third + (third - SPIN_FALL[2][0]) * 0.8F;
                fall(
                        f,
                        new double[][] {SPIN_FALL[0], SPIN_FALL[1], SPIN_FALL[2], {third, 9.3F}, {fourth, 6.9F}},
                        false);
                assertFalse(f.player.swimState.swimming(), version + " swam on a dry eye");
                assertTrue(sprintG.violations > 0, version + " let a sprint in water by");
            }
        }
    }

    /** Falls along {@code rows} holding forward and sprint; the server ends the spin before the tick into the water. */
    private static void fall(JavaTickFixture f, double[][] rows, boolean swims) throws Exception {
        float yaw = 0.0F;
        f.player.xRot = yaw;
        f.player.pose = Pose.SPIN_ATTACK;
        f.player.isRiptidePose = true;
        Vec3 position = new Vec3(0.5, rows[0][0], -4.0);
        f.place(position, new Vec3(0, rows[1][0] - rows[0][0], 0));
        command(f, PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD_SPRINT);
        double velocity = 0.0;
        for (int row = 1; row < rows.length; row++) {
            boolean inWater = row > 2;
            if (row == 2) f.player.isRiptidePose = false;
            f.player.yRot = (float) rows[row][1];
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, inWater ? 0.02F : 0.025999999F, yaw);
            double moved = velocity + input.z;
            position = new Vec3(position.x, rows[row][0], position.z + moved);
            assertExact(f.tick(position, false), "row " + row);
            assertEquals(swims && inWater, f.player.swimState.swimming(), "row " + row);
            velocity = moved * (inWater ? 0.9F : 0.91F);
        }
    }

    /** One block of water never covers a standing eye, so Entity#updateSwimming cannot swim the wader. */
    @Test
    void sprintingThroughShallowWaterIsSprintG() throws Exception {
        try (var f = pool(FLOOR_Y)) {
            SprintG sprintG = sprintG(f);
            float yaw = 0.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 4; tick++) {
                Vec3 delta = velocity.add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, yaw));
                position = position.add(delta.x, 0.0, delta.z);
                f.tick(position, true);
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertTrue(sprintG.violations > 0, "a sprinting wader is not SprintG");
        }
    }

    @Test
    void sprintingBackwardInWaterBeforeTheSwimIsSetBack() throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            f.player.xRot = 30.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            assertExact(f.tick(position, true), "standing");
            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(BACK_SPRINT);
            Vec3 delta = ClientMoveInput.of(f, BACK_SPRINT, 1.0F, 0.02F, 30.0F);
            PredictionResult result = f.tick(position.add(delta.x, 0.0, delta.z), true);
            assertEquals(Pose.STANDING, f.player.pose);
            assertTrue(result.hasFlag(OmniSprint.class), describe(result));
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), describe(result));
        }
    }

    @Test
    void swimmingBackwardOnTheFloorIsExact() throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            float yaw = 30.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(position, Vec3.ZERO);
            assertExact(f.tick(position, true), "standing");
            command(f, PlayerCommandAction.START_SPRINTING);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 1; tick < 9; tick++) {
                ServerboundPlayerInput keys = tick < 3 ? FORWARD_SPRINT : tick < 6 ? BACK_SPRINT : BACK_LEFT_SPRINT;
                f.input(keys);
                Vec3 delta = velocity.add(ClientMoveInput.of(f, keys, 1.0F, 0.02F, yaw));
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, true);
                assertExact(result, "sprint tick " + tick);
                assertFalse(result.hasFlag(OmniSprint.class), "sprint tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertEquals(Pose.SWIMMING, f.player.pose);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    @Test
    void swimmingBackwardOffTheFloorIsSetBack() throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            float yaw = 30.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.2, 0.5);
            f.place(position, Vec3.ZERO);
            f.input(FORWARD);
            Vec3 delta = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
            position = position.add(delta);
            assertExact(f.tick(position, false), "first tick");
            Vec3 velocity = new Vec3(delta.x * 0.8F, -0.005, delta.z * 0.8F);

            command(f, PlayerCommandAction.START_SPRINTING);
            for (int tick = 1; tick < 4; tick++) {
                ServerboundPlayerInput keys = tick < 3 ? FORWARD_SPRINT : BACK_SPRINT;
                f.input(keys);
                double y = swimPitch(f, velocity.y, 0.0, position, tick > 1);
                Vec3 input = ClientMoveInput.of(f, keys, 1.0F, 0.02F, yaw);
                double moved = onFloor(position, y);
                delta = new Vec3(velocity.x + input.x, moved, velocity.z + input.z);
                position = position.add(delta);
                PredictionResult result = f.tick(position, moved != y);
                if (tick < 3) {
                    assertExact(result, "sprint tick " + tick);
                    velocity = new Vec3(delta.x * 0.9F, (moved != y ? 0.0 : y) * 0.8F, delta.z * 0.9F);
                    continue;
                }
                assertEquals(Pose.SWIMMING, f.player.pose);
                assertTrue(result.hasFlag(OmniSprint.class), describe(result));
                assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), describe(result));
            }
        }
    }

    @Test
    void swimmingBackwardOffTheFloorHoldingShiftIsExact() throws Exception {
        try (var f = pool(FLOOR_Y + 2)) {
            float yaw = 30.0F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.2, 0.5);
            f.place(position, Vec3.ZERO);
            f.input(FORWARD);
            Vec3 delta = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
            position = position.add(delta);
            assertExact(f.tick(position, false), "first tick");
            Vec3 velocity = new Vec3(delta.x * 0.8F, -0.005, delta.z * 0.8F);

            command(f, PlayerCommandAction.START_SPRINTING);
            for (int tick = 1; tick < 6; tick++) {
                ServerboundPlayerInput keys = tick < 3 ? FORWARD_SPRINT : SHIFT_BACK_SPRINT;
                f.input(keys);
                double y = velocity.y;
                if (Math.abs(y) < 0.003) y = 0.0;
                if (keys.shift()) y -= 0.04F;
                y = swimPitch(f, y, 0.0, position, tick > 1);
                Vec3 input = ClientMoveInput.of(f, keys, 1.0F, 0.02F, yaw);
                double moved = onFloor(position, y);
                delta = new Vec3(velocity.x + input.x, moved, velocity.z + input.z);
                position = position.add(delta);
                PredictionResult result = f.tick(position, moved != y);
                assertExact(result, "sprint tick " + tick);
                assertFalse(result.hasFlag(OmniSprint.class), "sprint tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, (moved != y ? 0.0 : y) * 0.8F, delta.z * 0.9F);
            }
            assertEquals(Pose.SWIMMING, f.player.pose);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    private static void assertExact(PredictionResult result, String where) {
        assertTrue(result.getOffset() < 1.0E-5, where + ": " + describe(result));
    }

    private static JavaTickFixture pool(int surfaceY) throws Exception {
        return pool(surfaceY, ClientVersion.V_26_3);
    }

    private static JavaTickFixture pool(int surfaceY, ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y; y <= surfaceY; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    private static void water(JavaTickFixture f, boolean water) {
        int state = water ? BlockIds.WATER.defaultState() : BlockIds.AIR.defaultState();
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), state);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static SprintG sprintG(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        SprintG sprintG = f.player.checkManager.getCheck(SprintG.class);
        sprintG.violations = 0;
        return sprintG;
    }

    private static void command(JavaTickFixture f, PlayerCommandAction action) {
        var command = new ServerboundPlayerCommand(f.player.entityID, action, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, command), f.player, command);
    }

    /** Self entity data carrying the shared flags, applied by its trailing proof between client ticks. */
    private static void sharedFlags(JavaTickFixture f, byte flags) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.ENTITY_SHARED_FLAGS, flags, ByteBuffer.allocate(0))));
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
