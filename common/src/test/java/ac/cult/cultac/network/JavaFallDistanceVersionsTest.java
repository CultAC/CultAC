package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Entity#fallDistance of the local player. Through 26.3 Entity#baseTick resets it in water and halves it in lava, and
 * Entity#move accumulates it before the block callbacks that reset it. From 26.4 Entity#applyEffectsFromBlocks keeps
 * it: after its block callbacks it adds the downward movement and scales the sum by the fluids' multiplier.
 */
class JavaFallDistanceVersionsTest {
    private static final double GRAVITY = 0.08;
    private static final int BOAT = 100;
    private static final Vec3 BOAT_FLOOR = new Vec3(0.5, FLOOR_Y, 0.1);
    private static final float AIR_DRAG = 0.98F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void snowBesideTheNextFallIsNoLongerSolidAfterSteppingPastTheCorner(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            set(f, new BlockPos(0, FLOOR_Y, 0), "minecraft:powder_snow");
            set(f, new BlockPos(-1, FLOOR_Y, -1), "minecraft:grass_block");
            Vec3 start = new Vec3(0.26, FLOOR_Y + 1.15, 0.32);
            Vec3 velocity = new Vec3(0.09, -0.72, -0.28);
            f.place(start, velocity);
            f.input(NONE);
            setField(
                    SimulationProcessor.class,
                    f.player.checkManager.getSimulationProcessor(),
                    "profileCarry",
                    new JavaPredictionCarry(
                            f.player.compensatedEntities.getSelf(),
                            3.25,
                            List.of(new JavaPredictionCarry.State(velocity, 3.25, null))));
            Vec3 end = new Vec3(0.35, FLOOR_Y + 1, 0.04);
            PredictionResult step = f.tick(end, true);
            assertTrue(exact(step), describe(step));
            double dy = -GRAVITY * AIR_DRAG;
            Vec3 first = end.add(velocity.x * 0.91F, dy, velocity.z * 0.91F);
            PredictionResult fall = f.tick(first, false);
            assertTrue(exact(fall), describe(fall));
            double drag = (double) 0.91F * (0.6F * 0.91F);
            Vec3 second = first.add(velocity.x * drag, (dy - GRAVITY) * AIR_DRAG, velocity.z * drag);
            PredictionResult past = f.tick(second, false);
            assertTrue(exact(past), describe(past));
        }
    }

    /** The Z clip at a corner disappears after stepping up from the slab, then X clears the corner. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void steppingPastACornerOnTheWayDownEndsTheFall(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            set(f, new BlockPos(0, FLOOR_Y, 0), "minecraft:stone_slab");
            set(f, new BlockPos(-1, FLOOR_Y, -1), "minecraft:stone");
            Vec3 start = new Vec3(0.26, FLOOR_Y + 1.15, 0.32);
            f.place(start, new Vec3(0.09, -0.72, -0.28));
            f.input(NONE);
            PredictionResult step = f.tick(new Vec3(0.35, FLOOR_Y + 1, 0.04), true);
            assertTrue(exact(step), describe(step));
            assertEquals(Boolean.TRUE, step.getSourceProvenStep());
            assertEquals(0.0, fallDistance(f));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void fallingPastACornerWithoutTouchingItKeepsTheFall(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            set(f, new BlockPos(-1, FLOOR_Y, -1), "minecraft:stone");
            Vec3 start = new Vec3(0.36, FLOOR_Y + 1.15, 0.32);
            Vec3 velocity = new Vec3(0.09, -0.72, -0.28);
            f.place(start, velocity);
            f.input(NONE);
            PredictionResult fall = f.tick(start.add(velocity), false);
            assertTrue(exact(fall), describe(fall));
            assertEquals((double) 0.72F, fallDistance(f));
        }
    }

    /**
     * A fall into a cobweb. Through 26.3 Entity#makeStuckInBlock resets the distance the move had just added; from
     * 26.4 the cobweb's callbacks come first and the tick's fall stays.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aFallIntoACobwebKeepsItsLastMoveFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            set(f, new BlockPos(0, FLOOR_Y + 2, 0), "minecraft:cobweb");
            Vec3 start = new Vec3(0.5, FLOOR_Y + 3.2, 0.5);
            f.place(start, new Vec3(0, -0.3, 0));
            f.input(NONE);
            Vec3 end = start.add(0, -0.3, 0);
            PredictionResult fell = f.tick(end, false);
            assertTrue(exact(fell), describe(fell));
            assertEquals(version == ClientVersion.V_26_4 ? -(end.y - start.y) : 0.0, fallDistance(f));
        }
    }

    /**
     * A player sinking in deep lava. Through 26.3 Entity#baseTick halves the distance before the move adds to it; from
     * 26.4 the move's fall is added first and lava's 0.5 multiplier halves the sum.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void lavaHalvesTheDistanceAfterTheFallFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            for (int x = -8; x <= 8; x++)
                for (int z = -8; z <= 8; z++)
                    for (int y = FLOOR_Y; y <= FLOOR_Y + 9; y++)
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.LAVA.defaultState());
            settle(f);
            Vec3 position = new Vec3(0.5, FLOOR_Y + 6, 0.5);
            double velocity = -0.1;
            f.place(position, new Vec3(0, velocity, 0));
            f.input(NONE);
            double expected = 0.0;
            for (int tick = 0; tick < 3; tick++) {
                Vec3 next = position.add(0, velocity, 0);
                PredictionResult sank = f.tick(next, false);
                assertTrue(exact(sank), "tick " + tick + ": " + describe(sank));
                if (version == ClientVersion.V_26_4) {
                    expected = (expected - (next.y - position.y)) * 0.5F;
                } else {
                    expected = expected * 0.5 - (float) velocity;
                }
                assertEquals(expected, fallDistance(f), "tick " + tick);
                position = next;
                // LivingEntity#travelInLava in deep lava: half the velocity, then a quarter of gravity.
                velocity = velocity * 0.5 - GRAVITY / 4.0;
            }
        }
    }

    /**
     * A fall that crosses a sheet of water within one tick and ends under it. Through 26.3 nothing resets a distance
     * that starts at zero, and the move adds its fall; from 26.4 the water the moving box met makes the multiplier 0.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void waterMetWhileMovingClearsTheDistanceFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            for (int x = -1; x <= 1; x++)
                for (int z = -1; z <= 1; z++)
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y + 4, z), BlockIds.WATER.defaultState());
            settle(f);
            Vec3 start = new Vec3(0.5, FLOOR_Y + 5.2, 0.5);
            double velocity = -3.1;
            f.place(start, new Vec3(0, velocity, 0));
            f.input(NONE);
            PredictionResult fell = f.tick(start.add(0, velocity, 0), false);
            assertTrue(exact(fell), describe(fell));
            assertEquals(version == ClientVersion.V_26_4 ? 0.0 : (double) (float) -velocity, fallDistance(f));
        }
    }

    /** A fall in open air accumulates on both, and landing resets it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void anOpenFallAccumulatesAndLandingResetsIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.0, 0.5);
            double velocity = -0.3;
            f.place(position, new Vec3(0, velocity, 0));
            f.input(NONE);
            double expected = 0.0;
            for (int tick = 0; tick < 2; tick++) {
                Vec3 next = position.add(0, velocity, 0);
                PredictionResult fell = f.tick(next, false);
                assertTrue(exact(fell), "tick " + tick + ": " + describe(fell));
                // Through 26.3 Entity#checkFallDamage adds the float of the move; from 26.4 the positions' difference.
                expected -= version == ClientVersion.V_26_4 ? next.y - position.y : (double) (float) velocity;
                assertEquals(expected, fallDistance(f), "tick " + tick);
                position = next;
                velocity = (velocity - GRAVITY) * AIR_DRAG;
            }
            PredictionResult landed = f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true);
            assertTrue(exact(landed), describe(landed));
            assertEquals(0.0, fallDistance(f));
        }
    }

    /**
     * A ridden boat falling in air over a block of water. Through 26.3 AbstractBoat#checkFallDamage adds a move only
     * with no water under the boat's block; from 26.4 the boat takes Entity's rule, which adds every move the boat's
     * box makes clear of the water.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aBoatOverWaterAccumulatesLikeAnyEntityFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            // The first endpoint is in block Y+9 with air below; the second is in Y+9 over the water of Y+8.
            Vec3 start = BOAT_FLOOR.add(0, 10.05, 0);
            mount(f, start);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 8, 0), BlockIds.WATER.defaultState());
            settle(f);
            PredictionResult first = f.rideTick(start.add(0, -0.04, 0), false);
            assertTrue(exact(first), describe(first));
            PredictionResult second = f.rideTick(start.add(0, -0.04 - 0.08, 0), false);
            assertTrue(exact(second), describe(second));
            assertEquals(version == ClientVersion.V_26_4 ? 0.04 + 0.08 : (double) 0.04F, fallDistance(f), 1.0E-12);
        }
    }

    /**
     * A ridden boat landing. AbstractBoat#checkFallDamage notes deltaMovement's Y as lastYd: through 26.3 inside
     * Entity#move, before the collision zeroes it; from 26.4 in the block pass after the move.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLandingBoatNotesItsVelocityAfterTheCollisionFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 start = BOAT_FLOOR.add(0, 0.1, 0);
            mount(f, start);
            PredictionResult fell = f.rideTick(start.add(0, -0.04, 0), false);
            assertTrue(exact(fell), describe(fell));
            assertEquals(-0.04, f.player.boatData.lastYd, 1.0E-13);
            PredictionResult landed = f.rideTick(BOAT_FLOOR, true);
            assertTrue(exact(landed), describe(landed));
            assertEquals(version == ClientVersion.V_26_4 ? 0.0 : -0.08, f.player.boatData.lastYd, 1.0E-13);
            assertEquals(0.0, fallDistance(f));
        }
    }

    /**
     * From 26.4 AbstractBoat#tick's second Entity#applyEffectsFromBlocks accumulates nothing, but its
     * Entity#checkInsideBlocks still runs Entity#onInsideBlock: a vine the boat's position passes through resets the
     * distance the first pass added after its own reset. Before 26.4 only Entity#move's ray resets, on a move of a
     * block or more.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aBoatFallingThroughVinesKeepsNoFallDistanceFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 start = BOAT_FLOOR.add(0, 10.5, 0);
            mount(f, start);
            set(f, new BlockPos(0, FLOOR_Y + 10, 0), "minecraft:vine");
            PredictionResult first = f.rideTick(start.add(0, -0.04, 0), false);
            assertTrue(exact(first), describe(first));
            PredictionResult second = f.rideTick(start.add(0, -0.04 - 0.08, 0), false);
            assertTrue(exact(second), describe(second));
            assertEquals(
                    version == ClientVersion.V_26_4 ? 0.0 : (double) 0.04F + (double) 0.08F, fallDistance(f), 1.0E-13);
        }
    }

    private static void mount(JavaTickFixture f, Vec3 position) {
        f.place(position, Vec3.ZERO);
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, position, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).onGround = false;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
    }

    private static double fallDistance(JavaTickFixture f) {
        return ((JavaPredictionCarry)
                        f.player.checkManager.getSimulationProcessor().getCurrentPredictionCarry())
                .fallDistance();
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void set(JavaTickFixture f, BlockPos pos, String block) {
        f.player.compensatedWorld.updateBlock(
                pos, DataTables.defaults().registry().block(block).defaultState());
        settle(f);
    }
}
