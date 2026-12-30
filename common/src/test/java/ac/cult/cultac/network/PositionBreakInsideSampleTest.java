package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.breaking.PositionBreakA;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * VoxelShape#clip reports an inside hit when the point 0.001 of the way along the pick ray is in the
 * outline, with the face opposite the view's dominant axis. An eye just south of a cobweb looking
 * mostly west can therefore legally START on its EAST face.
 */
class PositionBreakInsideSampleTest {
    private static final BlockPos CELL = new BlockPos(0, 63, 0);
    private static final double EYE = 1.62;
    private static final int SCAFFOLDING = state("scaffolding", "bottom", "false");
    /** Full above half height, open at north below it. */
    private static final int STAIRS =
            DataTables.defaults().registry().with(state("stone_brick_stairs", "half", "top"), "facing", "south");

    private static int state(String block, String property, String value) {
        var blocks = DataTables.defaults().registry();
        return blocks.with(blocks.block("minecraft:" + block).defaultState(), property, value);
    }

    @BeforeAll
    static void registerVerboseTags() {
        VerboseCodecs.ensureRegistered();
    }

    /** The captured boundary: the eye is 0.0002586 past the movement threshold, the 0.0045 sample is inside. */
    @Test
    void anEyeWhoseRaySampleEntersTheBlockMayHitTheFaceOppositeItsView() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new Fixture()) {
            f.startOnEastFaceFrom(1.0 + 0.0002 + 0.0002586);
            assertEquals(0, f.check.getViolations());
        }
    }

    @Test
    void anEyeBeyondTheRaySampleStillCannotHitTheFarFace() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new Fixture()) {
            f.startOnEastFaceFrom(1.0 + 0.0002 + 0.0046);
            assertEquals(1, f.check.getViolations());
        }
    }

    /** The top slab of a scaffolding, one of the boxes of its outline, holds the eye. */
    @Test
    void anEyeInsideOneBoxOfAnOutlineMayHitAnyFace() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new Fixture()) {
            f.start(SCAFFOLDING, 0.62, 63.92, 0.66, Direction.UP);
            assertEquals(0, f.check.getViolations());
            f.start(STAIRS, 0.3, 63.62, 0.8, Direction.UP);
            assertEquals(0, f.check.getViolations());
        }
    }

    @Test
    void anEyeInTheOpenPartOfAnOutlineCannotHitTheFaceAboveIt() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new Fixture()) {
            f.start(STAIRS, 0.3, 63.3, 0.2, Direction.UP);
            assertEquals(1, f.check.getViolations());
        }
    }

    /** Minecraft#startAttack digs the water a click of the same tick left of a seagrass, on the face that click hit. */
    @Test
    void theWaterAnInstantBreakLeftHasNoFaceToJudge() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new Fixture()) {
            f.start(BlockIds.WATER.defaultState(), -0.2, 63.5, 0.08, Direction.NORTH);
            assertEquals(0, f.check.getViolations());
            f.start(BlockIds.COBWEB.defaultState(), -0.2, 63.5, 0.08, Direction.NORTH);
            assertEquals(1, f.check.getViolations());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final RecordReceiveFixture record = new RecordReceiveFixture(ProtocolVersion.MODEL);
        final CultPlayer player = record.player;
        final PositionBreakA check;

        Fixture() {
            record.user.bind(mock(PlatformPlayer.class));
            check = player.checkManager.getCheck(PositionBreakA.class);
        }

        /** No position packet arrived, so the eye box is widened by the 0.0002 movement threshold. */
        void startOnEastFaceFrom(double z) {
            start(BlockIds.COBWEB.defaultState(), 0.5, 62.0 + EYE, z, Direction.EAST);
        }

        void start(int block, double x, double eyeY, double z, Direction face) {
            player.x = x;
            player.y = eyeY - EYE;
            player.z = z;
            var action = PlayerAction.START_DESTROY_BLOCK;
            player.checkManager.dispatchEarlyReceive(new PacketReceiveEvent<>(
                    player.user,
                    ConnectionPhase.PLAY,
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(action, CELL, face, 1)));
            player.checkManager.onBlockBreak(new BlockBreak(
                    player,
                    CELL,
                    face,
                    face.ordinal(),
                    action,
                    1,
                    block));
        }

        @Override
        public void close() {
            record.close();
        }
    }
}
