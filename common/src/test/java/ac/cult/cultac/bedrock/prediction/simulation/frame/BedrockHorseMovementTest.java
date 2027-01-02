package ac.cult.cultac.bedrock.prediction.simulation.frame;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class BedrockHorseMovementTest {
    /** 60 degrees at the slowest rate are 7.56, which the client's wrap shifts by 180 and back. */
    @Test
    public void wrappingRoundsTheYawAsTheClientDoes() {
        assertEquals(7.5599976F, BedrockHorseMovement.yawAfterControl(0.0F, 60.0F), 0.0F);
    }

    @Test
    public void theHorseTurnsTheShortWayAcross180Degrees() {
        float yaw = BedrockHorseMovement.yawAfterControl(179.0F, -171.0F);

        assertEquals(-178.27777F, yaw, 1.0E-4F);
    }
}
