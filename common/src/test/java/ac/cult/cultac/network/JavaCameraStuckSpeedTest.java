package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * Entity#move applies Entity#stuckSpeedMultiplier and clears it on the first move that is not noPhysics, and
 * Player#tick takes noPhysics from Player#isSpectator, the client's own PlayerInfo game mode. LocalPlayer#tick keeps
 * travelling while another entity is the camera, so those ticks consume a web's multiplier even when the engine cannot
 * follow them.
 */
class JavaCameraStuckSpeedTest {
    private static final int CAMERA = 4243;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double AIR_STEP = (double) 0.98F * 0.02F;
    private static final Vec3 IN_WEB = new Vec3(0.5, FLOOR_Y, 0.3);
    private static final Vec3 AWAY = new Vec3(0.5, FLOOR_Y + 20, 0.5);

    /**
     * A game_event to spectator without a PlayerInfo update leaves the client physical: its flying ticks under another
     * camera consume the web's multiplier, so its first move after the camera returns is unslowed.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void ticksUnderAnotherCameraConsumeTheWebsStuckSpeed(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            walkInWeb(f);
            gameMode(f, 3);
            camera(f, CAMERA);
            f.teleport(AWAY, new RelativeFlag(0));
            f.input(NONE);
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            camera(f, f.player.entityID);
            f.teleport(AWAY, new RelativeFlag(0));
            gameMode(f, 0);
            f.input(FORWARD);
            PredictionResult free = f.tick(AWAY.add(0, 0, AIR_STEP), false);
            assertTrue(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
        }
    }

    /** The same session with its own camera and no teleport leaves the client in the web, still slowed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void ticksInTheWebUnderItsOwnCameraKeepItsStuckSpeed(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            Vec3 walked = walkInWeb(f);
            gameMode(f, 3);
            f.input(NONE);
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            gameMode(f, 0);
            f.input(FORWARD);
            PredictionResult free = f.tick(walked.add(0, 0, WALK), true);
            assertFalse(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
        }
    }

    /** Staying in the web with its own camera, the next move still carries the web's multiplier. */
    @Test
    void aMoveInTheWebStillRequiresItsStuckSpeed() throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            Vec3 walked = walkInWeb(f);
            PredictionResult free = f.tick(walked.add(0, 0, WALK), true);
            assertFalse(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
        }
    }

    /**
     * The client's own PlayerInfo in spectator makes Player#tick noPhysics, so its ticks under another camera leave the
     * multiplier, and the first move after the camera returns is still slowed.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void ticksOfAPlayerInfoSpectatorUnderAnotherCameraKeepTheWebsStuckSpeed(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            walkInWeb(f);
            playerInfoMode(f, GameMode.SPECTATOR);
            gameMode(f, 3);
            camera(f, CAMERA);
            f.teleport(AWAY, new RelativeFlag(0));
            f.input(NONE);
            for (int tick = 0; tick < 20; tick++) f.tickEnd();
            camera(f, f.player.entityID);
            f.teleport(AWAY, new RelativeFlag(0));
            playerInfoMode(f, GameMode.SURVIVAL);
            gameMode(f, 0);
            f.input(FORWARD);
            PredictionResult free = f.tick(AWAY.add(0, 0, AIR_STEP), false);
            assertFalse(JavaTickFixture.exact(free), JavaTickFixture.describe(free));
        }
    }

    /**
     * A walking tick under another camera clears the multiplier in Entity#move, and Player#makeStuckInBlock sets it
     * again where the tick ends in a web: a walk back in the web after the camera returns may be slowed or not.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void walkingTicksUnderAnotherCameraLeaveTheWebsStuckSpeedOrNone(ClientVersion version) throws Exception {
        for (double scale : new double[] {0.25, 1.0})
            try (var f = fixture(version)) {
                Vec3 walked = walkUnderAnotherCamera(f);
                PredictionResult walk = f.tick(walked.add(0, 0, WALK * scale), true);
                assertTrue(walk.getOffset() < 1.0E-5, scale + "x " + JavaTickFixture.describe(walk));
            }
    }

    /** A walk back between the two is rejected. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void walkingTicksUnderAnotherCameraLeaveNoOtherStuckSpeed(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            Vec3 walked = walkUnderAnotherCamera(f);
            PredictionResult walk = f.tick(walked.add(0, 0, WALK * 0.5), true);
            assertTrue(walk.getOffset() > 1.0E-5, JavaTickFixture.describe(walk));
        }
    }

    private static Vec3 walkUnderAnotherCamera(JavaTickFixture f) {
        Vec3 walked = walkInWeb(f);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 1), BlockIds.COBWEB.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        camera(f, CAMERA);
        f.input(FORWARD);
        for (int tick = 0; tick < 20; tick++) f.tickEnd();
        camera(f, f.player.entityID);
        f.teleport(walked, new RelativeFlag(0));
        f.input(FORWARD);
        return walked;
    }

    private static Vec3 walkInWeb(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.COBWEB.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.input(NONE);
        PredictionResult stood = f.tick(IN_WEB, true);
        assertTrue(JavaTickFixture.exact(stood), JavaTickFixture.describe(stood));
        f.input(FORWARD);
        Vec3 walked = IN_WEB.add(0, 0, WALK * 0.25);
        PredictionResult slowed = f.tick(walked, true);
        assertTrue(JavaTickFixture.exact(slowed), JavaTickFixture.describe(slowed));
        return walked;
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(IN_WEB, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(IN_WEB, Vec3.ZERO));
        f.addRemotePlayer(CAMERA, new Vec3(3.5, FLOOR_Y, 3.5), GameMode.SURVIVAL);
        return f;
    }

    /** ClientboundPlayerInfoUpdate ADD_PLAYER and UPDATE_GAME_MODE for the local player. */
    private static void playerInfoMode(JavaTickFixture f, GameMode mode) {
        var info = new ClientboundPlayerInfoUpdate(
                EnumSet.of(
                        ClientboundPlayerInfoUpdate.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdate.Entry(f.player.playerUUID, mode, Map.of())));
        var entities = f.player.compensatedEntities;
        entities.clientPlayerModes.update(info, Set.of(f.player.playerUUID), entities.entityMap.values());
    }

    /** ClientboundGameEvent CHANGE_GAME_MODE, answered through its ping. */
    private static void gameMode(JavaTickFixture f, int mode) {
        var packet = new ClientboundGameEvent(GameEventType.CHANGE_GAME_MODE, mode);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
        new PacketChangeGameState(f.player).onGameEvent(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** ClientboundSetCameraPacket, handled by the client once both of its pings are answered. */
    private static void camera(JavaTickFixture f, int id) {
        f.player.cameraEntity.onSetCamera(id);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
