package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client tick whose movement the timer rejects still ran on the client: Minecraft#tick runs Minecraft#pick and
 * handleKeybinds before ClientLevel#tickEntities moves the player, so the next tick's use-on is picked from the
 * position that movement carried, and the rejected tick's own from the position before it.
 */
class RotationPlaceRejectedTickTest {
    // RotationBreakRejectedTickTest's walk: the look hits the block from WALKED only.
    private static final Vec3 BEFORE_WALK = new Vec3(0.47985051580859, FLOOR_Y, 0.81884542428588);
    private static final Vec3 WALKED = new Vec3(0.63143521181032, FLOOR_Y, 0.94494961128746);
    private static final BlockPos WALK_TARGET = new BlockPos(-1, FLOOR_Y, 1);
    private static final float WALK_START_YAW = -2056.1487f;
    private static final float WALK_START_PITCH = 44.237926f;
    private static final float WALK_YAW = -2075.2717f;
    private static final float WALK_PITCH = 45.714138f;

    @Test
    void aUseOnAfterARejectedTickRaysFromThePositionItSent() throws Exception {
        try (var setup = new Setup(BEFORE_WALK, WALK_START_YAW, WALK_START_PITCH)) {
            assertTrue(setup.rejectedMove(WALKED, WALK_START_YAW, WALK_START_PITCH), "the movement reached prediction");
            setup.f.tickEnd();
            setup.useOn(WALK_TARGET, 1);
            setup.move(WALKED, WALK_YAW, WALK_PITCH);
            setup.f.tickEnd();

            assertEquals(0, setup.check.getViolations());
        }
    }

    @Test
    void aUseOnOfARejectedTickRaysFromThePositionBeforeItsMovement() throws Exception {
        try (var setup = new Setup(BEFORE_WALK, WALK_START_YAW, WALK_START_PITCH)) {
            setup.useOn(WALK_TARGET, 1);
            assertTrue(setup.rejectedMove(WALKED, WALK_YAW, WALK_PITCH), "the movement reached prediction");
            setup.f.tickEnd();

            assertEquals(1, setup.check.getViolations());
        }
    }

    private static final class Setup implements AutoCloseable {
        final JavaTickFixture f = new JavaTickFixture();
        final RotationPlace check;
        private final DumbTimer timer;

        Setup(Vec3 at, float yaw, float pitch) throws Exception {
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(RotationPlace.class);
            check.setEnabled(true);
            timer = f.player.checkManager.getListener(DumbTimer.class);
            f.player.compensatedWorld.updateBlock(WALK_TARGET, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.place(at, Vec3.ZERO);
            move(at, yaw, pitch);
            f.tickEnd();
            // MovementGate#insideUnloadedChunk: the client has answered a ping sent after its chunk.
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void useOn(BlockPos against, int sequence) {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, against, Direction.UP, new Vec3d(0.5, 1.0, 0.5), false, false, sequence);
            f.listener.onUseItemOn(f.event(ServerboundPackets.USE_ITEM_ON, packet), f.player, packet);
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
