package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.player.CultPlayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * The other states a root steered with a held item can be in on the client. The rider can change the selected slot
 * between two client ticks, before or after a movement packet the client handled there:
 * ClientPacketListener#handleMoveEntity and #handleEntityPositionSync move only a root the rider does not control by
 * then, and MultiPlayerGameMode#tick reports the slot with the next tick. Each state keeps the root's position and
 * interpolation and the velocity and ground its next travel starts from. The next move the root reports from its own
 * travel tells them apart; until then ServerboundMoveVehiclePacket#fromEntity can only show the interpolation target.
 */
public final class ClientRootPaths {
    private static final int MAX_PATHS = 16;

    /**
     * A state. {@code changes}: how often the hand changed between the packets handled since the last tick end, the last
     * of which it took when {@code took}, or null before the first. {@code start} is null while the rider is off.
     */
    private record Path(
            PacketEntity.RootState root,
            @Nullable SimulationProcessor.RootStart start,
            int changes,
            @Nullable Boolean took) {
        Path met(boolean takes) {
            return new Path(root, start, took != null && took != takes ? changes + 1 : changes, takes);
        }

        boolean same(Path other) {
            ClientPhysicsSnapshot physics = root.physics(), otherPhysics = other.root.physics();
            boolean sameStart = start == null || other.start == null
                    ? physics.velocity().equals(otherPhysics.velocity())
                    : Set.copyOf(start.velocities()).equals(Set.copyOf(other.start.velocities()))
                            && start.onGround() == other.start.onGround();
            return sameStart
                    && physics.ground() == otherPhysics.ground()
                    && physics.physicalPosition() != null
                    && physics.physicalPosition().equals(otherPhysics.physicalPosition())
                    && physics.location().sameInterpolation(otherPhysics.location());
        }
    }

    /** A controlled tick's travel from the state the root is put in. */
    public interface Travel {
        /** Whether it makes the reported move. */
        boolean explains(PacketEntity root);

        /** Whether the report is the interpolation target, which every state heading there shares. */
        boolean reportsTarget(PacketEntity root);

        /** Leaves the root in the state this travel, which {@link #explains} just judged, ends the tick with. */
        void finish(PacketEntity root);
    }

    private final CultPlayer player;
    /** States the root can be in since an earlier tick. */
    private List<Path> kept = List.of();
    /** States without some of the packets handled since the last tick end, which the engine applied. */
    private List<Path> without = List.of();
    /** Those of {@link #without} from before the packet being applied. */
    private List<Path> earlier = List.of();
    /** States with some of the packets handled since the last tick end, which the engine left out. */
    private List<Path> with = List.of();

    private @Nullable PacketEntity entity;
    /** Whether the engine applied the packets handled since the last tick end, or null before the first. */
    private @Nullable Boolean took;

    private boolean running;
    /** Whether the rider is off the root, which it may mount again. */
    private boolean left;

    public ClientRootPaths(CultPlayer player) {
        this.player = player;
    }

    public void clear() {
        if (running || entity == null) return;
        kept = earlier = List.of();
        startTick();
        entity = null;
        left = false;
    }

    /**
     * The rider gets off the root, and {@code leave} leaves it the velocity a state has. Entity#removeVehicle moves no
     * vehicle, and the server's movement reaches one nobody rides in every state.
     */
    public void leave(PacketEntity root, Runnable leave) {
        if (root != entity || left) {
            clear();
            return;
        }
        kept = fewestChanges(kept, with.isEmpty() ? without : with);
        startTick();
        kept = each(kept, root, leave);
        left = true;
        kept = apart(kept.stream()
                .map(path -> new Path(path.root(), null, 0, null))
                .toList(), capture(root));
        if (kept.isEmpty()) clear();
    }

    /** The client tick of the root while its rider is off, which {@code tick} runs on a state. */
    public void tickLeft(PacketEntity root, Runnable tick) {
        if (!left || root != entity) return;
        kept = apart(each(kept, root, tick), capture(root));
        if (kept.isEmpty()) clear();
    }

    /** The rider mounts {@code root}, whose next travel {@code mount} starts from what the root has. */
    public void mount(@Nullable PacketEntity root, Runnable mount) {
        if (!left || root != entity) {
            clear();
            return;
        }
        left = false;
        SimulationProcessor.RootStart start = simulation().captureRootStart();
        kept = kept.stream().map(path -> new Path(path.root(), start, 0, null)).toList();
        kept = apart(each(kept, root, mount), capture(root));
        if (kept.isEmpty()) clear();
    }

    /** The root whose rider is off while it can be in other states. */
    public @Nullable PacketEntity left() {
        return left ? entity : null;
    }

    /** Before the engine applies a movement packet to a root the rider did not control at the last tick end. */
    public void beforeApplied(PacketEntity root) {
        follow(root);
        earlier = without;
        without = met(all(root, without), false);
    }

    /** After a movement packet the engine applied, which {@code apply} applies to a root whoever controls it. */
    public void applied(PacketEntity root, Runnable apply) {
        if (root != entity) return;
        kept = met(each(kept, root, apply), true);
        without = fewestChanges(without, met(each(earlier, root, apply), true));
        earlier = List.of();
        took = true;
    }

    /** After a movement packet the engine left out for a root the rider controlled at the last tick end. */
    public void leftOut(PacketEntity root, Runnable apply) {
        follow(root);
        with = fewestChanges(met(with, false), met(each(all(root, with), root, apply), true));
        kept = met(kept, false);
        took = false;
    }

    /** Whether {@link #always} reaches another state of {@code root}. */
    public boolean hasOthers(PacketEntity root) {
        return root == entity && !(kept.isEmpty() && without.isEmpty() && with.isEmpty());
    }

    /** After a packet that reaches the root whoever controls it. */
    public void always(PacketEntity root, Runnable apply) {
        if (running || root != entity) return;
        kept = each(kept, root, apply);
        without = each(without, root, apply);
        with = each(with, root, apply);
    }

    /** The end of a client tick the rider controlled the root in. */
    public void controlledTick(PacketEntity root) {
        if (root != entity || kept.isEmpty()) clear();
        else startTick();
    }

    /**
     * The states the hand can have left the root in since the last tick end. One that steered at neither end of the gap
     * changed within this tick, after the packets.
     */
    private List<Path> others(boolean steering) {
        return !with.isEmpty() ? with : steering ? without : List.of();
    }

    private void startTick() {
        without = with = List.of();
        took = null;
    }

    /**
     * The end of a client tick the rider did not control the root in, which {@code tick} runs on a root.
     * {@code steering}: the hand the tick began with steers it.
     */
    public void uncontrolledTick(PacketEntity root, boolean steering, Runnable tick) {
        if (root != entity) {
            clear();
            return;
        }
        kept = fewestChanges(kept, others(steering));
        startTick();
        kept = apart(each(kept, root, tick), capture(root));
        if (kept.isEmpty()) clear();
    }

    /**
     * Before the root's reported move is judged: leaves the root in the first state whose {@code travel} makes that
     * move, if its present one does not. {@code steering}: the hand this tick began with steers it.
     */
    public void settle(PacketEntity root, boolean steering, Travel travel) {
        if (root != entity) {
            clear();
            return;
        }
        List<Path> paths = new ArrayList<>(kept);
        paths.addAll(others(steering));
        kept = List.of();
        startTick();
        if (paths.isEmpty()) return;
        Path present = capture(root);
        Path taken = null;
        boolean target = false;
        List<Path> after = new ArrayList<>();
        running = true;
        root.replayRootState(true);
        try {
            restore(root, present);
            if (travel.explains(root)) {
                taken = present;
                target = travel.reportsTarget(root);
            }
            for (Path path : paths) {
                restore(root, path);
                if (!travel.explains(root)) continue;
                boolean reportsTarget = travel.reportsTarget(root);
                if (taken == null) {
                    taken = path;
                    target = reportsTarget;
                    continue;
                }
                if (!target && !reportsTarget) continue;
                travel.finish(root);
                after = plus(after, capture(root));
            }
        } finally {
            restore(root, taken == null ? present : taken);
            root.replayRootState(false);
            running = false;
            kept = after;
        }
    }

    private void follow(PacketEntity root) {
        if (root == entity) return;
        clear();
        entity = root;
    }

    private Path capture(PacketEntity root) {
        return new Path(root.captureRootState(), left ? null : simulation().captureRootStart(), 0, null);
    }

    /** Puts the root in {@code path}, whose own interpolation stays as it is while the root's moves on. */
    private void restore(PacketEntity root, Path path) {
        root.restoreRootState(path.root());
        root.restoreRootState(root.captureRootState());
        if (path.start() != null) simulation().restoreRootStart(path.start());
    }

    private List<Path> each(List<Path> paths, PacketEntity root, Runnable operation) {
        if (paths.isEmpty()) return paths;
        Path present = capture(root);
        List<Path> next = new ArrayList<>(paths.size());
        running = true;
        root.replayRootState(true);
        try {
            for (Path path : paths) {
                restore(root, path);
                operation.run();
                Path end = capture(root);
                next.add(new Path(end.root(), end.start(), path.changes(), path.took()));
            }
        } finally {
            restore(root, present);
            root.replayRootState(false);
            running = false;
        }
        return next;
    }

    /** The present state and all others the next packet can meet. */
    private List<Path> all(PacketEntity root, List<Path> others) {
        Path present = capture(root);
        List<Path> paths = new ArrayList<>(List.of(new Path(present.root(), present.start(), 0, took)));
        paths.addAll(kept);
        paths.addAll(others);
        return paths;
    }

    private static List<Path> met(List<Path> paths, boolean takes) {
        return paths.stream().map(path -> path.met(takes)).toList();
    }

    /** The different ones of both, those that need the hand to change least first. */
    private static List<Path> fewestChanges(List<Path> paths, List<Path> others) {
        List<Path> sorted = new ArrayList<>(paths);
        sorted.addAll(others);
        sorted.sort(Comparator.comparingInt(Path::changes));
        List<Path> next = List.of();
        for (Path path : sorted) next = plus(next, path);
        return next;
    }

    private static List<Path> apart(List<Path> paths, Path present) {
        List<Path> next = List.of();
        for (Path path : paths) if (!path.same(present)) next = plus(next, new Path(path.root(), path.start(), 0, null));
        return next;
    }

    private static List<Path> plus(List<Path> paths, Path path) {
        if (paths.size() == MAX_PATHS) return paths;
        for (Path other : paths) if (other.same(path)) return paths;
        List<Path> next = new ArrayList<>(paths);
        next.add(path);
        return next;
    }

    private SimulationProcessor simulation() {
        return player.checkManager.getSimulationProcessor();
    }
}
