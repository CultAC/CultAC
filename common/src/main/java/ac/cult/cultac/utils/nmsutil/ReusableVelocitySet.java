package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.utils.math.Vec3;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A velocity set that can be cleared and refilled in place without allocating {@link HashSet} nodes. While
 * {@link #reusable()} holds its table is the default sixteen buckets of {@link HashSet} using the same spread hash and
 * per-bucket insertion order, so a clear and refill of at most {@link #MAX_REFILL} elements iterates in exactly the
 * order a freshly constructed {@link HashSet} would.
 */
public final class ReusableVelocitySet extends AbstractSet<Vec3> {
    /** {@code new HashSet<>(collection)} sizes larger collections past sixteen buckets. */
    private static final int MAX_REFILL = 11;

    // Eight elements stay below both the resize threshold and the nine-per-bin treeify resize.
    private static final int MAX_RETAINED = 8;

    private static final int TABLE_SIZE = 16;
    private static final int TABLE_MASK = TABLE_SIZE - 1;
    // HashMap#putVal calls treeifyBin (which resizes tables smaller than 64) when adding an element after 8 in a bin.
    private static final int TREEIFY_BIN_LIMIT = 8;

    private Vec3[] keys;
    private int[] hashes;
    private byte[] next;
    private byte[] bucketHead;
    private byte[] bucketTail;
    private int nonEmptyMask;
    private int size;
    private int used;
    private HashSet<Vec3> overflow;
    private boolean overgrown;

    public ReusableVelocitySet() {}

    public ReusableVelocitySet(Collection<? extends Vec3> velocities) {
        if (velocities.size() > MAX_REFILL) {
            overflow = new HashSet<>(velocities);
            overgrown = true;
            return;
        }
        addAll(velocities);
    }

    private void ensureTable() {
        if (keys != null) return;
        keys = new Vec3[MAX_REFILL];
        hashes = new int[MAX_REFILL];
        next = new byte[MAX_REFILL];
        bucketHead = new byte[TABLE_SIZE];
        bucketTail = new byte[TABLE_SIZE];
        Arrays.fill(bucketHead, (byte) -1);
        Arrays.fill(bucketTail, (byte) -1);
    }

    private static int spreadHash(Object key) {
        if (key == null) return 0;
        int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    @Override
    public int size() {
        return overflow != null ? overflow.size() : size;
    }

    @Override
    public boolean isEmpty() {
        return overflow != null ? overflow.isEmpty() : size == 0;
    }

    @Override
    public boolean contains(Object o) {
        if (overflow != null) return overflow.contains(o);
        if (size == 0) return false;
        int h = spreadHash(o);
        int b = h & TABLE_MASK;
        if ((nonEmptyMask & (1 << b)) == 0) return false;
        for (int i = bucketHead[b]; i >= 0; i = next[i]) {
            if (hashes[i] == h && Objects.equals(keys[i], o)) return true;
        }
        return false;
    }

    @Override
    public boolean add(Vec3 velocity) {
        if (overflow != null) {
            boolean added = overflow.add(velocity);
            if (overflow.size() > MAX_RETAINED) overgrown = true;
            return added;
        }
        ensureTable();
        int h = spreadHash(velocity);
        int b = h & TABLE_MASK;
        int binCount = 0;
        if ((nonEmptyMask & (1 << b)) != 0) {
            for (int i = bucketHead[b]; i >= 0; i = next[i]) {
                if (hashes[i] == h && Objects.equals(keys[i], velocity)) return false;
                binCount++;
            }
        }
        if (used >= MAX_REFILL || binCount >= TREEIFY_BIN_LIMIT) {
            promoteToOverflow();
            return overflow.add(velocity);
        }
        int slot = used++;
        keys[slot] = velocity;
        hashes[slot] = h;
        next[slot] = -1;
        if ((nonEmptyMask & (1 << b)) == 0) {
            bucketHead[b] = (byte) slot;
            bucketTail[b] = (byte) slot;
            nonEmptyMask |= 1 << b;
        } else {
            next[bucketTail[b]] = (byte) slot;
            bucketTail[b] = (byte) slot;
        }
        if (++size > MAX_RETAINED) overgrown = true;
        return true;
    }

    @Override
    public boolean addAll(Collection<? extends Vec3> velocities) {
        boolean modified = false;
        for (Vec3 velocity : velocities) {
            if (add(velocity)) modified = true;
        }
        return modified;
    }

    @Override
    public boolean remove(Object o) {
        if (overflow != null) return overflow.remove(o);
        if (size == 0) return false;
        int h = spreadHash(o);
        int b = h & TABLE_MASK;
        if ((nonEmptyMask & (1 << b)) == 0) return false;
        int prev = -1;
        for (int i = bucketHead[b]; i >= 0; prev = i, i = next[i]) {
            if (hashes[i] == h && Objects.equals(keys[i], o)) {
                unlink(b, prev, i);
                return true;
            }
        }
        return false;
    }

    private void unlink(int b, int prev, int idx) {
        byte after = next[idx];
        if (prev < 0) bucketHead[b] = after;
        else next[prev] = after;
        if (after < 0) bucketTail[b] = (byte) prev;
        if (bucketHead[b] < 0) nonEmptyMask &= ~(1 << b);
        keys[idx] = null;
        next[idx] = -1;
        size--;
    }

    @Override
    public void clear() {
        if (overflow != null) {
            overflow.clear();
            return;
        }
        int mask = nonEmptyMask;
        while (mask != 0) {
            int b = Integer.numberOfTrailingZeros(mask);
            bucketHead[b] = -1;
            bucketTail[b] = -1;
            mask &= mask - 1;
        }
        if (keys != null) {
            for (int i = 0; i < used; i++) keys[i] = null;
        }
        nonEmptyMask = 0;
        size = 0;
        used = 0;
    }

    @Override
    public Iterator<Vec3> iterator() {
        if (overflow != null) return overflow.iterator();
        if (size == 0) return Collections.emptyIterator();
        return new Iter();
    }

    public boolean reusable() {
        return !overgrown;
    }

    /** Replaces the contents with {@code velocities}; returns {@code false} without changes when a refill could iterate differently. */
    public boolean refill(Collection<? extends Vec3> velocities) {
        if (overgrown || velocities.size() > MAX_REFILL) return false;
        if (velocities == this) return true;
        clear();
        addAll(velocities);
        return true;
    }

    private void promoteToOverflow() {
        HashSet<Vec3> set = new HashSet<>();
        int mask = nonEmptyMask;
        while (mask != 0) {
            int b = Integer.numberOfTrailingZeros(mask);
            for (int i = bucketHead[b]; i >= 0; i = next[i]) {
                set.add(keys[i]);
            }
            bucketHead[b] = -1;
            bucketTail[b] = -1;
            mask &= mask - 1;
        }
        Arrays.fill(keys, 0, used, null);
        nonEmptyMask = 0;
        size = 0;
        used = 0;
        overgrown = true;
        overflow = set;
    }

    private final class Iter implements Iterator<Vec3> {
        private int remainingMask = nonEmptyMask;
        private int nextBucket = -1;
        private int nextIdx = -1;
        private int curBucket = -1;
        private int curIdx = -1;
        private int prevIdx = -1;

        Iter() {
            advanceBucket();
        }

        private void advanceBucket() {
            if (remainingMask == 0) {
                nextBucket = -1;
                nextIdx = -1;
                return;
            }
            nextBucket = Integer.numberOfTrailingZeros(remainingMask);
            remainingMask &= remainingMask - 1;
            nextIdx = bucketHead[nextBucket];
        }

        @Override
        public boolean hasNext() {
            return nextIdx >= 0;
        }

        @Override
        public Vec3 next() {
            if (nextIdx < 0) throw new NoSuchElementException();
            int b = nextBucket;
            int idx = nextIdx;
            if (b == curBucket && curIdx >= 0) prevIdx = curIdx;
            else if (b != curBucket) prevIdx = -1;
            curBucket = b;
            curIdx = idx;
            Vec3 value = keys[idx];
            int after = next[idx];
            if (after >= 0) {
                nextIdx = after;
            } else {
                advanceBucket();
            }
            return value;
        }

        @Override
        public void remove() {
            if (curIdx < 0) throw new IllegalStateException();
            unlink(curBucket, prevIdx, curIdx);
            curIdx = -1;
        }
    }
}
