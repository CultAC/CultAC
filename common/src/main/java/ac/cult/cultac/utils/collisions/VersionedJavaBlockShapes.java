package ac.cult.cultac.utils.collisions;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.NoCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.IntPredicate;

final class VersionedJavaBlockShapes {
    private static final int STATE_COUNT = DataTables.defaults().registry().stateCount();
    private static final BlockDefinition DRAGON_HEAD =
            DataTables.defaults().registry().block("minecraft:dragon_head");
    private static final List<ShapeOverride> MOVEMENT_OVERRIDES = List.of(
            movement(BlockIds.PALE_MOSS_CARPET, VersionedJavaBlockShapes::paleMossCarpetMovement),
            movement(BlockIds.PITCHER_CROP, VersionedJavaBlockShapes::pitcherCropMovement),
            movement(BlockIds.PISTON_HEAD, VersionedJavaBlockShapes::pistonHeadMovement));

    private static final List<ShapeOverride> VISUAL_OVERRIDES = List.of(
            movement(DRAGON_HEAD, VersionedJavaBlockShapes::dragonHeadVisual),
            movement(BlockIds.PITCHER_CROP, VersionedJavaBlockShapes::pitcherCropVisual));

    private static final long[][] MOVEMENT_CANDIDATES_BY_VERSION = buildCandidatesByVersion(MOVEMENT_OVERRIDES);
    private static final long[][] VISUAL_CANDIDATES_BY_VERSION = buildCandidatesByVersion(VISUAL_OVERRIDES);

    private VersionedJavaBlockShapes() {}

    static boolean hasMovementOverrides(ClientVersion shapeVersion) {
        return MOVEMENT_CANDIDATES_BY_VERSION[shapeVersion.ordinal()] != null;
    }

    static long[] movementCandidateBits(ClientVersion shapeVersion) {
        return MOVEMENT_CANDIDATES_BY_VERSION[shapeVersion.ordinal()];
    }

    static Optional<CollisionBox> movement(CultPlayer player, int state, int x, int y, int z) {
        if (player == null || player.bedrockState != null) {
            return Optional.empty();
        }
        return movement(player.getClientVersion(), state, x, y, z);
    }

    static Optional<CollisionBox> visual(CultPlayer player, int state, int x, int y, int z) {
        if (player == null || player.bedrockState != null) {
            return Optional.empty();
        }
        return visual(player.getClientVersion(), state, x, y, z);
    }

    static Optional<CollisionBox> visual(ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (state < 0 || state >= STATE_COUNT) {
            return Optional.empty();
        }
        long[] bits = VISUAL_CANDIDATES_BY_VERSION[shapeVersion.ordinal()];
        if (bits == null || (bits[state >>> 6] & (1L << state)) == 0L) {
            return Optional.empty();
        }
        return firstMatch(VISUAL_OVERRIDES, shapeVersion, state, x, y, z);
    }

    // The same Java geometry rules serve Java clients and the sparse Bedrock catalog's baseline.
    // State remains in the server registry; only the requested shape version changes.
    static Optional<CollisionBox> movement(ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (state < 0 || state >= STATE_COUNT) {
            return Optional.empty();
        }
        long[] bits = MOVEMENT_CANDIDATES_BY_VERSION[shapeVersion.ordinal()];
        if (bits == null || (bits[state >>> 6] & (1L << state)) == 0L) {
            return Optional.empty();
        }
        return firstMatch(MOVEMENT_OVERRIDES, shapeVersion, state, x, y, z);
    }

    private static long[][] buildCandidatesByVersion(List<ShapeOverride> overrides) {
        int[] matchedStates = matchedStates(overrides);
        ClientVersion[] versions = ClientVersion.values();
        long[][] byVersion = new long[versions.length][];
        int wordCount = (STATE_COUNT + 63) >>> 6;
        List<long[]> unique = new ArrayList<>();
        for (ClientVersion version : versions) {
            long[] bits = null;
            for (int state : matchedStates) {
                if (firstMatch(overrides, version, state, 0, 0, 0).isPresent()) {
                    if (bits == null) {
                        bits = new long[wordCount];
                    }
                    bits[state >>> 6] |= 1L << state;
                }
            }
            if (bits != null) {
                byVersion[version.ordinal()] = internBits(unique, bits);
            }
        }
        return byVersion;
    }

    private static int[] matchedStates(List<ShapeOverride> overrides) {
        int[] matched = new int[128];
        int count = 0;
        for (int state = 0; state < STATE_COUNT; state++) {
            for (int i = 0, size = overrides.size(); i < size; i++) {
                if (overrides.get(i).matches(state)) {
                    if (count == matched.length) {
                        matched = Arrays.copyOf(matched, count * 2);
                    }
                    matched[count++] = state;
                    break;
                }
            }
        }
        return Arrays.copyOf(matched, count);
    }

    private static long[] internBits(List<long[]> unique, long[] candidate) {
        for (int i = 0, size = unique.size(); i < size; i++) {
            long[] existing = unique.get(i);
            if (Arrays.equals(existing, candidate)) {
                return existing;
            }
        }
        unique.add(candidate);
        return candidate;
    }

    private static Optional<CollisionBox> firstMatch(
            List<ShapeOverride> overrides, ClientVersion shapeVersion, int state, int x, int y, int z) {
        for (int i = 0, size = overrides.size(); i < size; i++) {
            ShapeOverride override = overrides.get(i);
            if (override.matches(state)) {
                return override.create(shapeVersion, state, x, y, z);
            }
        }
        return Optional.empty();
    }

    private static Optional<CollisionBox> paleMossCarpetMovement(
            ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (shapeVersion.isNewerThanOrEquals(ClientVersion.V_26_2)) {
            return Optional.empty();
        }
        if (isRaisedMossyCarpet(state)) {
            return Optional.of(NoCollisionBox.INSTANCE);
        }
        return Optional.empty();
    }

    private static Optional<CollisionBox> pitcherCropMovement(
            ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (shapeVersion.isNewerThanOrEquals(ClientVersion.V_1_21_5)
                || !BlockProps.AGE_4.has(state)
                || BlockProps.AGE_4.value(state) != 0
                || !BlockProps.DOUBLE_BLOCK_HALF.has(state)
                || BlockProps.DOUBLE_BLOCK_HALF.value(state) != 0) {
            return Optional.empty();
        }
        // Vanilla PitcherCropBlock#getCollisionShape checks AGE first through 1.21.4;
        // from 1.21.5 it checks HALF first, so an upper age-zero crop has no collision.
        return Optional.of(box(x, y, z, 5, -1, 5, 11, 3, 11));
    }

    private static Optional<CollisionBox> dragonHeadVisual(ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (shapeVersion.isNewerThanOrEquals(ClientVersion.V_26_3)) {
            return Optional.empty();
        }
        // SkullBlock#getShape uses the ordinary 8-pixel skull through 26.2.
        // 26.3 adds the separate 8.5-pixel-high dragon outline, without changing collision.
        return Optional.of(box(x, y, z, 4, 0, 4, 12, 8, 12));
    }

    private static Optional<CollisionBox> pitcherCropVisual(
            ClientVersion shapeVersion, int state, int x, int y, int z) {
        if (shapeVersion.isNewerThanOrEquals(ClientVersion.V_1_21_5)
                || BlockProps.DOUBLE_BLOCK_HALF.value(state) != 0
                || BlockProps.AGE_4.value(state) >= 3) return Optional.empty();
        // Through 1.21.4, getShape indexes UPPER_SHAPE_BY_AGE using
        // min(abs(4 - (age + 1)), 1): upper ages 0..2 use FULL_UPPER_SHAPE.
        // The 1.21.5 state-shape function instead makes these states empty.
        return Optional.of(box(x, y, z, 3, 0, 3, 13, 15, 13));
    }

    private static boolean isRaisedMossyCarpet(int state) {
        // Vanilla MossyCarpetBlock.BASE is the shared "bottom" property.
        return BlockProps.BOTTOM.has(state) && !BlockProps.BOTTOM.booleanValue(state);
    }

    private static Optional<CollisionBox> pistonHeadMovement(ClientVersion version, int state, int x, int y, int z) {
        if (version.isNewerThanOrEquals(ClientVersion.V_1_21_5)) return Optional.empty();
        return Optional.of(new VoxelShapeCollisionBox(
                LegacyPistonHeadShapes.shape(BlockProps.FACING.value(state), BlockProps.SHORT.booleanValue(state))
                        .move(x, y, z)));
    }

    private static ShapeOverride movement(BlockDefinition material, ShapeFactory factory) {
        return movement(state -> BlockIds.is(state, material), factory);
    }

    private static ShapeOverride movement(IntPredicate matcher, ShapeFactory factory) {
        return new ShapeOverride(matcher, factory);
    }

    private static SimpleCollisionBox box(
            int x, int y, int z, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return new SimpleCollisionBox(
                x + minX / 16.0D,
                y + minY / 16.0D,
                z + minZ / 16.0D,
                x + maxX / 16.0D,
                y + maxY / 16.0D,
                z + maxZ / 16.0D);
    }

    private record ShapeOverride(IntPredicate matcher, ShapeFactory factory) {
        boolean matches(int state) {
            return matcher.test(state);
        }

        Optional<CollisionBox> create(ClientVersion shapeVersion, int state, int x, int y, int z) {
            return factory.create(shapeVersion, state, x, y, z);
        }
    }

    @FunctionalInterface
    private interface ShapeFactory {
        Optional<CollisionBox> create(ClientVersion shapeVersion, int state, int x, int y, int z);
    }
}
