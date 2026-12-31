package ac.cult.cultac.utils.collisions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings.Replacement;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings.Snapshot;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings.VersionMappings;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.NoCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import io.netty.channel.embedded.EmbeddedChannel;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.EnumMap;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ClientBlockShapesCacheParityTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockDefinition DRAGON_HEAD = REGISTRY.block("minecraft:dragon_head");

    private EmbeddedChannel channel;
    private CultPlayer player;
    private Snapshot previousSnapshot;

    @BeforeEach
    void setUp() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        previousSnapshot = ViaClientBlockShapeMappings.swapSnapshot(Snapshot.empty());
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Shape_Parity"), channel));
    }

    @AfterEach
    void tearDown() {
        ViaClientBlockShapeMappings.swapSnapshot(previousSnapshot);
        player.onRemove();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }

    @Test
    void versionedJavaMovementAndVisualMatchReferenceAcrossAllVersionsAndStates() {
        int stateCount = REGISTRY.stateCount();
        int pitcherUpperAgeZero = REGISTRY.with(
                REGISTRY.with(BlockIds.PITCHER_CROP.defaultState(), "age", "0"), "half", "upper");
        assertTrue(REGISTRY.facts(pitcherUpperAgeZero).collision().isEmpty());

        for (ClientVersion version : ClientVersion.values()) {
            ClientVersionFixtures.setClientVersion(player, version);
            boolean expectedHasAlternatives = version.isOlderThan(ClientVersion.V_26_2);
            assertEquals(expectedHasAlternatives, ClientBlockShapes.hasMovementAlternatives(player), version.name());
            assertEquals(
                    expectedHasAlternatives, VersionedJavaBlockShapes.hasMovementOverrides(version), version.name());

            for (int state = 0; state < stateCount; state++) {
                Optional<CollisionBox> expectedMovement = referenceVersionedMovement(version, state, 3, 64, -2);
                Optional<CollisionBox> actualMovement = VersionedJavaBlockShapes.movement(version, state, 3, 64, -2);
                assertSameOptionalShape(expectedMovement, actualMovement, version + " movement state=" + state);

                Optional<CollisionBox> actualPlayerAlternative =
                        ClientBlockShapes.movementAlternative(player, state, 3, 64, -2, 64.0);
                assertSameOptionalShape(expectedMovement, actualPlayerAlternative, version + " alt state=" + state);
                if (!expectedHasAlternatives) {
                    assertTrue(actualPlayerAlternative.isEmpty(), version + " non-empty alt state=" + state);
                }

                Optional<CollisionBox> expectedVisual = referenceVersionedVisual(version, state, 3, 64, -2);
                Optional<CollisionBox> actualVisual = VersionedJavaBlockShapes.visual(player, state, 3, 64, -2);
                assertSameOptionalShape(expectedVisual, actualVisual, version + " visual state=" + state);
            }

            CollisionBox pitcherCollision = ClientBlockShapes.movement(player, pitcherUpperAgeZero, 3, 64, -2);
            if (version.isOlderThan(ClientVersion.V_1_21_5)) {
                assertTrue(
                        ClientBlockShapes.sameShape(
                                pitcherCollision,
                                new SimpleCollisionBox(
                                        3 + 5.0 / 16.0,
                                        64 - 1.0 / 16.0,
                                        -2 + 5.0 / 16.0,
                                        3 + 11.0 / 16.0,
                                        64 + 3.0 / 16.0,
                                        -2 + 11.0 / 16.0)),
                        version.name());
            } else {
                assertTrue(pitcherCollision.isNull(), version.name());
            }
        }
    }

    @Test
    void bedrockAndViaSnapshotReloadsInvalidateImmediately() {
        int stone = BlockIds.STONE.defaultState();
        int oakSlab = REGISTRY.block("minecraft:oak_slab").defaultState();
        int pistonHead = BlockIds.PISTON_HEAD.defaultState();

        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_26_2);
        assertFalse(ClientBlockShapes.hasMovementAlternatives(player));
        assertFalse(ViaClientBlockShapeMappings.replacesBlockStates(player));

        // Direct mutation of bedrockState immediately enables alternatives and flips back when cleared.
        player.bedrockState = new BedrockPlayerState(player.playerUUID);
        assertTrue(ClientBlockShapes.hasMovementAlternatives(player));
        player.bedrockState = null;
        assertFalse(ClientBlockShapes.hasMovementAlternatives(player));

        // Installing a Via snapshot immediately enables alternatives for replaced versions only.
        var map26_2 = new Int2ObjectOpenHashMap<Replacement>();
        map26_2.put(stone, new Replacement(oakSlab));
        var map1_21_4 = new Int2ObjectOpenHashMap<Replacement>();
        map1_21_4.put(stone, new Replacement(pistonHead));

        EnumMap<ClientVersion, VersionMappings> versions = new EnumMap<>(ClientVersion.class);
        versions.put(
                ClientVersion.V_26_2,
                new VersionMappings(Int2ObjectMaps.unmodifiable(map26_2), Set.of(REGISTRY.blockIndex(stone))));
        versions.put(
                ClientVersion.V_1_21_4,
                new VersionMappings(Int2ObjectMaps.unmodifiable(map1_21_4), Set.of(REGISTRY.blockIndex(stone))));
        ViaClientBlockShapeMappings.swapSnapshot(new Snapshot(versions));

        assertTrue(ClientBlockShapes.hasMovementAlternatives(player));
        assertTrue(ViaClientBlockShapeMappings.replacesBlockStates(player));
        assertEquals(oakSlab, ViaClientBlockShapeMappings.clientBlockStateId(player, stone));
        assertEquals(oakSlab, ViaClientBlockShapeMappings.clientBlockStateId(player, oakSlab));
        Optional<CollisionBox> replaced = ClientBlockShapes.movementAlternative(player, stone, 1, 64, 2, 64.0);
        assertTrue(replaced.isPresent());
        assertTrue(ClientBlockShapes.sameShape(
                replaced.get(), new SimpleCollisionBox(1.0, 64.0, 2.0, 2.0, 64.5, 3.0)));
        assertTrue(ClientBlockShapes.movementAlternative(player, oakSlab, 1, 64, 2, 64.0).isEmpty());

        // Versions without Via replacements or versioned movement overrides remain direct.
        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_26_3);
        assertFalse(ClientBlockShapes.hasMovementAlternatives(player));
        assertFalse(ViaClientBlockShapeMappings.replacesBlockStates(player));
        assertTrue(ClientBlockShapes.movementAlternative(player, stone, 1, 64, 2, 64.0).isEmpty());

        // Via replacement into a block with a versioned override applies the versioned shape for 1.21.4.
        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_1_21_4);
        assertTrue(ClientBlockShapes.hasMovementAlternatives(player));
        assertEquals(pistonHead, ViaClientBlockShapeMappings.clientBlockStateId(player, stone));
        Optional<CollisionBox> legacyViaPiston = ClientBlockShapes.movementAlternative(player, stone, 1, 64, 2, 64.0);
        Optional<CollisionBox> legacyDirectPiston =
                VersionedJavaBlockShapes.movement(ClientVersion.V_1_21_4, pistonHead, 1, 64, 2);
        assertSameOptionalShape(legacyDirectPiston, legacyViaPiston, "1.21.4 via->piston_head");

        // Reloading back to an empty snapshot immediately clears Via replacements.
        ViaClientBlockShapeMappings.swapSnapshot(Snapshot.empty());
        ClientVersionFixtures.setClientVersion(player, ClientVersion.V_26_2);
        assertFalse(ClientBlockShapes.hasMovementAlternatives(player));
        assertFalse(ViaClientBlockShapeMappings.replacesBlockStates(player));
        assertEquals(stone, ViaClientBlockShapeMappings.clientBlockStateId(player, stone));
        assertTrue(ClientBlockShapes.movementAlternative(player, stone, 1, 64, 2, 64.0).isEmpty());
    }

    private static Optional<CollisionBox> referenceVersionedMovement(
            ClientVersion version, int state, int x, int y, int z) {
        if (BlockIds.is(state, BlockIds.PALE_MOSS_CARPET)) {
            if (version.isOlderThan(ClientVersion.V_26_2)
                    && BlockProps.BOTTOM.has(state)
                    && !BlockProps.BOTTOM.booleanValue(state)) {
                return Optional.of(NoCollisionBox.INSTANCE);
            }
            return Optional.empty();
        }
        if (BlockIds.is(state, BlockIds.PITCHER_CROP)) {
            if (version.isOlderThan(ClientVersion.V_1_21_5)
                    && BlockProps.AGE_4.has(state)
                    && BlockProps.AGE_4.value(state) == 0
                    && BlockProps.DOUBLE_BLOCK_HALF.has(state)
                    && BlockProps.DOUBLE_BLOCK_HALF.value(state) == 0) {
                return Optional.of(new SimpleCollisionBox(
                        x + 5.0 / 16.0,
                        y - 1.0 / 16.0,
                        z + 5.0 / 16.0,
                        x + 11.0 / 16.0,
                        y + 3.0 / 16.0,
                        z + 11.0 / 16.0));
            }
            return Optional.empty();
        }
        if (BlockIds.is(state, BlockIds.PISTON_HEAD)) {
            if (version.isOlderThan(ClientVersion.V_1_21_5)) {
                return Optional.of(new VoxelShapeCollisionBox(LegacyPistonHeadShapes.shape(
                                BlockProps.FACING.value(state), BlockProps.SHORT.booleanValue(state))
                        .move(x, y, z)));
            }
            return Optional.empty();
        }
        return Optional.empty();
    }

    private static Optional<CollisionBox> referenceVersionedVisual(
            ClientVersion version, int state, int x, int y, int z) {
        if (version.isNewerThanOrEquals(ClientVersion.V_26_3)) {
            return Optional.empty();
        }
        if (BlockIds.is(state, DRAGON_HEAD)) {
            return Optional.of(new SimpleCollisionBox(
                    x + 4.0 / 16.0, y, z + 4.0 / 16.0, x + 12.0 / 16.0, y + 8.0 / 16.0, z + 12.0 / 16.0));
        }
        if (BlockIds.is(state, BlockIds.PITCHER_CROP)
                && version.isOlderThan(ClientVersion.V_1_21_5)
                && BlockProps.DOUBLE_BLOCK_HALF.value(state) == 0
                && BlockProps.AGE_4.value(state) < 3) {
            return Optional.of(new SimpleCollisionBox(
                    x + 3.0 / 16.0, y, z + 3.0 / 16.0, x + 13.0 / 16.0, y + 15.0 / 16.0, z + 13.0 / 16.0));
        }
        return Optional.empty();
    }

    private static void assertSameOptionalShape(
            Optional<CollisionBox> expected, Optional<CollisionBox> actual, String label) {
        assertEquals(expected.isPresent(), actual.isPresent(), label);
        if (expected.isPresent()) {
            assertTrue(ClientBlockShapes.sameShape(expected.get(), actual.get()), label);
        }
    }
}
