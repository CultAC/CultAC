package ac.cult.cultac.bedrock.prediction.simulation.postmove;

import ac.cult.cultac.bedrock.prediction.world.BubbleColumnLayer;
import ac.cult.cultac.bedrock.prediction.world.BubbleColumnLayerType;
import ac.cult.cultac.bedrock.prediction.world.BubbleColumnState;

final class BedrockBubbleColumnMovement {
    private BedrockBubbleColumnMovement() {}

    static float velocityY(BubbleColumnState bubbleColumn, float currentVelocityY, double feetY, long simulationTick) {
        if (!Float.isFinite(currentVelocityY)) {
            throw new IllegalArgumentException("bubble column vertical velocity must be finite");
        }
        int minBlockY = (int) Math.floor(feetY + 0.001D);
        int maxBlockY = (int) Math.floor(feetY + bubbleColumn.playerHeight() - 0.001D);
        float velocityY = currentVelocityY;
        for (BubbleColumnLayer layer : bubbleColumn.layers()) {
            if (!layer.activeAt(simulationTick) || layer.blockY() < minBlockY || layer.blockY() > maxBlockY) {
                continue;
            }
            velocityY = applyLayer(velocityY, layer);
        }
        return velocityY;
    }

    private static float applyLayer(float velocityY, BubbleColumnLayer layer) {
        boolean above = layer.type() == BubbleColumnLayerType.ABOVE;
        if (layer.dragDown()) {
            // The vanilla entity-inside handling applies -0.03 with caps
            // -0.9/-0.3.
            return Math.max(velocityY - 0.03F, above ? -0.9F : -0.3F);
        }
        return Math.min(velocityY + (above ? 0.1F : 0.06F), above ? 1.8F : 0.7F);
    }
}
