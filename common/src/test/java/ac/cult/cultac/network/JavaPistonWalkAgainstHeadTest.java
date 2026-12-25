package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A client holds forward against an east piston that fires, with a slab one block east. The head shoves it 0.51 east
 * and up the slab, and its next travel goes west against the head and steps up that.
 */
class JavaPistonWalkAgainstHeadTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final BlockPos PISTON = new BlockPos(-1, FLOOR_Y, 0);
    private static final float WEST = 90.0F;
    private static final Vec3 PRESSED = new Vec3(0.6F / 2.0F, FLOOR_Y, 0.5);
    private static final double SHOVE = 0.51;

    /**
     * Before 26.2 the shove that steps the client up the slab zeroes its fall, so the first travel requests no y and
     * stops at the head halfway out. The second shove lifts nothing, and the travel after it steps up the head.
     */
    @Test
    void theSecondTravelStepsUpTheHeadBefore26_2() throws Exception {
        try (var f = pressed(ClientVersion.V_1_21_11)) {
            Vec3 at = PRESSED.add(0.5, 0.5, 0);
            accept(f, at, false);
            at = at.add(SHOVE + air(f), 0.5, 0);
            accept(f, at, true);
            walkOn(f, at);
        }
    }

    /** From 26.2 the fall stays, so the first travel steps up the head at once. */
    @Test
    void theFirstTravelStepsUpTheHeadFrom26_2() throws Exception {
        try (var f = pressed(ClientVersion.V_26_2)) {
            Vec3 at = PRESSED.add(SHOVE + air(f), 1.0, 0);
            accept(f, at, true);
            walkOn(f, at);
        }
    }

    /** From 26.3 the packet follows the block entities, so the shove comes alone and the next travel steps up. */
    @Test
    void theTravelAfterTheReportedShoveStepsUpTheHeadFrom26_3() throws Exception {
        try (var f = pressed(ClientVersion.V_26_3)) {
            walkOn(f, steppedUp(f, ClientVersion.V_26_3));
        }
    }

    /**
     * The server's own copy of the shove teleports the client in the way of the head. The client walks west, the head
     * shoves it back, and the next travel steps up the head while the move ends further east, away from the head.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theTravelStepsUpTheHeadThatShovedATeleportedClientBack(ClientVersion version) throws Exception {
        try (var f = teleported(version)) {
            accept(f, SHOVED_BACK.add(stepUp(f), 0.5, 0), true);
            double walked = stepUp(f) * 0.91F + ground(f);
            accept(f, SHOVED_BACK.add(stepUp(f) + walked, 0.5, 0), true);
        }
    }

    private static final Vec3 SHOVED_BACK = PRESSED.add(SHOVE, 0.5, 0);

    /** The travel west off the ground, from the velocity of a step on it. */
    private static double stepUp(JavaTickFixture f) {
        return ground(f) * (0.6F * 0.91F) + air(f);
    }

    /** The client teleported to {@link #SHOVED_BACK} that has walked one step west; the next pass shoves it back. */
    private static JavaTickFixture teleported(ClientVersion version) throws Exception {
        var f = pressed(version, false);
        f.playerPosition(SHOVED_BACK, Vec3.ZERO, Set.of());
        f.player.xRot = WEST;
        accept(f, SHOVED_BACK.add(ground(f), 0, 0), false);
        return f;
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLongerWalkAfterTheStepFlags(ClientVersion version) throws Exception {
        try (var f = pressed(version)) {
            Vec3 at = steppedUp(f, version);
            assertRejected(f.tick(at.add(air(f) * 0.91F + ground(f) - 0.01, 0, 0), true), "Speed");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiseAboveTheHeadFlags(ClientVersion version) throws Exception {
        try (var f = pressed(version)) {
            if (version == ClientVersion.V_1_21_11) accept(f, PRESSED.add(0.5, 0.5, 0), false);
            Vec3 at = version == ClientVersion.V_1_21_11
                    ? PRESSED.add(0.5 + SHOVE + air(f), 1.05, 0)
                    : PRESSED.add(SHOVE + air(f), 1.05, 0);
            assertFalse(f.tick(at, true).getFlags().isEmpty());
        }
    }

    /**
     * The shove lifts the client up the slab, and a travel steps up from there onto the head only where it meets it.
     * {@code away} is how far east of the shove's end the move ends.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, 0.55, 0", "V_1_21_11, 0.6, 0", "V_1_21_11, 0.8, 0", "V_1_21_11, 0.8, -0.02", "V_1_21_11, 1.0, 0.02",
        "V_26_2, 0.55, 0", "V_26_2, 0.6, 0", "V_26_2, 0.8, 0", "V_26_2, 0.8, -0.02", "V_26_2, 1.0, 0.02"
    })
    void aRiseFromTheSlabWithoutTheHeadFlags(ClientVersion version, double rise, double away) throws Exception {
        for (boolean keys : new boolean[] {true, false}) {
            for (boolean onGround : new boolean[] {true, false}) {
                try (var f = pressed(version)) {
                    if (!keys) f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
                    PredictionResult risen = f.tick(PRESSED.add(SHOVE + away, rise, 0), onGround);
                    assertFalse(risen.getFlags().isEmpty(), keys + " " + onGround + " " + describe(risen));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theClientRestsOnTheSlabItWasShovedUp(ClientVersion version) throws Exception {
        try (var f = pressed(version)) {
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            accept(f, PRESSED.add(0.5, 0.5, 0), version != ClientVersion.V_1_21_11);
        }
    }

    private static Vec3 steppedUp(JavaTickFixture f, ClientVersion version) {
        Vec3 at = PRESSED;
        if (version == ClientVersion.V_1_21_11) {
            at = at.add(0.5, 0.5, 0);
            accept(f, at, false);
            at = at.add(SHOVE + air(f), 0.5, 0);
        } else if (version == ClientVersion.V_26_3) {
            at = at.add(SHOVE, 0.5, 0);
            accept(f, at, false);
            at = at.add(air(f), 0.5, 0);
        } else {
            at = at.add(SHOVE + air(f), 1.0, 0);
        }
        accept(f, at, true);
        return at;
    }

    /** The walk west along the head, which starts from the velocity of the travel that stepped up. */
    private static void walkOn(JavaTickFixture f, Vec3 at) {
        double walked = air(f) * 0.91F + ground(f);
        for (int tick = 0; tick < 3; tick++) {
            at = at.add(walked, 0, 0);
            accept(f, at, true);
            walked = walked * (0.6F * 0.91F) + ground(f);
        }
    }

    private static void accept(JavaTickFixture f, Vec3 at, boolean onGround) {
        PredictionResult result = f.tick(at, onGround);
        assertTrue(exact(result), at + " " + describe(result));
    }

    private static double air(JavaTickFixture f) {
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, WEST).x;
    }

    private static double ground(JavaTickFixture f) {
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, WEST).x;
    }

    /** The client pressed against a piston that fires; its next packet carries the first shove. */
    private static JavaTickFixture pressed(ClientVersion version) throws Exception {
        return pressed(version, version != ClientVersion.V_26_3);
    }

    /** With {@code ticked}, the tick of the first block-entity pass has ended, and its packet carried no shove. */
    private static JavaTickFixture pressed(ClientVersion version, boolean ticked) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(PISTON, piston);
        for (int x = 1; x <= 5; x++) {
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(x, FLOOR_Y, 0),
                    registry.block("minecraft:smooth_stone_slab").defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.xRot = WEST;
        f.input(FORWARD);
        f.place(PRESSED, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        accept(f, PRESSED, true);
        JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, Direction.EAST.get3DDataValue(), piston);
        if (ticked) accept(f, PRESSED, true);
        return f;
    }
}
