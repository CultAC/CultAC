package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Until ClientPacketListener#hasClientLoaded, LocalPlayer#sendChanges sends no look while MouseHandler#turnPlayer
 * turns the player whenever no screen holds the mouse. A server container_close after a respawn removes the
 * LevelLoadingScreen, so Minecraft#handleKeybinds digs with a look the client has not reported yet. Each spawn and dig
 * is a 26.x capture's: the player_position after the respawn and the START before player_loaded, moved by whole
 * blocks onto the fixture's floor.
 */
class RotationUnreportedLookTest {
    private static final Spawn DOWN_BESIDE =
            new Spawn(new Vec3(1040.5, 101.5, 57000.5), 90, 0, new BlockPos(1039, 100, 57000), Direction.UP);

    private static final List<Spawn> CAPTURES = List.of(
            DOWN_BESIDE,
            new Spawn(new Vec3(960.5, 101.5, 67000.5), -90, 0, new BlockPos(962, 103, 67001), Direction.NORTH),
            new Spawn(new Vec3(1000.5, 117.5, 6975.5), 0, 0, new BlockPos(999, 119, 6977), Direction.NORTH),
            new Spawn(new Vec3(1040.5, 101.5, 87000.5), 90, 0, new BlockPos(1040, 102, 87002), Direction.UP));

    @Test
    void aDigBeforeLoadingAfterAServerScreenReplacedTheLoadingScreenIsPickedWithTheTurnedLook() throws Exception {
        for (Spawn spawn : CAPTURES) {
            try (var t = new Joined(spawn)) {
                t.containerClose();
                for (int tick = 0; tick < 8; tick++) t.f.tickEnd();

                t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, spawn.face());
                t.f.tickEnd();
                t.f.dig(PlayerAction.ABORT_DESTROY_BLOCK, t.dug, Direction.DOWN);
                t.f.tickEnd();
                assertEquals(0, t.check.getViolations(), spawn.toString());
            }
        }
    }

    /** Minecraft#startUseItem reads the hit of the same pick as a dig. */
    @Disabled("Not ported: 8852f0b0")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPlacementBeforeLoadingAfterAServerScreenReplacedTheLoadingScreenIsPickedWithTheTurnedLook(
            ClientVersion version) throws Exception {
        for (Spawn spawn : CAPTURES) {
            try (var t = new Joined(spawn, version)) {
                t.containerClose();
                t.f.tickEnd();

                t.f.useItemOn(t.dug, spawn.face());
                t.f.tickEnd();
                assertEquals(0, t.placed.getViolations(), spawn.toString());
            }
        }
    }

    @Test
    void aPlacementUnderTheLoadingScreenIsJudgedWithTheSpawnLook() throws Exception {
        for (Spawn spawn : CAPTURES) {
            try (var t = new Joined(spawn)) {
                t.f.useItemOn(t.dug, spawn.face());
                t.f.tickEnd();
                assertEquals(1, t.placed.getViolations(), spawn.toString());
            }
        }
    }

    @Test
    void aPlacementOutOfReachBeforeLoadingStillFlags() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos far = t.dug.offset(-5, 0, 0);
            t.f.player.compensatedWorld.updateBlock(far, BlockIds.STONE.defaultState());
            t.f.useItemOn(far, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.placed.getViolations());
        }
    }

    /** One pick serves every action of a client tick. */
    @Disabled("Not ported: 8852f0b0")
    @Test
    void aPlacementAndADigOnTwoBlocksInOneTickBeforeLoadingStillFlag() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos other = t.dug.offset(2, 0, 0);
            t.f.player.compensatedWorld.updateBlock(other, BlockIds.STONE.defaultState());
            t.f.useItemOn(t.dug, Direction.UP);
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, other, Direction.UP);
            t.f.tickEnd();
            assertEquals(0, t.placed.getViolations());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Disabled("Not ported: 8852f0b0")
    @Test
    void twoBlocksPlacedAgainstInOneTickBeforeLoadingStillFlag() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos other = t.dug.offset(2, 0, 0);
            t.f.player.compensatedWorld.updateBlock(other, BlockIds.STONE.defaultState());
            t.f.useItemOn(t.dug, Direction.UP);
            t.f.useItemOn(other, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.placed.getViolations());
        }
    }

    @Test
    void aPlacementAfterLoadingIsJudgedWithTheLookItsTickReports() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            t.f.player.packetStateData.playerLoadedIntoLevel = true;
            t.f.useItemOn(t.dug, Direction.UP);
            t.move(DOWN_BESIDE.yaw(), DOWN_BESIDE.pitch());
            t.f.tickEnd();
            assertEquals(1, t.placed.getViolations());
        }
    }

    /** Minecraft#tick hides keybinds under the LevelLoadingScreen, which also releases the mouse. */
    @Test
    void aDigUnderTheLoadingScreenIsJudgedWithTheSpawnLook() throws Exception {
        for (Spawn spawn : CAPTURES) {
            try (var t = new Joined(spawn)) {
                t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, spawn.face());
                t.f.tickEnd();
                assertEquals(1, t.check.getViolations(), spawn.toString());
            }
        }
    }

    @Test
    void twoBlocksDugInOneTickBeforeLoadingStillFlag() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos other = t.dug.offset(2, 0, 0);
            t.f.player.compensatedWorld.updateBlock(other, BlockIds.STONE.defaultState());
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, other, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /** After a stall the timer rejects the end of a queued tick, whose dig stays its own. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBlockDugInTheTickAfterARejectedTickEndHasItsOwnPick(ClientVersion version) throws Exception {
        try (var t = new Joined(DOWN_BESIDE, version)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos other = t.dug.offset(2, 0, 0);
            t.f.player.compensatedWorld.updateBlock(other, BlockIds.STONE.defaultState());
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            int ticks = t.f.player.packetStateData.acceptedClientTick;
            DumbTimer timer = t.f.player.checkManager.getListener(DumbTimer.class);
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", (double) System.nanoTime());
            t.f.tickEnd();
            assertEquals(ticks, t.f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, other, Direction.UP);
            t.f.tickEnd();
            assertEquals(0, t.check.getViolations());

            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", (double) System.nanoTime());
            t.f.tickEnd();
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, other, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.check.getViolations(), "two blocks in the tick after a rejected end");
        }
    }

    @Test
    void aDigOutOfReachBeforeLoadingStillFlags() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            BlockPos far = t.dug.offset(-5, 0, 0);
            t.f.player.compensatedWorld.updateBlock(far, BlockIds.STONE.defaultState());
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, far, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /**
     * LevelLoadTracker lets the player in once 30 s pass after LEVEL_CHUNKS_LOAD_START, and a client tick takes at least
     * 50 ms, so the 601st tick after it sends player_loaded before its keybinds dig.
     */
    @Test
    void aDigAfterTheLevelLoadTimeoutIsJudgedWithTheSpawnLook() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            for (int tick = 1; tick < 600; tick++) t.f.tickEnd();

            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            t.f.tickEnd();
            assertEquals(0, t.check.getViolations(), "the 600th tick may still be loading");

            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            t.f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /** ClientPacketListener#notifyPlayerLoaded runs before the tick's pick, whose look sendPosition then reports. */
    @Test
    void aDigAfterLoadingIsJudgedWithTheLookItsTickReports() throws Exception {
        try (var t = new Joined(DOWN_BESIDE)) {
            t.containerClose();
            t.f.tickEnd();

            t.f.player.packetStateData.playerLoadedIntoLevel = true;
            t.f.dig(PlayerAction.START_DESTROY_BLOCK, t.dug, Direction.UP);
            t.move(DOWN_BESIDE.yaw(), DOWN_BESIDE.pitch());
            t.f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /** The teleport after a respawn and the block dug before player_loaded. */
    private record Spawn(Vec3 at, float yaw, float pitch, BlockPos dug, Direction face) {}

    /** A player standing at a spawn whose respawn reached the client, which has not loaded the new level. */
    private static final class Joined implements AutoCloseable {
        final JavaTickFixture f;
        final RotationBreak check;
        final RotationPlace placed;
        final Vec3 at;
        final BlockPos dug;

        Joined(Spawn spawn) throws Exception {
            this(spawn, new JavaTickFixture());
        }

        Joined(Spawn spawn, ClientVersion version) throws Exception {
            this(spawn, new JavaTickFixture(ProtocolVersion.MODEL, version));
        }

        private Joined(Spawn spawn, JavaTickFixture fixture) throws Exception {
            f = fixture;
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            check = f.player.checkManager.getCheck(RotationBreak.class);
            check.setEnabled(true);
            placed = f.player.checkManager.getCheck(RotationPlace.class);
            placed.setEnabled(true);
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.player.setExperimentalChecks(true);

            int dx = -(int) Math.floor(spawn.at().x);
            int dy = FLOOR_Y - (int) Math.floor(spawn.at().y);
            int dz = -(int) Math.floor(spawn.at().z);
            at = spawn.at().add(dx, dy, dz);
            dug = spawn.dug().offset(dx, dy, dz);
            f.player.compensatedWorld.updateBlock(dug, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            f.place(at, Vec3.ZERO);
            // Looking straight up before the respawn: no earlier look reaches the dug block.
            move(spawn.yaw(), -90);
            f.tickEnd();
            respawn();
            chunksLoadStart();
            f.teleport(f.player.sendTrailingTransaction(), at, new RelativeFlag(0), 0, 0, spawn.yaw(), spawn.pitch());
            f.tickEnd();
        }

        void move(float yaw, float pitch) {
            var packet = new ServerboundMovePlayer(at.x, at.y, at.z, yaw, pitch, false, false, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        }

        void respawn() {
            var spawnInfo = new PlayerSpawnInfo(
                    ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_end"),
                    f.player.compensatedWorld.getLastClientboundDimension().dimension(),
                    GameMode.SURVIVAL);
            var packet = new ClientboundRespawn(spawnInfo, (byte) 0);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
            new PacketPlayerRespawn().onRespawn(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.packetStateData.playerLoadedIntoLevel, "the respawn did not reach the client");
        }

        /** PlayerList#sendLevelInfo follows every respawn with LEVEL_CHUNKS_LOAD_START. */
        void chunksLoadStart() {
            var packet = new ClientboundGameEvent(GameEventType.LEVEL_CHUNKS_LOAD_START, 0);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
            new PacketChangeGameState(f.player).onGameEvent(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        void containerClose() {
            var packet = new ClientboundContainerClose(0);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.CONTAINER_CLOSE, packet, false);
            new PacketPlayerWindow().onClientboundContainerClose(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
