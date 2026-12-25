package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client walks along a wall it also presses into while a piston head shoves it the way it walks. The shove ends on
 * the head's face whatever the walk was, Entity#move(PISTON) keeps deltaMovement and clears Entity#onGround, and the
 * travel after it starts from the walk.
 */
class JavaPistonShoveAlongWallTest {
    private static final ServerboundPlayerInput FORWARD_RIGHT =
            new ServerboundPlayerInput(true, false, false, true, false, false, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    private static final double START_X = 0.25;
    private static final double START_Z = 0.5;
    /** The travel the head does not reach ends at a rounding error of these from the start and the key input. */
    private static final List<Vec3> VELOCITIES = Stream.of(-0.02, -0.03, -0.04, -0.05, -0.06, -0.07, -0.08)
            .map(x -> new Vec3(x, FALL, 0.09))
            .toList();

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void theWalkInsideTheShoveCarries(ClientVersion version) throws Exception {
        for (Vec3 velocity : VELOCITIES) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                Vec3 shoved = shove(f, velocity);
                PredictionResult walked = f.tick(shoved.add(carry + air(f).x, 0, 0), true);
                assertTrue(exact(walked), velocity.x + " walked " + describe(walked));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLongerWalkAfterTheShoveFlags(ClientVersion version) throws Exception {
        for (Vec3 velocity : VELOCITIES) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                Vec3 shoved = shove(f, velocity);
                PredictionResult walked = f.tick(shoved.add(carry + air(f).x - 0.01, 0, 0), true);
                assertFalse(walked.getFlags().isEmpty(), velocity.x + " walked " + describe(walked));
            }
        }
    }

    private double carry;

    /** Plays the travel the head's first pass does not reach and the one its second pass shoves. */
    private Vec3 shove(JavaTickFixture f, Vec3 velocity) throws Exception {
        BlockPos base = new BlockPos(1, FLOOR_Y + 1, 0);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "west");
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int x = -4; x <= 4; x++) {
            for (int y = 0; y < 2; y++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + y, 1), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(new Vec3(START_X, FLOOR_Y, START_Z), velocity);
        f.player.onGround = f.player.lastOnGround = true;
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), piston);

        f.input(FORWARD_RIGHT);
        Vec3 input = ClientMoveInput.of(f, FORWARD_RIGHT, 1.0F, 0.1F, 0.0F);
        double travel = velocity.x + input.x;
        Vec3 at = new Vec3(START_X + travel, FLOOR_Y, START_Z + velocity.z + input.z);
        PredictionResult away = f.tick(at, true);
        assertTrue(exact(away), "away " + describe(away));

        travel = travel * GROUND_FRICTION + input.x;
        double end = at.x + travel;
        at = new Vec3(end - (end + HALF_WIDTH + 0.01), FLOOR_Y, 1.0 - HALF_WIDTH);
        PredictionResult shoved = f.tick(at, false);
        assertTrue(exact(shoved), "shoved " + describe(shoved));
        carry = travel * GROUND_FRICTION;
        return at;
    }

    private static Vec3 air(JavaTickFixture f) {
        return ClientMoveInput.of(f, FORWARD_RIGHT, 1.0F, 0.02F, 0.0F);
    }
}
