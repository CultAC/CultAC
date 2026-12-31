package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A piston pushes a client against a boat .2 beside it. Entity#collide steps a client on the ground up in any
 * Entity#move, and a boat is lower than its step, so the push ends on the boat and off the ground.
 */
class JavaPistonStepOntoABoatTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 AT = new Vec3(1.0 + (double) (0.6F / 2.0F), FLOOR_Y, 0.5);
    private static final double BOAT_HEIGHT = 0.5625F;

    /**
     * Before 26.2 the step also ends the fall. The next travel comes with the push, and Entity#push of the near boat
     * presses the client back against the block, .01 behind it. From 26.3 the packet precedes that travel.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_11,0.5", "V_26_1,0.5", "V_26_3,0.51", "V_26_4,0.51"})
    void thePushStepsTheClientOntoTheBoat(ClientVersion version, double pushed) throws Exception {
        try (var f = pushedAgainstABoat(version)) {
            PredictionResult stepped = f.tick(AT.add(pushed, BOAT_HEIGHT, 0), false);
            assertTrue(exact(stepped), "stepped " + describe(stepped));
        }
    }

    /** The push ends .005 over the boat, and the travel back against the block takes the client off its edge. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11", "V_26_1"})
    void theTravelTakesTheClientBackOffTheBoat(ClientVersion version) throws Exception {
        try (var f = pushedAgainstABoat(version, 0.505, 0.0)) {
            f.player.xRot = 90.0F;
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            PredictionResult stepped = f.tick(AT.add(0.5, BOAT_HEIGHT, 0), false);
            assertTrue(exact(stepped), "stepped " + describe(stepped));
        }
    }

    /** The push steps onto the slab first, and the boat that lies on it ends the push. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11", "V_26_1"})
    void theBoatEndsAPushThatSteppedOntoASlab(ClientVersion version) throws Exception {
        try (var f = pushedAgainstABoat(version, 0.45, 0.5)) {
            PredictionResult stepped = f.tick(AT.add(0.45, 0.5, 0), false);
            assertTrue(exact(stepped), "stepped " + describe(stepped));
        }
    }

    /** The push ends on the boat and nowhere else. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,0.1,false", "V_1_21_11,0.42,false", "V_1_21_11,0.6,false", "V_1_21_11,0.8,false",
        "V_1_21_11,0.8,true", "V_26_1,0.1,false", "V_26_1,0.42,false", "V_26_1,0.6,false", "V_26_1,0.8,false",
        "V_26_1,0.8,true", "V_26_3,0.8,false", "V_26_4,0.8,false"
    })
    void aRiseBesideTheBoatFlags(ClientVersion version, double rise, boolean onGround) throws Exception {
        try (var f = pushedAgainstABoat(version)) {
            PredictionResult risen = f.tick(AT.add(0.5, rise, 0), onGround);
            assertFalse(risen.getFlags().isEmpty(), describe(risen));
        }
    }

    /** The client standing between the block and the boat; its next packet carries the push. */
    private static JavaTickFixture pushedAgainstABoat(ClientVersion version) throws Exception {
        return pushedAgainstABoat(version, 0.2, 0.0);
    }

    /** With the boat {@code gap} beside the client, on a slab when it lies {@code height} above the floor. */
    private static JavaTickFixture pushedAgainstABoat(ClientVersion version, double gap, double height)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(-1, FLOOR_Y, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(base.relative(Direction.EAST), BlockIds.STONE.defaultState());
        if (height > 0.0) {
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(2, FLOOR_Y, 0),
                    registry.block("minecraft:smooth_stone_slab").defaultState());
        }
        double beside = (double) (0.6F / 2.0F) + gap + (double) (1.375F / 2.0F);
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.OAK_BOAT, AT.add(beside, height, 0), 0, 0, 0);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(NONE);
        f.place(AT, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        PredictionResult still = f.tick(AT, true);
        assertTrue(exact(still), "still " + describe(still));
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
        if (version.isOlderThan(ClientVersion.V_26_3)) {
            PredictionResult before = f.tick(AT, true);
            assertTrue(exact(before), "before " + describe(before));
        }
        return f;
    }
}
