package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.ClientOnlyBlockPositionTest.Client;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#useItemOn writes a cobweb into the ClientLevel whether or not the server receives the use, and
 * Entity#applyEffectsFromBlocks sticks the client in it until it applies the correction. A use on a refused placement
 * the server holds air at never reaches the server; that cobweb is a state only the client holds.
 */
class ClientOnlyCobwebTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** Beside the head of a client standing at {@link #START}. */
    private static final BlockPos SIDE = new BlockPos(1, FLOOR_Y + 1, 0);
    /** The refused placement against the west face of {@link #SIDE}. */
    private static final BlockPos REFUSED = new BlockPos(0, FLOOR_Y + 1, 0);

    private static final double STUCK_Y = 0.05F;
    private static final double REST = (0.0 - 0.08) * (double) 0.98F;
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void aClientStaysStuckInACobwebOnlyItHoldsUntilItAppliesTheCorrection() throws Exception {
        try (var s = new Session(1)) {
            Jump jump = new Jump(s);
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult result = jump.fall(tick < 2 ? STUCK_Y : 1.0);
                assertTrue(JavaTickFixture.exact(result), "tick " + tick + " " + JavaTickFixture.describe(result));
            }
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aClientThatFallsFreelyInACobwebOnlyItHoldsIsRejected() throws Exception {
        try (var s = new Session(1)) {
            Jump jump = new Jump(s);
            assertTrue(JavaTickFixture.exact(jump.fall(STUCK_Y)));
            PredictionResult result = jump.fall(1.0);
            assertTrue(result.getOffset() > 0.07, JavaTickFixture.describe(result));
            assertEquals(1, s.flags.getOrDefault("Simulation", 0), s.flags.toString());
        }
    }

    @Test
    void aClientStuckAfterItAppliedTheCorrectionIsRejected() throws Exception {
        try (var s = new Session(1)) {
            Jump jump = new Jump(s);
            assertTrue(JavaTickFixture.exact(jump.fall(STUCK_Y)));
            assertTrue(JavaTickFixture.exact(jump.fall(STUCK_Y)));
            PredictionResult result = jump.fall(STUCK_Y);
            assertTrue(result.getOffset() > 0.07, JavaTickFixture.describe(result));
            assertEquals(1, s.flags.getOrDefault("Simulation", 0), s.flags.toString());
        }
    }

    /**
     * A jump from {@link #START}: a cobweb placed at {@link #REFUSED} as the client rises, refused with air and
     * answered at the tick's end, and a second cobweb on top of it a tick later, a use on the client's block the
     * server never receives. The client applies the first answer after the second use's tick and the correction of
     * the second a tick later.
     */
    private static final class Jump {
        private final Session s;
        private double y = START.y;
        private double v = REST;

        Jump(Session s) throws Exception {
            this.s = s;
            s.f.player.compensatedWorld.updateBlock(SIDE, state("stone"));
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            var client = new Client(s, START);
            s.readsTeleports = true;
            s.move(START, true);
            s.endTick();
            s.settle();
            s.f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:cobweb", 8));
            s.placement = state("air");

            double velocity = 0.42F;
            s.f.input(JUMP);
            move(velocity);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            s.f.input(NO_KEYS);

            velocity = (velocity - 0.08) * (double) 0.98F;
            client.at = here();
            client.place(SIDE, Direction.WEST);
            move(velocity);

            velocity = (velocity - 0.08) * (double) 0.98F;
            client.at = here();
            client.place(REFUSED, Direction.UP);
            move(velocity * STUCK_Y);
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly(), "the second cobweb is the client's alone");
            assertFalse(s.f.player.compensatedWorld.holdsBlockServerLacks(REFUSED), "the client applied the answer");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }

        /** One tick from {@link #v} at {@code stuck}, Entity#move clearing the velocity of a stuck move. */
        PredictionResult fall(double stuck) {
            move(v * stuck);
            v = stuck == 1.0 ? (v - 0.08) * (double) 0.98F : REST;
            return s.f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }

        private void move(double dy) {
            y += dy;
            s.move(here(), false);
            s.endTick();
        }

        private Vec3 here() {
            return new Vec3(START.x, y, START.z);
        }
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
