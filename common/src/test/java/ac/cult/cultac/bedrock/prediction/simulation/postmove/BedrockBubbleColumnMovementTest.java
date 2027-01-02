package ac.cult.cultac.bedrock.prediction.simulation.postmove;

import static org.junit.Assert.assertEquals;

import ac.cult.cultac.bedrock.prediction.world.BubbleColumnLayer;
import ac.cult.cultac.bedrock.prediction.world.BubbleColumnState;
import java.util.List;
import org.junit.Test;

public final class BedrockBubbleColumnMovementTest {
    @Test
    public void mixedBubbleColumnsRetainEachLayersDragDirection() {
        BubbleColumnState state = state(List.of(
                BubbleColumnLayer.inside(4, false, 0L, Long.MAX_VALUE),
                BubbleColumnLayer.inside(4, true, 0L, Long.MAX_VALUE)));

        assertEquals(0.03F, BedrockBubbleColumnMovement.velocityY(state, 0.0F, 4.0D, 1L), 1.0E-7F);
    }

    @Test
    public void aboveAndInsideLayersUseTheirOwnBedrockCaps() {
        BubbleColumnState upward = state(List.of(
                BubbleColumnLayer.inside(4, false, 0L, Long.MAX_VALUE),
                BubbleColumnLayer.above(5, false, 0L, Long.MAX_VALUE)));
        BubbleColumnState downward = state(List.of(
                BubbleColumnLayer.inside(4, true, 0L, Long.MAX_VALUE),
                BubbleColumnLayer.above(5, true, 0L, Long.MAX_VALUE)));

        assertEquals(0.8F, BedrockBubbleColumnMovement.velocityY(upward, 0.69F, 4.0D, 1L), 1.0E-7F);
        assertEquals(-0.33F, BedrockBubbleColumnMovement.velocityY(downward, -0.29F, 4.0D, 1L), 1.0E-7F);
    }

    private static BubbleColumnState state(List<BubbleColumnLayer> layers) {
        return new BubbleColumnState(4.0D, 5.0D, 5.0D, 6.0D, 1.8D, layers);
    }
}
