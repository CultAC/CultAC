package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * LivingEntity#aiStep ends a tick with Entity#applyEffectsFromBlocks, where a column under air adds 0.1 to the y that
 * LivingEntity#travel left, and starts the next one by zeroing a y under 0.003. A travel that leaves 0.002957 in an
 * upward column therefore rises 0.102957.
 */
class JavaBubbleColumnThresholdTest {
    private static final double LEFT_BY_TRAVEL = 0.002957;
    private static final double TRAVELLED = (LEFT_BY_TRAVEL + 0.005) / 0.8F;

    static Stream<Arguments> versions() {
        return Stream.of(
                Arguments.of(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11),
                Arguments.of(ProtocolVersion.MODEL, ClientVersion.V_26_3));
    }

    @ParameterizedTest
    @MethodSource("versions")
    void theColumnPushesTheVelocityTheThresholdWouldZero(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        try (var f = surfaceColumn(protocol, client)) {
            Vec3 at = travelled(f);
            PredictionResult result = f.tick(at.add(0, 0.1 + LEFT_BY_TRAVEL, 0), false);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @MethodSource("versions")
    void aRiseByThePushAloneFlags(ProtocolVersion protocol, ClientVersion client) throws Exception {
        try (var f = surfaceColumn(protocol, client)) {
            Vec3 at = travelled(f);
            assertRejected(f.tick(at.add(0, 0.1, 0), false), "VerticalOffset");
        }
    }

    private static Vec3 travelled(JavaTickFixture f) {
        Vec3 at = new Vec3(0.5, FLOOR_Y + 0.3 + TRAVELLED, 0.5);
        PredictionResult result = f.tick(at, false);
        assertTrue(exact(result), describe(result));
        return at;
    }

    private static JavaTickFixture surfaceColumn(ProtocolVersion protocol, ClientVersion client) throws Exception {
        var f = new JavaTickFixture(protocol, client);
        // Water on every side of the column block leaves it no current.
        f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y, 2));
        int up = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), up);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.5, FLOOR_Y + 0.3, 0.5), new Vec3(0, TRAVELLED, 0));
        // Looking up, no swim pull lowers the rise.
        f.player.xRot = 0;
        f.player.yRot = -90;
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        return f;
    }
}
