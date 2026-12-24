package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static java.lang.Math.addExact;
import static java.lang.Math.multiplyExact;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.Column;

/** Projects an actual epoch's lake with the production reader before a dry-head proposal may write. */
public final class Q4LakePlacement {
    private Q4LakePlacement() {}

    private static long count(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative Q4 count");
        return value;
    }

    private static long array(long width, long entries) {
        long payload = multiplyExact(width, count(entries));
        return addExact(32L, addExact(payload, 15L) & ~15L);
    }

    private static long area(long width, long height) {
        return Math.toIntExact(multiplyExact(count(width), count(height)));
    }

    private static long localColumns(long spacing) {
        if (spacing <= 0) throw new IllegalArgumentException("Q4 needs positive native spacing");
        long side = addExact(multiplyExact(4, spacing), 1);
        return area(side, side);
    }

    private static long maskBytes(long columns) {
        return addExact(48, array(8, Math.ceilDiv(columns, 64L)));
    }

    // Two coarse cells at each end, inclusive floor/ceil even for fractional origins.
    private static long extent(long nodes, long spacing, long apron) {
        if (spacing <= 0) throw new IllegalArgumentException("Q4 needs positive native spacing");
        return addExact(multiplyExact(addExact(count(nodes), 3), spacing), multiplyExact(2, addExact(1, count(apron))));
    }

    private static long scanColumns(long width, long height, long spacing, long apron) {
        long w = extent(width, spacing, apron), h = extent(height, spacing, apron);
        return area(width, height) == 0 ? 0 : Math.min(Integer.MAX_VALUE, multiplyExact(w, h));
    }

    private static long pages(long width, long height, int side) {
        // Account for every possible alignment of the first block.
        return multiplyExact(Math.ceilDiv(addExact(width, side - 1L), side),
            Math.ceilDiv(addExact(height, side - 1L), side));
    }

    /** One native receipt after WetRuns.seal. Publication retains a Frame shell without the five planes. */
    public static long actualCertificateBytes(long spacing, long wetRuns, long protectedPoints) {
        Math.toIntExact(multiplyExact(3, count(wetRuns)));
        Math.toIntExact(count(protectedPoints));
        long masks = multiplyExact(2, maskBytes(localColumns(spacing)));
        long wet = addExact(32, array(12, wetRuns));
        long points = protectedBytes(protectedPoints);
        return addExact(addExact(64 + 80, array(4, 28)), addExact(masks, addExact(wet, points)));
    }

    private static long protectedBytes(long points) {
        return addExact(96, addExact(array(4, points), addExact(multiplyExact(2, array(8, points)), array(1, points))));
    }

    private static long localMaskBytes(double spacing) {
        long radius = Math.toIntExact((long) Math.floor(2 * spacing));
        long side = Math.toIntExact(2 * radius + 1);
        return maskBytes(multiplyExact(side, side));
    }

    /** Native, equal-area EpochDrainage. Each commit consumes at least one of the lake's
     * disjoint wet cells. The five-percent cap leaves at most floor(n/20) commits per
     * payable epoch. Supply the actual schedule, including overrides, never a fixed age. */
    public static long aprioriCertificatesBytes(long width, long height, long spacing, long filterApron,
                                                long payableEpochs) {
        long rows = multiplyExact(area(width, height) / 20, count(payableEpochs));
        long row = aprioriCertificateBytes(width, height, spacing, filterApron);
        return multiplyExact(rows, row);
    }

    /** Only the portion of the Q4 reservation retained across erosion graph calls.
     * Use a proved active LAND ceiling, or n. The whole-lattice geometry and the
     * downstream receiver chain still bound each receipt. Do not add to aprioriQ4Bytes. */
    public static long aprioriEpochReceiptsBytes(long width, long height, long spacing, long filterApron,
                                                 long active, long payableEpochs) {
        if (count(active) > area(width, height)) throw new IllegalArgumentException("Invalid Q4 land count");
        long pending = count(payableEpochs) == 0 ? 0 : active / 20;
        long rows = multiplyExact(pending, payableEpochs);
        long row = aprioriCertificateBytes(width, height, spacing, filterApron);
        return actualEpochReceiptsBytes(rows, pending, multiplyExact(rows, row));
    }

    /** Count all staged and committed rows once and retain the pending high-water mark. */
    public static long actualEpochReceiptsBytes(long rows, long peakPending, long payload) {
        return addExact(count(payload), addExact(committedDirectoryBytes(count(rows)),
            actualPendingDirectoryBytes(peakPending)));
    }

    /** The trial has at most twelve approved cells and one protected point per coarse
     * node. The two protection maps coexist with the immutable copy during packing.
     * This workspace is additional to the receipt, the sets and the verification order. */
    public static long aprioriProposalMapsBytes(long nodes) {
        return actualProposalMapsBytes(Math.min(12, count(nodes)), nodes);
    }

    /** Use distinct proposed nodes and protection keys, including the receiver chain.
     * The JDK 21 tables can grow early on collisions. Include old and new tables and
     * tree nodes, boxed values, and Map.copyOf's entry, key/value and MapN arrays. */
    public static long actualProposalMapsBytes(long proposed, long protectedPoints) {
        if (count(proposed) > 12) throw new IllegalArgumentException("Invalid Q4 proposed cell count");
        Math.toIntExact(count(protectedPoints));
        long maps = addExact(mapStorage(proposed), multiplyExact(2, mapStorage(protectedPoints)));
        long values = addExact(multiplyExact(64, proposed), multiplyExact(32 + 32 + 48, protectedPoints));
        long copies = addExact(array(8, protectedPoints), addExact(array(16, protectedPoints),
            array(32, protectedPoints)));
        return addExact(2048, addExact(maps, addExact(values, copies)));
    }

    private static long mapStorage(long rows) {
        long slots = Math.min(1L << 30, Math.max(64, multiplyExact(4, rows)));
        return addExact(addExact(array(8, slots), array(4, slots)), multiplyExact(2 * 128, rows));
    }

    private static long runBound(long w, long h) {
        // A new run needs a gap on the same row. WetRuns grows from 4 triples by checked
        // doubling, so storage beyond 2^29 triples cannot be allocated by this implementation.
        return Math.min(1L << 29, multiplyExact(Math.ceilDiv(w, 2L), h));
    }

    /** Every protected column comes from a coarse node. A scan may extend beyond that grid. */
    public static long aprioriCertificateBytes(long width, long height, long spacing, long filterApron) {
        long n = area(width, height);
        long runs = runBound(extent(width, spacing, filterApron), extent(height, spacing, filterApron));
        return n == 0 ? 0 : actualCertificateBytes(spacing, runs, n);
    }

    /** After settlement the solver list (or its statistics copy) owns each row exactly once. */
    public static long actualCertificatesBytes(List<?> admissions) {
        long bytes = 0;
        for (Object row : admissions) bytes = addExact(bytes, ((Q4PlacementGate.Admission) row).bytes());
        return bytes;
    }

    /** The scan rectangle also encloses the local dry mask. The two FIFOs run separately. */
    public static long aprioriFloodQueueBytes(long width, long height, long spacing, long filterApron) {
        return actualFloodQueueBytes(scanColumns(width, height, spacing, filterApron));
    }

    /** One full FIFO, including an allocated zero-length directory and the exact last page. */
    public static long actualFloodQueueBytes(long columns) {
        Math.toIntExact(count(columns));
        long queue = addExact(64, array(8, Math.ceilDiv(columns, FloodQueue.PAGE)));
        queue = addExact(queue, multiplyExact(columns / FloodQueue.PAGE, array(8, FloodQueue.PAGE)));
        long tail = columns % FloodQueue.PAGE;
        return tail == 0 ? queue : addExact(queue, array(8, tail));
    }

    /** Upper for any one order. Trial holds paid, wet and protected collections together. */
    public static long aprioriVerificationOrderBytes(long width, long height, long spacing, long filterApron) {
        return actualVerificationOrderBytes(scanColumns(width, height, spacing, filterApron));
    }

    /** JDK 21 scan and Set.copyOf, including both HashSets, old and new tables, tree
     * nodes during replacement, the temporary array, SetN storage and Column keys. */
    public static long actualVerificationOrderBytes(long columns) {
        Math.toIntExact(count(columns));
        long slots = Math.min(1L << 30, Math.max(64, multiplyExact(4, columns)));
        long tables = addExact(1024, multiplyExact(4, array(8, slots)));
        long copies = addExact(array(8, columns), array(16, columns));
        return addExact(tables, addExact(copies, multiplyExact(4 * 128 + 32, columns)));
    }

    /** Only receipt pages reconstruct a Set.copyOf order in the packed verification pass. */
    public static long verificationOrderBytes(Set<Column> columns) {
        return columns instanceof Page ? actualVerificationOrderBytes(columns.size()) : 0;
    }

    /** The original paid scan inserts at most four distinct halo origins per point. */
    public static long originBytes(long paid) {
        long origins = Math.min(Integer.MAX_VALUE, multiplyExact(4, count(paid)));
        return addExact(128, addExact(mapStorage(origins), multiplyExact(32, origins)));
    }

    /** Paid +/-1 selects chunks. Their one-block halo extends at most 17 blocks
     * beyond a paid point on each side. The final pass has no such halo. */
    public static long aprioriPlansBytes(long width, long height, long spacing, long filterApron, boolean placed) {
        long halo = placed ? 0 : 34;
        long w = addExact(extent(width, spacing, filterApron), halo);
        long h = addExact(extent(height, spacing, filterApron), halo);
        return planBound(area(width, height) == 0 ? 0 : pages(w, h, 16), placed);
    }

    /** Before verification, each paid point touches at most four origin chunks and
     * each origin touches at most nine answer chunks. The final pass only visits points. */
    public static long actualPlansBytes(long paid, long wet, long protectedPoints, boolean placed) {
        long pages = addExact(multiplyExact(placed ? 1 : 36, count(paid)), addExact(count(wet), count(protectedPoints)));
        return planBound(pages, placed);
    }

    /** NativeQ4Placement.Plans for a known number of distinct answer pages. The peak is
     * either the last insertion or the last grow, when only capacity/4 rows exist.
     * Transient WaterPlan instances, profiles and fluid solver work are separate. */
    public static long actualPlansBytes(long answerPages, boolean placed) {
        if (count(answerPages) == 0) return 80;
        long capacity = 16;
        while (capacity / 2 < answerPages) capacity = Math.toIntExact(multiplyExact(2, capacity));
        long row = addExact(48, placed ? addExact(array(8, 8), array(4, 256)) : array(8, 12));
        long directory = addExact(80, multiplyExact(2, array(8, capacity)));
        long growth = capacity == 16 ? 0 : addExact(multiplyExact(2, array(8, capacity / 2)),
            multiplyExact(capacity / 4, row));
        return addExact(directory, Math.max(growth, multiplyExact(answerPages, row)));
    }

    /** Only local masks and coarse protected nodes enter the rill index. */
    public static long aprioriRillIndexBytes(long width, long height, long spacing) {
        long w = extent(width, spacing, 0), h = extent(height, spacing, 0);
        return indexBound(area(width, height) == 0 ? 0 : pages(w, h, 8));
    }

    /** After settlement each point can require at most one page, without prebuilding the index. */
    public static long actualRillIndexBytes(List<?> admissions) {
        long pages = 0;
        for (Object row : admissions) {
            var site = (Q4PlacementGate.Admission) row;
            if (site.protectedBlocks().isEmpty()) continue;
            long local = addExact((long) site.paidBlocks().size(), site.drySupport().size());
            pages = addExact(pages, addExact(local, site.protectedBlocks().size()));
        }
        return indexBound(pages);
    }

    /** All three directories overlap their predecessors. RillIndex borrows the masks. */
    public static long actualRillIndexBytes(long distinctPages) {
        if (count(distinctPages) == 0) return 48;
        long capacity = 8;
        while (Math.ceilDiv(multiplyExact(2, capacity), 3L) < distinctPages) {
            capacity = Math.toIntExact(multiplyExact(2, capacity));
        }
        long old = capacity == 8 ? 0 : array(8, capacity / 2);
        return addExact(48, multiplyExact(3, addExact(array(8, capacity), old)));
    }

    /** Fixed epoch settlement precedes rescale and update. Conditioning creates at most n
     * IDs, then splitLakeSpills and classify can each add at most n per preceding epoch.
     * Extra settle rounds occur after the last Q4 trial. Drained IDs remain allocated. */
    public static long aprioriTrialReadersBytes(long width, long height, long steps) {
        long n = area(width, height);
        if (count(steps) == 0 || n == 0) return 0;
        long generations = addExact(1, multiplyExact(2, steps - 1));
        return actualTrialReadersBytes(width, height, Math.min(Integer.MAX_VALUE, multiplyExact(n, generations)));
    }

    /** Once check() has its clipped scope and current lakeCount, both readers can retain
     * every tile. Only the second construction still needs flat planes and rock/support scratch. */
    public static long actualTrialReadersBytes(long width, long height, long lakeCount) {
        long n = area(width, height);
        Math.toIntExact(count(lakeCount));
        if (n == 0) return 0;
        long t = multiplyExact(Math.ceilDiv(width, StoredForm.TILE), Math.ceilDiv(height, StoredForm.TILE));
        long e = multiplyExact((long) StoredForm.EDGE, StoredForm.EDGE);
        long page = addExact(128, multiplyExact(3, addExact(array(2, e), array(1, e))));
        long retained = addExact(EMPTY_READER, addExact(multiplyExact(2, array(4, lakeCount)),
            addExact(array(8, t), multiplyExact(t, page))));
        long planes = addExact(multiplyExact(2, array(4, n)), addExact(array(2, n), multiplyExact(3, array(1, n))));
        return addExact(multiplyExact(2, retained), addExact(planes, multiplyExact(2, array(1, e))));
    }

    /** Pending retains the largest single epoch's directory when the list is cleared. */
    public static long aprioriPendingDirectoryBytes(long width, long height, long payableEpochs) {
        long n = area(width, height);
        return actualPendingDirectoryBytes(count(payableEpochs) == 0 ? 0 : n / 20);
    }

    /** Reusable Pending directory and its predecessor during growth. Receipts move by reference. */
    public static long actualPendingDirectoryBytes(long maxPending) {
        if (count(maxPending) == 0) return addExact(48, array(8, 0));
        long capacity = 4;
        while (capacity < maxPending) capacity = Math.toIntExact(multiplyExact(2, capacity));
        return addExact(48, addExact(array(8, capacity), array(8, capacity == 4 ? 0 : capacity / 2)));
    }

    // The solver's append-only ArrayList starts at ten, then grows by at most 1.5x.
    // List.copyOf keeps both toArray() and ListN storage. This also covers the smaller
    // old ArrayList directory during growth. No receipt payload is copied.
    private static long committedDirectoryBytes(long rows) {
        long capacity = Math.min(Integer.MAX_VALUE, Math.max(10, multiplyExact(2, rows)));
        return addExact(128, addExact(array(8, capacity), multiplyExact(2, array(8, rows))));
    }

    // These two tables use checked int doubling. Larger cardinality bounds include
    // their last reachable directories, not a promise that an insertion can succeed.
    private static long planBound(long pages, boolean placed) {
        return actualPlansBytes(Math.min(1L << 29, pages), placed);
    }

    private static long indexBound(long pages) {
        return actualRillIndexBytes(Math.min(Math.ceilDiv(1L << 31, 3L), pages));
    }

    private static long finalWorkspace(long paid, long wet, long dry, long mask, long answerBytes) {
        long plans = addExact(answerBytes,
            Math.max(actualVerificationOrderBytes(paid), actualVerificationOrderBytes(wet)));
        // verifyFinalNative returns before verifyFinal starts the dry connection.
        long join = addExact(mask, Math.max(actualVerificationOrderBytes(dry), actualFloodQueueBytes(dry)));
        return Math.max(plans, join);
    }

    /** Native settlement observes the datum at epoch entry, before that epoch's rescale.
     * Use the configured parameters even when they depart from the default B85 schedule. */
    public static long aprioriQ4Bytes(long width, long height, long spacing, long filterApron,
                                       ErosionParameters erosion) {
        long payable = 0;
        if (erosion.epochFlow && erosion.sediment) {
            for (int completed = 0; completed < erosion.steps; completed++) {
                if (!erosion.uplift() || ErosionSolver.scaleAt(erosion, completed) == 1.0) payable = addExact(payable, 1);
            }
        }
        return aprioriQ4Bytes(width, height, spacing, filterApron, erosion.steps, payable);
    }

    /** Native production sub-total at graph admission. Includes receipt and list storage,
     * both trial readers, order reconstruction, dry and wet queues, answer pages, and
     * the later rill directory. The grid and configured filter apron bound a scan even
     * outside owned land. The number of paid epochs is supplied by the actual schedule.
     *
     * Excludes EpochDryLakeHeads load/lake/history collections, proposal maps, filtered
     * base and overlay scratch, WaterPlan profiles and fluid settlement. These require
     * separate admission. The result cannot establish a guarantee for those allocations.
     */
    public static long aprioriQ4Bytes(long width, long height, long spacing, long filterApron,
                                       long steps, long payableEpochs) {
        if (count(payableEpochs) > count(steps)) throw new IllegalArgumentException("Invalid Q4 schedule");
        long n = area(width, height), local = localColumns(spacing);
        long w = extent(width, spacing, filterApron), h = extent(height, spacing, filterApron);
        long pending = payableEpochs == 0 ? 0 : n / 20;
        long rows = multiplyExact(pending, payableEpochs);
        long directories = addExact(committedDirectoryBytes(rows), actualPendingDirectoryBytes(pending));
        if (rows == 0) return addExact(directories, actualRillIndexBytes(0));
        long wet = scanColumns(width, height, spacing, filterApron);
        long row = aprioriCertificateBytes(width, height, spacing, filterApron);
        long receipts = addExact(directories, multiplyExact(rows, row));

        // The candidate may fail after all earlier successes. Charge its own evidence
        // and the larger, pre-seal WetRuns array (also covers growth before sealing).
        long capacity = 4;
        long runs = runBound(w, h);
        while (capacity < runs) capacity = multiplyExact(2, capacity);
        long trial = addExact(aprioriTrialReadersBytes(width, height, steps), addExact(row, array(12, capacity)));
        long order = addExact(actualVerificationOrderBytes(local),
            addExact(actualVerificationOrderBytes(wet), actualVerificationOrderBytes(n)));
        long plans = aprioriPlansBytes(width, height, spacing, filterApron, false);
        long dry = addExact(maskBytes(local), actualFloodQueueBytes(local));
        long verification = addExact(plans, Math.max(originBytes(local), actualFloodQueueBytes(wet)));
        trial = addExact(trial, Math.max(dry, addExact(order, verification)));
        long placed = finalWorkspace(local, wet, local, maskBytes(local),
            aprioriPlansBytes(width, height, spacing, filterApron, true));
        long index = aprioriRillIndexBytes(width, height, spacing);
        return addExact(receipts, Math.max(trial, Math.max(placed, index)));
    }

    /** Remaining sub-total after the last settlement, from solved.q4Admissions or its
     * statistics list. Read existing masks and cardinalities, without constructing an
     * order, plan or index. Each point can add at most one page to a future directory.
     * This does not reconstruct earlier, possibly rejected, trials from successful rows. */
    public static long actualQ4Bytes(List<?> admissions) {
        long receipts = addExact(committedDirectoryBytes(admissions.size()), actualCertificatesBytes(admissions));
        long placed = 0;
        for (Object row : admissions) {
            var site = (Q4PlacementGate.Admission) row;
            if (!(site.drySupport() instanceof LocalMask mask)) throw new IllegalArgumentException("Native Q4 mask required");
            long paid = site.paidBlocks().size(), dry = mask.size();
            long wet = site.retainedWet().size(), protectedPoints = site.protectedBlocks().size();
            long plans = actualPlansBytes(paid, wet, protectedPoints, true);
            placed = Math.max(placed, finalWorkspace(paid, wet, dry, mask.bytes(), plans));
        }
        return addExact(receipts, Math.max(placed, actualRillIndexBytes(admissions)));
    }

    /** Observer lives on the gate so a solver can attach a lease without a global context. */
    public interface WorkspaceGrant {
        void readers(long bytes);
        void resize(long bytes);
        default void proposal(long bytes) {}
        default void receipts(long bytes) {}
        default Pricing pricing() { return null; }
    }

    /** Coordinator-only observations. No reader, proposal or admission survives through this hook. */
    public static final class Pricing {
        private final Consumer<String> events;
        private long trial;

        public Pricing(Consumer<String> events) { this.events = events; }

        void event(String value) {
            event(value, null);
        }

        void event(String value, Throwable primary) {
            try {
                events.accept(value);
            } catch (RuntimeException | Error diagnostic) {
                if (primary != null) {
                    if (diagnostic != primary) primary.addSuppressed(diagnostic);
                } else if (diagnostic instanceof Error error) {
                    throw error;
                } else {
                    System.getLogger(Pricing.class.getName()).log(System.Logger.Level.WARNING,
                        "Failed to record " + value, diagnostic);
                }
            }
        }
    }

    static Pricing pricing(HydrologyInput.Q4Placement input) {
        return input != null && input.gate() instanceof WorkspaceGrant grant ? grant.pricing() : null;
    }

    /** Publication took ownership of the list, or a packed refusal discarded this attempt. */
    static void transferReceipts(HydrologyInput.Q4Placement input) {
        if (input != null && input.gate() instanceof WorkspaceGrant grant) grant.receipts(0);
    }

    /** FIFO ordinals advance once. Pages are allocated on demand, never by copying the queue. */
    public static final class FloodQueue {
        private static final int SHIFT = 8, PAGE = 1 << SHIFT;
        private final long[][] pages;
        private final java.util.function.LongConsumer grant;
        private final int capacity;
        private int head, tail;
        private long held;

        public FloodQueue(int capacity, java.util.function.LongConsumer grant) {
            this.capacity = capacity;
            this.grant = grant;
            int slots = Math.ceilDiv(capacity, PAGE);
            held = 64 + AdaptiveLeaves.arrayBytes(8L * slots);
            grant.accept(held);
            pages = new long[slots][];
        }

        public long bytes() { return held; }
        public boolean isEmpty() { return head == tail; }

        public void add(int x, int z) {
            int page = tail >>> SHIFT, local = tail & (PAGE - 1);
            if (local == 0) {
                int length = Math.min(capacity - tail, PAGE);
                held += AdaptiveLeaves.arrayBytes(8L * length);
                grant.accept(held);
                pages[page] = new long[length];
            }
            pages[page][local] = ((long) x << 32) | Integer.toUnsignedLong(z);
            tail++;
        }

        public long remove() {
            int at = head++;
            return pages[at >>> SHIFT][at & (PAGE - 1)];
        }
    }



    /** The transient maps, evidence and immutable verification sets coexist with the
     * two readers, answer pages and flood queues. Grow on new runs or protection keys,
     * without a second scan of the lake, the receiver chain or the filtered views. */
    private static final class TrialStorage {
        final WorkspaceGrant grant;
        final int changes, limit;
        int capacity;
        long maps, evidence, wet, order;

        TrialStorage(WorkspaceGrant grant, int changes, int limit) {
            this.grant = grant;
            this.changes = changes;
            this.limit = limit;
        }

        void reserve(long overlap) {
            if (grant != null) grant.proposal(addExact(addExact(maps, evidence), addExact(order, addExact(wet, overlap))));
        }

        void begin(double spacing) {
            if (grant == null) return;
            maps = actualProposalMapsBytes(changes, 0);
            evidence = addExact(64 + 80 + 32 + array(4, 28), multiplyExact(2, localMaskBytes(spacing)));
            wet = array(4, 12);
            reserve(0);
        }

        void protect(Map<Column, Integer> protection, Column point, int node) {
            if (grant != null && protection.size() == capacity) {
                if (protection.containsKey(point)) return;
                capacity = (int) Math.min(limit, Math.max(4L, 2L * capacity));
                maps = actualProposalMapsBytes(changes, capacity);
                reserve(0);
            }
            protection.putIfAbsent(point, node);
        }

        void verification(int paid, int retained, int points) {
            if (grant == null) return;
            maps = actualProposalMapsBytes(changes, points);
            order = addExact(actualVerificationOrderBytes(paid),
                addExact(actualVerificationOrderBytes(retained), actualVerificationOrderBytes(points)));
            reserve(0);
        }
    }

    static Q4PlacementGate.Admission check(ErosionState st, EpochTransaction proposal,
            SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
            SedimentTransport.DryLakePatch patch, int previouslyPaid) {
        return check(st, proposal, load, head, patch, previouslyPaid, null);
    }

    static Q4PlacementGate.Admission check(ErosionState st, EpochTransaction proposal,
            SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
            SedimentTransport.DryLakePatch patch, int previouslyPaid, LongConsumer retain) {
        var workers = proposal.transactionWorkers();
        String previousCost = EvolutionMetrics.mark(workers, "q4Trial");
        try {
            return checkTrial(st, proposal, load, head, patch, previouslyPaid, retain);
        } finally {
            EvolutionMetrics.mark(workers, previousCost);
        }
    }

    private static Q4PlacementGate.Admission checkTrial(ErosionState st, EpochTransaction proposal,
            SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
            SedimentTransport.DryLakePatch patch, int previouslyPaid, LongConsumer retain) {
        WorkspaceGrant grant = st.q4Placement.gate() instanceof WorkspaceGrant observer ? observer : null;
        var storage = new TrialStorage(grant, patch.cells().size(), st.lattice.size);
        var prices = pricing(st.q4Placement);
        try {
            if (prices != null) {
                var key = proposal.key();
                prices.event("Q4_TRIAL trial=" + ++prices.trial + " age=" + key.age() + " epoch=" + key.epoch()
                    + " lake=" + head.lakeKey() + " inletNode=" + load.inlet());
            }
            storage.begin(st.lattice.spacing);
            var admitted = scanTrial(st, proposal, load, head, patch, previouslyPaid, storage);
            if (admitted != null && retain != null) retain.accept(admitted.bytes());
            if (prices != null) {
                prices.event("Q4_TRIAL_END trial=" + prices.trial + (admitted == null ? " result=REJECTED"
                    : " result=ADMITTED x=" + admitted.inlet().x() + " z=" + admitted.inlet().z()));
            }
            return admitted;
        } catch (RuntimeException | Error failure) {
            if (prices != null) prices.event("Q4_TRIAL_END trial=" + prices.trial + " result=FAILED", failure);
            throw failure;
        } finally {
            if (grant != null) grant.proposal(0);
        }
    }

    private static Q4PlacementGate.Admission scanTrial(ErosionState st, EpochTransaction proposal,
            SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
            SedimentTransport.DryLakePatch patch, int previouslyPaid, TrialStorage storage) {
        var input = st.q4Placement;
        var waterBounds = new Bounds();
        for (int i = head.wetCells().nextSetBit(0); i >= 0; i = head.wetCells().nextSetBit(i + 1)) {
            waterBounds.add(grid(st, i));
        }
        boolean nativePlacement = input.filteredBase() != null;
        var approved = new HashMap<Integer, Float>();
        var changeBounds = new Bounds();
        for (var cell : patch.cells()) {
            approved.put(cell.node(), cell.surface());
            changeBounds.add(grid(st, cell.node()));
        }
        var footprint = blockBounds(st, waterBounds.expand(2));
        if (nativePlacement) footprint.include(blockBounds(st, changeBounds.expand(2)).expand(input.filterApron()));

        // Include the chunk settle reach, the filter tile apron, and the reader's lattice support.
        int margin = (int) Math.ceil((82.0 + 2.0 * input.filterApron()) / st.lattice.spacing) + 4;
        var scope = waterBounds.expand(margin).clamp(st.lattice.width - 1, st.lattice.height - 1);
        WorkspaceGrant grant = storage.grant;
        try {
            var before = reader(st, scope, Map.of(), proposal.solveControl(), grant, 0);
            var after = reader(st, scope, approved, proposal.solveControl(), grant, before.bytes());
            try (var prior = open(input, before.reader(), true, proposal.solveControl(), "BEFORE");
                 var next = open(input, after.reader(), true, proposal.solveControl(), "AFTER")) {
                return check(st, proposal, load, head, patch, previouslyPaid, footprint,
                    before.reader(), after.reader(), prior, next, storage);
            } catch (AdaptiveDrainage.Refusal refused) {
                if (!nativePlacement || refused.reason() != AdaptiveDrainage.Reason.MISSING_SURFACE) throw refused;
                return null;
            }
        } finally {
            if (grant != null) grant.readers(0);
        }
    }

    private static Q4PlacementGate.Admission check(ErosionState st, EpochTransaction proposal,
            SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
            SedimentTransport.DryLakePatch patch, int previouslyPaid, Bounds footprint, FluvialReader before, FluvialReader after,
            Q4PlacementGate.FilteredBase previous, Q4PlacementGate.FilteredBase proposed, TrialStorage storage) {
        var input = st.q4Placement;
        var flow = proposal.entryFlow();
        boolean nativePlacement = input.filteredBase() != null;
        var quantizer = input.gate().quantizer();
        var inlet = point(flow, load.inlet());
        var paid = new LocalMask(inlet, st.lattice.spacing);
        var wet = new WetRuns();
        var dryConnection = new LocalMask(inlet, st.lattice.spacing);
        var paidBounds = new Bounds();
        double radiusSquared = 4 * st.lattice.cellArea();
        long basin = flow.basinKey(load.inlet());
        var prior = new BlockSample();
        var next = new BlockSample();
        double representedVolume = 0, retainedDepth = 0;
        int waterTop = quantizer.waterTopY(head.level());
        int dryTop = waterTop + 1;
        for (int z = footprint.minZ; z <= footprint.maxZ; z++) {
            proposal.checkCancelled();
            for (int x = footprint.minX; x <= footprint.maxX; x++) {
                if (!previous.sample(x, z, prior) || !proposed.sample(x, z, next)) return null;
                boolean oldWet = prior.landform == BlockSample.LAKE && prior.lake == head.lake();
                boolean newWet = next.landform == BlockSample.LAKE && next.lake == head.lake();
                if (newWet && !oldWet) return null;
                double dx = (double) x - inlet.x(), dz = (double) z - inlet.z();
                boolean near = dx * dx + dz * dz <= radiusSquared;
                if (oldWet && newWet) {
                    wet.put(x, z, storage);
                    retainedDepth += Math.max(0, waterTop - quantizer.solidTopY(next.height));
                } else if (oldWet) {
                    if (!Double.isNaN(next.water) || quantizer.solidTopY(next.height) != dryTop
                        || (next.landform != BlockSample.FLOODPLAIN && next.landform != BlockSample.DEPOSIT)
                        || !near || nativePlacement && !sameBasin(st, flow, basin, x, z)) return null;
                    double rise = next.height - prior.height;
                    if (!(rise > 0) || !Double.isFinite(rise)) return null;
                    representedVolume += rise;
                    var point = new Column(x, z);
                    paid.put(x, z);
                    paidBounds.add(point);
                    if (nativePlacement) dryConnection.put(x, z);
                } else if (nativePlacement && near && Double.isNaN(prior.water) && Double.isNaN(next.water)
                    && quantizer.solidTopY(prior.height) > waterTop && quantizer.solidTopY(next.height) > waterTop
                    && sameBasin(st, flow, basin, x, z)) {
                    dryConnection.put(x, z);
                }
                if (nativePlacement && !(oldWet && !newWet) && !samePlacement(prior, next, quantizer)) return null;
            }
        }
        int dryColumns = paid.size() + (nativePlacement ? previouslyPaid : 0);
        int originalWet = dryColumns + wet.size();
        if (paid.isEmpty() || 20L * dryColumns > originalWet
            || representedVolume > patch.cubicBlocks() + Math.ulp(patch.cubicBlocks()) * 8
            || nativePlacement && (retainedDepth < head.retainedDepth() * wet.size()
                || !joinsTrialInlet(dryConnection, inlet, paid, storage.grant))) return null;
        var anchor = point(flow, head.wetAnchor());
        var outlet = point(flow, head.outlet());
        if (!wet.contains(anchor)) return null;
        var protection = new HashMap<Column, Integer>();
        storage.protect(protection, outlet, head.outlet());
        for (int i = head.protectedCells().nextSetBit(0); i >= 0; i = head.protectedCells().nextSetBit(i + 1)) {
            storage.protect(protection, point(flow, i), i);
        }
        if (nativePlacement) {
            storage.protect(protection, inlet, load.inlet());
            // The physical escape's receiver chain is protected wherever the patch and its filters can reach.
            for (int node = flow.receiver(head.outlet()), left = flow.orderedCount(); node >= 0 && left-- > 0;
                 node = flow.receiver(node)) {
                if ((left & 255) == 0) proposal.checkCancelled();
                var point = point(flow, node);
                if (footprint.contains(point)) storage.protect(protection, point, node);
            }
        }
        if (!Collections.disjoint(paid, protection.keySet())) return null;

        storage.verification(paid.size(), wet.size(), protection.size());
        var trial = new Q4PlacementGate.Trial(head.level(), before::sample, after::sample, paid, wet, anchor, protection.keySet());
        var gate = nativePlacement ? input.gate().verifyNative(previous, proposed, trial, proposal.solveControl())
            : input.gate().verify(input.exactBase(), trial, proposal.solveControl());
        if (!gate.accepted()) return null;
        var protectedBlocks = new HashMap<Column, Q4PlacementGate.ProtectedColumn>();
        if (nativePlacement) {
            for (var point : protection.keySet()) {
                if (!proposed.sample(point.x(), point.z(), next)) return null;
                protectedBlocks.put(point, new Q4PlacementGate.ProtectedColumn(next.height, next.water, next.landform));
            }
        }
        paidBounds.add(anchor);
        paidBounds.add(outlet);
        paidBounds.add(inlet);
        var frame = frame(previous, proposed, paidBounds.expand(6), proposal.solveControl(), input.gate().retainFrame());
        if (frame == null) return null;
        wet.seal(storage);
        storage.reserve(protectedBytes(protectedBlocks.size()));
        var points = new ProtectedPoints(st.epochOriginX, st.epochOriginZ, st.lattice, protection, Map.copyOf(protectedBlocks));
        return new Q4PlacementGate.Admission(proposal.key().epoch(), head.lakeKey(), inlet,
            point(flow, load.wetReceiver()), anchor, outlet, st.lattice.spacing, patch.area(), paid.size(),
            originalWet, patch.cubicBlocks(), load.cubicBlocks() - patch.cubicBlocks(), head.level(), paid, frame,
            nativePlacement ? wet : Set.of(), points, dryConnection,
            head.retainedDepth());
    }

    private static boolean sameBasin(ErosionState st, Round6Contracts.Topology flow, long basin, int x, int z) {
        int col = (int) Math.floor((x - st.epochOriginX) / st.lattice.spacing + 0.5);
        int row = (int) Math.floor((z - st.epochOriginZ) / st.lattice.spacing + 0.5);
        if (col < 0 || row < 0 || col >= st.lattice.width || row >= st.lattice.height) return false;
        int node = row * st.lattice.width + col;
        return flow.owned(node) && flow.basinKey(node) == basin;
    }

    private static boolean samePlacement(BlockSample before, BlockSample after, Round6Contracts.Quantizer quantizer) {
        return before.owned == after.owned && before.landform == after.landform
            && quantizer.solidTopY(before.height) == quantizer.solidTopY(after.height)
            && placedWater(before, quantizer) == placedWater(after, quantizer)
            && (Double.isNaN(before.water) || before.lake == after.lake);
    }

    private static int placedWater(BlockSample sample, Round6Contracts.Quantizer quantizer) {
        if (Double.isNaN(sample.water)) return Round6Contracts.NO_Y;
        int top = sample.exactColumn == null ? quantizer.waterTopY(sample.water) : sample.exactColumn.waterTopY();
        return top > quantizer.solidTopY(sample.height) ? top : Round6Contracts.NO_Y;
    }

    private static boolean joinsTrialInlet(LocalMask witness, Column inlet, Set<Column> paid, WorkspaceGrant grant) {
        try {
            if (grant != null) grant.resize(witness.bytes());
            return joinsInlet(new LocalMask(witness), inlet, paid, grant);
        } finally {
            if (grant != null) grant.resize(0);
        }
    }

    private static boolean joinsInlet(LocalMask dry, Column inlet, Set<Column> paid, WorkspaceGrant grant) {
        if (!dry.take(inlet.x(), inlet.z())) return false;
        var queue = new FloodQueue(dry.size() + 1, bytes -> {
            if (grant != null) grant.resize(addExact(dry.bytes(), bytes));
        });
        queue.add(inlet.x(), inlet.z());
        int joined = 0;
        while (!queue.isEmpty()) {
            long point = queue.remove();
            int x = (int) (point >> 32), z = (int) point;
            if (paid instanceof LocalMask mask ? mask.contains(x, z) : paid.contains(new Column(x, z))) joined++;
            for (int side = 0; side < 4; side++) {
                int nx = x + Lattice.DX[2 * side], nz = z + Lattice.DZ[2 * side];
                if (dry.take(nx, nz)) queue.add(nx, nz);
            }
        }
        return joined == paid.size();
    }

    static void verifyFinal(HydrologyInput.Q4Placement input, java.util.List<Q4PlacementGate.Admission> admissions,
                            FluvialReader reader, SolveControl control) {
        var prices = pricing(input);
        int index = 0;
        try (var placed = open(input, reader, false, control, "FINAL")) {
            var sample = new BlockSample();
            var quantizer = input.gate().quantizer();
            for (var site : admissions) {
                if (prices != null) {
                    var inlet = site.inlet();
                    prices.event("Q4_SITE site=" + ++index + " epoch=" + site.epoch() + " lake=" + site.lakeKey()
                        + " x=" + inlet.x() + " z=" + inlet.z());
                }
                control.check();
                if (input.filteredBase() != null) {
                    input.gate().verifyFinalNative(placed, site, control);
                    WorkspaceGrant grant = input.gate() instanceof WorkspaceGrant observer ? observer : null;
                    try {
                        if (grant != null) grant.resize(addExact(localMaskBytes(site.latticeSpacing()),
                            verificationOrderBytes(site.drySupport())));
                        var dry = new LocalMask(site.inlet(), site.latticeSpacing());
                        int level = quantizer.waterTopY(site.lakeWater());
                        for (var point : Q4PlacementGate.verificationOrder(site.drySupport())) {
                            if (placed.sample(point.x(), point.z(), sample) && Double.isNaN(sample.water)
                                && quantizer.solidTopY(sample.height) > level) dry.put(point.x(), point.z());
                        }
                        if (!joinsInlet(dry, site.inlet(), site.paidBlocks(), grant)) {
                            throw new Q4PlacementGate.PackedRefusal("Packed Q4 land lost its dry inlet connection at " + site.inlet());
                        }
                    } finally {
                        if (grant != null) grant.resize(0);
                    }
                    continue;
                }
                int target = quantizer.waterTopY(site.lakeWater()) + 1;
                for (var point : Q4PlacementGate.verificationOrder(site.paidBlocks())) {
                    if (!placed.sample(point.x(), point.z(), sample) || !sample.owned || !Double.isNaN(sample.water)
                        || quantizer.solidTopY(sample.height) != target) {
                        throw new IllegalStateException("packed form changed admitted lake-head column at " + point);
                    }
                }
            }
        } catch (RuntimeException | Error failure) {
            if (prices != null) prices.event("Q4_FINAL_END site=" + index + " result="
                + (failure instanceof Q4PlacementGate.PackedRefusal ? "PACKED_REFUSAL" : "FAILED"), failure);
            throw failure;
        }
        if (prices != null) prices.event("Q4_FINAL_END site=" + index + " result=PASS");
    }

    private static Q4PlacementGate.FilteredBase open(HydrologyInput.Q4Placement input, FluvialReader reader,
                                                     boolean epochWindow, SolveControl control, String view) {
        var prices = pricing(input);
        if (prices != null) prices.event("Q4_OPEN view=" + view + (epochWindow ? " trial=" + prices.trial : ""));
        if (input.filteredBase() != null) return input.filteredBase().open(reader, epochWindow, control);
        return new Q4PlacementGate.FilteredBase() {
            @Override public double height(int x, int z) { return input.exactBase().source().height(x, z); }

            @Override public boolean sample(int x, int z, BlockSample out) {
                double raw = height(x, z);
                if (!Double.isFinite(raw)) return false;
                reader.sample(x, z, raw, out);
                return true;
            }

            @Override public void close() {}
        };
    }

    private record TrialReader(FluvialReader reader, long bytes) {}

    /** Scope-dependent Java array capacity, including temporary rock and supportOr rows.
     * Other reader fields are independent of the grid: the trial has no streams. */
    static long readerPeak(int width, int height, int lakes, boolean nativePlacement) {
        int n = Math.multiplyExact(width, height);
        int tiles = Math.multiplyExact(Math.ceilDiv(width, StoredForm.TILE), Math.ceilDiv(height, StoredForm.TILE));
        long planes = 2 * a(4L * n) + a(2L * n) + (nativePlacement ? 3 : 2) * a(n);
        long e = (long) StoredForm.EDGE * StoredForm.EDGE;
        long pages = a(8L * tiles) + tiles * (128 + 3 * a(2 * e) + (nativePlacement ? 3 : 1) * a(e));
        return planes + 2 * a(4L * lakes) + pages + 2 * a(e) + EMPTY_READER;
    }

    // No channel vertices or streams. Charge the fixed wrapper, header, read settings,
    // vector and source objects separately from the reader's own arrays and records.
    private static final long READER_OBJECTS = 32 + 112 + 272 + 224 + 64 + 32;
    private static final long EMPTY_READER = READER_OBJECTS + 192 + 112 + 96
        + 21 * a(0) + 3 * a(4) + a(8) + 2 * a(8);
    private static long a(long payload) { return AdaptiveLeaves.arrayBytes(payload); }

    private static TrialReader reader(ErosionState st, Bounds grid, Map<Integer, Float> patch, SolveControl control,
                                      WorkspaceGrant grant, long held) {
        int w = grid.maxX - grid.minX + 1;
        int h = grid.maxZ - grid.minZ + 1;
        int n = Math.multiplyExact(w, h);
        if (grant != null) grant.readers(held + readerPeak(w, h, st.lakeCount, st.q4Placement.filteredBase() != null));
        var height = new float[n];
        var dz = new float[n];
        var flags = new byte[n];
        var lake = new short[n];
        var flags2 = st.q4Placement.filteredBase() == null ? null : new byte[n];
        var writes = st.epochWriteMask;
        IntPredicate ocean = node -> st.terminal(node) == Round6Contracts.Terminal.SEA;
        for (int z = 0, at = 0; z < h; z++) {
            control.check();
            for (int x = 0; x < w; x++, at++) {
                int node = (grid.minZ + z) * st.lattice.width + grid.minX + x;
                Float newGround = patch.get(node);
                byte current = st.flags[node];
                float ground = st.groundAt(node);
                if (!st.active(node) && st.seaFill != null) ground += st.seaFill.get(node);
                if (newGround != null) {
                    current = (byte) ((current & ~(NodeFlags.LAKE | NodeFlags.FILLED)) | NodeFlags.FLOODPLAIN);
                    ground = newGround;
                }
                height[at] = ground;
                dz[at] = ground - st.z0[node];
                if (st.epochOwned[node] != 0 && !st.wall(node)) flags[at] |= StoredForm.OWNED;
                if (st.wall(node)) flags[at] |= StoredForm.OUTSIDE;
                if (ocean.test(node)) flags[at] |= StoredForm.OCEAN;
                if ((current & NodeFlags.FILLED) != 0) flags[at] |= StoredForm.FILLED;
                if (StoredForm.keepsFloor(current, st.lattice, ocean, node)) flags[at] |= StoredForm.FLOODPLAIN;
                if ((current & NodeFlags.LAKE) != 0) {
                    flags[at] |= StoredForm.LAKE;
                    lake[at] = (short) (st.lakeId.get(node) + 1);
                }
                if (flags2 != null) {
                    float laid = !st.active(node) ? (st.seaFill == null ? 0f : st.seaFill.get(node))
                        : newGround != null ? ground - st.bedAt(node)
                        : (current & NodeFlags.LAKE) != 0 ? st.lakeBedFill.get(node) : st.deposited.get(node);
                    if (laid > 0f) flags2[at] |= StoredForm.RAISED;
                    if (laid >= 1f && st.active(node) && (current & NodeFlags.LAKE) == 0) flags2[at] |= StoredForm.DEPOSIT;
                    if (st.corridor != null && st.corridor[node] != 0) flags2[at] |= StoredForm.CORRIDOR;
                    if (writes != null && st.active(node)
                        && (writes.inValley(node) || writes.containsProposed(node) || newGround != null)) {
                        flags2[at] |= StoredForm.WRITE_SUPPORT;
                    }
                }
            }
        }
        double sx = st.epochOriginX + grid.minX * st.lattice.spacing;
        double sz = st.epochOriginZ + grid.minZ * st.lattice.spacing;
        var read = st.epochRead.copy();
        if (flags2 != null) read.confinedTerrainWrites = writes != null;
        var header = new StoredForm.Header(sx, sz, st.lattice.spacing, w, h, st.seaLevel, read);
        var vectors = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], Arrays.copyOf(st.lakeLevel, st.lakeCount),
            new int[st.lakeCount], sx, sz, 1, 1, new int[2], new int[0]);
        var tiles = StoredForm.buildTiles(header, dz, height, flags, lake, new byte[n], null, flags2);
        var stored = new StoredForm(header, tiles, vectors);
        // Both trial rasters are already materialized. Passing just the tile
        // source would allocate a deferred shoreline cache for each trial.
        var reader = new FluvialReader(stored);
        if (grant == null) return new TrialReader(reader, 0);
        long bytes = 2 * a(4L * st.lakeCount) + a(8L * tiles.length) + reader.bytes()
            + a(4) + 9 * a(0) + a(8) + READER_OBJECTS;
        long e = (long) StoredForm.EDGE * StoredForm.EDGE;
        for (var tile : tiles) if (tile != null) {
            bytes += 128 + a(2 * e) + a(e);
            if (tile.zFinal != null) bytes += a(2 * e);
            if (tile.lake != null) bytes += a(2 * e);
            if (tile.flags2 != null) bytes += 2 * a(e);
        }
        grant.readers(held + bytes);
        return new TrialReader(reader, bytes);
    }

    static Q4PlacementGate.Frame frame(Q4PlacementGate.FilteredBase before, Q4PlacementGate.FilteredBase after,
                                                Bounds box, SolveControl control, boolean retain) {
        int w = box.maxX - box.minX + 1;
        int h = box.maxZ - box.minZ + 1;
        int n = Math.multiplyExact(w, h);
        if (n < 0) throw new NegativeArraySizeException(Integer.toString(n));
        float[] raw = retain ? new float[n] : null;
        float[] beforeGround = retain ? new float[n] : null, beforeWater = retain ? new float[n] : null;
        float[] afterGround = retain ? new float[n] : null, afterWater = retain ? new float[n] : null;
        var sample = new BlockSample();
        for (int z = 0, i = 0; z < h; z++) {
            control.check();
            for (int x = 0; x < w; x++, i++) {
                int xx = box.minX + x, zz = box.minZ + z;
                float height = (float) before.height(xx, zz);
                if (!Float.isFinite(height) || !before.sample(xx, zz, sample)) return null;
                if (retain) {
                    raw[i] = height;
                    beforeGround[i] = (float) sample.height;
                    beforeWater[i] = (float) sample.water;
                }
                if (!after.sample(xx, zz, sample)) return null;
                if (retain) {
                    afterGround[i] = (float) sample.height;
                    afterWater[i] = (float) sample.water;
                }
            }
        }
        return new Q4PlacementGate.Frame(box.minX, box.minZ, w, h, raw, beforeGround, beforeWater, afterGround, afterWater);
    }

    private static Column grid(ErosionState st, int node) {
        return new Column(node % st.lattice.width, node / st.lattice.width);
    }

    private static Column point(Round6Contracts.Topology flow, int node) {
        return new Column((int) Math.round(flow.x(node)), (int) Math.round(flow.z(node)));
    }

    private static Bounds blockBounds(ErosionState st, Bounds grid) {
        var b = new Bounds();
        b.add(new Column((int) Math.floor(st.epochOriginX + grid.minX * st.lattice.spacing),
            (int) Math.floor(st.epochOriginZ + grid.minZ * st.lattice.spacing)));
        b.add(new Column((int) Math.ceil(st.epochOriginX + grid.maxX * st.lattice.spacing),
            (int) Math.ceil(st.epochOriginZ + grid.maxZ * st.lattice.spacing)));
        return b;
    }

    interface Page { long bytes(); }

    /** Local coordinates are measured in long so opposite int edges never become adjacent. */
    static final class LocalMask extends AbstractSet<Column> implements Page {
        private final int x, z, radius, side;
        private final long[] words;
        private int count;

        LocalMask(Column inlet, double spacing) {
            x = inlet.x();
            z = inlet.z();
            radius = Math.toIntExact((long) Math.floor(2 * spacing));
            side = Math.toIntExact(2L * radius + 1);
            words = new long[Math.toIntExact(Math.ceilDiv((long) side * side, 64L))];
        }

        private LocalMask(LocalMask source) {
            x = source.x;
            z = source.z;
            radius = source.radius;
            side = source.side;
            count = source.count;
            words = source.words.clone();
        }

        private boolean take(int px, int pz) {
            long i = index(px, pz);
            if (i < 0 || (words[(int) (i >>> 6)] & (1L << i)) == 0) return false;
            words[(int) (i >>> 6)] &= ~(1L << i);
            count--;
            return true;
        }

        private long index(int px, int pz) {
            long dx = (long) px - x + radius, dz = (long) pz - z + radius;
            return dx < 0 || dz < 0 || dx >= side || dz >= side ? -1 : dz * side + dx;
        }

        private void put(int x, int z) {
            long i = index(x, z);
            int word = (int) (i >>> 6);
            long bit = 1L << i;
            if ((words[word] & bit) == 0) {
                words[word] |= bit;
                count++;
            }
        }

        boolean contains(int x, int z) {
            long i = index(x, z);
            return i >= 0 && (words[(int) (i >>> 6)] & (1L << i)) != 0;
        }

        @Override public boolean contains(Object key) {
            return key instanceof Column c && contains(c.x(), c.z());
        }

        @Override public int size() { return count; }
        @Override public long bytes() { return 48 + AdaptiveLeaves.arrayBytes(8L * words.length); }

        @Override public Iterator<Column> iterator() {
            return new Iterator<>() {
                int word;
                long pending = words[0];
                public boolean hasNext() {
                    while (pending == 0 && word + 1 < words.length) pending = words[++word];
                    return pending != 0;
                }
                public Column next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    long i = 64L * word + Long.numberOfTrailingZeros(pending);
                    pending &= pending - 1;
                    return new Column(x + (int) (i % side) - radius, z + (int) (i / side) - radius);
                }
            };
        }
    }

    /** The scan visits each wet column once in z/x order. Bounds are inclusive. */
    static final class WetRuns extends AbstractSet<Column> implements Page {
        private int[] runs = new int[12];
        private int used, count;

        private void put(int x, int z, TrialStorage storage) {
            if (used > 0 && runs[used - 3] == z && runs[used - 1] + 1L == x) {
                runs[used - 1] = x;
            } else {
                if (used == runs.length) replace(storage, Math.multiplyExact(used, 2));
                runs[used++] = z;
                runs[used++] = x;
                runs[used++] = x;
            }
            count++;
        }

        private void replace(TrialStorage storage, int length) {
            long next = array(4, length);
            storage.reserve(next);
            runs = Arrays.copyOf(runs, length);
            storage.wet = next;
            storage.reserve(0);
        }

        private void seal(TrialStorage storage) { if (used != runs.length) replace(storage, used); }
        @Override public int size() { return count; }
        @Override public long bytes() { return 32 + AdaptiveLeaves.arrayBytes(4L * runs.length); }

        @Override public boolean contains(Object key) {
            if (!(key instanceof Column point)) return false;
            int lo = 0, hi = used / 3;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1, at = mid * 3;
                if (runs[at] < point.z() || runs[at] == point.z() && runs[at + 2] < point.x()) lo = mid + 1;
                else hi = mid;
            }
            int at = 3 * lo;
            return at < used && runs[at] == point.z() && runs[at + 1] <= point.x();
        }

        @Override public Iterator<Column> iterator() {
            return new Iterator<>() {
                int at, x = used == 0 ? 0 : runs[1];
                public boolean hasNext() { return at < used; }
                public Column next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    var point = new Column(x, runs[at]);
                    if (x == runs[at + 2]) {
                        at += 3;
                        if (at < used) x = runs[at + 1];
                    } else x++;
                    return point;
                }
            };
        }
    }

    /** Preserve the original immutable map's verification order. Recreate the two rounded
     * coordinates exactly as EpochDrainage.x/z, without keeping its state or flow. */
    static final class ProtectedPoints extends AbstractMap<Column, Q4PlacementGate.ProtectedColumn> implements Page {
        private final double originX, originZ, spacing;
        private final int width;
        private final int[] nodes;
        private final double[] ground, water;
        private final byte[] landform;

        ProtectedPoints(double originX, double originZ, Lattice lattice, Map<Column, Integer> nodeByPoint,
                        Map<Column, Q4PlacementGate.ProtectedColumn> values) {
            this.originX = originX;
            this.originZ = originZ;
            this.spacing = lattice.spacing;
            this.width = lattice.width;
            int size = values.size();
            nodes = new int[size];
            ground = new double[size];
            water = new double[size];
            landform = new byte[size];
            int i = 0;
            for (var entry : values.entrySet()) {
                nodes[i] = nodeByPoint.get(entry.getKey());
                var value = entry.getValue();
                ground[i] = value.ground();
                water[i] = value.water();
                landform[i++] = value.landform();
            }
        }

        @Override public int size() { return nodes.length; }
        @Override public long bytes() {
            return 96 + AdaptiveLeaves.arrayBytes(4L * nodes.length) + 2 * AdaptiveLeaves.arrayBytes(8L * nodes.length)
                + AdaptiveLeaves.arrayBytes(nodes.length);
        }

        Column point(int at) {
            return new Column((int) Math.round(originX + nodes[at] % width * spacing),
                (int) Math.round(originZ + nodes[at] / width * spacing));
        }

        @Override public Set<Entry<Column, Q4PlacementGate.ProtectedColumn>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return nodes.length; }
                @Override public Iterator<Entry<Column, Q4PlacementGate.ProtectedColumn>> iterator() {
                    return new Iterator<>() {
                        int at;
                        public boolean hasNext() { return at < nodes.length; }
                        public Entry<Column, Q4PlacementGate.ProtectedColumn> next() {
                            if (!hasNext()) throw new NoSuchElementException();
                            int i = at++;
                            return Map.entry(point(i), new Q4PlacementGate.ProtectedColumn(ground[i], water[i], landform[i]));
                        }
                    };
                }
            };
        }
    }

    static final class Bounds {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        void add(Column col) {
            minX = Math.min(minX, col.x());
            maxX = Math.max(maxX, col.x());
            minZ = Math.min(minZ, col.z());
            maxZ = Math.max(maxZ, col.z());
        }

        void include(Bounds bounds) {
            add(new Column(bounds.minX, bounds.minZ));
            add(new Column(bounds.maxX, bounds.maxZ));
        }

        boolean contains(Column col) {
            return col.x() >= minX && col.x() <= maxX && col.z() >= minZ && col.z() <= maxZ;
        }

        Bounds expand(int amount) {
            var b = new Bounds();
            b.add(new Column(minX - amount, minZ - amount));
            b.add(new Column(maxX + amount, maxZ + amount));
            return b;
        }

        Bounds clamp(int x, int z) {
            minX = Math.max(0, minX);
            minZ = Math.max(0, minZ);
            maxX = Math.min(maxX, x);
            maxZ = Math.min(maxZ, z);
            return this;
        }
    }
}
