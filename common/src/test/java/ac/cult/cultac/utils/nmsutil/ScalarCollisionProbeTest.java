package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScalarCollisionProbeTest {

    @Test
    void primitiveStepCollectionRetainsInternalFacesFloatCastingDeduplicationAndSorting() throws Exception {
        var occupancy = new BitSet();
        occupancy.set(0, 4);
        var root = Shapes.fromGrid(new double[][] {{0, 1}, {0, .25, .5, .75, 1}, {0, 1}}, false, occupancy);
        var voxel = new VoxelShapeCollisionBox(root).offset(0, 64, 0);
        var actor = SimpleCollisionBox.between(.2, 64.1, .2, .8, 65.9, .8);
        var colliders = List.of(
                voxel,
                SimpleCollisionBox.between(0, 64.3, 0, 1, 64.35, 1),
                SimpleCollisionBox.between(0, 64.5, 0, 1, 65, 1));
        var method = Collisions.class.getDeclaredMethod(
                "collectCandidateStepUpHeights", SimpleCollisionBox.class, List.class, double.class, double.class);
        method.setAccessible(true);
        assertArrayEquals(new float[] {.2F, .25F, .4F}, (float[]) method.invoke(null, actor, colliders, .6, .15));
    }
}
