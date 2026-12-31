package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.ComplexCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.NoCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import java.util.ArrayList;
import java.util.List;

public final class NativeBlockCollisionHelper {
    private NativeBlockCollisionHelper() {}

    public static CollisionBox getCollisionBox(CultPlayer player, int state, int x, int y, int z, double entityBottom) {
        return getCollisionBox(
                player,
                state,
                x,
                y,
                z,
                entityBottom,
                JavaCollisionState.readsActor(state) ? JavaCollisionState.current(player) : null);
    }

    public static CollisionBox getCollisionBox(
            CultPlayer player, int state, int x, int y, int z, double entityBottom, JavaCollisionState actor) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) {
            return NoCollisionBox.INSTANCE;
        }

        return collider(player, getCollisionShape(player, state, x, y, z, entityBottom, actor), x, y, z);
    }

    /** {@link #getContextFreeCollisionShape} as a collider at the block's position. */
    public static CollisionBox getContextFreeCollisionBox(CultPlayer player, int state, int x, int y, int z) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) {
            return NoCollisionBox.INSTANCE;
        }

        return collider(player, getContextFreeCollisionShape(player, state, x, y, z), x, y, z);
    }

    /**
     * BlockState#getCollisionShape(BlockGetter, BlockPos), which queries CollisionContext.empty(): no moving entity,
     * so its isAbove returns the caller's default and it never descends. Scaffolding is therefore its stable shape
     * and powder snow, which reads only an entity, is empty. Vanilla probes that pass no entity use this shape, never
     * the actor's.
     */
    public static VoxelShape getContextFreeCollisionShape(CultPlayer player, int state, int x, int y, int z) {
        return getCollisionShape(
                player,
                state,
                new ac.cult.blocksim.engine.BlockPos(x, y, z),
                Double.NaN,
                null,
                EntityCollisionContext.emptyContext());
    }

    static CollisionBox collider(CultPlayer player, VoxelShape shape, int x, int y, int z) {
        // Entity#collideWithShapes scans VoxelShape's cells, including internal
        // faces when a server update places the actor partly inside a shape.
        boolean voxelMovement = !player.isBedrockMovement();
        if (voxelMovement && !shape.isEmpty())
            return new VoxelShapeCollisionBox(shape, shape == Shapes.block()).offset(x, y, z);
        return fromShape(shape, x, y, z);
    }

    /** Adds getCollisionBox's boxes to {@code result} when any of them intersects {@code query}. */
    public static void addIfAnyIntersects(
            CultPlayer player,
            int state,
            int x,
            int y,
            int z,
            double entityBottom,
            JavaCollisionState actor,
            SimpleCollisionBox query,
            List<SimpleCollisionBox> scratch,
            List<SimpleCollisionBox> result) {
        VoxelShape shape = getCollisionShape(player, state, x, y, z, entityBottom, actor);
        if (shape.isEmpty()) return;
        if (shape == Shapes.block() && !player.isBedrockMovement() && query.getClass() == SimpleCollisionBox.class) {
            // The single box VoxelShapeCollisionBox.downCast emits for a unit cube.
            double minX = 0.0 + x, minY = 0.0 + y, minZ = 0.0 + z;
            double maxX = 1.0 + x, maxY = 1.0 + y, maxZ = 1.0 + z;
            if (maxX - SimpleCollisionBox.COLLISION_EPSILON > query.minX
                    && minX + SimpleCollisionBox.COLLISION_EPSILON < query.maxX
                    && maxY - SimpleCollisionBox.COLLISION_EPSILON > query.minY
                    && minY + SimpleCollisionBox.COLLISION_EPSILON < query.maxY
                    && maxZ - SimpleCollisionBox.COLLISION_EPSILON > query.minZ
                    && minZ + SimpleCollisionBox.COLLISION_EPSILON < query.maxZ)
                result.add(SimpleCollisionBox.between(minX, minY, minZ, maxX, maxY, maxZ));
            return;
        }
        var boxes = !player.isBedrockMovement()
                        && query.getClass() == SimpleCollisionBox.class
                        && shape.hasFiniteCoordinates()
                ? ClientShapeBoxes.cached(shape)
                : null;
        if (boxes != null) {
            // The boxes VoxelShapeCollisionBox.downCast emits for a translated cached shape.
            for (int i = 0; i < boxes.size(); i++) {
                var box = boxes.get(i);
                double x1 = box.minX() + x, y1 = box.minY() + y, z1 = box.minZ() + z;
                double x2 = box.maxX() + x, y2 = box.maxY() + y, z2 = box.maxZ() + z;
                if (Math.max(x1, x2) - SimpleCollisionBox.COLLISION_EPSILON > query.minX
                        && Math.min(x1, x2) + SimpleCollisionBox.COLLISION_EPSILON < query.maxX
                        && Math.max(y1, y2) - SimpleCollisionBox.COLLISION_EPSILON > query.minY
                        && Math.min(y1, y2) + SimpleCollisionBox.COLLISION_EPSILON < query.maxY
                        && Math.max(z1, z2) - SimpleCollisionBox.COLLISION_EPSILON > query.minZ
                        && Math.min(z1, z2) + SimpleCollisionBox.COLLISION_EPSILON < query.maxZ) {
                    for (int j = 0; j < boxes.size(); j++) {
                        var part = boxes.get(j);
                        result.add(SimpleCollisionBox.between(
                                part.minX() + x,
                                part.minY() + y,
                                part.minZ() + z,
                                part.maxX() + x,
                                part.maxY() + y,
                                part.maxZ() + z));
                    }
                    return;
                }
            }
            return;
        }
        addIfAnyIntersects(collider(player, shape, x, y, z), query, scratch, result);
    }

    /** Adds {@code box}'s boxes to {@code result} when any of them intersects {@code query}. */
    public static void addIfAnyIntersects(
            CollisionBox box,
            SimpleCollisionBox query,
            List<SimpleCollisionBox> scratch,
            List<SimpleCollisionBox> result) {
        scratch.clear();
        box.downCast(scratch);
        for (int i = 0; i < scratch.size(); i++) {
            if (query.isIntersected(scratch.get(i))) {
                result.addAll(scratch);
                return;
            }
        }
    }

    public static CollisionBox getSelectionBox(CultPlayer player, int state, int x, int y, int z) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) {
            return NoCollisionBox.INSTANCE;
        }

        return fromShape(getSelectionShape(player, state, x, y, z), x, y, z);
    }

    public static VoxelShape getCollisionShape(CultPlayer player, int state, int x, int y, int z) {
        return getCollisionShape(player, state, x, y, z, player == null ? Double.NaN : player.y);
    }

    public static VoxelShape getCollisionShape(CultPlayer player, int state, int x, int y, int z, double entityBottom) {
        return getCollisionShape(
                player,
                state,
                x,
                y,
                z,
                entityBottom,
                JavaCollisionState.readsActor(state) ? JavaCollisionState.current(player) : null);
    }

    public static VoxelShape getCollisionShape(
            CultPlayer player, int state, int x, int y, int z, double entityBottom, JavaCollisionState actor) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) {
            return Shapes.empty();
        }

        if (BlockIds.is(state, BlockIds.POWDER_SNOW) && actor != null) {
            return actor.powderSnowShape(y, entityBottom);
        }

        if (actor != null && JavaCollisionState.isLiquidBlock(state)) {
            return actor.liquidShape(player, state, x, y, z, entityBottom);
        }

        if (BlockIds.is(state, BlockIds.MOVING_PISTON)) {
            return player.compensatedWorld.pistons.getMovingPistonCollisionShape(new BlockPos(x, y, z));
        }

        var fixed = player.compensatedWorld.geometry().staticCollision(state);
        if (fixed != null) return fixed;

        // CollisionContext.of(entity) reads the moving entity's own isDescending, not its rider's shift key.
        boolean descending = actor == null ? player.isSneaking : actor.descending();
        return player.compensatedWorld
                .geometry()
                .collision(
                        state,
                        new ac.cult.blocksim.engine.BlockPos(x, y, z),
                        entityContext(player, entityBottom, descending));
    }

    /** Inputs shared only by one synchronous old/new-state shape comparison. */
    public static VoxelShape getCollisionShape(
            CultPlayer player,
            int state,
            ac.cult.blocksim.engine.BlockPos pos,
            double entityBottom,
            JavaCollisionState actor,
            EntityCollisionContext context) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) return Shapes.empty();
        if (BlockIds.is(state, BlockIds.POWDER_SNOW) && actor != null)
            return actor.powderSnowShape(pos.y(), entityBottom);
        if (actor != null && !context.alwaysCollideWithFluid() && JavaCollisionState.isLiquidBlock(state))
            return actor.liquidShape(player, state, pos.x(), pos.y(), pos.z(), entityBottom);
        if (BlockIds.is(state, BlockIds.MOVING_PISTON))
            return player.compensatedWorld.pistons.getMovingPistonCollisionShape(
                    new BlockPos(pos.x(), pos.y(), pos.z()));
        var fixed = player.compensatedWorld.geometry().staticCollision(state);
        if (fixed != null) return fixed;
        return player.compensatedWorld.geometry().collision(state, pos, context);
    }

    public static VoxelShape getSelectionShape(CultPlayer player, int state, int x, int y, int z) {
        if (player == null
                || player.compensatedWorld == null
                || state < 0
                || DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) {
            return Shapes.empty();
        }

        return player.compensatedWorld
                .geometry()
                .outline(state, new ac.cult.blocksim.engine.BlockPos(x, y, z), entityContext(player, player.y));
    }

    /** VoxelShape.toAabbs uses this same ordered callback, without needing native box objects. */
    public static List<SimpleCollisionBox> toBoxes(VoxelShape shape) {
        var cached = ClientShapeBoxes.cached(shape);
        if (cached != null) {
            List<SimpleCollisionBox> boxes = new ArrayList<>(cached.size());
            for (int i = 0; i < cached.size(); i++) {
                var box = cached.get(i);
                boxes.add(SimpleCollisionBox.between(
                        box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()));
            }
            return boxes;
        }
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        shape.forEachBox((minX, minY, minZ, maxX, maxY, maxZ) ->
                boxes.add(SimpleCollisionBox.between(minX, minY, minZ, maxX, maxY, maxZ)));
        return boxes;
    }

    public static CollisionBox fromShape(VoxelShape shape, int x, int y, int z) {
        if (shape == null || shape.isEmpty()) {
            return NoCollisionBox.INSTANCE;
        }

        var result = new ColliderBuilder(x, y, z);
        ClientShapeBoxes.forEach(shape, result);
        return result.complex != null ? result.complex : result.first == null ? NoCollisionBox.INSTANCE : result.first;
    }

    private static final class ColliderBuilder implements VoxelShape.BoxConsumer {
        final int x, y, z;
        SimpleCollisionBox first;
        ComplexCollisionBox complex;

        ColliderBuilder(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public void accept(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            // Normalize before adding offsets, then normalize again as between(...).move(...) does.
            var box = SimpleCollisionBox.between(
                    Math.min(minX, maxX) + x,
                    Math.min(minY, maxY) + y,
                    Math.min(minZ, maxZ) + z,
                    Math.max(minX, maxX) + x,
                    Math.max(minY, maxY) + y,
                    Math.max(minZ, maxZ) + z);
            if (first == null) first = box;
            else {
                if (complex == null) {
                    complex = new ComplexCollisionBox();
                    complex.add(first);
                }
                complex.add(box);
            }
        }
    }

    public static EntityCollisionContext entityContext(CultPlayer player, double entityBottom) {
        return entityContext(player, entityBottom, player.isSneaking);
    }

    private static EntityCollisionContext entityContext(CultPlayer player, double entityBottom, boolean descending) {
        return player.compensatedWorld.geometry().entityContext(entityBottom, descending, heldItem(player));
    }

    private static String heldItem(CultPlayer player) {
        String selectionItem = player.compensatedWorld.selectionHeldItemKey();
        if (selectionItem != null) return selectionItem;
        try {
            var held = player.getInventory().getHeldItem();
            return held == null || held.isEmpty() ? "minecraft:air" : held.itemKey();
        } catch (RuntimeException ignored) {
            return "minecraft:air";
        }
    }
}
