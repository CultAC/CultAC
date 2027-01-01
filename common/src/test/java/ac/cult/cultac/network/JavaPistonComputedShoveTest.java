package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Locale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Where the computed piston pass is not the shove of a move. */
class JavaPistonComputedShoveTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final Vec3 SHOVE = new Vec3(0.51, 0, 0);

    // The box touches the block an east piston pushes.
    private static final Vec3 AT = new Vec3(1.0 + (double) (0.6F / 2.0F), FLOOR_Y, -0.2);

    /** Entity#collide steps up only onto a collision shape, and none is in the way of a client shoved along a floor. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,0.1,true", "V_1_21_11,0.3,true", "V_1_21_11,0.5,true", "V_1_21_11,0.6,true",
        "V_1_21_11,0.1,false", "V_1_21_11,0.42,false", "V_1_21_11,0.6,false",
        "V_26_1,0.3,true", "V_26_1,0.6,true", "V_26_1,0.6,false",
        "V_26_2,0.1,true", "V_26_2,0.3,true", "V_26_2,0.5,true", "V_26_2,0.6,true",
        "V_26_2,0.1,false", "V_26_2,0.42,false", "V_26_2,0.6,false"
    })
    void aRiseWithNothingToStepOnFlags(ClientVersion version, double rise, boolean onGround) throws Exception {
        try (var f = shoved(version)) {
            assertRejected(f.tick(AT.add(SHOVE).add(0, rise, 0), onGround), "VerticalOffset");
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_3", "V_26_4"})
    void aRestingPistonGivesNoPushAfterTheStep(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            piston(f, new BlockPos(0, FLOOR_Y - 2, 1), Direction.UP);
            settle(f);
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.65);
            f.place(at, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            accept(f, at, true);
            accept(f, at, true);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            assertRejected(f.tick(at.add(0, 1.01, 0.1F * 0.98F), false), "VerticalOffset");
        }
    }

    /** The client standing at {@link #AT} at the end of the tick whose block-entity pass shoves it. */
    private static JavaTickFixture shoved(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        BlockPos base = new BlockPos(-1, FLOOR_Y, 0);
        int piston = piston(f, base, Direction.EAST);
        settle(f);
        f.place(AT, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        accept(f, AT, true);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
        accept(f, AT, true);
        return f;
    }

    /** A piston at {@code base} with a block in front of it; its state. */
    private static int piston(JavaTickFixture f, BlockPos base, Direction facing) {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(
                registry.block("minecraft:piston").defaultState(),
                "facing",
                facing.name().toLowerCase(Locale.ROOT));
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(base.relative(facing), BlockIds.STONE.defaultState());
        return piston;
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(NONE);
    }

    private static PredictionResult accept(JavaTickFixture f, Vec3 at, boolean onGround) {
        PredictionResult result = f.tick(at, onGround);
        assertTrue(exact(result), at + " " + describe(result));
        return result;
    }
}
