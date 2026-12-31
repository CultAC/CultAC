package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Entity#move ends Entity#stuckSpeedMultiplier with a zeroed deltaMovement for MoverType.PISTON too. A client a piston
 * shoves in a cobweb has no fall left for its next travel, which then meets no floor and reports that it is off the
 * ground while it stands.
 */
class JavaPistonShoveInWebTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 AT = new Vec3(-0.137, FLOOR_Y, 0.4);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theTravelAfterTheShoveMeetsNoFloor(ClientVersion version) throws Exception {
        for (boolean piston : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                BlockPos base = new BlockPos(2, FLOOR_Y + 1, 0);
                int state = REGISTRY.with(
                        REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "west");
                f.player.compensatedWorld.updateBlock(base, state);
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(1, FLOOR_Y + 1, 0), REGISTRY.block("minecraft:stone").defaultState());
                for (int x = -2; x <= 0; x++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y, 0), REGISTRY.block("minecraft:cobweb").defaultState());
                }
                for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                f.place(AT, new Vec3(0, -0.08 * (double) 0.98F, 0));
                f.player.onGround = f.player.lastOnGround = true;
                f.player.xRot = f.player.yRot = 0.0F;
                assertExact(f.tick(AT, true));
                assertExact(f.tick(AT, true));

                f.input(FORWARD);
                // WebBlock#entityInside; a travel through it keeps no speed.
                Vec3 step = new Vec3(0, 0, ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 0.0F).z * 0.25);
                if (piston) JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), state);
                Vec3 at = AT.add(step);
                assertExact(f.tick(at, true));
                at = at.add(step);
                assertExact(f.tick(at, true));

                if (!piston) {
                    assertGroundSpoof(f.tick(at.add(step), false));
                    continue;
                }
                // The shove cleared the ground, so the input is the one of the air.
                Vec3 airStep = new Vec3(0, 0, ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F).z * 0.25);
                at = new Vec3(0.0 - (double) (0.6F / 2.0F) - 0.01, at.y, at.z + airStep.z);
                assertExact(f.tick(at, false));
                // Its fall starts again and meets the floor.
                at = at.add(airStep);
                assertExact(f.tick(at, true));
                assertGroundSpoof(f.tick(at.add(step), false));
            }
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static void assertGroundSpoof(PredictionResult result) {
        assertTrue(result.hasFlag(NoFallPseudo.class), describe(result));
    }
}
