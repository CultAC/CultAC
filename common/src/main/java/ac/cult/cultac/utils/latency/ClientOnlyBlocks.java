package ac.cult.cultac.utils.latency;

import ac.cult.cultac.protocol.value.BlockPos;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;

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

    private static final int MAX_HELD = 256;

    // The client's state while the world shows the server's, and the server's while the view shows the client's.
    private final Long2IntLinkedOpenHashMap states = new Long2IntLinkedOpenHashMap();
    private final Long2IntOpenHashMap sequences = new Long2IntOpenHashMap();

    boolean isEmpty() {
        return states.isEmpty();
    }

    boolean holds(long position) {
        return states.containsKey(position);
    }

    /** The client wrote {@code state} with the prediction of the use that carried {@code sequence}. */
    void hold(long position, int state, int sequence) {
        if (!states.containsKey(position) && states.size() >= MAX_HELD) forget(states.firstLongKey());
        states.putAndMoveToLast(position, state);
        sequences.put(position, sequence);
    }

    void forget(long position) {
        states.remove(position);
        sequences.remove(position);
    }

    /** BlockStatePredictionHandler#endPredictionsUpTo. */
    void endUpTo(int sequence) {
        for (LongIterator held = states.keySet().iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            if (sequences.get(position) > sequence) continue;
            held.remove();
            sequences.remove(position);
        }
    }

    void forgetChunk(int chunkX, int chunkZ) {
        for (LongIterator held = states.keySet().iterator(); held.hasNext(); ) {
            long position = held.nextLong();
            BlockPos block = BlockPos.of(position);
            if (block.getX() >> 4 != chunkX || block.getZ() >> 4 != chunkZ) continue;
            held.remove();
            sequences.remove(position);
        }
    }

    void clear() {
        states.clear();
        sequences.clear();
    }

    /** Exchanges every held state with the one in the world. */
    void exchange(Swap world) {
        for (var held : states.long2IntEntrySet()) held.setValue(world.swap(held.getLongKey(), held.getIntValue()));
    }
}
