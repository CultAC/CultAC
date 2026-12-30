package ac.cult.cultac.checks.impl.prediction.runner;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.data.TeleportData;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Flags that lose their proof are raised on the first settled tick that is not exempt, never on an exempt one. */
class UnsentLookSettleTest {
    private static final float SENT = 0.0F;
    private static final float TURNED = 90.0F;

    private final Check check = mock(Check.class);
    private final StringReturner verbose = () -> "turned";

    @Test
    void aRotationThatDoesNotProveTheTurnRaisesOnTheNextJudgedTick() {
        UnsentLook look = this.holding();
        look.rotationSent(SENT + 1.0F);
        this.assertRaisedAfterExemptTicks(look);
    }

    @Test
    void aStatedLookIsTakenOnlyOnceItLeavesNoFlag() {
        UnsentLook look = new UnsentLook();
        TeleportData teleport = mock(TeleportData.class);
        when(teleport.getFlags()).thenReturn(new RelativeFlag(0));
        when(teleport.getFinalYaw()).thenReturn(TURNED);
        look.teleportAnswered(teleport);
        look.turnedWithoutSending(TURNED, 0.0F, SENT);
        assertTrue(look.holdsStated());
        PredictionResult flagged = mock(PredictionResult.class);
        when(flagged.getFlags()).thenReturn(List.of(new PredictionResult.Flag(this.check, this.verbose, 1.0D)));
        look.withhold(flagged, flagged);
        assertFalse(look.taken());
        look.withhold(flagged, mock(PredictionResult.class));
        assertTrue(look.taken());
        look.teleportAnswered(teleport);
        look.turnedWithoutSending(TURNED, 0.0F, SENT);
        assertFalse(look.taken());
    }

    @Test
    void aProvingRotationOnAnExemptTickRaisesNothing() {
        UnsentLook look = this.holding();
        look.rotationSent(TURNED + 0.5F);
        look.settle(exempt());
        PredictionResult next = mock(PredictionResult.class);
        look.settle(next);
        verify(next, never()).addFlag(any(), any(), anyDouble());
    }

    /** A turn from {@link #SENT} to {@link #TURNED} whose first held tick withheld one flag. */
    private UnsentLook holding() {
        UnsentLook look = new UnsentLook();
        look.rotationSent(SENT);
        look.tickMovementSent();
        look.teleportAnswered(null);
        look.turnedWithoutSending(TURNED, 0.0F, SENT);
        PredictionResult sent = mock(PredictionResult.class);
        when(sent.getFlags()).thenReturn(List.of(new PredictionResult.Flag(this.check, this.verbose, 1.0D)));
        look.withhold(sent, mock(PredictionResult.class));
        return look;
    }

    private void assertRaisedAfterExemptTicks(UnsentLook look) {
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult exempt = exempt();
            look.settle(exempt);
            verify(exempt, never()).addFlag(any(), any(), anyDouble());
        }
        PredictionResult judged = mock(PredictionResult.class);
        look.settle(judged);
        verify(judged).addFlag(this.check, this.verbose, 1.0D);
        PredictionResult after = mock(PredictionResult.class);
        look.settle(after);
        verify(after, never()).addFlag(any(), any(), anyDouble());
    }

    private static PredictionResult exempt() {
        PredictionResult result = mock(PredictionResult.class);
        when(result.isExempt()).thenReturn(true);
        return result;
    }
}
