package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client falls into a ring of three sticky pistons that extend and retract on alternate server ticks: two face
 * east from x 0, one faces north from x 2. Both events reach the client before one tick, so the east head is finished
 * and its base retracts. On the next tick LivingEntity#travel lands the player on the retracting head's arm, then
 * PistonMovingBlockEntity#moveCollidedEntities shoves it 0.51 west into the extended base's shape, and Entity#collide
 * steps that MoverType.PISTON move onto the base's top. The step makes no downward move, so Entity#move clears
 * onGround and the client reports the move airborne.
 */
class JavaPistonRingLandingTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int RING_Y = FLOOR_Y + 2;
    private static final BlockPos EAST_BASE = new BlockPos(0, RING_Y, 0);
    private static final BlockPos SECOND_EAST_BASE = new BlockPos(0, RING_Y, -1);
    private static final BlockPos NORTH_BASE = new BlockPos(2, RING_Y, 1);
    /** The player's X and Z at the drop, over the east head's block. */
    private static final double X = 1.3;
    private static final double Z = 0.7;
    /** X once the retraction's first pass has moved the player out of the base. */
    private static final double HEAD_X = 1.3200000119213655;
    /** X after the shove on the next tick. */
    private static final double SHOVED_X = 0.8100000119229662;
    /** Y at the end of the tick before the landing. */
    private static final double ARM_Y = RING_Y + 0.8904474532599806;

    @Test
    void aShoveThatStepsOntoTheRetractingBaseReportsTheMoveAirborne() throws Exception {
        try (var f = new JavaTickFixture()) {
            fallIntoTheRing(f);
            // The shove 0.51 west after the travel landed on the arm, stepped 0.375 onto the base's top.
            assertExact(f.tick(new Vec3(SHOVED_X, RING_Y + 1.0, Z), false));

            serverRetraction(f);
            f.statusTick(true, false);
            assertExact(f.player.checkManager.getSimulationProcessor().getLastPrediction());
        }
    }

    @Test
    void aShoveStepClaimedAirborneOffTheShovesEndFlags() throws Exception {
        for (double nudge : new double[] {-0.005, 0.005}) {
            try (var f = new JavaTickFixture()) {
                fallIntoTheRing(f);
                assertRejected(
                        f.tick(new Vec3(SHOVED_X + nudge, RING_Y + 1.0, Z), false), "GroundSpoof");
            }
        }
    }

    @Test
    void aRiseWithoutTheShoveStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fallIntoTheRing(f);
            PredictionResult risen = f.tick(new Vec3(HEAD_X, RING_Y + 1.0, Z), false);
            assertFalse(exact(risen), describe(risen));
        }
    }

    @Test
    void aTravelThatStepsOntoTheBaseAboveTheShoveReportsGround() throws Exception {
        try (var f = new JavaTickFixture()) {
            fallIntoTheRing(f);
            momentumWest(f);
            assertExact(f.tick(steppedOntoTheBase(), true));
        }
    }

    @Test
    void aTravelThatStepsOntoTheBaseAboveTheShoveClaimedAirborneFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fallIntoTheRing(f);
            momentumWest(f);
            assertRejected(f.tick(steppedOntoTheBase(), false), "GroundSpoof");
        }
    }

    @Test
    void aTravelThatStepsOntoTheBaseClaimedAirborneANudgeAlongTheShoveFlags() throws Exception {
        for (double nudge : new double[] {-1.0E-7, -0.005, -0.05, 0.005}) {
            try (var f = new JavaTickFixture()) {
                fallIntoTheRing(f);
                momentumWest(f);
                assertRejected(f.tick(steppedOntoTheBase().add(nudge, 0.0, 0.0), false), "GroundSpoof");
            }
        }
    }

    /**
     * Westward momentum on the landing tick: LivingEntity#travel lands on the arm, Entity#collide stops the move at the
     * extended base and steps it onto the base's top, above the retracting head's moving area, so no shove follows.
     */
    private static void momentumWest(JavaTickFixture f) {
        f.place(new Vec3(HEAD_X, ARM_Y, Z), new Vec3(-0.4, -0.5, 0.0));
    }

    private static Vec3 steppedOntoTheBase() {
        return new Vec3(HEAD_X - 0.4, RING_Y + 1.0, Z);
    }

    /**
     * The fall up to the tick that lands: one tick before the events, then the tick after both, where the
     * retraction's first pass shoves the box 0.36 west, the base stops it, and
     * PistonMovingBlockEntity#fixEntityWithinPistonBase moves it 0.27 east out of the base.
     */
    private static void fallIntoTheRing(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        world.updateBlock(EAST_BASE, piston("east", false));
        world.updateBlock(SECOND_EAST_BASE, piston("east", false));
        world.updateBlock(NORTH_BASE, piston("north", false));
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);

        double start = RING_Y + 1.8548932993483618;
        double first = RING_Y + 1.4073954023649549;
        f.place(new Vec3(X, start, Z), new Vec3(0, first - start, 0));
        assertExact(f.tick(new Vec3(X, first, Z), false));

        events(f, 0);
        update(f, NORTH_BASE, piston("north", true));
        update(f, SECOND_EAST_BASE, piston("east", true));
        update(f, EAST_BASE, piston("east", true));
        events(f, 1);
        assertExact(f.tick(new Vec3(HEAD_X, ARM_Y, Z), false));

        clearHeads(f);
    }

    /** The server's own state of the retraction, which the client already holds. */
    private static void serverRetraction(JavaTickFixture f) {
        update(f, SECOND_EAST_BASE, moving("east"));
        update(f, EAST_BASE, moving("east"));
        update(f, NORTH_BASE, moving("north"));
    }

    private static void clearHeads(JavaTickFixture f) {
        update(f, new BlockPos(2, RING_Y, 0), air());
        update(f, new BlockPos(1, RING_Y, -1), air());
        update(f, new BlockPos(1, RING_Y, 0), air());
    }

    private static void events(JavaTickFixture f, int action) {
        JavaPistonSlimeLaunchTest.blockEvent(
                f, NORTH_BASE, action, Direction.NORTH.get3DDataValue(), piston("north", false));
        JavaPistonSlimeLaunchTest.blockEvent(
                f, EAST_BASE, action, Direction.EAST.get3DDataValue(), piston("east", false));
        JavaPistonSlimeLaunchTest.blockEvent(
                f, SECOND_EAST_BASE, action, Direction.EAST.get3DDataValue(), piston("east", false));
    }

    private static void update(JavaTickFixture f, BlockPos pos, int state) {
        var packet = new BlockUpdate(pos, state);
        var type = f.fixture.connection.packets().writableType(packet);
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        new PacketWorldReaderTwentySix().handleBlockChange(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static int piston(String facing, boolean extended) {
        int state = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing);
        return REGISTRY.with(state, "extended", Boolean.toString(extended));
    }

    private static int moving(String facing) {
        int state = REGISTRY.with(REGISTRY.block("minecraft:moving_piston").defaultState(), "facing", facing);
        return REGISTRY.with(state, "type", "sticky");
    }

    private static int air() {
        return REGISTRY.block("minecraft:air").defaultState();
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
