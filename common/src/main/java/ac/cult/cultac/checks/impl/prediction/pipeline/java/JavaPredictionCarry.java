package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GeyserVelocity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Complete states attached to the runner's existing next-tick velocity candidates. */
public record JavaPredictionCarry(PacketEntity actor, double fallDistance, List<State> states)
        implements PredictionCarry {
    public JavaPredictionCarry(PacketEntity actor, double fallDistance) {
        this(actor, fallDistance, List.of());
    }

    public JavaPredictionCarry {
        requireDistance(fallDistance);
        states = List.copyOf(states);
    }

    /** Every carried state with x and z of its deltaMovement times {@code factor}; beside the unchanged ones where {@code open}. */
    public JavaPredictionCarry withSpeedFactor(float factor, boolean open) {
        var next = new ArrayList<State>(states.size() * (open ? 2 : 1));
        for (var state : states) {
            Vec3 velocity = state.velocity();
            if (open) addOnce(next, state);
            addOnce(
                    next,
                    new State(
                            new Vec3(velocity.x * factor, velocity.y, velocity.z * factor),
                            state.fallDistance(),
                            state.stuckSpeed()));
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    /** The loading player's block entity tick runs without an intervening travel. */
    public JavaPredictionCarry afterGeysers(List<Double> caps) {
        var next = new ArrayList<State>(states.size());
        for (var state : states) {
            addOnce(next, new State(
                    GeyserVelocity.launch(state.velocity(), caps),
                    GeyserVelocity.capFallDistance(state.fallDistance(), state.velocity().y),
                    state.stuckSpeed()));
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    /** LocalPlayer#onGameModeChanged changes only deltaMovement.Y of every carried state. */
    public JavaPredictionCarry withVelocityY(double y) {
        var next = new ArrayList<State>(states.size());
        for (var state : states)
            addOnce(next, new State(state.velocity().with(Direction.Axis.Y, y), state.fallDistance(), state.stuckSpeed()));
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    /** These states and the same ones with each of {@code speeds} as their vertical deltaMovement. */
    public JavaPredictionCarry withVelocitiesY(double[] speeds) {
        return withVelocities(Direction.Axis.Y, speeds);
    }

    /** Adds a state with each of {@code speeds} on {@code axis} of its velocity. */
    public JavaPredictionCarry withVelocities(Direction.Axis axis, double... speeds) {
        var next = new ArrayList<State>(states);
        for (var state : states) {
            for (double speed : speeds) {
                Vec3 velocity = state.velocity().with(axis, speed);
                addOnce(next, new State(velocity, state.fallDistance(), state.stuckSpeed()));
            }
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    /** Every carried state with each of {@code velocities} as its deltaMovement. */
    public JavaPredictionCarry replacingVelocities(Collection<Vec3> velocities) {
        var next = new ArrayList<State>(states.size() * velocities.size());
        for (var state : states) {
            for (Vec3 velocity : velocities) {
                addOnce(next, new State(velocity, state.fallDistance(), state.stuckSpeed()));
            }
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    /**
     * Entity#move applied and cleared every state's stuckSpeedMultiplier, and Player#makeStuckInBlock set none again: the
     * tick flew.
     */
    public JavaPredictionCarry withoutStuckSpeed() {
        boolean stuck = false;
        for (var state : states) stuck |= state.stuckSpeed() != null;
        return stuck ? afterUnseenMove(false, null) : this;
    }

    /**
     * Entity#move applied and cleared every state's stuckSpeedMultiplier, and the tick's inside-block pass either set
     * none again or the one the state carried, {@code last} where it carried none.
     */
    public JavaPredictionCarry withOrWithoutStuckSpeed(Vec3 last) {
        for (var state : states) {
            Vec3 again = state.stuckSpeed() != null ? state.stuckSpeed() : last;
            if (!holdsStuckSpeed(state, null) || again != null && !holdsStuckSpeed(state, again))
                return afterUnseenMove(true, last);
        }
        return this;
    }

    /**
     * Entity#move did not run, so every state keeps {@code kept} as its stuckSpeedMultiplier, unless the tick's
     * inside-block pass set the state its own.
     */
    public JavaPredictionCarry withKeptStuckSpeed(Vec3 kept) {
        var next = new ArrayList<State>(states.size());
        for (var state : states) {
            Vec3 stuck = state.stuckSpeed() != null ? state.stuckSpeed() : kept;
            addOnce(next, new State(state.velocity(), state.fallDistance(), stuck));
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    private boolean holdsStuckSpeed(State like, Vec3 stuckSpeed) {
        for (var state : states)
            if (Objects.equals(state.stuckSpeed(), stuckSpeed)
                    && Objects.equals(state.velocity(), like.velocity())
                    && Double.compare(state.fallDistance(), like.fallDistance()) == 0) return true;
        return false;
    }

    private JavaPredictionCarry afterUnseenMove(boolean setAgain, Vec3 last) {
        var next = new ArrayList<State>(setAgain ? states.size() * 2 : states.size());
        for (var state : states) {
            Vec3 again = setAgain ? state.stuckSpeed() != null ? state.stuckSpeed() : last : null;
            if (again != null) addOnce(next, new State(state.velocity(), state.fallDistance(), again));
            addOnce(next, new State(state.velocity(), state.fallDistance(), null));
        }
        return new JavaPredictionCarry(actor, fallDistance, next);
    }

    private static void addOnce(List<State> states, State state) {
        if (!states.contains(state)) states.add(state);
    }

    public record State(Vec3 velocity, double fallDistance, Vec3 stuckSpeed) {
        public State {
            requireDistance(fallDistance);
        }
    }

    private static void requireDistance(double distance) {
        if (!Double.isFinite(distance) || distance < 0)
            throw new IllegalArgumentException("Invalid client fall distance");
    }
}
