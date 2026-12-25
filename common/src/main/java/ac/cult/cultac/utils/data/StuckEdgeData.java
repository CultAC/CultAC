package ac.cult.cultac.utils.data;

import lombok.AllArgsConstructor;
import lombok.Data;

@AllArgsConstructor
@Data
public class StuckEdgeData {
    boolean north, south, east, west, zeroHorizBug;
    /** Whether a slow move ends between two supports closer together than a step of the back-off; not an edge. */
    boolean gap;

    public boolean isOnEdge() {
        return north || south || east || west;
    }
}
