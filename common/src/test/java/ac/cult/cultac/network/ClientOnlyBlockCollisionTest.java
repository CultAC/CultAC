package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.ClientOnlyBlockPositionTest.Client;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#useItemOn writes a placed block into the ClientLevel in the tick of the use, before the local
 * player's move, and Entity#move collides with it there and zeroes the deltaMovement of the axis it shortened. A move
 * stopped against that block only just short of where it was headed reads, without the block, as an unstopped move;
 * the next tick then starts from zero on that axis.
 */
class ClientOnlyBlockCollisionTest {
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double HALF_WIDTH = 0.6F / 2.0;
    private static final float WEST = 90F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** The east face of a block placed at x -2 stops the box's west side here. */
    private static final double STOP = -1.0 + HALF_WIDTH;
    /** How far past {@link #STOP} the last walking tick was headed. */
    private static final double OVERSHOOT = 7.0E-4;
    private static final int WALK_TICKS = 7;
    /** The uses a tick before the placement that leave the server's use limit no room for it. */
    private static final int USES_BEFORE_LIMIT = 9;

    @Test
    void aClientStoppedByTheBlockItJustPlacedStartsItsNextMoveFromRest() throws Exception {
        try (var s = new Session(2)) {
            new Walk(s).stopAgainst(new BlockPos(-2, FLOOR_Y - 1, 0)).back();
            assertEquals(0, s.flags.getOrDefault("InputKeys", 0), s.flags.toString());
            assertEquals(0, s.flags.getOrDefault("Simulation", 0), s.flags.toString());
        }
    }

    @Test
    void aClientThatStopsShortOfTheBlockItPlacedIsRejected() throws Exception {
        try (var s = new Session(2)) {
            new Walk(s).stopAgainst(new BlockPos(-3, FLOOR_Y - 1, 0)).back();
            assertTrue(s.flags.getOrDefault("InputKeys", 0) > 0, s.flags.toString());
        }
    }

    /**
     * A walk west from rest that, {@link #WALK_TICKS} ticks in, places a block on the floor ahead and moves in the
     * same tick, headed {@link #OVERSHOOT} past {@link #STOP}; then a tick walking back east. The uses of the tick
     * before leave the placement withheld from the server, so only the client holds the block.
     */
    private static final class Walk {
        private final Session s;
        private final Client client;
        private double x;
        private double vx;

        Walk(Session s) throws Exception {
            this.s = s;
            double walked = 0.0;
            double v = 0.0;
            for (int tick = 0; tick < WALK_TICKS; tick++) {
                v += input(FORWARD);
                walked += v;
                v *= FRICTION;
            }
            x = STOP - OVERSHOOT - walked;
            Vec3 start = here();
            client = new Client(s, start);
            s.readsTeleports = true;
            s.f.player.xRot = WEST;
            s.move(start, true);
            s.endTick();
            s.settle();
            s.f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 8));
        }

        Walk stopAgainst(BlockPos support) throws Exception {
            s.f.input(FORWARD);
            for (int tick = 0; tick < WALK_TICKS - 2; tick++) step(FORWARD);
            for (int use = 0; use < USES_BEFORE_LIMIT; use++) s.use();
            step(FORWARD);
            client.at = here();
            client.place(support, Direction.UP);
            x = STOP;
            vx = 0.0;
            move();
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly(), "the placed block is the client's alone");
            return this;
        }

        void back() {
            s.f.input(BACK);
            step(BACK);
            s.f.input(NO_KEYS);
            for (int tick = 0; tick < 3; tick++) step(NO_KEYS);
        }

        private void step(ServerboundPlayerInput keys) {
            if (vx * vx < 9.0E-6) vx = 0.0;
            vx += input(keys);
            x += vx;
            vx *= FRICTION;
            move();
        }

        private void move() {
            s.f.player.xRot = WEST;
            s.move(here(), true);
            s.endTick();
        }

        private double input(ServerboundPlayerInput keys) {
            return ClientMoveInput.of(s.f, keys, 1.0F, 0.1F, WEST).x;
        }

        private Vec3 here() {
            return new Vec3(x, FLOOR_Y, 0.5);
        }
    }
}
