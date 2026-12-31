package ac.cult.cultac.network;

import static ac.cult.cultac.network.ItemUseTestSupport.fixture;
import static ac.cult.cultac.network.ItemUseTestSupport.setOffhand;
import static ac.cult.cultac.network.ItemUseTestSupport.useOffhand;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseAnalyzer;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.FluidPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.InsideBlock;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client raising an offhand shield on the floor of flowing water, Depth Strider boots on, its velocity zero.
 * LivingEntity#travelInWater moves it by getSpeed() 0.12 times its input, which LocalPlayer#modifyInput scaled by the
 * shield's 0.2, plus the current Entity#updateFluidHeightAndDoFluidPushing added, at most 0.014 in any direction.
 */
class ItemUseFluidCurrentTest {
    private static final float YAW = -174.09576F;
    private static final double SPEED = 0.12;
    private static final Vec3 FEET = new Vec3(0.5, 64.0, 0.5);
    /**
     * The current in {@link #flowingWest}: FlowingFluid#getFlow of the level 1 cell is the normalized (-1, 0, 0), the
     * fluid stands above 0.4 of the box, and the player's mean of one cell scales by 0.014.
     */
    private static final Vec3 WEST_CURRENT = new Vec3(-0.014, 0.0, 0.0);
    /** A carry {@link #WEST_CURRENT} leaves at (-0.002, 0, 0.001), under LivingEntity#aiStep's movement threshold. */
    private static final Vec3 CARRY = new Vec3(0.012, 0.0, 0.001);

    /**
     * Inside a suffocating block with its south neighbour free: Entity#baseTick adds the resolved current on x before
     * LocalPlayer#moveTowardsClosestSpace sets z to 0.1, so x keeps all of it beside the slowed input.
     */
    @Test
    void aShieldMoveKeepingTheCurrentBesideABlockPushIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(pushedSouth(player, slowed(0.0).scale(-1.0)));
            assertTrue(pushedSouth(player, slowed(0.012).scale(-1.0)));
        }
    }

    /** {@code input} after the current on x and a block push that sets z to 0.1. */
    private static boolean pushedSouth(CultPlayer player, Vec3 input) {
        Vec3 target = new Vec3(WEST_CURRENT.x + input.x, 0.0, 0.1 + input.z);
        return flags(player, target, FEET, DesyncStatus.TRUE, SPEED, result -> {
            var world = result.getSimulationContext().getWorldData();
            when(world.isMightBeInBlock()).thenReturn(true);
            when(world.getClosestSpaceEscapes()).thenReturn(WorldData.ESCAPE_SOUTH);
            var current = (PredVector) result.getAcceptedClosestToTarget();
            result.setProfilePredictionVector(new InsideBlock()
                    .handleUncertainty(player, null, result, result.getSimulationContext(), null, current, target));
        });
    }

    /** Input past the shield's square after the zeroed carry still flags. */
    @Test
    void aPartialNoSlowAfterTheCurrentIsZeroedIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertTrue(fromThresholdedCarry(player, forward(0.02 * 0.98F * 0.2F + 0.012)));
        }
    }

    private static boolean fromThresholdedCarry(CultPlayer player, Vec3 target) {
        return fromZeroedCarry(player, CARRY, target);
    }

    private static boolean fromZeroedCarry(CultPlayer player, Vec3 carried, Vec3 target) {
        return fromZeroedCarry(player, ClientVersion.V_1_21_11, carried, target);
    }

    /**
     * One tick of a {@code version} client at getSpeed() 0.02 from {@code carried}, zeroed by aiStep's movement
     * threshold; Entity#updateFluidHeightAndDoFluidPushing adds one mean current before 26.4.
     */
    private static boolean fromZeroedCarry(CultPlayer player, ClientVersion version, Vec3 carried, Vec3 target) {
        ClientVersionFixtures.setClientVersion(player, version);
        var start = new PredVector(carried).withXYZ(0.0, 0.0, 0.0, "Inertia threshold");
        return flags(player, target, FEET, DesyncStatus.TRUE, 0.02, start, version, result -> {});
    }

    /** The forward key's LivingEntity#moveRelative at {@code speed}. */

    @Test
    void aPartialNoSlowShortOfTheWallItsCarryReachesIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertTrue(shortOfSouthWall(player, 0.002));
        }
    }

    /** One tick whose accepted movement ends at the wall; the input is {@code past} longer than the slowed diagonal. */
    private static boolean shortOfSouthWall(CultPlayer player, double past) {
        Vec3 carry = new Vec3(0.0, 0.0, 0.05);
        double axis = SPEED * (0.98F * 0.2F) + past;
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        Vec3 target = carry.add(WEST_CURRENT).add(axis * g - axis * f, 0.0, axis * f + axis * g);
        return flags(
                player,
                target,
                FEET,
                DesyncStatus.TRUE,
                SPEED,
                new PredVector(carry),
                ClientVersion.V_1_21_11,
                result -> {
                    var whole = (PredVector) result.getAcceptedClosestToTarget();
                    assertTrue(whole.z > 0.04 && target.z < 0.04);
                    PredVector clipped = whole.withXYZ(whole.x, whole.y, 0.04, "collide z");
                    var valid = mock(ValidMovements.class);
                    when(valid.getClosestTrace())
                            .thenReturn(new MovementTrace(clipped, Vec3.ZERO, Vec3.ZERO, whole, whole));
                    result.setValidMovements(valid);
                    result.setProfilePredictionVector(clipped);
                });
    }

    private static Vec3 forward(double speed) {
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        return new Vec3(-speed * f, 0.0, speed * g);
    }

    /** The forward and right keys at the shield's scale, moved {@code past} further along the forward direction. */
    private static Vec3 slowed(double past) {
        double axis = SPEED * (0.98F * 0.2F);
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        return new Vec3(-axis * g - axis * f - past * f, 0.0, axis * g - axis * f + past * g);
    }

    /** Water at the feet at level 1 between a source to the east and level 2 to the west, the client's for 3 ticks. */
    private static void flowingWest(CultPlayer player) {
        BlockRegistry registry = DataTables.defaults().registry();
        int water = registry.block("minecraft:water").defaultState();
        for (int chunkX = -1; chunkX <= 0; chunkX++) {
            for (int chunkZ = -1; chunkZ <= 0; chunkZ++) {
                player.compensatedWorld.ensureValidationChunkLoaded(chunkX, chunkZ);
            }
        }
        player.compensatedWorld.updateBlock(1, 64, 0, water);
        player.compensatedWorld.updateBlock(0, 64, 0, registry.with(water, "level", "1"));
        player.compensatedWorld.updateBlock(-1, 64, 0, registry.with(water, "level", "2"));
        for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static CultPlayer blocking(RecordReceiveFixture fixture) {
        var player = fixture.player;
        player.gamemode = GameMode.SURVIVAL;
        player.canInstabuild = false;
        player.isInvulnerable = false;
        player.entityID = 7;
        setOffhand(player, OfflineCultTestBootstrap.item("minecraft:shield"));
        useOffhand(player, 1);
        assertTrue(player.isClientUsingItem());
        return player;
    }

    private static boolean flags(CultPlayer player, Vec3 target) {
        return flags(player, target, null);
    }

    private static boolean flags(CultPlayer player, Vec3 target, Vec3 start) {
        return flags(player, target, start, DesyncStatus.TRUE);
    }

    /** One tick in flowing water from {@code start} after a tick of {@code lastFlowing}: whether NoSlow flags it. */
    private static boolean flags(CultPlayer player, Vec3 target, Vec3 start, DesyncStatus lastFlowing) {
        return flags(player, target, start, lastFlowing, SPEED, result -> {});
    }

    private static boolean flags(
            CultPlayer player,
            Vec3 target,
            Vec3 start,
            DesyncStatus lastFlowing,
            double speed,
            Consumer<PredictionResult> trace) {
        return flags(
                player, target, start, lastFlowing, speed, new PredVector(Vec3.ZERO), ClientVersion.V_1_21_11, trace);
    }

    private static boolean flags(
            CultPlayer player,
            Vec3 target,
            Vec3 start,
            DesyncStatus lastFlowing,
            double speed,
            PredVector velocity,
            ClientVersion version,
            Consumer<PredictionResult> trace) {
        var check = player.checkManager.getListener(NoSlow.class);
        double before = check.violations;
        player.packetStateData.acceptedClientTick++;
        var snapshot = ItemUseInventory.prepare(player);
        var world = mock(WorldData.class);
        when(world.getInFlowingLiquid()).thenReturn(DesyncStatus.TRUE);
        var context = mock(SimulationContext.class);
        when(context.getItemUse()).thenReturn(snapshot);
        when(context.getVersion()).thenReturn(version);
        when(context.getXRot()).thenReturn(YAW);
        when(context.getWorldData()).thenReturn(world);
        when(context.getMaxSprintInputSpeed(any(), any())).thenReturn(speed);
        when(context.getStart()).thenReturn(start);
        when(context.getPose()).thenReturn(Pose.STANDING);
        when(context.getScale()).thenReturn(1.0F);
        var lastWorld = mock(WorldData.class);
        when(lastWorld.getInFlowingLiquid()).thenReturn(lastFlowing);
        var lastContext = mock(SimulationContext.class);
        when(lastContext.getWorldData()).thenReturn(lastWorld);
        var last = mock(PredictionResult.class);
        when(last.getSimulationContext()).thenReturn(lastContext);
        var realities = new ArrayList<PredictionResult>();
        var result = new PredictionResult(player, velocity, context, target, null, realities, realities);
        result.setProfilePredictionVector(
                new FluidPush().handleUncertainty(player, null, result, context, last, velocity, target));
        trace.accept(result);
        realities.add(result);
        new ItemUseAnalyzer().handleResult(player, result, null);
        check.onPredictionComplete(new PredictionComplete(result));
        return check.violations > before;
    }
}
