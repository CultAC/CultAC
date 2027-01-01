package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client falls to the floor of shallow flowing lava, whose flow stops before the client walks on. LivingEntity#checkFallDamage
 * runs inside the move of a client out of water: from 26.1 its updateFluidInteraction pushes by the lava the move
 * reached, scaled by its depth below 0.4, and the 1.21.11 updateInWaterStateAndDoWaterCurrentPushing by water only.
 */
class JavaLavaEntryCurrentTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    private static final Vec3 ABOVE = new Vec3(0.5D, FLOOR_Y + 0.4D, 0.5D);

    private static final Vec3 FALL = new Vec3(0.05D, -0.5D, 0.0D);

    private static final double AIR_FRICTION = 0.91F;

    private static final double LAVA_FLOW = 0.0023333333333333335D;

    /** Level 5 lava is 3/9 of a block deep. */
    private static final double PUSH = LAVA_FLOW * (double) (3.0F / 9.0F);

    private static final double MINIMUM_PUSH = 0.0045000000000000005D;

    private static final double DRIFT = 0.0028D;

    private static final float DOWNSTREAM = -90.0F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3", "V_26_4"})
    void slowFallingOffAShallowLavaLedge(ClientVersion version) throws Exception {
        // The floor stops Y before X clears the ledge. Fluid falling clamps zero to -0.003
        // before travelInLava subtracts a quarter of the slow falling gravity.
        double fall = -0.003D - 0.01D / 4;
        PredictionResult result = leaveLava(version, fall);
        assertTrue(exact(result), describe(result));
        assertEquals(fall, result.getInitialStartingVel().y, 1.0E-9D);
        assertRejected(leaveLava(version, fall - 0.01D), "VerticalOffset");
    }

    private static PredictionResult leaveLava(ClientVersion version, double fall) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.SLOW_FALLING, 0);
            set(f, 0, DataTables.defaults().registry().with(BlockIds.LAVA.defaultState(), "level", "6"));
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y - 1, 0), BlockIds.AIR.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(1.28D, FLOOR_Y, 0.5D);
            f.place(start, new Vec3(0.04D, -0.01D, 0.0D));
            f.input(NONE);
            Vec3 edge = start.add(0.04D, 0.0D, 0.0D);
            PredictionResult step = f.tick(edge, true);
            assertTrue(exact(step), describe(step));
            return f.tick(edge.add(0.02D, fall, 0.0D), false);
        }
    }

    enum Client {
        V_26_1(ClientVersion.V_26_1),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPushOfDeeperLavaFlags(Client client) throws Exception {
        assertFlags(afterLanding(client.version, LAVA_FLOW));
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondMinimumPushFromRestFlags(Client client) throws Exception {
        assertRejected(afterDrifting(client.version, MINIMUM_PUSH, DOWNSTREAM), "Speed");
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theWallHidesCarriedVelocityFromTheReportedMove(Client client) throws Exception {
        assertWeakPushAtWall(client.version, 0.02D, NONE);
    }

    private static void assertWeakPushAtWall(ClientVersion version, double startZ, ServerboundPlayerInput keys)
            throws Exception {
        // Z exceeds 0.003 before restitution. After restitution and drag the remaining X is below aiStep's
        // horizontal cutoff. Raising the second push would keep it above.
        PredictionResult result = afterDiagonalDrift(version, LAVA_FLOW, startZ, keys, 0.0D, 0.0D);
        assertTrue(exact(result), describe(result));
        double raised = (DRIFT + MINIMUM_PUSH) * 0.5D;
        assertRejected(afterDiagonalDrift(version, LAVA_FLOW, startZ, keys, raised, 0.0D), "Speed");
    }

    /** Identical reported X and Z, with or without a wall hiding a larger attempted Z. */
    private static PredictionResult afterDiagonalDrift(
            ClientVersion version, double firstPush, double startZ, ServerboundPlayerInput keys, double x, double z)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            float yaw = 45.0F;
            Vec3 input = ClientMoveInput.of(f, keys, 1.0F, 0.02F, yaw);
            boolean wall = startZ + input.z > DRIFT;
            if (wall) f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), BlockIds.STONE.defaultState());
            flowingLava(f);
            Vec3 start = new Vec3(0.5D, FLOOR_Y, 1.0D - 0.3F - DRIFT);
            f.place(start, new Vec3(DRIFT - firstPush - input.x, -0.02D, startZ));
            f.input(keys);
            Vec3 to = start.add(DRIFT, 0.0D, DRIFT);
            var packet = new ServerboundMovePlayer(to.x, to.y, to.z, yaw, 0.0F, true, wall, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
            f.tickEnd();
            PredictionResult drift = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(exact(drift), describe(drift));
            set(f, 1, BlockIds.STONE.defaultState());
            f.player.xRot = DOWNSTREAM;
            if (keys != FORWARD) f.input(FORWARD);
            return f.tick(to.add(x, 0.0D, z).add(ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, DOWNSTREAM)), true);
        }
    }

    @Disabled("Undecided: a sneaking player between two narrow supports in lava")
    @ParameterizedTest
    @EnumSource(Client.class)
    void backingOffAcrossAGapKeepsTheVelocityForTheSecondPush(Client client) throws Exception {
        PredictionResult normal = afterBackoff(client.version, 0.0D);
        assertTrue(exact(normal), describe(normal));
        assertRejected(afterBackoff(client.version, (0.0026D + MINIMUM_PUSH) * 0.5D), "NoSneakSlow");
    }

    private static PredictionResult afterBackoff(ClientVersion version, double extra) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            for (int z = 0; z <= 1; z++) {
                int support = registry.block(z == 0 ? "minecraft:end_rod" : "minecraft:skeleton_skull")
                        .defaultState();
                f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, z), support);
                for (int x = 0; x <= 1; x++) {
                    int lava = registry.with(BlockIds.LAVA.defaultState(), "level", x == 0 ? "2" : "3");
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), lava);
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            // The rod ends at 10/16. A 0.0032 step would put both feet in the gap before the skull.
            Vec3 start = new Vec3(0.5D, FLOOR_Y, 10.0D / 16.0D + 0.3F - 0.002D);
            f.place(start, new Vec3(0.0026D - LAVA_FLOW, -0.02D, 0.0032D));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            f.player.xRot = DOWNSTREAM;
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            Vec3 to = start.add(0.0026D, 0.0D, 0.0D);
            PredictionResult drift = f.tick(to, true);
            assertTrue(exact(drift), describe(drift));
            // Only the displacement lost its Z. The weak second push leaves a horizontal speed below
            // 0.003 after drag, so aiStep zeros it once the current stops.
            for (int z = 0; z <= 1; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, z), BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.input(FORWARD);
            return f.tick(to.add(extra, 0.0D, 0.0D).add(ClientMoveInput.of(f, FORWARD, 0.3F, 0.02F, DOWNSTREAM)), true);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void openingShulkerClipsTheStepButNotTheVelocityUsedForTheCurrent(Client client) throws Exception {
        // The same reported movement can have two different currents before restitution.
        assertShulkerDrift(client.version, 0.02D, LAVA_FLOW);
        assertShulkerDrift(client.version, 0.0029D, MINIMUM_PUSH);
    }

    private static void assertShulkerDrift(ClientVersion version, double normal, double push) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            // A floor shulker opens upwards, keeping its north face at Z=1.
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.SHULKER, new Vec3(0.5D, FLOOR_Y, 1.5D), 0, 0, 0);
            flowingLava(f);
            Vec3 start = new Vec3(0.5D, FLOOR_Y, 1.0D - 0.3F - 0.002D);
            f.place(start, new Vec3(DRIFT - push, -0.02D, normal));
            int proof = f.player.lastTransactionSent.get() + 1;
            f.player.compensatedEntities.updateEntityMetadata(
                    100,
                    List.of(new EntityMetadata.Entry(
                            WatchableIndexUtil.SHULKER_PEEK, (byte) 100, ByteBuffer.allocate(0))),
                    proof);
            assertEquals(proof, f.player.sendTrailingTransaction());
            f.pongThrough(proof);
            f.input(NONE);
            Vec3 to = start.add(DRIFT, 0, 0.002D);
            var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, true, true, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
            f.tickEnd();
            var processor = f.player.checkManager.getSimulationProcessor();
            var drift = processor.getLastPrediction();
            assertTrue(exact(drift), describe(drift));

            // checkFallDamage reads the full normal speed. Then the collision clears Z and lava halves X.
            double expected = (DRIFT + push) * 0.5D;
            var carried = processor.getValidPlayerStartingVels();
            assertTrue(
                    carried.stream().anyMatch(v -> v.z == 0.0D && Math.abs(v.x - expected) < 1.0E-9D),
                    carried.toString());
            assertTrue(carried.stream().noneMatch(v -> v.x > expected + 1.0E-9D), carried.toString());
        }
    }

    private static void flowingLava(JavaTickFixture f) {
        var registry = DataTables.defaults().registry();
        set(f, 0, registry.with(BlockIds.LAVA.defaultState(), "level", "2"));
        set(f, 1, registry.with(BlockIds.LAVA.defaultState(), "level", "3"));
    }

    private static PredictionResult afterDrifting(ClientVersion version, double secondPush, float yaw) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            // Deep enough for full flow so the carry survives LivingEntity#aiStep's 0.003 cut.
            flowingLava(f);
            Vec3 start = new Vec3(0.5D, FLOOR_Y, 0.5D);
            f.place(start, new Vec3(0.0D, -0.02D, 0.0D));
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            f.input(NONE);
            // Entity#baseTick pushes from rest. By checkFallDamage the player is already moving.
            Vec3 drifted = start.add(MINIMUM_PUSH, 0.0D, 0.0D);
            PredictionResult drift = f.tick(drifted, true);
            assertTrue(exact(drift), describe(drift));
            set(f, 1, BlockIds.STONE.defaultState());
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, yaw);
            return f.tick(drifted.add((MINIMUM_PUSH + secondPush) * 0.5D, 0.0D, 0.0D).add(input), true);
        }
    }

    @Test
    void anOldClientTakesNoLavaPushFromItsLanding() throws Exception {
        PredictionResult result = afterLanding(ClientVersion.V_1_21_11, 0.0D);
        assertTrue(exact(result), describe(result));
        assertFlags(afterLanding(ClientVersion.V_1_21_11, PUSH));
    }

    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    /** The tick after a landing whose deltaMovement took {@code push} along the flow. */
    private static PredictionResult afterLanding(ClientVersion version, double push) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var registry = DataTables.defaults().registry();
            set(f, 0, registry.with(BlockIds.LAVA.defaultState(), "level", "5"));
            set(f, 1, registry.with(BlockIds.LAVA.defaultState(), "level", "6"));
            f.place(ABOVE, FALL);
            f.player.onGround = false;
            f.player.lastOnGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
            f.player.xRot = DOWNSTREAM;
            f.player.yRot = 0.0F;
            f.input(NONE);
            Vec3 landed = new Vec3(ABOVE.x + FALL.x, FLOOR_Y, ABOVE.z);
            PredictionResult landing = f.tick(landed, true);
            assertTrue(exact(landing), describe(landing));
            set(f, 1, registry.block("minecraft:cobblestone").defaultState());
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, DOWNSTREAM);
            return f.tick(landed.add((FALL.x + push) * AIR_FRICTION + input.x, 0.0D, input.z), true);
        }
    }

    private static void set(JavaTickFixture f, int x, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, 0), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void bothPushesReachTheMinimumWhenEachComponentStaysSmall(Client client) throws Exception {
        // Both before and after the first push the horizontal length exceeds 0.003, but each axis is under it.
        double x = (DRIFT + MINIMUM_PUSH) * 0.5D;
        for (double attemptedZ : new double[] {DRIFT, 0.0029D}) {
            double z = attemptedZ == DRIFT ? DRIFT * 0.5D : 0.0D;
            PredictionResult result = afterDiagonalDrift(client.version, MINIMUM_PUSH, attemptedZ, NONE, x, z);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theWallHidesInputEvenFromZeroZVelocity(Client client) throws Exception {
        // At 45 degrees both keys press into the wall, with opposite X inputs. For the Speed assertion
        // start against the current so carrying the starting X alone cannot explain extra downstream speed.
        assertWeakPushAtWall(client.version, 0.0D, LEFT);
        PredictionResult result = afterDiagonalDrift(client.version, LAVA_FLOW, 0.0D, FORWARD, 0.0D, 0.0D);
        assertTrue(exact(result), describe(result));
    }

    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);
}
