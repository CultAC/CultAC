package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.player.CultPlayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * The other states the pig or strider the player steers with a held item can be in on the client. MouseHandler#onScroll
 * selects a slot between two client ticks, before or after the client handles a movement packet there, and
 * MultiPlayerGameMode#tick claims it only with the next tick. ClientPacketListener#handleMoveEntity and
 * #handleEntityPositionSync move only a root whose rider does not steer it by then. So the root may have taken such a
 * packet or not, which its next own move tells.
 */
public final class ItemSteeredRootStates {
    /** Each packet between two ticks can double the states of a root that queues its steps. */
    private static final int MAX_STATES = 16;

    /**
     * A state the root can be in. {@code otherHand}: it met a packet since the last tick end with the other hand than
     * the engine's root. {@code changes}: how often the hand changed between those packets, the last of which the root
     * took when {@code took}, or null before the first.
     */
    private record State(
            PacketEntity.RootState root,
            SimulationProcessor.RootStart start,
            boolean otherHand,
            int changes,
            @Nullable Boolean took) {
        private State after(PacketEntity.RootState nextRoot, SimulationProcessor.RootStart nextStart) {
            return new State(nextRoot, nextStart, otherHand, changes, took);
        }

        private State met(boolean takes, boolean engineTakes) {
            return new State(
                    root,
                    start,
                    otherHand || takes != engineTakes,
                    took != null && took != takes ? changes + 1 : changes,
                    takes);
        }
    }

    private final CultPlayer player;
    private @Nullable PacketEntity root;
    private List<State> others = new ArrayList<>();
    /** How the engine's own root met the packets since the last tick end. */
    private int ownChanges;

    private @Nullable Boolean ownTook;
    private boolean running;

    public ItemSteeredRootStates(CultPlayer player) {
        this.player = player;
    }

    /** Forgets the other states, when the client places the root anew or no longer rides it. */
    public void clear() {
        if (running) return;
        root = null;
        others.clear();
        startTick();
    }

    /** {@link #clear}, when the states are those of {@code entity}. */
    public void clear(PacketEntity entity) {
        if (entity == root) clear();
    }

    private void startTick() {
        ownChanges = 0;
        ownTook = null;
    }

    /** Before the client's root takes, or as {@code applied} says leaves, a movement packet {@code apply} applies. */
    public void handled(PacketEntity entity, boolean applied, Runnable apply) {
        if (running) return;
        if (entity != root) {
            clear();
            root = entity;
        }
        State present = present();
        State own = new State(present.root(), present.start(), false, ownChanges, ownTook);
        List<State> before = new ArrayList<>(others.size() + 1);
        before.add(own);
        before.addAll(others);
        List<State> next = new ArrayList<>(2 * before.size());
        for (State state : before) next.add(state.met(false, applied));
        for (State state : after(before, apply)) next.add(state.met(true, applied));
        State ownNext = next.remove(applied ? before.size() : 0);
        ownChanges = ownNext.changes();
        ownTook = ownNext.took();
        next.sort(Comparator.comparingInt(State::changes));
        others = distinct(next, ownNext);
    }

    /** After a packet that reaches the root whoever steers it. */
    public void always(PacketEntity entity, Runnable apply) {
        if (running || entity != root) return;
        others = after(others, apply);
    }

    /**
     * The end of a client tick that did not steer {@code entity}, which {@code tick} runs on it. {@code eitherHand}:
     * the last tick steered it, or this one began with a hand that does. Only then can the rider have held the other
     * hand between the two and still sent what it sent.
     */
    public void tick(@Nullable PacketEntity entity, boolean eitherHand, Runnable tick) {
        if (entity == null || entity != root) {
            clear();
            return;
        }
        others = after(possible(eitherHand), tick);
        startTick();
    }

    /** After the root itself ended the tick: drops the states it shares, as every path to a target ends there. */
    public void ticked(@Nullable PacketEntity entity) {
        if (entity == null || entity != root) return;
        others = distinct(others, present());
        if (others.isEmpty()) clear();
    }

    /** A steered tick's travel from the state the root is in. */
    public interface Travel {
        /** Whether it sends the reported move. */
        boolean makes(PacketEntity root);

        /** Whether that move names the target of a path, which every state on its way there sends. */
        boolean namesTarget(PacketEntity root);

        /** Leaves the root where the travel {@link #makes} judged ends its tick. */
        void finish(PacketEntity root);
    }

    /**
     * Before the root's own move is judged: leaves it in the first state that makes the move, its present one first, or
     * in that when none does. A path's target hides the travel, which can also end just there without the path, so a
     * move that can name one keeps the other states that make it; any other move ends them. {@code eitherHand} as for
     * {@link #tick}.
     */
    public void settle(PacketEntity entity, boolean eitherHand, Travel travel) {
        if (entity != root) {
            clear();
            return;
        }
        State present = present();
        List<State> states = new ArrayList<>();
        states.add(present);
        states.addAll(possible(eitherHand));
        State taken = null;
        boolean takenNames = false;
        List<State> ended = new ArrayList<>();
        running = true;
        try {
            for (State state : states) {
                restore(state);
                if (!travel.makes(entity)) continue;
                boolean names = travel.namesTarget(entity);
                if (taken == null) {
                    taken = state;
                    takenNames = names;
                } else if (names || takenNames) {
                    travel.finish(entity);
                    ended.add(present());
                }
            }
        } finally {
            restore(taken == null ? present : taken);
            running = false;
            others = ended;
            startTick();
        }
    }

    /** Those of the other states the rider's hands allow, of whose packets nothing is left to tell. */
    private List<State> possible(boolean eitherHand) {
        List<State> states = new ArrayList<>(others.size());
        for (State state : others) {
            if (eitherHand || !state.otherHand()) {
                states.add(new State(state.root(), state.start(), false, 0, null));
            }
        }
        return states;
    }

    private List<State> after(List<State> states, Runnable step) {
        List<State> next = new ArrayList<>(states.size());
        if (states.isEmpty()) return next;
        State present = present();
        running = true;
        try {
            for (State state : states) {
                restore(state);
                step.run();
                next.add(state.after(root.captureRootState(), simulation().captureRootStart()));
            }
        } finally {
            restore(present);
            running = false;
        }
        return next;
    }

    /** The first {@link #MAX_STATES} different ones, none the engine's {@code own}. */
    private static List<State> distinct(List<State> states, State own) {
        List<State> kept = new ArrayList<>();
        next:
        for (State state : states) {
            if (same(state, own)) continue;
            for (int i = 0; i < kept.size(); i++) {
                State other = kept.get(i);
                if (!same(other, state)) continue;
                if (other.otherHand() && !state.otherHand()) kept.set(i, state);
                continue next;
            }
            if (kept.size() < MAX_STATES) kept.add(state);
        }
        return kept;
    }

    private static boolean same(State first, State second) {
        return first.root().sameAs(second.root()) && first.start().equals(second.start());
    }

    private State present() {
        return new State(root.captureRootState(), simulation().captureRootStart(), false, 0, null);
    }

    private void restore(State state) {
        root.restoreRootState(state.root());
        player.compensatedEntities.vehicles.setServerGround(root, state.root().onGround());
        simulation().restoreRootStart(state.start());
    }

    private SimulationProcessor simulation() {
        return player.checkManager.getSimulationProcessor();
    }
}
