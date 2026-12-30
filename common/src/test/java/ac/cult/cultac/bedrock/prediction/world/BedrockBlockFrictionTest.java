package ac.cult.cultac.bedrock.prediction.world;

import static org.junit.Assert.assertEquals;

import ac.cult.cultac.bedrock.prediction.geometry.BlockPosition;
import java.util.List;
import org.junit.Test;

public final class BedrockBlockFrictionTest {
    @Test
    public void brittleIceIsAsSlipperyAsIce() {
        assertEquals(BedrockBlockFriction.ICE, friction("minecraft:brittle_ice"), 0.0D);
        assertEquals(BedrockBlockFriction.ICE, friction("minecraft:ice"), 0.0D);
        assertEquals(BedrockBlockFriction.ICE, friction("minecraft:packed_ice"), 0.0D);
        assertEquals(BedrockBlockFriction.ICE, friction("minecraft:frosted_ice[age=2]"), 0.0D);
        assertEquals(BedrockBlockFriction.BLUE_ICE, friction("minecraft:blue_ice"), 0.0D);
    }

    private static double friction(String javaState) {
        int bracket = javaState.indexOf('[');
        String identifier = bracket < 0 ? javaState : javaState.substring(0, bracket);
        return BedrockBlockFriction.from(
                PlacedBlockCollision.manual(new BlockPosition(0, 64, 0), javaState, identifier, List.of()));
    }
}
