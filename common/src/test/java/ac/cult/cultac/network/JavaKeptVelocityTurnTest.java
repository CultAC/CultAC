package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A change of dimension keeps the player's velocity, and the player_position behind it turns that velocity from the
 * look the client holds when it handles the packet, which the mouse has moved since the last report, to the packet's
 * absolute look.
 */
class JavaKeptVelocityTurnTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Set<Relative> KEPT =
            EnumSet.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z, Relative.ROTATE_DELTA);
    private static final int KEEP_ALL =
            ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS | ClientboundRespawn.KEEP_ENTITY_DATA;

    private static final Vec3 LANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AIR = new Vec3(0.5, FLOOR_Y + 5, 0.5);
    private static final float YAW = 90.0F;
    private static final float PITCH = 28.787327F;
    /** The recorded fall before the change of dimension, and the look the client reported with it. */
    private static final Vec3 FALL = afterAirTick(new Vec3(-0.0400856642509666, -0.3043168274575443, -0.08814104170431847));

    private static final float REPORTED_YAW = -2094.7507F;
    private static final float REPORTED_PITCH = 33.313103F;
    /** The recorded first move after player_loaded. */
    private static final Vec3 FIRST_MOVE = new Vec3(-0.027016123466196973, 0.0, -0.02826919369472297);

    @Test
    void aRecordedFallTurnsFromTheLookTheMouseReached() throws Exception {
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, LANDING, KEPT)) {
            PredictionResult first = f.tick(LANDING.add(FIRST_MOVE), true);
            assertTrue(exact(first), describe(first));
            PredictionResult second =
                    f.tick(LANDING.add(FIRST_MOVE).add(-0.024584673062761908, 0.0, -0.025724967003587007), true);
            assertTrue(exact(second), describe(second));
        }
    }

    /** Another recorded change of dimension; the first move also shows that the client began it in the air. */
    @Test
    void aRecordedFallOntoThePlatformKeepsTheAirFrictionOfItsFirstTick() throws Exception {
        Vec3 fall = afterAirTick(new Vec3(0.00736970860870656, -0.6938090120284812, 0.07875429930356859));
        try (var f = arrival(ClientVersion.V_26_4, NONE, LANDING, KEPT, fall, -105.964455F, 52.350025F, 33.75003F)) {
            Vec3 position = LANDING;
            for (Vec3 move : List.of(
                    new Vec3(0.16678701441058763, 0.0, -0.1751786986265289),
                    new Vec3(0.15177618748779764, 0.0, -0.1594126203443855),
                    new Vec3(0.08286980799388743, 0.0, -0.08703930081787797))) {
                position = position.add(move);
                PredictionResult result = f.tick(position, true);
                assertTrue(exact(result), describe(result));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void anyLookTheClientMayHoldTurnsTheVelocityInTheAir(ClientVersion client) throws Exception {
        boolean rounded = client == ClientVersion.V_26_4;
        for (float yaw : new float[] {-140.0F, 12.0F, 97.5F}) {
            for (float pitch : new float[] {-90.0F, -31.0F, 20.0F, 75.0F, 90.0F}) {
                try (var f = arrival(client, NONE, AIR, KEPT)) {
                    Vec3 turned = FALL.xRot((float) Math.toRadians(pitch - PITCH), rounded)
                            .yRot((float) Math.toRadians(yaw - YAW), rounded);
                    PredictionResult first = f.tick(AIR.add(turned), false);
                    assertTrue(exact(first), yaw + "/" + pitch + " " + describe(first));
                    PredictionResult second = f.tick(AIR.add(turned).add(afterAirTick(turned)), false);
                    assertTrue(exact(second), yaw + "/" + pitch + " " + describe(second));
                }
            }
        }
    }

    @Test
    void theKeysOfTheFirstTickAddToTheTurnedVelocity() throws Exception {
        try (var f = arrival(ClientVersion.V_26_3, FORWARD, LANDING, KEPT)) {
            Vec3 input = new Vec3(-0.02F * 0.98F, 0.0, 0.0);
            PredictionResult first = f.tick(LANDING.add(FIRST_MOVE).add(input), true);
            assertTrue(exact(first), describe(first));
        }
    }

    /**
     * The landing hides the height, so one look lays the whole velocity flat. Vec3#xRot and Vec3#yRot never lengthen
     * it: past its length and the input of one tick no look and no key explains the move.
     */
    @Test
    void aLandingMoveIsNoLongerThanTheKeptVelocity() throws Exception {
        double length = Math.sqrt(FALL.lengthSqr());
        for (double past : new double[] {0.0, 0.025, 0.1}) {
            try (var f = arrival(ClientVersion.V_1_21_11, NONE, LANDING, KEPT)) {
                PredictionResult first = f.tick(LANDING.add(length + past, 0.0, 0.0), true);
                if (past == 0.0) assertTrue(exact(first), describe(first));
                else assertRejected(first, "Strafe");
            }
        }
    }

    /** A mount or a new LocalPlayer replaces the velocity the teleport turned. */
    @Test
    void aRespawnEndsTheTurn() throws Exception {
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, LANDING, KEPT)) {
            assertNotNull(f.player.checkManager.getSimulationProcessor().getKeptVelocityTurn());
            DeadPlayerSetbackTest.respawn(
                    f, KEEP_ALL, f.player.compensatedWorld.getLastClientboundDimension().dimension());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertNull(f.player.checkManager.getSimulationProcessor().getKeptVelocityTurn());
        }
    }

    @Test
    void aMountEndsTheTurn() throws Exception {
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, LANDING, KEPT)) {
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.PIG, LANDING, 0, 0, 0);
            f.setPassengers(100, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertNull(f.player.checkManager.getSimulationProcessor().getKeptVelocityTurn());
        }
    }

    /** In the air the fall the turn leaves shows how much of the velocity it laid flat. */
    @Test
    void aMoveThatKeepsTheFallAndTurnsItFlatFlags() throws Exception {
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, AIR, KEPT)) {
            PredictionResult first = f.tick(AIR.add(-0.3, FALL.y, 0.0), false);
            assertRejected(first, "VerticalOffset");
        }
    }

    /** A packet that adds to the client's own look turns the velocity by its own angles, whatever that look is. */
    @Test
    void aRelativeLookTurnsTheVelocityByThePacketsAnglesOnly() throws Exception {
        Set<Relative> relative = EnumSet.copyOf(KEPT);
        relative.addAll(List.of(Relative.Y_ROT, Relative.X_ROT));
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, LANDING, relative)) {
            assertNull(f.player.checkManager.getSimulationProcessor().getKeptVelocityTurn());
            PredictionResult first = f.tick(LANDING.add(FIRST_MOVE), true);
            assertRejected(first, "Strafe");
        }
    }

    /** Only the travel after the teleport starts from the turned velocity. */
    @Test
    void aLaterTickCannotTurnTheVelocityAgain() throws Exception {
        try (var f = arrival(ClientVersion.V_1_21_11, NONE, AIR, KEPT)) {
            f.tick(AIR.add(FALL), false);
            Vec3 next = afterAirTick(FALL);
            PredictionResult second = f.tick(AIR.add(FALL).add(-0.1, next.y, 0.1), false);
            assertRejected(second, "Strafe");
        }
    }

    /** The falling client's change of dimension, with the ticks LocalPlayer#tick skips until the level has loaded. */
    private static JavaTickFixture arrival(
            ClientVersion client, ServerboundPlayerInput keys, Vec3 target, Set<Relative> relatives) throws Exception {
        return arrival(client, keys, target, relatives, FALL, REPORTED_YAW, REPORTED_PITCH, PITCH);
    }

    private static JavaTickFixture arrival(
            ClientVersion client,
            ServerboundPlayerInput keys,
            Vec3 target,
            Set<Relative> relatives,
            Vec3 fall,
            float yaw,
            float pitch,
            float targetPitch)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        f.player.entityID = 7;
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(new Vec3(0.5, FLOOR_Y + 9, 0.5), fall);
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        f.input(keys);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        DeadPlayerSetbackTest.respawn(
                f, KEEP_ALL, f.player.compensatedWorld.getLastClientboundDimension().dimension());
        f.pongThrough(f.player.lastTransactionSent.get());
        f.playerPosition(target, Vec3.ZERO, YAW, targetPitch, relatives);
        for (int tick = 0; tick < 3; tick++) f.tickEnd();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
    }

    private static Vec3 afterAirTick(Vec3 move) {
        return new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
    }
}
