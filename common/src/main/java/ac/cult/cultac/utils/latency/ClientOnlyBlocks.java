package ac.cult.cultac.utils.latency;

import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Block states only the client holds. MultiPlayerGameMode#useItemOn and #useItem write their prediction into the
 * ClientLevel whether or not the server receives the use, and ClientLevel#handleBlockChangedAck restores the server's
 * state once the client applies an acknowledgement at or above the use's sequence. The simulation world keeps the
 * server's states at these positions; {@link CompensatedWorld#setClientOnlyView} shows the client's. Owner-thread only.
 */
final class ClientOnlyBlocks {
    /** Writes {@code state} at the position and returns the state it replaced. */
    interface Swap {
        int swap(long position, int state);
    }

    /** What {@link #hold} was given for one position. */
    record Held(int state, int sequence, boolean placed, @Nullable Vec3 origin) {}

    /** A hold ended by {@link #endUpTo}, with the state the client held. */
    record Ended(long position, int state, @Nullable Vec3 origin) {}

    private static final int MAX_HELD = 256;

    // The client's state while the world shows the server's, and the server's while the view shows the client's.
    private final Long2IntLinkedOpenHashMap states = new Long2IntLinkedOpenHashMap();
    private final Long2IntOpenHashMap sequences = new Long2IntOpenHashMap();
    // The held positions whose block the client placed against one the server holds, in a use the server received.
    private final LongOpenHashSet placed = new LongOpenHashSet();
    // ServerVerifiedState#playerPos: where the client was at its first pending write there; none if not to be trusted.
    private final Long2ObjectOpenHashMap<Vec3> origins = new Long2ObjectOpenHashMap<>();

    boolean isEmpty() {
        return states.isEmpty();
    }

    boolean holds(long position) {
        return states.containsKey(position);
    }

    /** Whether a held position lies in the block range, bounds inclusive; positions pack as {@link BlockPos#asLong}. */
    boolean holdsWithin(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (LongIterator held = states.keySet().iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            int x = (int) (position >> 38);
            int y = (int) (position << 52 >> 52);
            int z = (int) (position << 26 >> 38);
            if (x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) return true;
        }
        return false;
    }

    /** The state held at {@code position}: the server's while the view shows the client's. */
    int state(long position) {
        return states.get(position);
    }

    /** The sequence of the use that wrote the state held at {@code position}. */
    int sequence(long position) {
        return sequences.get(position);
    }

    /** Where ClientLevel#syncBlockState puts a client the ended prediction at {@code position} leaves in the block. */
    @Nullable
    Vec3 origin(long position) {
        return origins.get(position);
    }

    /** The hold at {@code position}, where the client has {@code clientState}. */
    Held held(long position, int clientState) {
        return new Held(clientState, sequences.get(position), placed.contains(position), origins.get(position));
    }

    /**
     * The client wrote {@code state} with the prediction of the use that carried {@code sequence}; {@code placed} when
     * the server received that use and the block stands against one the server holds. {@code origin} is the
     * {@link #origin} of a position not held yet; a held one keeps its own.
     */
    void hold(long position, int state, int sequence, boolean placed, @Nullable Vec3 origin) {
        if (!states.containsKey(position)) {
            if (states.size() >= MAX_HELD) forget(states.firstLongKey());
            if (origin != null) origins.put(position, origin);
        }
        states.putAndMoveToLast(position, state);
        sequences.put(position, sequence);
        if (placed) this.placed.add(position);
        else this.placed.remove(position);
    }

    /** The held positions whose block the client placed against one the server holds, in a use the server received. */
    LongSet placed() {
        return placed;
    }

    void forget(long position) {
        states.remove(position);
        sequences.remove(position);
        placed.remove(position);
        origins.remove(position);
    }

    /** BlockStatePredictionHandler#endPredictionsUpTo; the holds it ended. */
    List<Ended> endUpTo(int sequence) {
        if (states.isEmpty()) return List.of();
        List<Ended> ended = new ArrayList<>();
        for (LongIterator held = states.keySet().iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            if (sequences.get(position) > sequence) continue;
            ended.add(new Ended(position, states.get(position), origins.remove(position)));
            held.remove();
            sequences.remove(position);
            placed.remove(position);
        }
        return ended;
    }

    void forgetChunk(int chunkX, int chunkZ) {
        for (LongIterator held = states.keySet().iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            BlockPos block = BlockPos.of(position);
            if (block.getX() >> 4 != chunkX || block.getZ() >> 4 != chunkZ) continue;
            held.remove();
            sequences.remove(position);
            placed.remove(position);
            origins.remove(position);
        }
    }

    void clear() {
        states.clear();
        sequences.clear();
        placed.clear();
        origins.clear();
    }

    /** Exchanges every held state with the one in the world. */
    void exchange(Swap world) {
        for (var held : states.long2IntEntrySet()) held.setValue(world.swap(held.getLongKey(), held.getIntValue()));
    }

    /** Exchanges the state held at {@code position} with the one in the world. */
    void exchange(long position, Swap world) {
        if (states.containsKey(position)) states.put(position, world.swap(position, states.get(position)));
    }
}
