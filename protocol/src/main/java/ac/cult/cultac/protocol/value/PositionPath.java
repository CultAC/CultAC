package ac.cult.cultac.protocol.value;

import java.util.List;
import java.util.Objects;

/** Absolute wire positions. A stepped path ends at its final step. */
public sealed interface PositionPath permits PositionPath.Linear, PositionPath.Stepped {
    Vec3d endPosition();

    record Linear(Vec3d endPosition) implements PositionPath {
        public Linear {
            Objects.requireNonNull(endPosition);
        }
    }

    /**
     * {@code startImmediately} is PositionPath.Stepped's flag, with which SteppedInterpolationHandler#startInterpolating
     * cancels the active interpolation first; false on wires before 26.4, which carry none.
     */
    record Stepped(List<Step> steps, boolean startImmediately) implements PositionPath {
        public Stepped {
            steps = List.copyOf(steps);
            if (steps.isEmpty()) throw new IllegalArgumentException("A stepped position path needs an endpoint");
        }

        public Stepped(List<Step> steps) {
            this(steps, false);
        }

        @Override
        public Vec3d endPosition() {
            return steps.get(steps.size() - 1).position();
        }
    }

    record Step(Vec3d position, int tickOffset) {
        public Step {
            Objects.requireNonNull(position);
        }
    }
}
