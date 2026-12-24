package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.player.CultPlayer;
import java.util.ArrayList;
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
    private static final int MAX_PATHS = 6;

    private record Path(PacketEntity.RootState root, SimulationProcessor.RootStart start) {
        boolean same(Path other) {
            ClientPhysicsSnapshot physics = root.physics(), otherPhysics = other.root.physics();
            return Set.copyOf(start.velocities()).equals(Set.copyOf(other.start.velocities()))
                    && start.onGround() == other.start.onGround()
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
    private boolean running;

    public ClientRootPaths(CultPlayer player) {
        this.player = player;
    }

    public void clear() {
        if (running || entity == null) return;
        kept = without = earlier = with = List.of();
        entity = null;
    }

    /** Before the engine applies a movement packet to a root the rider did not control at the last tick end. */
    public void beforeApplied(PacketEntity root) {
        follow(root);
        earlier = without;
        for (Path path : kept) without = plus(without, path);
        without = plus(without, capture(root));
    }

    /** After a movement packet the engine applied, which {@code apply} applies to a root whoever controls it. */
    public void applied(PacketEntity root, Runnable apply) {
        if (root != entity) return;
        kept = each(kept, root, apply);
        for (Path path : each(earlier, root, apply)) without = plus(without, path);
        earlier = List.of();
    }

    /** After a movement packet the engine left out for a root the rider controlled at the last tick end. */
    public void leftOut(PacketEntity root, Runnable apply) {
        follow(root);
        List<Path> paths = plus(with, capture(root));
        for (Path path : kept) paths = plus(paths, path);
        List<Path> before = with;
        with = each(paths, root, apply);
        for (Path path : before) with = plus(with, path);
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
        else without = with = List.of();
    }

    /**
     * The end of a client tick the rider did not control the root in, which {@code tick} runs on a root.
     * {@code controlledBefore}: the rider controlled it at the last tick end, so the hand left it at some point since.
     */
    public void uncontrolledTick(PacketEntity root, boolean controlledBefore, Runnable tick) {
        if (root != entity) {
            clear();
            return;
        }
        if (controlledBefore) for (Path path : with) kept = plus(kept, path);
        without = with = List.of();
        kept = apart(each(kept, root, tick), capture(root));
        if (kept.isEmpty()) clear();
    }

    /**
     * Before the root's reported move is judged: leaves the root in the first state whose {@code travel} makes that
     * move, if its present one does not. {@code controlledBefore}: the rider also controlled it at the last tick end.
     * The hand can have left it in between, even one that steers it again now. {@code steering}: the hand this tick
     * began with steers it. One that did neither before nor then changed within this tick, after the packets.
     */
    public void settle(PacketEntity root, boolean controlledBefore, boolean steering, Travel travel) {
        if (root != entity) {
            clear();
            return;
        }
        List<Path> paths = new ArrayList<>(kept);
        if (controlledBefore || steering) for (Path path : controlledBefore ? with : without) paths.addFirst(path);
        kept = without = with = List.of();
        if (paths.isEmpty()) return;
        Path present = capture(root);
        Path taken = null;
        List<Path> after = new ArrayList<>();
        running = true;
        root.replayRootState(true);
        try {
            restore(root, present);
            boolean explained = travel.explains(root);
            if (explained && !travel.reportsTarget(root)) return;
            if (explained) taken = present;
            for (Path path : paths) {
                restore(root, path);
                if (!travel.explains(root)) continue;
                if (taken == null) {
                    taken = path;
                    if (!travel.reportsTarget(root)) return;
                    continue;
                }
                if (!travel.reportsTarget(root)) continue;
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
        return new Path(root.captureRootState(), simulation().captureRootStart());
    }

    /** Puts the root in {@code path}, whose own interpolation stays as it is while the root's moves on. */
    private void restore(PacketEntity root, Path path) {
        root.restoreRootState(path.root());
        root.restoreRootState(root.captureRootState());
        simulation().restoreRootStart(path.start());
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
                next.add(capture(root));
            }
        } finally {
            restore(root, present);
            root.replayRootState(false);
            running = false;
        }
        return next;
    }

    private static List<Path> apart(List<Path> paths, Path present) {
        List<Path> next = List.of();
        for (Path path : paths) if (!path.same(present)) next = plus(next, path);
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
