package ac.cult.cultac.utils.latency;

import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntUnaryOperator;
import org.jetbrains.annotations.ApiStatus;

public final class SectionPool {
    private static final CachedSection CANONICAL_AIR = createCanonicalAir();

    static final long STABILITY_DELAY_NANOS = TimeUnit.SECONDS.toNanos(5);

    public static final AtomicLong internCallCounter = new AtomicLong(0);
    public static final AtomicLong internDedupCounter = new AtomicLong(0);
    public static final AtomicLong tryReinternSuccessCounter = new AtomicLong(0);
    /** Block containers offered to a pool's wire match, each counted once whatever it holds. */
    public static final LongAdder wireOfferCounter = new LongAdder();
    /** Offered block containers that share the storage of a pooled section. */
    public static final LongAdder wireHitCounter = new LongAdder();
    /** Pooled sections compared with offered block containers. */
    public static final LongAdder wireCandidateCounter = new LongAdder();
    /**
     * Offered block containers that no pooled section held, read in full or shared with a {@link SectionStore} entry,
     * into storage with a non-zero bit width, including a uniform container written with a multi-entry palette. A hit
     * always has a non-zero bit width, so hits / (hits + this) is the share of such containers that share a pooled
     * section's storage.
     */
    public static final LongAdder multiValueFullReadCounter = new LongAdder();
    /**
     * Storage clones on a write to a section whose storage is shared only through a hit: the pooled section's next
     * write after any hit, and the first write of a section a hit returned.
     */
    public static final LongAdder sharedCloneCounter = new LongAdder();

    /** Every element is a pooled section; replaced, never written, and null when there is none. */
    private CachedSection[] nonUniformSections;
    /** The players' columns that hold this position, under this pool's lock. */
    int references;

    SectionPool() {}

    /** The air section every pool interns an empty section without fluid to; shared, so writers replace it first. */
    static CachedSection canonicalAir() {
        return CANONICAL_AIR;
    }

    private static CachedSection createCanonicalAir() {
        CachedSection air = CachedSection.createAirSection();
        air.markShared();
        return air;
    }

    public static SectionPool forChunk(String dimension, int chunkX, int sectionIndex, int chunkZ) {
        return SectionPoolRegistry.forChunk(dimension, chunkX, sectionIndex, chunkZ);
    }

    /**
     * The pools of a column by section index, as {@link #forChunk} gives them, for each non-null section; else null,
     * reusing {@code reuse} when long enough.
     */
    static SectionPool[] forSections(
            String dimension, int chunkX, int chunkZ, CachedSection[] sections, SectionPool[] reuse) {
        return SectionPoolRegistry.forSections(dimension, chunkX, chunkZ, sections, reuse);
    }

    /** The pool at a section position if one exists; null otherwise and for a null dimension. Creates nothing. */
    public static SectionPool existing(String dimension, int chunkX, int sectionIndex, int chunkZ) {
        return SectionPoolRegistry.existing(dimension, chunkX, sectionIndex, chunkZ);
    }

    /**
     * A copy-on-write view of a pooled section whose contents the block container at the reader index holds exactly,
     * read past that container; null, with the reader index unchanged, when none does. A pooled section's storage is
     * not written until it leaves the pool under this lock, and the view marks it shared before then. The match carries
     * no fluid count.
     */
    synchronized PalettedSection.PooledRead sharedBlocks(
            ByteBuf input,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        long fingerprint =
                SectionStore.fingerprint(input, lengthPrefixed, sourceRegistrySize, mapper, targetRegistrySize);
        return sharedBlocks(
                input,
                lengthPrefixed,
                fingerprint,
                sourceRegistrySize,
                mapper,
                targetRegistrySize,
                ReadCounts.NOW,
                false);
    }

    /** As {@link #sharedBlocks(ByteBuf, boolean, int, IntUnaryOperator, int)}, using a precomputed {@code fingerprint}. */
    synchronized PalettedSection.PooledRead sharedBlocks(
            ByteBuf input,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        return sharedBlocks(
                input,
                lengthPrefixed,
                fingerprint,
                sourceRegistrySize,
                mapper,
                targetRegistrySize,
                ReadCounts.NOW,
                false);
    }

    /**
     * As {@link #sharedBlocks(ByteBuf, boolean, long, int, IntUnaryOperator, int)}; with {@code countFluids} the match
     * carries the fluid count of the pooled section's contents, which equal contents share, and never a count it
     * received.
     */
    synchronized PalettedSection.PooledRead sharedBlocks(
            ByteBuf input,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            boolean countFluids) {
        return sharedBlocks(
                input,
                lengthPrefixed,
                fingerprint,
                sourceRegistrySize,
                mapper,
                targetRegistrySize,
                ReadCounts.NOW,
                countFluids);
    }

    /**
     * As {@link #sharedBlocks(ByteBuf, boolean, long, int, IntUnaryOperator, int)}, its counts going to {@code counts}.
     */
    synchronized PalettedSection.PooledRead sharedBlocks(
            ByteBuf input,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            ReadCounts counts) {
        return sharedBlocks(
                input, lengthPrefixed, fingerprint, sourceRegistrySize, mapper, targetRegistrySize, counts, false);
    }

    private PalettedSection.PooledRead sharedBlocks(
            ByteBuf input,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            ReadCounts counts,
            boolean countFluids) {
        counts.offer();
        if (nonUniformSections == null) return null;
        if (fingerprint == SectionStore.NOT_STORED) {
            if (!input.isReadable()) return null;
            int wireBits = input.getByte(input.readerIndex());
            if (wireBits < 5 || wireBits > 8) return null;
        }
        int copiedAt = PalettedSection.NO_WORD_COPY;
        int compared = 0;
        for (int i = 0, size = nonUniformSections.length; i < size; i++) {
            CachedSection pooled = nonUniformSections[i];
            if (pooled.wireFingerprint() != fingerprint) continue;
            compared++;
            PalettedSection states = pooled.states();
            copiedAt = states.skipIfEncodes(
                    input, lengthPrefixed, sourceRegistrySize, mapper, targetRegistrySize, copiedAt);
            if (copiedAt == PalettedSection.MATCHED) {
                counts.hit(compared);
                return new PalettedSection.PooledRead(
                        states.copyOnWriteFromPool(), countFluids ? pooled.countedFluidCount() : -1);
            }
        }
        if (compared > 0) counts.miss(compared);
        return null;
    }

    /**
     * The wire match and full read counts of one block container read: added to the counters as they occur, or held
     * until the consumer that keeps the read adds them. A holder is confined to the thread that reads.
     */
    @ApiStatus.Internal
    public static final class ReadCounts {
        static final ReadCounts NOW = new ReadCounts();
        private static final int OFFER = 1, HIT = 2, FULL_READ = 4, CANDIDATES = 3;
        private int held;

        void offer() {
            if (this == NOW) wireOfferCounter.increment();
            else held |= OFFER;
        }

        void hit(int candidates) {
            if (this == NOW) {
                wireCandidateCounter.add(candidates);
                wireHitCounter.increment();
            } else held |= HIT | candidates << CANDIDATES;
        }

        void miss(int candidates) {
            if (this == NOW) wireCandidateCounter.add(candidates);
            else held |= candidates << CANDIDATES;
        }

        void fullRead() {
            if (this == NOW) multiValueFullReadCounter.increment();
            else held |= FULL_READ;
        }

        /** The counts held since the last take, never negative; none are held afterwards. */
        public int take() {
            int taken = held;
            held = 0;
            return taken;
        }

        /** Adds counts {@link #take} gave to the counters. */
        public static void add(int counts) {
            if ((counts & OFFER) != 0) wireOfferCounter.increment();
            wireCandidateCounter.add(counts >>> CANDIDATES);
            if ((counts & HIT) != 0) wireHitCounter.increment();
            if ((counts & FULL_READ) != 0) multiValueFullReadCounter.increment();
        }
    }

    CachedSection internRetained(CachedSection section) {
        return internRetained(section, false);
    }

    /**
     * The pooled section for {@code section}. With {@code emptyKeepsContents}, an empty section without fluid that holds
     * a non-air state keeps its contents; without it, that section becomes the canonical air section.
     */
    CachedSection internRetained(CachedSection section, boolean emptyKeepsContents) {
        internCallCounter.incrementAndGet();

        if (section.isEmpty() && !section.hasFluid() && !(emptyKeepsContents && holdsBlocks(section))) {
            internDedupCounter.incrementAndGet();
            return CANONICAL_AIR;
        }

        if (isUniform(section)) {
            return section;
        }

        synchronized (this) {
            if (nonUniformSections == null) {
                return addNonUniformSectionDirectly(section, true);
            }

            if (!section.hasCachedContentHash()) {
                section.cacheContentHash(section.states().contentHash());
            }

            int hash = section.cachedContentHash();
            for (int i = 0, size = nonUniformSections.length; i < size; i++) {
                CachedSection candidate = nonUniformSections[i];
                if (!candidate.hasCachedContentHash()) {
                    candidate.cacheContentHash(candidate.states().contentHash());
                }
                if (hash == candidate.cachedContentHash() && contentEquals(section, candidate)) {
                    internDedupCounter.incrementAndGet();
                    candidate.retainPoolReference();
                    return candidate;
                }
            }
            return addNonUniformSectionDirectly(section, true);
        }
    }

    private ReinternResult intern(
            CachedSection section,
            int startComparisonIndex,
            ComparisonBudget comparisonBudget,
            boolean retainReference,
            boolean emptyKeepsContents) {
        internCallCounter.incrementAndGet();

        if (section.isEmpty() && !section.hasFluid() && !(emptyKeepsContents && holdsBlocks(section))) {
            internDedupCounter.incrementAndGet();
            return new ReinternResult(CANONICAL_AIR, true, 0);
        }

        if (isUniform(section)) {
            return new ReinternResult(section, true, 0);
        }

        synchronized (this) {
            int startIndex = Math.max(0, startComparisonIndex);
            if (nonUniformSections == null || startIndex >= nonUniformSections.length) {
                return new ReinternResult(addNonUniformSectionDirectly(section, retainReference), true, 0);
            }

            if (!ensureContentHash(section, comparisonBudget)) {
                return new ReinternResult(section, false, startIndex);
            }

            int hash = section.cachedContentHash();
            for (int i = startIndex; i < nonUniformSections.length; i++) {
                if (!comparisonBudget.consumeAttemptedComparison()) {
                    return new ReinternResult(section, false, i);
                }

                CachedSection candidate = nonUniformSections[i];
                if (!ensureContentHash(candidate, comparisonBudget)) {
                    return new ReinternResult(section, false, i);
                }

                if (hash != candidate.cachedContentHash()) {
                    continue;
                }
                if (!comparisonBudget.consumeContentComparison()) {
                    return new ReinternResult(section, false, i);
                }
                if (contentEquals(section, candidate)) {
                    internDedupCounter.incrementAndGet();
                    if (retainReference) {
                        candidate.retainPoolReference();
                    }
                    return new ReinternResult(candidate, true, 0);
                }
            }
            return new ReinternResult(addNonUniformSectionDirectly(section, retainReference), true, 0);
        }
    }

    private CachedSection addNonUniformSectionDirectly(CachedSection section, boolean retainReference) {
        section.states().pack();
        section.markShared();
        section.clearPoolReferences();
        if (retainReference) {
            section.retainPoolReference();
        }
        int held = nonUniformSections == null ? 0 : nonUniformSections.length;
        var grown = new CachedSection[held + 1];
        if (held != 0) System.arraycopy(nonUniformSections, 0, grown, 0, held);
        grown[held] = section;
        nonUniformSections = grown;
        return section;
    }

    ReinternResult tryReinternRetained(
            CachedSection section,
            int startComparisonIndex,
            ComparisonBudget comparisonBudget,
            boolean emptyKeepsContents) {
        return tryReintern(section, startComparisonIndex, comparisonBudget, true, emptyKeepsContents);
    }

    private ReinternResult tryReintern(
            CachedSection section,
            int startComparisonIndex,
            ComparisonBudget comparisonBudget,
            boolean retainReference,
            boolean emptyKeepsContents) {
        if (section.isShared()) {
            return new ReinternResult(section, true, 0);
        }
        if (!isStableForReintern(section, System.nanoTime())) {
            return new ReinternResult(section, true, 0);
        }

        ReinternResult result =
                intern(section, startComparisonIndex, comparisonBudget, retainReference, emptyKeepsContents);
        if (result.complete() && result.section() != section) {
            tryReinternSuccessCounter.incrementAndGet();
        }
        return result;
    }

    static boolean isStableForReintern(CachedSection section, long nowNanos) {
        return nowNanos - section.getLastMutatedNanos() >= STABILITY_DELAY_NANOS;
    }

    private static boolean isUniform(CachedSection section) {
        return section.states().isUniform();
    }

    /**
     * Whether a cell of {@code section} can hold a block. A section emptied cell by cell keeps the blocks in its
     * palette while every cell is air.
     */
    private static boolean holdsBlocks(CachedSection section) {
        return section.maybeHas(CachedSection::isNotAir)
                && !(isUniform(section) && !CachedSection.isNotAir(section.getStateId(0)));
    }

    synchronized int nonUniformPoolSize() {
        return nonUniformSections == null ? 0 : nonUniformSections.length;
    }

    public static int globalNonUniformPoolSize() {
        return SectionPoolRegistry.globalNonUniformPoolSize();
    }

    public static int globalUniformPoolSize() {
        return SectionPoolRegistry.globalUniformPoolSize();
    }

    public static int poolCount() {
        return SectionPoolRegistry.poolCount();
    }

    public static int totalReferences() {
        return SectionPoolRegistry.totalReferences();
    }

    public static List<DimensionStats> dimensionStats() {
        return SectionPoolRegistry.dimensionStats();
    }

    static boolean tryMakeExclusiveForMutation(
            String dimension, int chunkX, int sectionIndex, int chunkZ, CachedSection section) {
        return SectionPoolRegistry.tryMakeExclusiveForMutation(dimension, chunkX, sectionIndex, chunkZ, section);
    }

    static void releaseSectionReference(
            String dimension, int chunkX, int sectionIndex, int chunkZ, CachedSection section) {
        // A pool holds only sections it has marked shared.
        if (section == CANONICAL_AIR || !section.isShared()) return;
        SectionPoolRegistry.releaseSectionReference(dimension, chunkX, sectionIndex, chunkZ, section);
    }

    synchronized void releaseSectionReference(CachedSection section) {
        int sectionIndex = indexOfPooledSection(section);
        if (sectionIndex >= 0 && section.releasePoolReference() <= 0) {
            removePooledSection(sectionIndex, section);
        }
    }

    synchronized boolean detachForSingleReferenceMutation(CachedSection section) {
        if (section == CANONICAL_AIR || nonUniformSections == null) {
            return false;
        }

        int sectionIndex = indexOfPooledSection(section);
        if (sectionIndex < 0 || section.poolReferences() > 1) {
            return false;
        }

        removePooledSection(sectionIndex, section);
        return true;
    }

    private int indexOfPooledSection(CachedSection section) {
        if (section == CANONICAL_AIR || nonUniformSections == null) {
            return -1;
        }

        for (int i = 0; i < nonUniformSections.length; i++) {
            if (nonUniformSections[i] == section) {
                return i;
            }
        }
        return -1;
    }

    private void removePooledSection(int sectionIndex, CachedSection section) {
        int left = nonUniformSections.length - 1;
        CachedSection[] kept = null;
        if (left != 0) {
            kept = new CachedSection[left];
            System.arraycopy(nonUniformSections, 0, kept, 0, sectionIndex);
            System.arraycopy(nonUniformSections, sectionIndex + 1, kept, sectionIndex, left - sectionIndex);
        }
        nonUniformSections = kept;
        section.clearPoolReferences();
        section.markPrivate();
    }

    private static boolean ensureContentHash(CachedSection section, ComparisonBudget comparisonBudget) {
        if (section.hasCachedContentHash()) {
            return true;
        }
        if (!comparisonBudget.consumeHashCalculation()) {
            return false;
        }

        section.cacheContentHash(section.states().contentHash());
        return true;
    }

    private static boolean contentEquals(CachedSection a, CachedSection b) {
        if (a.isEmpty() != b.isEmpty()) return false;
        if (a.fluidCount() != b.fluidCount()) return false;
        if (a.isEmpty()
                && !a.hasFluid()
                && !a.maybeHas(CachedSection::isNotAir)
                && !b.maybeHas(CachedSection::isNotAir)) return true;

        return a.states().sameContents(b.states());
    }

    static final class ComparisonBudget {
        private static final ComparisonBudget UNLIMITED = new ComparisonBudget(-1, -1, -1);

        private int contentComparisonsRemaining;
        private int hashCalculationsRemaining;
        private int attemptedComparisonsRemaining;

        private ComparisonBudget(
                int contentComparisonsRemaining, int hashCalculationsRemaining, int attemptedComparisonsRemaining) {
            this.contentComparisonsRemaining = contentComparisonsRemaining;
            this.hashCalculationsRemaining = hashCalculationsRemaining;
            this.attemptedComparisonsRemaining = attemptedComparisonsRemaining;
        }

        static ComparisonBudget limited(int contentComparisons, int hashCalculations, int attemptedComparisons) {
            return new ComparisonBudget(
                    Math.max(0, contentComparisons), Math.max(0, hashCalculations), Math.max(0, attemptedComparisons));
        }

        static ComparisonBudget unlimited() {
            return UNLIMITED;
        }

        boolean consumeAttemptedComparison() {
            if (attemptedComparisonsRemaining < 0) return true;
            if (attemptedComparisonsRemaining == 0) return false;
            attemptedComparisonsRemaining--;
            return true;
        }

        boolean consumeHashCalculation() {
            if (hashCalculationsRemaining < 0) return true;
            if (hashCalculationsRemaining == 0) return false;
            hashCalculationsRemaining--;
            return true;
        }

        boolean consumeContentComparison() {
            if (contentComparisonsRemaining < 0) return true;
            if (contentComparisonsRemaining == 0) return false;
            contentComparisonsRemaining--;
            return true;
        }
    }

    record ReinternResult(CachedSection section, boolean complete, int nextComparisonIndex) {}

    public record DimensionStats(String dimension, int poolCount, int sectionReferences) {}
}
