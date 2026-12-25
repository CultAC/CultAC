package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A client at rest in the air. LocalPlayer#travel moves it by its deltaMovement of zero before it applies gravity, so
 * its first tick sends no movement and the second one falls, whether or not a timer check accepts the first one's end.
 */
class RejectedSilentTickTest {
    private static final double FIRST_FALL = -0.08 * (double) 0.98F;
    private static final double SECOND_FALL = (FIRST_FALL - 0.08) * (double) 0.98F;
    private static final Vec3 AIR = new Vec3(0.5, FLOOR_Y + 40, 0.5);
    private static final Vec3 FLOOR = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos FACE = new BlockPos(0, FLOOR_Y - 1, 0);

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false", "V_26_2,false", "V_26_3,false",
        "V_1_21_11,true", "V_26_2,true", "V_26_3,true"
    })
    void aClientTheServerStoppedInTheAirFalls(ClientVersion version, boolean rejects) throws Exception {
        try (var f = inTheAir(version)) {
            f.place(AIR.add(0, 0.1, 0), new Vec3(0, -0.1, 0));
            assertExact("falls", f.tick(AIR, false));
            // LocalPlayer#sendPosition sends any other place than the one it last sent.
            f.playerPosition(AIR, Vec3.ZERO, Set.of());
            end(f, rejects);
            Vec3 at = AIR.add(0, FIRST_FALL, 0);
            assertExact("falls again", f.tick(at, false));
            assertExact("falls on", f.tick(at.add(0, SECOND_FALL, 0), false));
        }
    }

    /** A piston lifts the client under a ceiling, which leaves it there with no fall after its second pass. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11,false", "V_26_2,false", "V_1_21_11,true", "V_26_2,true"})
    void aClientAPistonHeldBelowACeilingFalls(ClientVersion version, boolean rejects) throws Exception {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var world = f.player.compensatedWorld;
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    world.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
                    world.updateBlock(new BlockPos(x, FLOOR_Y + 2, z), BlockIds.STONE.defaultState());
                }
            }
            world.updateBlock(FACE, piston);
            f.place(FLOOR, new Vec3(0, FIRST_FALL, 0));
            f.player.onGround = f.player.lastOnGround = true;
            assertExact("stands", f.tick(FLOOR, true));
            JavaPistonSlimeLaunchTest.blockEvent(f, FACE, 0, Direction.UP.get3DDataValue(), piston);
            f.tickEnd();
            double lift = 2.0 - (double) 1.8F;
            assertExact("lifted", f.tick(FLOOR.add(0, lift, 0), false));
            end(f, rejects);
            assertExact("falls", f.tick(FLOOR.add(0, lift + FIRST_FALL, 0), false));
            assertExact("lands", f.tick(FLOOR, true));
        }
    }

    /**
     * The engine landed the client and its report left it in the air over that floor. The server then stops it: its
     * next tick is at rest, and the one after it falls.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false", "V_26_2,false", "V_26_3,false",
        "V_1_21_11,true", "V_26_2,true", "V_26_3,true"
    })
    void aClientStoppedOverTheFloorItsReportLeftFalls(ClientVersion version, boolean rejects) throws Exception {
        try (var f = inTheAir(version)) {
            Vec3 above = FLOOR.add(0, 0.2, 0);
            f.place(FLOOR.add(0, 0.3, 0), new Vec3(0, -0.4, 0));
            f.tick(above, false);
            assertEquals(DesyncStatus.FALSE, f.player.checkManager.getSimulationProcessor().getLastOnGround());
            int proof = f.velocity(Vec3.ZERO);
            f.pongThrough(Math.max(proof, f.player.lastTransactionSent.get()));
            end(f, rejects);
            assertExact("falls", f.tick(above.add(0, FIRST_FALL, 0), false));
            assertExact("lands", f.tick(FLOOR, true));
        }
    }

    /** The same client, whose next movement lands it: the rejected tick before it moved nothing. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aClientItsReportLeftOverTheFloorLandsAfterARejectedTick(ClientVersion version) throws Exception {
        try (var f = inTheAir(version)) {
            f.place(FLOOR.add(0, 0.05, 0), new Vec3(0, -0.4, 0));
            f.tick(FLOOR.add(0, 0.02, 0), false);
            end(f, true);
            assertEquals(DesyncStatus.FALSE, f.player.checkManager.getSimulationProcessor().getLastOnGround());
            assertExact("lands", f.tick(FLOOR, true));
        }
    }

    /** A client whose teleports read the world the platform player is in. */
    private static JavaTickFixture inTheAir(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        return f;
    }

    /** A hovering client leaves flight in a tick that moves nothing: before its travel or after it, by its version. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aHoveringClientThatStopsFlyingGoesOnAsAfterAnAcceptedTick(ClientVersion version) throws Exception {
        for (boolean shift : new boolean[] {false, true}) {
            for (double move : new double[] {FIRST_FALL, FIRST_FALL + SECOND_FALL}) {
                boolean[] explained = new boolean[2];
                Pose[] pose = new Pose[2];
                for (int twin = 0; twin < 2; twin++) {
                    try (var f = inTheAir(version)) {
                        f.player.packetStateData.playerLoadedIntoLevel = true;
                        f.place(AIR, Vec3.ZERO);
                        CreativeFlightTest.grantFlight(f, true);
                        f.tick(AIR.add(0, 0, 0.001), false);
                        f.playerPosition(AIR.add(0, 0, 0.001), Vec3.ZERO, Set.of());
                        f.tickEnd();
                        if (shift) f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
                        f.abilities(false);
                        end(f, twin == 1);
                        pose[twin] = f.player.pose;
                        explained[twin] = f.tick(AIR.add(0, move, 0.001), false).getOffset() < 1.0E-7;
                    }
                }
                String when = version + " move " + move + " shift " + shift;
                assertEquals(shift ? Pose.CROUCHING : Pose.STANDING, pose[0], when);
                assertEquals(pose[0], pose[1], when);
                assertEquals(explained[0], explained[1], when);
            }
        }
    }

    private static void end(JavaTickFixture f, boolean rejects) throws Exception {
        if (!rejects) {
            f.tickEnd();
            return;
        }
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        int ticks = f.player.packetStateData.acceptedClientTick;
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        f.tickEnd();
        timer.setEnabled(false);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 10_000_000_000L);
        assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
    }

    private static void assertExact(String name, PredictionResult result) {
        assertTrue(JavaTickFixture.exact(result), name + " " + JavaTickFixture.describe(result));
    }
}
