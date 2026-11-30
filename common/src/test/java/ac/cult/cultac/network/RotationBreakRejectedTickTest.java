package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client tick whose movement the timer rejects still ran on the client: Minecraft#tick picked its digs with the
 * look LocalPlayer#sendPosition sent after them, and picks the next tick's from the position that movement carried.
 * DumbTimer rejects the first tick past its backlog when a stalled connection delivers its queued ticks at once.
 */
class RotationBreakRejectedTickTest {
    private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final BlockPos SOUTH = new BlockPos(0, JavaTickFixture.FLOOR_Y + 1, 3);
    private static final BlockPos WEST = new BlockPos(-3, JavaTickFixture.FLOOR_Y + 1, 0);
    private static final BlockPos EAST = new BlockPos(3, JavaTickFixture.FLOOR_Y + 1, 0);
    private static final float SOUTH_YAW = 0f;
    private static final float WEST_YAW = 90f;

    // RotationBreakTickStartTest's first dig on the fixture's floor: the look hits the block from WALKED only.
    private static final Vec3 BEFORE_WALK = new Vec3(0.47985051580859, JavaTickFixture.FLOOR_Y, 0.81884542428588);
    private static final Vec3 WALKED = new Vec3(0.63143521181032, JavaTickFixture.FLOOR_Y, 0.94494961128746);
    private static final BlockPos WALK_TARGET = new BlockPos(-1, JavaTickFixture.FLOOR_Y, 1);
    private static final float WALK_START_YAW = -2056.1487f;
    private static final float WALK_START_PITCH = 44.237926f;
    private static final float WALK_YAW = -2075.2717f;
    private static final float WALK_PITCH = 45.714138f;

    @Test
    void aDigOfARejectedTickIsJudgedByTheLookThatTickSent() throws Exception {
        try (var setup = new Setup(AT, SOUTH_YAW, 0)) {
            setup.dig(PlayerAction.START_DESTROY_BLOCK, WEST, 1);
            assertTrue(setup.rejectedMove(AT, WEST_YAW, 0), "the movement reached prediction");
            setup.f.tickEnd();

            assertEquals(0, setup.check.getViolations());
            assertEquals(WEST_YAW, setup.f.player.xRot);
        }
    }

    @Test
    void aDigTheRejectedTicksLookMissesFlags() throws Exception {
        try (var setup = new Setup(AT, SOUTH_YAW, 0)) {
            setup.dig(PlayerAction.START_DESTROY_BLOCK, EAST, 1);
            assertTrue(setup.rejectedMove(AT, WEST_YAW, 0), "the movement reached prediction");
            setup.f.tickEnd();

            assertEquals(1, setup.check.getViolations());
        }
    }

    @Test
    void aDigAfterARejectedTickKeepsTheLookItSent() throws Exception {
        try (var setup = new Setup(AT, SOUTH_YAW, 0)) {
            assertTrue(setup.rejectedMove(AT, WEST_YAW, 0), "the movement reached prediction");
            setup.f.tickEnd();
            // LocalPlayer#sendPosition sends no movement while neither the position nor the look changes.
            setup.dig(PlayerAction.START_DESTROY_BLOCK, WEST, 1);
            setup.f.tickEnd();

            assertEquals(0, setup.check.getViolations());
        }
    }

    @Test
    void aDigAfterARejectedTickRaysFromThePositionItSent() throws Exception {
        try (var setup = new Setup(BEFORE_WALK, WALK_START_YAW, WALK_START_PITCH)) {
            assertTrue(setup.rejectedMove(WALKED, WALK_START_YAW, WALK_START_PITCH), "the movement reached prediction");
            setup.f.tickEnd();
            setup.dig(PlayerAction.START_DESTROY_BLOCK, WALK_TARGET, 1);
            setup.move(WALKED, WALK_YAW, WALK_PITCH);
            setup.f.tickEnd();

            assertEquals(0, setup.check.getViolations());
        }
    }

    @Test
    void aDigOfAnIdleTickWhoseEndIsRejectedIsJudgedByTheHeldLook() throws Exception {
        try (var setup = new Setup(AT, SOUTH_YAW, 0)) {
            setup.dig(PlayerAction.START_DESTROY_BLOCK, EAST, 1);
            setup.overBudget(true);
            var event =
                    setup.f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue());
            setup.f.listener.processClientTickEndReceive(event, setup.f.player);
            setup.overBudget(false);

            assertTrue(event.isCancelled(), "the tick end was accepted");
            assertEquals(1, setup.check.getViolations());
        }
    }

    private static final class Setup implements AutoCloseable {
        final JavaTickFixture f = new JavaTickFixture();
        final RotationBreak check;
        private final PacketPlayerDigging digging = new PacketPlayerDigging();
        private final DumbTimer timer;

        Setup(Vec3 at, float yaw, float pitch) throws Exception {
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(RotationBreak.class);
            check.setEnabled(true);
            f.player.setExperimentalChecks(true);
            timer = f.player.checkManager.getListener(DumbTimer.class);
            for (BlockPos block : new BlockPos[] {SOUTH, WEST, EAST, WALK_TARGET}) {
                f.player.compensatedWorld.updateBlock(block, BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(at, Vec3.ZERO);
            move(at, yaw, pitch);
            f.tickEnd();
            // MovementGate#insideUnloadedChunk: the client has answered a ping sent after its chunk.
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void dig(PlayerAction action, BlockPos pos, int sequence) {
            var packet = new ServerboundPlayerAction(action, pos, Direction.UP, sequence);
            digging.onPlayerAction(f.event(ServerboundPackets.PLAYER_ACTION, packet), f.player, packet);
        }

        /** Whether the movement was cancelled. */
        boolean move(Vec3 to, float yaw, float pitch) {
            var packet = new ServerboundMovePlayer(to.x, to.y, to.z, yaw, pitch, true, false, true, true);
            var event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
            f.listener.onMovePlayer(event, f.player, packet);
            return event.isCancelled();
        }

        /** A movement DumbTimer rejects; whether it was cancelled before prediction took its position. */
        boolean rejectedMove(Vec3 to, float yaw, float pitch) throws Exception {
            double x = f.player.x;
            double y = f.player.y;
            double z = f.player.z;
            overBudget(true);
            boolean cancelled = move(to, yaw, pitch);
            overBudget(false);
            return cancelled && x == f.player.x && y == f.player.y && z == f.player.z;
        }

        /** DumbTimer#exceedsBacklog as it stands at the first tick past a one-second backlog. */
        void overBudget(boolean over) throws Exception {
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", over ? 1_000_000_000L : -1L);
            JavaTickFixture.setField(
                    DumbTimer.class, timer, "balance", over ? (double) System.nanoTime() : Double.NEGATIVE_INFINITY);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
