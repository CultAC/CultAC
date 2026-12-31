package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/** Where the computed piston pass is not the shove of a move. */
class JavaPistonComputedShoveTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 SHOVE = new Vec3(0.51, 0, 0);
    // The box touches the block an east piston pushes.
    private static final Vec3 AT = new Vec3(1.0 + (double) (0.6F / 2.0F), FLOOR_Y, -0.2);

    /**
     * Entity#move applies Entity#stuckSpeedMultiplier to the travel and not to a MoverType.PISTON move. A block pushed
     * down on the head of a client that sinks through powder snow adds its whole shove to the fall, which is 1.5 times
     * the velocity, and the shove the engine takes out of the move is that one.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aShoveInPowderSnowIsNotScaled(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            BlockPos base = new BlockPos(0, FLOOR_Y + 5, 0);
            int piston = piston(f, base, Direction.DOWN);
            for (int y = 0; y < 4; y++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(1, FLOOR_Y + y, 0), BlockIds.POWDER_SNOW.defaultState());
            }
            settle(f);
            double sink = 1.5 * JavaTickFixture.RESTING_Y;
            // The feet are in the powder snow, and the head is .125 inside the block's way of the first pass.
            Vec3 at = new Vec3(1.1, FLOOR_Y + 3.625 - (double) 1.8F, 0.5);
            // The travel into the snow is not slowed, so only the one after it ends the fall.
            double entry = -0.01, slowed = 1.5 * (entry - 0.08) * (double) 0.98F;
            f.place(at.add(0, -sink - slowed - entry, 0), new Vec3(0, entry, 0));
            accept(f, at.add(0, -sink - slowed, 0), false);
            accept(f, at.add(0, -sink, 0), false);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.DOWN.get3DDataValue(), piston);
            accept(f, at, false);
            Vec3 shove = f.player.compensatedWorld.pistons.unreportedMovement(at);
            assertEquals(-0.135, shove.y, 1.0E-6);
            PredictionResult shoved = accept(f, at.add(0, shove.y + sink, 0), false);
            // The trace is in the target's space, the move divided by the multiplier.
            Vec3 traced = shoved.getValidMovements().getClosestTrace().collisionBaseOffset();
            assertEquals(shove.y / 1.5, traced.y, 1.0E-6);
        }
    }

    /** The pass moved the client from its last reported position, so it says nothing about a move from another. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theShoveBelongsToTheMoveFromWhereThePassStarted(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            var pistons = f.player.compensatedWorld.pistons;
            Vec3 shove = pistons.unreportedMovement(AT);
            assertEquals(0, shove.distanceTo(SHOVE), 1.0E-9);
            f.move(AT.add(SHOVE), true);
            assertNull(pistons.unreportedMovement(AT.add(SHOVE)));
        }
    }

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

    /** A client a pass leaves where it stood starts the next travel with the Entity#onGround of its last one. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientWithoutTheSidewaysShoveWalksOnTheGround(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            var forward = new ServerboundPlayerInput(true, false, false, false, false, false, false);
            f.input(forward);
            f.player.xRot = 180.0F;
            double step = ClientMoveInput.of(f, forward, 1.0F, 0.1F, 180.0F).z;
            accept(f, AT.add(0, 0, step), true);
        }
    }

    /** A server teleport after the pass replaces where it left the client, whose sneaking steps keep their speed. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aTeleportedClientSneaksOnWithItsOwnSpeed(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            Vec3 at = AT.add(SHOVE);
            accept(f, at, true);
            // The second pass is the block's last.
            f.playerPosition(at, Vec3.ZERO, Set.of());
            var sneak = new ServerboundPlayerInput(true, false, false, false, false, true, false);
            f.input(sneak);
            f.player.xRot = -90.0F;
            f.player.isSneaking = true;
            double air = ClientMoveInput.of(f, sneak, 0.3F, 0.02F, -90.0F).x;
            at = at.add(air, 0, 0);
            PredictionResult step = accept(f, at, false);
            assertEquals(0.0, step.getPositionOnlyDelta().x, "the step is the client's own");
            accept(f, at.add(air * 0.91F + air, 0, 0), true);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_26_3, false, 1.01, true",
        "V_26_3, false, 1.02, false",
        "V_26_3, false, 1.011, false",
        "V_26_2, false, 1.01, false",
        "V_26_4, false, 1.01, true",
        "V_26_4, false, 1.011, false",
        "V_26_3, true, 1.01, true",
        "V_26_3, true, 1.011, false",
        "V_26_3, true, 1.52, false"
    })
    void stepsOntoTheRisingBlockBeforeItPushes(
            ClientVersion client, boolean seam, double rise, boolean legal) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            BlockPos base = new BlockPos(0, FLOOR_Y - 2, 1);
            int piston = piston(f, base, Direction.UP);
            BlockPos neighbor = base.relative(Direction.EAST);
            if (seam) piston(f, neighbor, Direction.UP);
            settle(f);
            Vec3 at = new Vec3(seam ? 0.9 : 0.5, FLOOR_Y, 0.65);
            f.place(at, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            accept(f, at, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
            if (seam) JavaPistonSlimeLaunchTest.blockEvent(f, neighbor, 0, Direction.UP.get3DDataValue(), piston);
            accept(f, at, true);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            Vec3 to = at.add(0, rise, 0.1F * 0.98F);
            if (legal) {
                PredictionResult result = accept(f, to, false);
                assertEquals(0.51, result.getPositionOnlyDelta().y, 1.0E-7);
            } else {
                assertRejected(f.tick(to, false), "VerticalOffset");
            }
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
