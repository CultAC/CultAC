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
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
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

    /** Its move this tick beside an unknown world: the shield's input with a current of unknown direction. */
    @Test
    void aShieldMoveAcrossACurrentIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            assertFalse(flags(player, new Vec3(0.025814975933371898, 0.0, -0.034975408324953605)));
        }
    }

    /** The same current beside the full input, as a client that ignores the shield's slowdown moves. */
    @Test
    void anUnslowedMoveAcrossACurrentIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            // LivingEntity#moveRelative of the forward and right keys, scaled 0.98 and normalized, times getSpeed().
            double axis = SPEED / Math.sqrt(2);
            double f = Math.sin(YAW * 0.017453292F);
            double g = Math.cos(YAW * 0.017453292F);
            double inputX = -axis * g - axis * f;
            double inputZ = axis * g - axis * f;
            assertTrue(flags(player, new Vec3(inputX + 0.014, 0.0, inputZ)));
        }
    }

    /** The shield's input carried by the current the blocks around it resolve. */
    @Test
    void aShieldMoveWithTheResolvedCurrentIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(flags(player, slowed(0.0).add(WEST_CURRENT), FEET));
        }
    }

    /** Input past the shield's square by less than the current's reach, carried by the resolved current. */
    @Test
    void aPartialNoSlowPastTheResolvedCurrentIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertTrue(flags(player, slowed(0.012).add(WEST_CURRENT), FEET));
        }
    }

    /** The tick it steps in from dry ground: vanilla pushes the same mean flow, with no push carried from last tick. */
    @Test
    void aPartialNoSlowPastTheResolvedCurrentOnEntryIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(flags(player, slowed(0.0).add(WEST_CURRENT), FEET, DesyncStatus.FALSE));
            assertTrue(flags(player, slowed(0.012).add(WEST_CURRENT), FEET, DesyncStatus.FALSE));
        }
    }

    /** Entry where last tick's flowing status is unknown: last tick's push may be in the carried velocity. */
    @Test
    void aPartialNoSlowPastLastTicksPushOnAnUnknownEntryIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(flags(player, slowed(0.012).add(WEST_CURRENT), FEET, DesyncStatus.UNKNOWN));
            assertTrue(flags(player, slowed(0.02).add(WEST_CURRENT), FEET, DesyncStatus.UNKNOWN));
        }
    }

    /** Player#isPushedByFluid is false in flight, so flowing water adds nothing to the slowed input. */
    @Test
    void aPartialNoSlowInFlightInFlowingWaterIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            player.canFly = true;
            player.isFlying = true;
            assertFalse(flags(player, slowed(0.0), FEET));
            assertTrue(flags(player, slowed(0.012), FEET));
        }
    }

    /**
     * Without Depth Strider (getSpeed() 0.02 in water) against a wall west of the box: Entity#collide clips the westward
     * current with the delta movement, so a slowed move along the wall carries none of it, and input past the square
     * still flags.
     */
    @Test
    void theCurrentIntoAFlushWallIsClippedAndAPartialNoSlowAlongItIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            player.compensatedWorld.updateBlock(
                    -1, 65, 0, DataTables.defaults().registry().block("minecraft:stone").defaultState());
            for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            // LivingEntity#moveRelative of the forward key at the shield's scale is 0.02 * 0.98 * 0.2.
            double slowed = 0.02 * 0.98F * 0.2F;
            double cos = Math.cos(YAW * 0.017453292F);
            assertFalse(againstWestWall(player, new Vec3(0.0, 0.0, 0.9 * slowed * cos)));
            assertTrue(againstWestWall(player, new Vec3(0.0, 0.0, (slowed + 0.012) * cos)));
        }
    }

    /** The same against the world border's west plane at x = 0, which Entity#collide gathers as a wall. */
    @Test
    void theCurrentIntoTheWorldBorderIsClippedAndAPartialNoSlowAlongItIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            player.lastX = 0.3;
            player.lastZ = 0.5;
            var packet = new ClientboundInitializeBorder(5.0, 0.0, 10.0, 10.0, 0L, 29_999_984);
            player.checkManager
                    .getWorldBorder()
                    .onInitializeBorder(
                            new PacketSendEvent<>(
                                    fixture.user,
                                    ConnectionPhase.PLAY,
                                    ClientboundPackets.INITIALIZE_BORDER,
                                    packet,
                                    false),
                            player,
                            packet);
            pongThrough(player);
            player.sendTransaction();
            pongThrough(player);
            double slowed = 0.02 * 0.98F * 0.2F;
            double cos = Math.cos(YAW * 0.017453292F);
            assertFalse(againstWestWall(player, new Vec3(0.0, 0.0, 0.9 * slowed * cos)));
            assertTrue(againstWestWall(player, new Vec3(0.0, 0.0, (slowed + 0.012) * cos)));
        }
    }

    /**
     * Without Depth Strider, carrying (0.012, 0, 0.001) into the westward current: Entity#baseTick pushes it to
     * (-0.002, 0, 0.001), under LivingEntity#aiStep's 9.0E-6 squared horizontal threshold, so aiStep zeroes the
     * current with the carried velocity and travel moves by the shield's input alone.
     */
    @Test
    void theCurrentZeroedByTheMovementThresholdLeavesTheShieldsInputAlone() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(fromThresholdedCarry(player, forward(0.02 * 0.98F * 0.2F)));
        }
    }

    /** The same zeroed carry beside the full input, as a client that ignores the shield's slowdown moves. */
    @Test
    void anUnslowedMoveAfterTheCurrentIsZeroedIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertTrue(fromThresholdedCarry(player, forward(0.02 * 0.98F)));
        }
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

    /**
     * A zeroed carry of (0.02, 0, 0) the current leaves at (0.006, 0, 0), above the threshold: the current stays in the
     * measure, so the shield's input alone, missing it, flags.
     */
    @Test
    void aCarryTheCurrentLeavesAboveTheThresholdKeepsTheCurrent() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertTrue(fromZeroedCarry(player, new Vec3(0.02, 0.0, 0.0), forward(0.02 * 0.98F * 0.2F)));
        }
    }

    /**
     * A 1.21.4 client's zeroed carry keeps the current in the measure: the shield's input with the current is not
     * NoSlow, and the shield's input alone is.
     */
    @Test
    void aClientBefore1215KeepsTheCurrentAfterAZeroedCarry() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            Vec3 slowed = forward(0.02 * 0.98F * 0.2F);
            assertFalse(fromZeroedCarry(player, ClientVersion.V_1_21_4, CARRY, slowed.add(WEST_CURRENT)));
            assertTrue(fromZeroedCarry(player, ClientVersion.V_1_21_4, CARRY, slowed));
        }
    }

    /**
     * A 26.4 client's Entity#baseTick adds EntityFluidInteraction#applyCurrentsTo's one sum before LivingEntity#aiStep's
     * threshold too: a carry it leaves under the threshold holds none of the current, and one it leaves above keeps it.
     */
    @Test
    void aSummedImpulseTheMovementThresholdZeroesLeavesTheShieldsInputAlone() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            Vec3 slowed = forward(0.02 * 0.98F * 0.2F);
            assertFalse(fromZeroedCarry(player, ClientVersion.V_26_4, CARRY, slowed));
            assertTrue(fromZeroedCarry(player, ClientVersion.V_26_4, CARRY, slowed.add(WEST_CURRENT)));
            assertTrue(fromZeroedCarry(player, ClientVersion.V_26_4, CARRY, forward(0.02 * 0.98F)));
            assertTrue(fromZeroedCarry(player, ClientVersion.V_26_4, new Vec3(0.02, 0.0, 0.0), slowed));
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
    /**
     * Carrying (0, 0, 0.05) across the westward current towards a wall 0.04 south, with the forward and left keys at the
     * shield's scale leading north-west: LivingEntity#travel adds the input before Entity#collide, so the move stops
     * short of the wall and holds the whole carry, although the carry alone reaches the wall.
     */
    @Test
    void aShieldMoveThatStaysShortOfTheWallItsCarryReachesIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
            assertFalse(shortOfSouthWall(player, 0.0));
        }
    }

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

    private static void pongThrough(CultPlayer player) {
        for (int id = player.lastTransactionReceived.get() + 1; id <= player.lastTransactionSent.get(); id++) {
            player.lastTransactionReceived.set(id);
            player.latencyUtils.handleNettySyncTransaction(id);
        }
    }

    /** One tick from feet flush against the face x = 0, at getSpeed() 0.02, the accepted move being {@code target}. */
    private static boolean againstWestWall(CultPlayer player, Vec3 target) {
        Vec3 feet = new Vec3(0.3, 64.0, 0.5);
        return flags(player, target, feet, DesyncStatus.TRUE, 0.02, result -> {
            var valid = mock(ValidMovements.class);
            when(valid.getClosestTrace())
                    .thenReturn(new MovementTrace(new PredVector(target), Vec3.ZERO, Vec3.ZERO, target, target));
            result.setValidMovements(valid);
            when(result.getSimulationContext().getFromActualPose())
                    .thenReturn(new SimpleCollisionBox(0.0, 64.0, 0.2, 0.6, 65.8, 0.8));
        });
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
