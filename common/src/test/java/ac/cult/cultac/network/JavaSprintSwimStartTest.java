package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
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
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput BACK_SPRINT =
            new ServerboundPlayerInput(false, true, false, false, false, false, true);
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

    /**
     * The water of the swimming box may be gone for a tick, which ends the swim, and comes back. The client stands up:
     * LocalPlayer#aiStep stops its sprint in that water, and only a wet standing eye lets it sprint again. On these
     * slabs the swimming eye is above the water around the feet, and the standing eye in the layer over the air.
     */
    @Test
    void aSprintAfterASwimThatMayHaveEndedNeedsAWetStandingEye() throws Exception {
        int dry = DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
        int wet = BlockProps.WATERLOGGED.with(dry, true);
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            for (boolean deep : new boolean[] {true, false}) {
                try (var f = pool(FLOOR_Y + 2, version)) {
                    SprintG sprintG = sprintG(f);
                    float yaw = 0.0F;
                    fillFloorLayer(f, FLOOR_Y, wet);
                    settle(f);
                    Vec3[] state = startSwim(f, yaw, FLOOR_Y + 0.5);

                    fillFloorLayer(f, FLOOR_Y + 1, BlockIds.AIR.defaultState());
                    if (!deep) fillFloorLayer(f, FLOOR_Y + 2, BlockIds.AIR.defaultState());
                    settle(f);
                    fillFloorLayer(f, FLOOR_Y, dry);
                    waterTick(f, state, yaw);
                    assertTrue(f.player.swimState.mayHaveEnded());

                    fillFloorLayer(f, FLOOR_Y, wet);
                    settle(f);
                    command(f, PlayerCommandAction.STOP_SPRINTING);
                    wadeTick(f, state, yaw);
                    command(f, PlayerCommandAction.START_SPRINTING);
                    for (int tick = 0; tick < 3; tick++) waterTick(f, state, yaw);
                    assertEquals(deep, sprintG.violations == 0, version + " deep " + deep);
                }
            }
        }
    }

    /**
     * LocalPlayer#aiStep ends the sprint of a client that left the swim in shallow water, so a sprint that goes on
     * proves the swim, also where the swimming eye stays in water.
     */
    @Test
    void aSprintKeptInShallowWaterClosesTheSwimThatMayHaveEnded() throws Exception {
        for (ClientVersion version :
                new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3, ClientVersion.V_26_4}) {
            for (int openTicks = 1; openTicks <= 3; openTicks++) {
                try (var f = pool(FLOOR_Y + 2, version)) {
                    float yaw = 0.0F;
                    Vec3[] state = startSwim(f, yaw);
                    for (int y = 1; y <= 2; y++) fillFloorLayer(f, FLOOR_Y + y, BlockIds.AIR.defaultState());
                    settle(f);
                    for (int tick = 0; tick < openTicks; tick++) {
                        fillFloorLayer(f, FLOOR_Y, BlockIds.AIR.defaultState());
                        fillFloorLayer(f, FLOOR_Y, BlockIds.WATER.defaultState());
                        waterTick(f, state, yaw);
                        assertTrue(f.player.swimState.mayHaveEnded(), version + " tick " + tick);
                    }
                    settle(f);
                    for (int tick = 0; tick < 3; tick++) waterTick(f, state, yaw);
                    assertTrue(f.player.swimState.swimming(), version.toString());
                    assertFalse(f.player.swimState.mayHaveEnded(), version + " after " + openTicks);
                }
            }
        }
    }

    /** A sprinter on the pool floor under three ticks of forward swimming, in the swimming pose. */
    private static Vec3[] startSwim(JavaTickFixture f, float yaw) {
        return startSwim(f, yaw, FLOOR_Y);
    }

    private static Vec3[] startSwim(JavaTickFixture f, float yaw, double y) {
        f.player.xRot = yaw;
        f.player.yRot = 0.0F;
        Vec3[] state = {new Vec3(0.5, y, -7.0), Vec3.ZERO};
        f.place(state[0], Vec3.ZERO);
        assertExact(f.tick(state[0], true), "standing");
        command(f, PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD_SPRINT);
        for (int tick = 1; tick < 4; tick++) waterTick(f, state, yaw);
        assertEquals(Pose.SWIMMING, f.player.pose);
        return state;
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void fillFloorLayer(JavaTickFixture f, int y, int blockState) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), blockState);
        }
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
    static void sharedFlags(JavaTickFixture f, byte flags) {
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
