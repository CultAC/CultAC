package ac.cult.cultac.utils.latency;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.Arrays;

/**
 * The block states the server has most recently sent, ahead of the client acknowledging them.
 *
 * <p>{@link CompensatedWorld} applies server packets only once the client has processed them. A
 * resync written now is ordered after every packet already sent, so it must carry the newest sent
 * value rather than the acknowledged one. This overlay holds sent block updates until their proof
 * applies them to the compensated world. Columns or worlds whose replacement is still in flight are
 * unknown: the fresh chunk or world already resynchronizes those positions. Owner-thread only.
 */
final class ServerBlockView {
    static final int UNKNOWN = Integer.MIN_VALUE;

    private static final int INITIAL_CAPACITY = 16;
    private static final int MAX_RETAINED_CAPACITY = 512;
    private static final int MIN_SWEEP_COLUMNS = 64;
    private static final int TRIM_COLUMNS = 256;

    // Fused open-addressing table mapping packed BlockPos -> (id, state).
    // ids[slot] == 0L marks an empty slot; valid ids start at 1L.
    private long[] keys;
    private long[] ids;
    private int[] states;
    private int mask;
    private int size;
    private int maxFill;

    /**
     * Per column, the newest id issued before its last sent chunk. An update in the column with an id
     * up to that one is superseded and stays in the table until its own proof or a sweep removes it.
     * Empty whenever {@link #size} is 0; a sent chunk sweeps once it holds more than twice as many
     * columns as there are pending updates.
     */
    private final Long2LongOpenHashMap supersededIds = new Long2LongOpenHashMap();

    private final Long2IntOpenHashMap pendingColumns = new Long2IntOpenHashMap();
    private int pendingWorldChanges;
    private long nextId;

    long lastIssuedId() {
        return nextId;
    }

    void ensureCapacity(int additional) {
        if (additional <= 0) return;
        int needed = size + additional;
        if (ids != null && needed <= maxFill) return;
        int cap = Math.max(INITIAL_CAPACITY, HashCommon.arraySize(needed, 0.75f));
        if (cap - (cap >>> 2) < needed && cap < (1 << 30)) cap <<= 1;
        if (ids == null) {
            allocate(cap);
        } else {
            rehash(cap);
        }
    }

    long sent(long position, int state) {
        long id = ++nextId;
        if (ids == null) allocate(INITIAL_CAPACITY);
        long[] idArr = this.ids;
        long[] keyArr = this.keys;
        int m = this.mask;
        int pos = (int) HashCommon.mix(position) & m;
        while (true) {
            long existing = idArr[pos];
            if (existing == 0L) {
                keyArr[pos] = position;
                idArr[pos] = id;
                states[pos] = state;
                if (++size > maxFill) rehash(idArr.length << 1);
                return id;
            }
            if (keyArr[pos] == position) {
                idArr[pos] = id;
                states[pos] = state;
                return id;
            }
            pos = (pos + 1) & m;
        }
    }

    void applied(long position, long id) {
        if (size == 0) return;
        int slot = findSlot(position);
        if (slot < 0 || ids[slot] != id) return;
        removeAt(slot);
        if (size == 0) onEmpty();
    }

    /** A chunk load or unload was sent; it supersedes every earlier update in the column. */
    void columnSent(int chunkX, int chunkZ) {
        long column = CompensatedWorld.chunkPositionToLong(chunkX, chunkZ);
        pendingColumns.addTo(column, 1);
        if (size == 0) return;
        supersededIds.put(column, nextId);
        if (supersededIds.size() > Math.max(MIN_SWEEP_COLUMNS, 2 * size)) dropSuperseded();
    }

    private void dropSuperseded() {
        if (size > 0) {
            long[] idArr = this.ids;
            long[] keyArr = this.keys;
            for (int pos = 0; pos < idArr.length; ) {
                long id = idArr[pos];
                if (id != 0L && id <= supersededIds.get(columnOf(keyArr[pos]))) {
                    removeAt(pos);
                } else {
                    pos++;
                }
            }
        }
        clearSuperseded();
        if (size == 0 && ids != null && ids.length > MAX_RETAINED_CAPACITY) {
            allocate(INITIAL_CAPACITY);
        }
    }

    private void onEmpty() {
        if (!supersededIds.isEmpty()) clearSuperseded();
        if (ids != null && ids.length > MAX_RETAINED_CAPACITY) {
            allocate(INITIAL_CAPACITY);
        }
    }

    private void clearSuperseded() {
        boolean grown = supersededIds.size() > TRIM_COLUMNS;
        supersededIds.clear();
        if (grown) supersededIds.trim(Hash.DEFAULT_INITIAL_SIZE);
    }

    private static long columnOf(long position) {
        int chunkX = ((int) (position >> 38)) >> 4;
        int chunkZ = ((int) (position << 26 >> 38)) >> 4;
        return CompensatedWorld.chunkPositionToLong(chunkX, chunkZ);
    }

    void columnApplied(int chunkX, int chunkZ) {
        long column = CompensatedWorld.chunkPositionToLong(chunkX, chunkZ);
        if (pendingColumns.addTo(column, -1) <= 1) pendingColumns.remove(column);
    }

    /** A login or dimension change was sent; nothing earlier describes the next world. */
    void worldChangeSent() {
        pendingWorldChanges++;
        if (size > 0) {
            if (ids.length > MAX_RETAINED_CAPACITY) {
                allocate(INITIAL_CAPACITY);
            } else {
                Arrays.fill(ids, 0L);
            }
            size = 0;
        }
        clearSuperseded();
    }

    void worldChangeApplied() {
        if (pendingWorldChanges > 0) pendingWorldChanges--;
    }

    boolean isUnknown(int chunkX, int chunkZ) {
        return pendingWorldChanges > 0
                || pendingColumns.containsKey(CompensatedWorld.chunkPositionToLong(chunkX, chunkZ));
    }

    /** The id of the newest sent but unapplied state, or 0 when the compensated world is current. */
    long sentId(long position) {
        if (size == 0) return 0L;
        int slot = findSlot(position);
        if (slot < 0) return 0L;
        long id = ids[slot];
        return !supersededIds.isEmpty() && id <= supersededIds.get(columnOf(position)) ? 0L : id;
    }

    /** The newest sent but unapplied state, or {@link #UNKNOWN} when the compensated world is current. */
    int sentState(long position) {
        if (size == 0) return UNKNOWN;
        int slot = findSlot(position);
        if (slot < 0) return UNKNOWN;
        long id = ids[slot];
        if (!supersededIds.isEmpty() && id <= supersededIds.get(columnOf(position))) return UNKNOWN;
        return states[slot];
    }

    private void allocate(int capacity) {
        keys = new long[capacity];
        ids = new long[capacity];
        states = new int[capacity];
        mask = capacity - 1;
        maxFill = capacity - (capacity >>> 2);
    }

    private void rehash(int newCapacity) {
        long[] oldKeys = this.keys;
        long[] oldIds = this.ids;
        int[] oldStates = this.states;
        int newMask = newCapacity - 1;
        long[] newKeys = new long[newCapacity];
        long[] newIds = new long[newCapacity];
        int[] newStates = new int[newCapacity];
        for (int i = 0; i < oldIds.length; i++) {
            long id = oldIds[i];
            if (id == 0L) continue;
            long key = oldKeys[i];
            int pos = (int) HashCommon.mix(key) & newMask;
            while (newIds[pos] != 0L) {
                pos = (pos + 1) & newMask;
            }
            newKeys[pos] = key;
            newIds[pos] = id;
            newStates[pos] = oldStates[i];
        }
        this.keys = newKeys;
        this.ids = newIds;
        this.states = newStates;
        this.mask = newMask;
        this.maxFill = newCapacity - (newCapacity >>> 2);
    }

    private int findSlot(long position) {
        long[] idArr = this.ids;
        long[] keyArr = this.keys;
        int m = this.mask;
        int pos = (int) HashCommon.mix(position) & m;
        while (true) {
            long id = idArr[pos];
            if (id == 0L) return -1;
            if (keyArr[pos] == position) return pos;
            pos = (pos + 1) & m;
        }
    }

    private void removeAt(int pos) {
        size--;
        long[] k = this.keys;
        long[] idArr = this.ids;
        int[] stArr = this.states;
        int m = this.mask;
        int last, slot;
        long currKey, currId;
        while (true) {
            pos = ((last = pos) + 1) & m;
            while (true) {
                currId = idArr[pos];
                if (currId == 0L) {
                    idArr[last] = 0L;
                    k[last] = 0L;
                    stArr[last] = 0;
                    return;
                }
                currKey = k[pos];
                slot = (int) HashCommon.mix(currKey) & m;
                if (last <= pos ? last >= slot || slot > pos : last >= slot && slot > pos) break;
                pos = (pos + 1) & m;
            }
            k[last] = currKey;
            idArr[last] = currId;
            stArr[last] = stArr[pos];
        }
    }
}
