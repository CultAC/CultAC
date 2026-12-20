package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies the 2x2 direct-mapped chunk cache and empty-section/canonical-air fast paths match exact
 * map lookups, in-flight read tracking, and version/platform air rules.
 */
class CompensatedWorldCacheParityTest {
    private static final int AIR = BlockIds.AIR.defaultState();
    private static final int STONE = BlockIds.STONE.defaultState();
    private static final int DIRT =
            DataTables.defaults().registry().block("minecraft:dirt").defaultState();
    private static final int GLASS = BlockIds.GLASS.defaultState();
    private static final int OAK_PLANKS =
            DataTables.defaults().registry().block("minecraft:oak_planks").defaultState();

    private EmbeddedChannel channel;
    private CultPlayer player;
    private CompensatedWorld world;

    @BeforeEach
    void setUp() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Cache_Parity"), channel));
        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_1_21_11);
        world = player.compensatedWorld;
    }

    @AfterEach
    void tearDown() {
        player.onRemove();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }

    @Test
    void twoByTwoChunkCacheMatchesAcrossBoundaryStraddlingReplacementsUnloadsAndClears() {
        CachedChunk nw = singleBlockChunk(0, 64, 0, STONE, 1);
        CachedChunk ne = singleBlockChunk(0, 64, 0, DIRT, 1);
        CachedChunk sw = singleBlockChunk(0, 64, 0, GLASS, 1);
        CachedChunk se = singleBlockChunk(0, 64, 0, OAK_PLANKS, 1);
        world.putChunk(-1, -1, nw);
        world.putChunk(0, -1, ne);
        world.putChunk(-1, 0, sw);
        world.putChunk(0, 0, se);

        // Straddle the (-1..0, -1..0) four-chunk corner repeatedly across all 4 slots.
        for (int i = 0; i < 4; i++) {
            assertSame(nw, world.getChunk(-1, -1));
            assertSame(ne, world.getChunk(0, -1));
            assertSame(sw, world.getChunk(-1, 0));
            assertSame(se, world.getChunk(0, 0));
            assertTrue(world.isChunkLoaded(-1, -1));
            assertTrue(world.isChunkLoaded(0, -1));
            assertTrue(world.isChunkLoaded(-1, 0));
            assertTrue(world.isChunkLoaded(0, 0));
            assertEquals(STONE, world.getBlockStateIdAt(-16, 64, -16));
            assertEquals(DIRT, world.getBlockStateIdAt(0, 64, -16));
            assertEquals(GLASS, world.getBlockStateIdAt(-16, 64, 0));
            assertEquals(OAK_PLANKS, world.getBlockStateIdAt(0, 64, 0));
            // Canonical air section above returns AIR identically.
            assertEquals(AIR, world.getBlockStateIdAt(0, 80, 0));
        }

        // Missing chunk caches null without perturbing sibling slots, and same-slot eviction restores cleanly.
        assertNull(world.getChunk(2, 0));
        assertFalse(world.isChunkLoaded(2, 0));
        assertNull(world.getChunk(2, 0));
        assertSame(nw, world.getChunk(-1, -1));
        assertSame(ne, world.getChunk(0, -1));
        assertSame(sw, world.getChunk(-1, 0));
        assertSame(se, world.getChunk(0, 0));

        // Direct replacement invalidates cached entry.
        CachedChunk seReplacement = singleBlockChunk(0, 64, 0, STONE, 1);
        world.putChunk(0, 0, seReplacement);
        assertSame(seReplacement, world.getChunk(0, 0));
        assertEquals(STONE, world.getBlockStateIdAt(0, 64, 0));

        // Explicit null column remains loaded in isChunkLoaded while getChunk answers null.
        world.putChunk(0, 0, null);
        assertNull(world.getChunk(0, 0));
        assertTrue(world.isChunkLoaded(0, 0));
        world.putChunk(0, 0, seReplacement);
        assertSame(seReplacement, world.getChunk(0, 0));

        // Unload via removeChunkLater invalidates once its transaction lands.
        int unloadTx = seReplacement.getTransaction() + 1;
        world.removeChunkLater(world.getVisibleDimension(), 0, 0, unloadTx);
        assertSame(seReplacement, world.getChunk(0, 0));
        player.latencyUtils.handleNettySyncTransaction(unloadTx);
        assertNull(world.getChunk(0, 0));
        assertFalse(world.isChunkLoaded(0, 0));
        assertEquals(AIR, world.getBlockStateIdAt(0, 64, 0));
        assertSame(nw, world.getChunk(-1, -1));

        // ClientChunkCache view bounds and clearChunksForDimension invalidate the 2x2 cache.
        world.initializeClientChunkCache(2);
        world.clientChunkCacheCenter(0, 0);
        world.putChunk(0, 0, seReplacement);
        assertSame(seReplacement, world.getChunk(0, 0));
        world.clientChunkCacheCenter(10, 10);
        assertNull(world.getChunk(0, 0));
        assertFalse(world.isChunkLoaded(0, 0));
        world.clientChunkCacheCenter(0, 0);
        assertSame(seReplacement, world.getChunk(0, 0));

        world.clearChunksForDimension(world.getVisibleDimension());
        assertNull(world.getChunk(0, 0));
        assertFalse(world.isChunkLoaded(0, 0));

        world.putChunk(-1, -1, nw);
        assertSame(nw, world.getChunk(-1, -1));
        world.clearChunks();
        assertNull(world.getChunk(-1, -1));
        assertFalse(world.isChunkLoaded(-1, -1));
    }

    @Test
    void twoByTwoChunkCachePreservesInFlightReadTrackingAcrossCacheHitsAndEvictions() {
        CachedChunk base = singleBlockChunk(0, 64, 0, STONE, 1);
        CachedChunk other = singleBlockChunk(0, 64, 0, DIRT, 1);
        world.putChunk(0, 0, base);
        world.putChunk(2, 0, other);

        int tx = base.getTransaction() + 1;
        CachedChunk incoming = singleBlockChunk(0, 64, 0, GLASS, tx);
        world.addToCache(incoming, world.getVisibleDimension(), tx, 0, 0, List.of());

        // First read populates slot 0 as in-flight; second read hits cache and must still record in-flight read.
        world.watchInFlight();
        assertSame(base, world.getChunk(0, 0));
        assertTrue(world.readInFlight());
        long firstOrder = world.oldestInFlightRead(0, 0, 0, 0);
        assertTrue(firstOrder >= 0);

        world.watchInFlight();
        assertFalse(world.readInFlight());
        assertSame(base, world.getChunk(0, 0));
        assertTrue(world.readInFlight());
        assertEquals(firstOrder, world.oldestInFlightRead(0, 0, 0, 0));

        // Overwriting slot 0 with a non-in-flight chunk (2, 0) must clear the slot's in-flight bit.
        world.watchInFlight();
        assertSame(other, world.getChunk(2, 0));
        assertFalse(world.readInFlight());
        assertSame(other, world.getChunk(2, 0));
        assertFalse(world.readInFlight());

        // Switching inFlightView shows the sent chunk; handledInFlightThrough suppresses readInFlight.
        world.setInFlightView(true);
        assertSame(incoming, world.getChunk(0, 0));
        assertEquals(GLASS, world.getBlockStateIdAt(0, 64, 0));
        world.setInFlightView(false);
        assertSame(base, world.getChunk(0, 0));

        world.handledInFlightThrough(firstOrder);
        world.watchInFlight();
        assertSame(incoming, world.getChunk(0, 0));
        assertFalse(world.readInFlight());
        world.watchInFlight();
        assertSame(other, world.getChunk(2, 0));
        assertSame(incoming, world.getChunk(0, 0));
        assertFalse(world.readInFlight());
        world.stopWatchingInFlight();
    }

    @Test
    void emptySectionAirRuleAndCanonicalAirMatchAcrossVersionsAndPlatforms() {
        PalettedSection states = PalettedSection.blocks();
        states.getAndSet(CachedChunk.index(3, 4, 5), STONE);
        CachedSection emptyWithHiddenStone = CachedSection.received(states, 0, -1);
        assertTrue(emptyWithHiddenStone.isEmpty());
        assertFalse(emptyWithHiddenStone.isCanonicalAir());

        CachedSection canonicalAir = SectionPool.canonicalAir();
        assertTrue(canonicalAir.isEmpty());
        assertTrue(canonicalAir.isCanonicalAir());

        CachedSection[] sections = new CachedSection[world.getLastClientboundSectionCount()];
        int section4 = (64 - world.getMinHeight()) >> 4;
        sections[section4] = emptyWithHiddenStone;
        sections[section4 + 1] = canonicalAir;
        world.putChunk(0, 0, new CachedChunk(sections, 1));

        for (MovementPlatform platform : MovementPlatform.values()) {
            player.movementPlatform = platform;
            for (ClientVersion version : ClientVersion.values()) {
                ClientVersionFixtures.setClientVersion(player, version);
                boolean expectedEmptyAsAir =
                        !player.isBedrockMovement() && version.isNewerThanOrEquals(ClientVersion.V_1_21_11);

                assertEquals(expectedEmptyAsAir, world.readsAsAir(emptyWithHiddenStone), platform + "/" + version);
                assertEquals(
                        expectedEmptyAsAir ? AIR : STONE, world.getBlockStateIdAt(3, 68, 5), platform + "/" + version);
                assertEquals(
                        expectedEmptyAsAir ? AIR : STONE, world.peekBlockStateIdAt(3, 68, 5), platform + "/" + version);
                // Canonical air always holds only AIR regardless of version or platform.
                assertEquals(AIR, world.getBlockStateIdAt(3, 84, 5), platform + "/" + version);
                assertEquals(AIR, world.peekBlockStateIdAt(3, 84, 5), platform + "/" + version);
            }
        }
    }

    private CachedChunk singleBlockChunk(int localX, int worldY, int localZ, int state, int transaction) {
        CachedSection[] sections = new CachedSection[world.getLastClientboundSectionCount()];
        for (int i = 0; i < sections.length; i++) sections[i] = SectionPool.canonicalAir();
        int sectionIndex = (worldY - world.getMinHeight()) >> 4;
        CachedSection section = CachedSection.createAirSection();
        section.setStateId(CachedChunk.index(localX, (worldY - world.getMinHeight()) & 0xF, localZ), state);
        sections[sectionIndex] = section;
        return new CachedChunk(sections, transaction);
    }
}
