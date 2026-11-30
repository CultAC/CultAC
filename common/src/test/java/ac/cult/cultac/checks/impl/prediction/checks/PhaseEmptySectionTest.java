package ac.cult.cultac.checks.impl.prediction.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A section whose received non-empty count is short of its blocks: LevelChunk#getBlockState reads it as air once block
 * updates take the count to 0, and LevelChunk#setBlockState drops every further air write into it.
 */
class PhaseEmptySectionTest {
    private static final int STONE = DataTables.defaults().registry().block("minecraft:stone").defaultState();
    private static final int AIR = DataTables.defaults().registry().block("minecraft:air").defaultState();
    private static final Vec3 STANDING = new Vec3(0.5, 65, 0.5);
    // A recorded first fall tick after a setback, dy -0.07840000152587834.
    private static final Vec3 FALLEN = new Vec3(0.5, 64.92159999847412, 0.5);
    private static final int[][] TRAP = {{5, 70, 5}, {6, 70, 5}, {7, 70, 5}};

    private CultPlayer player;
    private EmbeddedChannel channel;

    @BeforeEach
    void setUp() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Empty_Test"), channel));
        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_1_21_11);
        player.gamemode = GameMode.SURVIVAL;
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        player.checkManager.getSimulationProcessor().handleRespawn();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
    }

    @AfterEach
    void close() {
        player.onRemove();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }

    @Test
    void airWritesPastACountOfZeroLeaveTheSectionAir() {
        receiveFloorAndTrap(2);
        revealTrap();

        CompensatedWorld world = player.compensatedWorld;
        assertEquals(AIR, world.getBlockStateIdAt(0, 64, 0));
        assertEquals(0, phaseFlagsOnFall());
    }

    @Test
    void aBlockWrittenIntoTheEmptySectionShowsItsKeptContents() {
        receiveFloorAndTrap(2);
        revealTrap();
        player.compensatedWorld.updateBlock(1, 70, 1, STONE);

        assertEquals(STONE, player.compensatedWorld.getBlockStateIdAt(0, 64, 0));
        assertEquals(STONE, player.compensatedWorld.getBlockStateIdAt(TRAP[2][0], TRAP[2][1], TRAP[2][2]));
        assertEquals(1, phaseFlagsOnFall());
    }

    @Test
    void aPooledEmptySectionKeepsItsContentsForTheNextBlockWrite() {
        receiveFloorAndTrap(2);
        revealTrap();
        CompensatedWorld world = player.compensatedWorld;
        CachedChunk column = world.getChunk(0, 0);
        int sectionIndex = (64 - world.getMinHeight()) >> 4;
        column.getSection(sectionIndex).setLastMutatedNanos(System.nanoTime() - TimeUnit.SECONDS.toNanos(6));
        world.onClientTickEnd();
        assertTrue(column.getSection(sectionIndex).isShared());
        assertEquals(AIR, world.getBlockStateIdAt(0, 64, 0));

        world.updateBlock(1, 70, 1, STONE);

        assertEquals(STONE, world.getBlockStateIdAt(0, 64, 0));
        assertEquals(STONE, world.getBlockStateIdAt(TRAP[2][0], TRAP[2][1], TRAP[2][2]));
        assertEquals(1, phaseFlagsOnFall());
    }

    @Test
    void theEmptySectionHoldsNoBlockForABoxScan() {
        receiveFloorAndTrap(2);
        revealTrap();
        CompensatedWorld world = player.compensatedWorld;
        var stone = DataTables.defaults().registry().block("minecraft:stone");

        assertFalse(world.containsBlock(0, 64, 0, 15, 79, 15, stone));
        world.updateBlock(1, 70, 1, STONE);
        assertTrue(world.containsBlock(0, 64, 0, 0, 64, 0, stone));
    }

    @Test
    void aCorrectCountKeepsTheFloorSolid() {
        receiveFloorAndTrap(4);
        revealTrap();

        assertEquals(STONE, player.compensatedWorld.getBlockStateIdAt(0, 64, 0));
        assertEquals(AIR, player.compensatedWorld.getBlockStateIdAt(TRAP[2][0], TRAP[2][1], TRAP[2][2]));
        assertEquals(1, phaseFlagsOnFall());
    }

    /** One stone floor under the player and three trap stones in the section from y 64, sent with {@code count}. */
    private void receiveFloorAndTrap(int count) {
        CompensatedWorld world = player.compensatedWorld;
        PalettedSection states = PalettedSection.blocks();
        states.getAndSet(CachedChunk.index(0, 0, 0), STONE);
        for (int[] cell : TRAP) states.getAndSet(CachedChunk.index(cell[0], cell[1] - 64, cell[2]), STONE);
        world.getChunk(0, 0).setSection((64 - world.getMinHeight()) >> 4, CachedSection.received(states, count, -1));
    }

    private void revealTrap() {
        for (int[] cell : TRAP) player.compensatedWorld.updateBlock(cell[0], cell[1], cell[2], AIR);
    }

    private int phaseFlagsOnFall() {
        RecordingPhase phase = new RecordingPhase(player);
        phase.oldBox = GetBoundingBox.getBoundingBoxFromPosAndSize(STANDING.x, STANDING.y, STANDING.z, 0.6F, 1.8F);
        player.x = player.lastX = STANDING.x;
        player.y = player.lastY = STANDING.y;
        player.z = player.lastZ = STANDING.z;
        player.boundingBox =
                GetBoundingBox.getBoundingBoxFromPosAndSize(STANDING.x, STANDING.y, STANDING.z, 0.6F, 1.8F);
        assertFalse(player.getSetbackTeleportUtil().shouldBlockMovement());
        assertFalse(player.checkManager.getSimulationProcessor().isExempt());
        var packet = new ServerboundMovePlayer(FALLEN.x, FALLEN.y, FALLEN.z, 0, 0, false, false, true, false);
        phase.onMovePlayer(
                new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet),
                player,
                packet);
        return phase.flags;
    }

    /** Retain the real flag decision while collecting it before alert/setback side effects. */
    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
