package ac.cult.cultac.protocol.value;

import java.util.List;

/** Wire deltas in units of 1/4096 block; stepped paths retain each tick offset. */
public sealed interface EntityDelta permits EntityDelta.Linear, EntityDelta.Stepped {
    Linear ZERO = new Linear((short) 0, (short) 0, (short) 0);

    record Linear(short x, short y, short z) implements EntityDelta {}

    /**
     * {@code startImmediately} is VecDelta.Stepped's flag, with which SteppedInterpolationHandler#startInterpolating
     * cancels the active interpolation first; false on wires before 26.4, which carry none.
     */
    record Stepped(List<Step> steps, boolean startImmediately) implements EntityDelta {
        public Stepped {
            steps = List.copyOf(steps);
        }

        public Stepped(List<Step> steps) {
            this(steps, false);
        }
    }

    record Step(short x, short y, short z, int ticks) {}
}
