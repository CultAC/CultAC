package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LocalPlayer#sendPosition sends nothing unless LocalPlayer#isControlledCamera, while LocalPlayer#tick keeps travelling:
 * a tick without a move under another camera does not end within 2.0E-4 of the last sent position. A server that ends a
 * spectated round teleports the player before it hands the camera back, and the tick between the two sends nothing.
 */
class JavaCameraUnreportedTickTest {
    private static final int CAMERA = 4243;
    private static final Vec3 SENT = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The recorded teleport, relative to the last position the client sent. */
    private static final Vec3 ROUND_END = SENT.add(-4.4122329448950, 1.36961801921957, 4.99999999999964);

    private static final Vec3 ROUND_START = new Vec3(1.5, FLOOR_Y + 20, 1.5);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theTickBetweenTheTeleportAndTheCameraRaisesNoFlag(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            camera(f, CAMERA);
            f.teleport(ROUND_END, new RelativeFlag(0));
            f.tickEnd();
            assertNoFlag(f);

            camera(f, f.player.entityID);
            f.teleport(ROUND_START, new RelativeFlag(0));
            assertFallsFrom(f, ROUND_START);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void fallingUnderAnotherCameraRaisesNoFlag(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            camera(f, CAMERA);
            f.teleport(ROUND_START, new RelativeFlag(0));
            for (int tick = 0; tick < 10; tick++) {
                f.tickEnd();
                assertNoFlag(f);
            }

            camera(f, f.player.entityID);
            f.teleport(ROUND_START, new RelativeFlag(0));
            assertFallsFrom(f, ROUND_START);
        }
    }

    /** With its own camera the client sends the teleport's position on that tick, or a move away from it. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theSameTickUnderTheOwnCameraFlags(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            f.teleport(ROUND_END, new RelativeFlag(0));
            f.tickEnd();
            assertTrue(last(f).hasEffectiveFlags(), describe(last(f)));
        }
    }

    /** The camera's return ends it: a move no travel from the teleport gives flags again. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void hoveringOnceTheCameraIsBackFlags(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            camera(f, CAMERA);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tickEnd();
            camera(f, f.player.entityID);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tick(ROUND_START, false);
            f.tickEnd();
            assertTrue(last(f).hasEffectiveFlags(), describe(last(f)));
        }
    }

    /** LocalPlayer#sendPosition sends a move only under the own camera, so the return's ping need not be answered. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void hoveringBetweenMovesBeforeTheReturnsPingIsAnsweredFlags(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            camera(f, CAMERA);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tickEnd();
            f.player.cameraEntity.onSetCamera(f.player.entityID);
            f.player.sendTransaction();
            f.tickEnd();
            assertNoFlag(f);
            f.tick(ROUND_START, false);
            f.tickEnd();
            assertTrue(last(f).hasEffectiveFlags(), describe(last(f)));
        }
    }

    /** Unreported ticks leave the client where the server has it: the next move is one travel from there. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aMoveNoTravelGivesAfterUnreportedTicksFlags(ClientVersion version) throws Exception {
        for (Vec3 beyond : new Vec3[] {new Vec3(0, 0.5, 0), new Vec3(1.0, -0.08, 0), new Vec3(0, -3.0, 0)}) {
            try (var f = fixture(version)) {
                camera(f, CAMERA);
                f.teleport(ROUND_START, new RelativeFlag(0));
                f.player.cameraEntity.onSetCamera(f.player.entityID);
                f.player.sendTransaction();
                for (int tick = 0; tick < 20; tick++) {
                    f.tickEnd();
                    assertNoFlag(f);
                }
                PredictionResult moved = f.tick(ROUND_START.add(beyond), false);
                assertTrue(moved.hasEffectiveFlags(), beyond + " " + describe(moved));
            }
        }
    }

    /** A camera sent after the return keeps ticks unreported again once the client may hold it. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aCameraAfterTheReturnLeavesTicksUnreportedAgain(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            camera(f, CAMERA);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tickEnd();
            camera(f, f.player.entityID);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tick(ROUND_START, false);
            camera(f, CAMERA);
            for (int tick = 0; tick < 5; tick++) {
                f.tickEnd();
                assertNoFlag(f);
            }
        }
    }

    private static void assertFallsFrom(JavaTickFixture f, Vec3 at) {
        PredictionResult still = f.tick(at, false);
        assertTrue(exact(still), describe(still));
        double velocity = JavaTickFixture.RESTING_Y;
        for (int tick = 0; tick < 4; tick++) {
            at = at.add(0, velocity, 0);
            PredictionResult fallen = f.tick(at, false);
            assertTrue(exact(fallen), "tick " + tick + " " + describe(fallen));
            velocity = (velocity - 0.08) * (double) 0.98F;
        }
    }

    private static void assertNoFlag(JavaTickFixture f) {
        assertFalse(last(f).hasEffectiveFlags(), describe(last(f)));
    }

    private static PredictionResult last(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(SENT, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(SENT, Vec3.ZERO));
        f.addRemotePlayer(CAMERA, new Vec3(3.5, FLOOR_Y, 3.5), GameMode.SURVIVAL);
        PredictionResult stood = f.tick(SENT, true);
        assertTrue(exact(stood), describe(stood));
        return f;
    }

    /** ClientboundSetCameraPacket, handled by the client once both of its pings are answered. */
    private static void camera(JavaTickFixture f, int id) {
        f.player.cameraEntity.onSetCamera(id);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
