package ac.cult.cultac.bedrock.prediction.world;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import java.util.List;
import org.junit.Test;

public class BedrockBlockMaterialsTest {
    @Test
    public void everyRegisteredBlockHasAMaterial() {
        var materials = BedrockBlockMaterials.bundled();
        for (BlockDefinition block : DataTables.defaults().registry().blocks()) {
            var placed = PlacedBlockCollision.manual(new BlockPosition(0, 0, 0), block.key(), block.key(), List.of());
            materials.blocksMotion(placed);
        }
    }
}
