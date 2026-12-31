package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Ordered shape decomposition; only the fixed generated geometry has a retained index. */
public final class ClientShapeBoxes {
    private ClientShapeBoxes() {}

    private static final class Defaults {
        static final Map<VoxelShape, List<Box>> BOXES = index();

        private static Map<VoxelShape, List<Box>> index() {
            var registry = DataTables.defaults().registry();
            var shapes = registry.shapes();
            var result = new IdentityHashMap<VoxelShape, List<Box>>();
            for (int state = 0; state < registry.stateCount(); state++) {
                var facts = registry.facts(state);
                result.putIfAbsent(shapes.collision(state), facts.collision());
                result.putIfAbsent(shapes.outline(state), facts.outline());
                result.putIfAbsent(shapes.support(state), facts.support());
                result.putIfAbsent(shapes.interaction(state), facts.interaction());
            }
            return Collections.unmodifiableMap(result);
        }
    }

    /** Fixed generated boxes only; transient/world-dependent shapes are never retained here. */
    public static List<Box> cached(VoxelShape shape) {
        return Defaults.BOXES.get(shape);
    }

    public static void forEach(VoxelShape shape, VoxelShape.BoxConsumer consumer) {
        var boxes = cached(shape);
        if (boxes == null) {
            shape.forEachBox(consumer);
        } else {
            for (int i = 0; i < boxes.size(); i++) {
                var box = boxes.get(i);
                consumer.accept(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
            }
        }
    }
}
