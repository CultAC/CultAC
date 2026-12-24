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
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A client holding shift alone at the edge of a blue ice floor while a zombie behind it pushes it over the drop.
 * Player#maybeBackOffFromEdge cuts every move, while deltaMovement keeps the pushes, 0.989 * 0.91 of the last tick's
 * with this tick's on top. Releasing shift moves on all of them.
 */
class JavaSneakEdgeEntityPushTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    // JavaTickFixture's floor ends at x = 9; the player's box overhangs it by 0.299.
    private static final Vec3 EDGE = new Vec3(9.299, FLOOR_Y, 0.5);
    private static final double BEHIND = 0.5;
    /** Entity#push from {@link #BEHIND} blocks away along x. */
    private static final double PUSH = 0.05F * BEHIND / Math.sqrt(BEHIND);

    private static final float FRICTION = 0.989F * 0.91F;
    private static final int HELD_TICKS = 6;
    /** One tick of the zombie running past along z: further than the two boxes reach. */
    private static final double PASSING = 0.9;

    private static final int RUNNERS = 4;

    @Test
    void thePushesTheEdgeHidesAreReleasedWithShift() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            PredictionResult released = release(version, true, 0.0);
            assertTrue(exact(released), version + " " + describe(released));
        }
    }

    @Test
    void aReleaseBeyondThePushesStillFlags() throws Exception {
        assertRejected(release(ClientVersion.V_26_3, true, 0.5), "Speed");
    }

    /** Nothing pushes the player, so the edge hides nothing to move on. */
    @Test
    void theSameReleaseWithoutAPusherStillFlags() throws Exception {
        assertRejected(release(ClientVersion.V_26_3, false, 0.0), "Speed");
    }

    /**
     * The edge holds the client in place, so its tick sends no movement, while zombies that tick before it run past
     * and touch it in that tick alone.
     */
    @Test
    void aPushInATickWithoutAMovementComesFromThatTicksPlace() throws Exception {
        for (ClientVersion version : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_3}) {
            for (double extra : new double[] {0.0, 0.5}) {
                try (var f = fixture(version)) {
                    blueIce(f);
                    f.place(EDGE, Vec3.ZERO);
                    f.input(SHIFT);
                    PredictionResult still = f.tick(EDGE, true);
                    assertTrue(exact(still), version + " " + describe(still));
                    for (int id = 100; id < 100 + RUNNERS; id++) {
                        f.player.compensatedEntities.addEntity(
                                id, EntityTypeIds.ZOMBIE, EDGE.add(-BEHIND, 0.0, -PASSING), 0, 0, 0);
                        PacketEntity zombie = f.player.compensatedEntities.getEntity(id);
                        zombie.setClientTickOrder(-1L);
                        // Three interpolation steps.
                        zombie.onBundleFirstTransaction(true, true, 0.0, 0.0, 3.0 * PASSING, f.player);
                        zombie.onSecondTransaction();
                    }
                    f.tickEnd();
                    f.input(NONE);
                    PredictionResult released = f.tick(EDGE.add(RUNNERS * PUSH * FRICTION + extra, 0.0, 0.0), true);
                    if (extra == 0.0) assertTrue(exact(released), version + " " + describe(released));
                    else assertRejected(released, "Speed");
                }
            }
        }
    }

    /** The deltaMovement outlives the zombie, under the ice's friction alone. */
    @Test
    void thePushesOutliveThePusher() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            double hidden = hold(f, BEHIND, HELD_TICKS);
            f.player.compensatedEntities.removeEntity(100);
            for (int tick = 0; tick < 2; tick++) {
                PredictionResult held = f.tick(EDGE, true);
                assertTrue(exact(held), "tick " + tick + " " + describe(held));
                hidden *= FRICTION;
            }
            f.input(NONE);
            PredictionResult released = f.tick(EDGE.add(hidden, 0.0, 0.0), true);
            assertTrue(exact(released), describe(released));
        }
    }

    /** A zombie over the drop pushes the player back onto the ice, so the edge keeps nothing toward the drop. */
    @Test
    void aPusherOverTheDropHidesNothingTowardIt() throws Exception {
        for (double past : new double[] {0.2, 0.3, 0.6}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
                hold(f, -BEHIND, 20);
                f.input(NONE);
                PredictionResult released = f.tick(EDGE.add(past, 0.0, 0.0), true);
                assertFalse(exact(released), past + " " + describe(released));
            }
        }
    }

    /** Player#maybeBackOffFromEdge leaves the axis along the edge whole. */
    @Test
    void thePushOverTheEdgeCannotBeSpentAlongIt() throws Exception {
        for (double z : new double[] {-0.2, 0.2}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
                hold(f, BEHIND, 20);
                f.input(NONE);
                PredictionResult released = f.tick(EDGE.add(0.0, 0.0, z), true);
                assertFalse(exact(released), z + " " + describe(released));
            }
        }
    }

    /** Player#maybeBackOffFromEdge cuts a move over the drop however much deltaMovement holds. */
    @Test
    void theSumCannotCarryThePlayerOverTheDropUnderShift() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            double hidden = hold(f, BEHIND, 20) + PUSH;
            for (int tick = 1; tick <= 2; tick++) {
                PredictionResult over = f.tick(EDGE.add(tick * hidden, 0.0, 0.0), true);
                assertFalse(exact(over), "tick " + tick + " " + describe(over));
            }
        }
    }

    /**
     * Further from the drop the back-off leaves the player what of deltaMovement the ice still holds, a step at a time.
     * The position then shows a part of the pushes, and the release moves on the rest once.
     */
    @Test
    void theReleaseSpendsWhatTheBackOffLeftOnce() throws Exception {
        for (double again : new double[] {0.0, 0.3}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
                blueIce(f);
                Vec3 position = EDGE.add(-0.18, 0.0, 0.0);
                f.place(position, Vec3.ZERO);
                f.player.compensatedEntities.addEntity(
                        100, EntityTypeIds.ZOMBIE, EDGE.add(-BEHIND, 0.0, 0.0), 0, 0, 0);
                f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
                Vec3 zombie = EDGE.add(-BEHIND, 0.0, 0.0);
                f.input(SHIFT);
                double velocity = 0.0;
                for (int tick = 0; tick < 12; tick++) {
                    velocity += push(zombie, position).x;
                    double move = backedOff(position, velocity);
                    position = position.add(move, 0.0, 0.0);
                    PredictionResult held = f.tick(position, true);
                    assertTrue(exact(held), "tick " + tick + " " + describe(held));
                    // A move the edge left whole shows every push.
                    SimpleCollisionBox delta = held.getSneakEdgeDelta();
                    if (move == velocity && delta != null) assertEquals(velocity * FRICTION, delta.maxX, 1.0E-9);
                    velocity *= FRICTION;
                }
                f.player.compensatedEntities.removeEntity(100);
                f.input(NONE);
                position = position.add(velocity, 0.0, 0.0);
                PredictionResult released = f.tick(position, true);
                assertTrue(exact(released), describe(released));
                velocity *= FRICTION;
                PredictionResult next = f.tick(position.add(velocity + again, -0.0784000015258789, 0.0), false);
                assertEquals(again == 0.0, exact(next), again + " " + describe(next));
            }
        }
    }

    private static IntStream seeds() {
        return IntStream.range(0, 150);
    }

    /** Vanilla's own arithmetic from many starts: each held tick and the release are exact. */
    @ParameterizedTest
    @MethodSource("seeds")
    void everyHeldTickAndTheReleaseAreExact(int seed) throws Exception {
        PredictionResult released = heldThenReleased(seed, 0.0);
        assertTrue(exact(released), describe(released));
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void aReleasePastWhatTheEdgeHeldFlags(int seed) throws Exception {
        assertRejected(heldThenReleased(seed, 0.2), "Speed");
    }

    /** Shift is held beside the edge from a velocity toward it, a zombie on any side pushes for some of the ticks. */
    private static PredictionResult heldThenReleased(int seed, double past) throws Exception {
        var random = new Random(seed);
        random.nextDouble();
        Vec3 position = EDGE.add(-0.25 * random.nextDouble(), 0.0, 0.0);
        Vec3 zombie = position.add(random.nextDouble() - 0.6, 0.0, 0.8 * random.nextDouble() - 0.4);
        Vec3 velocity = new Vec3(0.1 * random.nextDouble(), 0.0, 0.1 * random.nextDouble() - 0.05);
        int ticks = 2 + random.nextInt(8);
        int pushing = random.nextInt(ticks + 1);
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            blueIce(f);
            f.input(SHIFT);
            f.place(position, Vec3.ZERO);
            // The first tick finds the ice that supports the player.
            f.tick(position, true);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, zombie, 0, 0, 0);
            f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
            for (int tick = 0; tick < ticks; tick++) {
                if (tick == pushing) f.player.compensatedEntities.removeEntity(100);
                if (tick < pushing) velocity = velocity.add(touchingPush(zombie, position));
                position = position.add(backedOff(position, velocity.x), 0.0, velocity.z);
                PredictionResult held = f.tick(position, true);
                assertTrue(exact(held), "tick " + tick + " of " + ticks + " " + describe(held));
                velocity = velocity.multiply(FRICTION, 1.0, FRICTION);
            }
            if (pushing == ticks) f.player.compensatedEntities.removeEntity(100);
            f.input(NONE);
            return f.tick(position.add(velocity.x + past, 0.0, velocity.z), true);
        }
    }

    private static Vec3 touchingPush(Vec3 zombie, Vec3 player) {
        boolean touching = Math.abs(player.x - zombie.x) < 0.6 && Math.abs(player.z - zombie.z) < 0.6;
        return touching ? push(zombie, player) : Vec3.ZERO;
    }

    /** Player#maybeBackOffFromEdge along x: the player's box ends 0.3 behind it, the ice at x = 9. */
    private static double backedOff(Vec3 position, double move) {
        while (move > 0.0 && position.x + move - 0.3 > 9.0) move = move <= 0.05 ? 0.0 : move - 0.05;
        return move;
    }

    /**
     * Entity#move takes the web's multiplier from the move and zeroes deltaMovement, so the edge holds back no push of
     * an earlier tick: the release moves by a quarter of the last one.
     */
    @Test
    void aWebLeavesOnlyTheLastPushForTheRelease() throws Exception {
        for (boolean all : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(9, FLOOR_Y, 0), BlockIds.COBWEB.defaultState());
                double hidden = hold(f, BEHIND, 20);
                PredictionResult held = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(held), describe(held));
                f.input(NONE);
                double released = 0.25 * (PUSH + (all ? hidden : 0.0));
                PredictionResult result = f.tick(EDGE.add(released, 0.0, 0.0), true);
                if (all) assertRejected(result, "Speed");
                else assertTrue(exact(result), describe(result));
            }
        }
    }

    /** ClientPacketListener#handleMovePlayer sets the deltaMovement that held the pushes. */
    @Test
    void aTeleportDropsThePushesTheEdgeKept() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            double hidden = hold(f, BEHIND, 20);
            f.player.compensatedEntities.removeEntity(100);
            f.teleport(EDGE, new RelativeFlag(0));
            f.input(NONE);
            PredictionResult released = f.tick(EDGE.add(hidden, 0.0, 0.0), true);
            assertFalse(exact(released), describe(released));
        }
    }

    /**
     * The zombie stands behind and to the north, so its pushes also slide the player along the edge: z shows its share
     * of deltaMovement while the edge hides the share on x.
     */
    @Test
    void thePushOverTheEdgeIsKeptWhileThePushAlongItMoves() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            blueIce(f);
            // The velocity toward the drop the player had when shift went down.
            Vec3 velocity = new Vec3(0.04, 0.0, 0.0);
            f.place(EDGE, velocity);
            Vec3 zombie = EDGE.add(-0.4, 0.0, -0.2);
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, zombie, 0, 0, 0);
            f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
            f.input(SHIFT);
            Vec3 position = EDGE;
            for (int tick = 0; tick < 4; tick++) {
                velocity = velocity.add(push(zombie, position));
                position = position.add(0.0, 0.0, velocity.z);
                PredictionResult held = f.tick(position, true);
                assertTrue(exact(held), "tick " + tick + " " + describe(held));
                velocity = velocity.multiply(FRICTION, 1.0, FRICTION);
            }
            f.input(NONE);
            velocity = velocity.add(push(zombie, position));
            PredictionResult released = f.tick(position.add(velocity.x, 0.0, velocity.z), true);
            assertTrue(exact(released), describe(released));
        }
    }

    /** Entity#push of the zombie on the player. */
    private static Vec3 push(Vec3 zombie, Vec3 player) {
        double x = player.x - zombie.x;
        double z = player.z - zombie.z;
        double axis = Math.max(Math.abs(x), Math.abs(z));
        if (axis < 0.01F) return Vec3.ZERO;
        double scale = 0.05F / Math.sqrt(axis);
        return new Vec3(x * scale, 0.0, z * scale);
    }

    private static PredictionResult release(ClientVersion version, boolean pushed, double past) throws Exception {
        try (var f = fixture(version)) {
            blueIce(f);
            f.place(EDGE, Vec3.ZERO);
            if (pushed) {
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, EDGE.add(-BEHIND, 0.0, 0.0), 0, 0, 0);
                f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
            }
            f.input(SHIFT);
            double hidden = 0.0;
            for (int tick = 0; tick < HELD_TICKS; tick++) {
                PredictionResult held = f.tick(EDGE, true);
                assertTrue(exact(held), version + " tick " + tick + " " + describe(held));
                hidden = (hidden + PUSH) * FRICTION;
            }
            f.input(NONE);
            return f.tick(EDGE.add(hidden + PUSH + past, 0.0, 0.0), true);
        }
    }

    /** A client tick without a travel counts the last travel's pushers again: the range is theirs, not one more. */
    @Test
    void countingThePushersAgainKeepsTheirRange() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3)) {
            blueIce(f);
            f.place(EDGE, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, EDGE.add(-BEHIND, 0.0, 0.0), 0, 0, 0);
            f.input(SHIFT);
            PredictionResult held = f.tick(EDGE, true);
            WorldData world = held.getSimulationContext().getWorldData();
            assertEquals(1, world.getNumCollidingTickingAfterPlayer());
            assertEquals(PUSH, world.getEntityPushesAfterPlayer().maxX, 1.0E-9);
            for (int tick = 0; tick < 3; tick++) {
                WorldStageBuilder.recountCollidingTickingAfterPlayer(f.player, held);
                assertEquals(PUSH, world.getEntityPushesAfterPlayer().maxX, 1.0E-9);
            }
        }
    }

    /** Holds shift at the edge with a zombie {@code behind} the player along x; what the edge keeps then. */
    private static double hold(JavaTickFixture f, double behind, int ticks) throws Exception {
        blueIce(f);
        f.place(EDGE, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, EDGE.add(-behind, 0.0, 0.0), 0, 0, 0);
        f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
        f.input(SHIFT);
        double hidden = 0.0;
        for (int tick = 0; tick < ticks; tick++) {
            f.tick(EDGE, true);
            hidden = (hidden + PUSH) * FRICTION;
        }
        return hidden;
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        return new JavaTickFixture(
                version == ClientVersion.V_1_21_11 ? ProtocolVersion.V1_21_11 : ProtocolVersion.V26_3, version);
    }

    private static void blueIce(JavaTickFixture f) {
        int ice = DataTables.defaults().registry().block("minecraft:blue_ice").defaultState();
        for (int x = 5; x <= 8; x++) {
            for (int z = -2; z <= 2; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), ice);
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }
}
