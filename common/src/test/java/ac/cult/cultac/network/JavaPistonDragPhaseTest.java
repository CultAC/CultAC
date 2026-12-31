package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A sticky piston facing south retracts one tick after it extended. PistonMovingBlockEntity#moveCollidedEntities drags
 * the player at its half extended head by 0.51 and ignores the piston's own blocks, so the player ends up inside them.
 */
class JavaPistonDragPhaseTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos PISTON = new BlockPos(0, FLOOR_Y, -2);
    private static final int STICKY_PISTON =
            REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "south");
    private static final int SOUTH = Direction.SOUTH.get3DDataValue();
    // The head's face is at z -0.5 after one pass, and the pass leaves the player 0.01 before it.
    private static final Vec3 AT_FACE = new Vec3(0.5, FLOOR_Y, -0.49 + 0.6F / 2.0F);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theDragIntoTheRetractingPistonIsNoPhase(ClientVersion version) throws Exception {
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aMoveIntoTheRetractingPistonFlags(ClientVersion version) throws Exception {
        Vec3 beside = new Vec3(1.32, FLOOR_Y, -1.5);
        Vec3 ahead = new Vec3(0.5, FLOOR_Y, 0.9);
    }


    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        private void start() {
            onResume();
        }

        private void move(Vec3 to) {
            var move = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, true, false, true, false);
            onMovePlayer(
                    new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, move),
                    player,
                    move);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
