package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Span;

import static java.lang.Math.addExact;
import static java.lang.Math.multiplyExact;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** The capture and bend budget is shared by the stages of a single material transaction. */
public final class EpochEventHistory implements Round6Contracts.History {
    static final int MAX_CAPTURES = 5;
    static final int CUTOFF_ATTEMPTS = 64;
    private static final int MAX_PATH_STATIONS = 1 << 28;
    private static final int MAX_CUT = 254;

    private final int captureCap;
    private final List<EventReceipt> events = new ArrayList<>();
    private final Map<Long, Span> geometry = new HashMap<>();
    private final Map<Long, CaptureTraceCompiler.Site> captureSites = new HashMap<>();
    private final ArrayList<EventReceipt> pending = new ArrayList<>();
    private final Map<Long, Span> pendingGeometry = new HashMap<>();
    private EpochKey key;
    private CaptureTraceCompiler.Site pendingCaptureSite;
    private EventLimits limits;
    private long nextSpan;
    private int committedCaptures;
    private int captures, cutoffs;
    private int captureAttempts, cutoffAttempts;

    EpochEventHistory(int captureCap) {
        this.captureCap = Math.min(captureCap, MAX_CAPTURES);
        limits = EventLimits.fromEligibleLength(0.0, this.captureCap);
    }

    private static int captureLimit(int epochs, int budget) {
        if (epochs < 1 || epochs > 60 || budget < 0) throw new IllegalArgumentException("invalid event schedule");
        return Math.min(Math.min(epochs, MAX_CAPTURES), budget);
    }

    /**
     * Native erosion only. CaptureEpoch returns at its first success. EpochPlanformMotion makes
     * at most 64 attempts per epoch. Each stage creates two keys, including a proposal
     * which will roll back. Publication retains both directories until rollback clears
     * the pending one. The shared domain belongs to the solve. Charge spans separately.
     */
    public static long aprioriEventDirectoryBytes(int epochs, int captureBudget, boolean receiptsCharged) {
        int captures = captureLimit(epochs, captureBudget);
        return actualEventDirectoryBytes(addExact(multiplyExact(CUTOFF_ATTEMPTS, epochs), captures),
            captures, addExact(CUTOFF_ATTEMPTS, Math.min(1, captures)), receiptsCharged);
    }

    /**
     * Use high-water counts including staged rows, even after clear(). Set receiptsCharged
     * only if the same receipts and epoch keys have transferred to the frozen history.
     * The fixed allowance covers this owner, three limits, the active key, the publication
     * iterator and temporary boxed keys. A capture owns a Site and at most three Ranges.
     */
    public static long actualEventDirectoryBytes(int events, int captures, int peakPending, boolean receiptsCharged) {
        if (captures < 0 || captures > MAX_CAPTURES || events < captures || events - captures > 60 * CUTOFF_ATTEMPTS
            || peakPending < 0 || peakPending > events || (events > 0 && peakPending == 0)
            || peakPending > CUTOFF_ATTEMPTS + Math.min(1, captures)) {
            throw new IllegalArgumentException("invalid event counts");
        }
        long bytes = addExact(384L, addExact(listBytes(events), listBytes(peakPending)));
        bytes = addExact(bytes, mapBytes(multiplyExact(2, events)));
        bytes = addExact(bytes, mapBytes(multiplyExact(2, peakPending)));
        bytes = addExact(bytes, addExact(mapBytes(captures), multiplyExact(48L + 3 * 32, captures)));
        return receiptsCharged ? bytes : addExact(bytes, multiplyExact(96L + 32, events));
    }

    // JDK 21 default ArrayList growth. Its previous array can overlap the new one.
    private static long listBytes(int rows) {
        if (rows == 0) return 32;
        long slots = 10, previous = 0;
        while (slots < rows) {
            previous = slots;
            slots = addExact(slots, slots / 2);
        }
        return addExact(32L, addExact(arrayBytes(multiplyExact(8L, slots)),
            previous == 0 ? 0 : arrayBytes(multiplyExact(8L, previous))));
    }

    // JDK 21 default HashMap: collisions can force early growth up to 64 slots.
    // Include old and new tables, boxed Long keys and both generations of tree nodes.
    private static long mapBytes(int rows) {
        if (rows == 0) return 80;
        long slots = 64;
        while (multiplyExact(3L, slots) < multiplyExact(4L, rows)) slots = multiplyExact(2L, slots);
        long tables = addExact(arrayBytes(multiplyExact(8L, slots)), arrayBytes(multiplyExact(4L, slots)));
        return addExact(80L, addExact(tables, multiplyExact(32L + 2 * 128, rows)));
    }

    /**
     * Extra live geometry referenced by the two maps, before the separate frozen copy.
     * Use an upper bound on active coarse LAND at graph admission (all lattice nodes
     * also suffice). CaptureEvidence follows distinct dry nodes plus one SEA terminal.
     * The cut length only bounds the pinned station, not either full drainage path.
     * A cutoff splits a reach of h stations into f+c=h+2 with f>=3 and c<=h-1.
     * For odd h, maxima of the four and nine rounded arrays together occur at f=3.
     */
    public static long aprioriEventGeometryBytes(AdaptiveDrainage.Profile profile, int landNodes,
                                                  int epochs, int captureBudget) {
        int captures = captureLimit(epochs, captureBudget);
        int h = captureStations(landNodes);
        long cutoffs = multiplyExact((long) CUTOFF_ATTEMPTS, epochs);
        long bends = multiplyExact(cutoffs, addExact(pathBytes(3), reachBytes(profile.coarse() / 2)));
        return addExact(bends, multiplyExact(multiplyExact(2L, captures), pathBytes(h)));
    }

    /** Completed native transactions only. The original spans coexist with their archived
     * copies until the final capture trace pass. A live axis shared with planform is one allocation. */
    public static long actualEventGeometryBytes(EpochHistoryFacts history) {
        long bytes = 0;
        for (var event : history.events()) {
            int current = event.current().size();
            bytes = addExact(bytes, pathBytes(event.former().size()));
            bytes = addExact(bytes, event.receipt().kind() == EventKind.CAPTURE
                ? pathBytes(current) : reachBytes(current));
        }
        return bytes;
    }

    private static int captureStations(int landNodes) {
        if (landNodes < 1) throw new IllegalArgumentException("invalid coarse land count");
        // CaptureEvidence.path doubles from 64 stations. The next growth beyond
        // 2^28 stations (2^30 doubles) overflows its checked int multiplication.
        return Math.toIntExact(Math.min(MAX_PATH_STATIONS, addExact(1L, landNodes)));
    }

    // CaptureTraceCompiler.compactIndexed and EpochReach.formerBend retain four double[].
    private static long pathBytes(int stations) {
        return addExact(48L, multiplyExact(4L, arrayBytes(multiplyExact(8L, stations))));
    }

    // RelictTerraceAssembly requires the actual shortened EpochReach, including its anchors.
    private static long reachBytes(int stations) {
        return addExact(112L, multiplyExact(9L, arrayBytes(multiplyExact(8L, stations))));
    }

    /**
     * Temporary native capture proposal before a graph call. The initial lake
     * classification, relevel splits and new classification per epoch can each
     * create at most n IDs. Each extra final settlement can classify once more.
     * Use the configured number of extra rounds even if a sample ended early.
     * The topology rebuild, corridor mask, original and archived paths, archive
     * scratch and current ledger have independent owners.
     */
    public static long aprioriCaptureProposalBytes(int nodes, int landNodes, int epochs, int settleRounds) {
        if (epochs < 1 || epochs > 60 || settleRounds < 0) throw new IllegalArgumentException("invalid lake schedule");
        long generations = addExact(1L + 2L * epochs, settleRounds);
        long lakes = Math.min(Integer.MAX_VALUE, multiplyExact(generations, nodes));
        return actualCaptureProposalBytes(nodes, landNodes, Math.toIntExact(lakes));
    }

    /** Baseline registers each terminal with positive contributing area once.
     * Before enumeration, active land is a valid terminal bound. The donor
     * BitSet can double past its last set bit, retaining its previous array. */
    public static long actualCaptureProposalBytes(int nodes, int terminals, int lakeCount) {
        if (nodes < 1 || terminals < 0 || terminals > nodes || lakeCount < 0) {
            throw new IllegalArgumentException("invalid capture proposal counts");
        }
        long baseline = addExact(arrayBytes(4L * nodes), arrayBytes(4L * lakeCount));
        long outlets = addExact(listBytes(terminals), addExact(64L * terminals, 2 * arrayBytes(8L * terminals)));
        long words = Math.ceilDiv(nodes, 64L);
        long donors = addExact(arrayBytes(16 * words), arrayBytes(8 * words));
        // Eight ranked grades plus one candidate, each with a path and target.
        // One untrimmed path, the sorted copy, four saved fields and the mutable
        // debit list overlap. The immutable debit rows belong to CaptureLedger.
        long grade = 192 + 2 * arrayBytes(4L * MAX_CUT);
        long scratch = arrayBytes(4L * (MAX_CUT + 1)) + arrayBytes(4L * MAX_CUT) + arrayBytes(16L * MAX_CUT);
        long candidates = 9 * grade + scratch + listBytes(MAX_CUT) + arrayBytes(8L * MAX_CUT);
        // Baseline and Before, two endpoints, eight-entry heap and sorted stream, iterators.
        return addExact(8192 + candidates, addExact(donors, addExact(baseline, outlets)));
    }

    /** Native RiverCapture.Report plus one pending EpochResult through publication.
     * The corridor belongs to the event. Its debit list does not transfer to Report. */
    public static long aprioriCaptureLedgerBytes(int epochs, int captureBudget) {
        int captures = captureLimit(epochs, captureBudget);
        int cut = captures == 0 ? 0 : MAX_CUT;
        return actualCaptureLedgerBytes(epochs, captures, cut, cut);
    }

    /**
     * At both graph calls the current step is still private, even if every candidate failed.
     * Pass null only if capture was skipped or the result has been published and released.
     * Until the outcome is known retain the scheduled upper bound. The report has at most
     * five native events, so scanning the corridors needs no separate counter or iterator.
     */
    static long actualCaptureLedgerBytes(RiverCapture.Report report, RiverCapture.EpochResult pending) {
        int steps = report.steps.size();
        int captures = report.events.size();
        int largestCut = 0;
        for (int i = 0; i < captures; i++) {
            largestCut = Math.max(largestCut, report.events.get(i).corridor.length);
        }
        int debits = 0;
        if (pending != null) {
            steps++;
            if (pending.event() != null) {
                captures++;
                largestCut = Math.max(largestCut, pending.event().corridor.length);
                debits = pending.receipt().debits().size();
            }
        }
        return actualCaptureLedgerBytes(steps, captures, largestCut, debits);
    }

    /** Include the current step and event, if any. For publication-only use zero
     * pending debits. Paths and the history's EventReceipt are charged separately. */
    public static long actualCaptureLedgerBytes(int steps, int captures, int largestCut, int pendingDebits) {
        if (steps < 0 || steps > 60 || captures < 0 || captures > Math.min(steps, MAX_CAPTURES)
            || largestCut < 0 || largestCut > MAX_CUT || pendingDebits < 0 || pendingDebits > largestCut
            || (captures == 0) != (largestCut == 0)) {
            throw new IllegalArgumentException("invalid capture ledger counts");
        }
        long directories = addExact(listBytes(steps), listBytes(captures));
        long reports = 192L * steps + captures * (320 + arrayBytes(4L * largestCut));
        long receipt = 512 + arrayBytes(8L * pendingDebits) + 64L * pendingDebits;
        return addExact(directories, addExact(reports, receipt));
    }

    /**
     * Separate solver-owned source paths. The accepted EpochResult keeps its Receipt
     * through publication, even after compact paths transfer to the event directory.
     * Baseline, donors, trial debits and the cut corridor are separate solver allocations.
     */
    public static long aprioriCapturePathBytes(int landNodes, boolean building) {
        int h = captureStations(landNodes);
        return actualCapturePathBytes(h, h, building);
    }

    /** Pre-compaction lengths. The previous buffer during doubling is shorter than the
     * final path. At the trim, its full capacity overlaps the exact-length copy. */
    public static long actualCapturePathBytes(int former, int current, boolean building) {
        int longest = Math.max(former, current);
        if (Math.min(former, current) < 2 || longest > MAX_PATH_STATIONS) {
            throw new IllegalArgumentException("invalid capture path lengths");
        }
        long old = addExact(48L, arrayBytes(multiplyExact(32L, former)));
        long live = addExact(48L, arrayBytes(multiplyExact(32L, current)));
        if (!building) return addExact(old, live);
        return addExact(old, Math.max(pathBufferBytes(former), addExact(live, pathBufferBytes(current))));
    }

    private static long pathBufferBytes(int stations) {
        long slots = 64;
        while (slots < stations) slots = multiplyExact(2L, slots);
        return arrayBytes(multiplyExact(32L, slots));
    }

    /** One in-progress capture archive. CaptureEvidence source paths and compacted outputs
     * have their own lifetimes. CaptureEpoch limits the checked grade to 254 stations. */
    public static long aprioriCaptureArchiveScratchBytes(int landNodes) {
        int h = captureStations(landNodes);
        return h < 3 ? 0 : actualCaptureArchiveScratchBytes(h, h, Math.min(MAX_CUT, h - 2));
    }

    /** Pre-compaction lengths, before either Compact index is released. Site and its
     * ranges belong to the event directory. Include both BitSets, Compacts and Archived. */
    public static long actualCaptureArchiveScratchBytes(int former, int current, int lastCut) {
        if (former < 2 || lastCut < 1 || lastCut > MAX_CUT || addExact(1L, lastCut) >= current) {
            throw new IllegalArgumentException("invalid capture archive counts");
        }
        long indexes = addExact(arrayBytes(multiplyExact(4L, former)), arrayBytes(multiplyExact(4L, current)));
        return addExact(256L, addExact(indexes, addExact(pinBytes(Math.max(1, former - 2)), pinBytes(lastCut))));
    }

    private static long pinBytes(int last) {
        // BitSet starts at one word. Only the last station can force growth.
        long words = addExact(1L, last / Long.SIZE);
        return words == 1 ? arrayBytes(8L) : addExact(arrayBytes(8L), arrayBytes(multiplyExact(8L, words)));
    }

    void begin(EpochKey epoch) {
        if (key != null) throw new IllegalStateException("unclosed event history transaction");
        key = epoch;
        captures = cutoffs = 0;
    }

    void eligibleLength(double length) {
        var next = EventLimits.fromEligibleLength(length, captureCap);
        limits = new EventLimits(Math.max(next.shared(), committedCount()), captureCap);
    }

    @Override public EventLimits limits() { return limits; }
    @Override public int committedCount() { return events.size() + pending.size(); }
    @Override public int committedCaptures() { return committedCaptures + (hasPendingCapture() ? 1 : 0); }
    @Override public int attempts(EventKind kind) { return kind == EventKind.CAPTURE ? captureAttempts : cutoffAttempts; }
    @Override public EventReceipt event(int ordinal) {
        return ordinal < events.size() ? events.get(ordinal) : pending.get(ordinal - events.size());
    }
    @Override public Span geometry(long spanKey) {
        Span staged = pendingGeometry.get(spanKey);
        return staged == null ? geometry.get(spanKey) : staged;
    }

    @Override public boolean recordAttempt(EventKind kind) {
        if (!room(kind)) return false;
        if (kind == EventKind.CAPTURE) {
            if (captures == 8) return false;
            captures++;
            captureAttempts++;
        } else {
            if (cutoffs == CUTOFF_ATTEMPTS) return false;
            cutoffs++;
            cutoffAttempts++;
        }
        return true;
    }

    boolean room(EventKind kind) {
        return key != null && committedCount() < limits.shared()
            && (kind != EventKind.CAPTURE || committedCaptures < limits.captureSubCap() && !hasPendingCapture());
    }

    private boolean hasPendingCapture() {
        // commit accepts a capture only as the first event of the epoch.
        return !pending.isEmpty() && pending.getFirst().kind() == EventKind.CAPTURE;
    }

    long nextEventId() { return committedCount(); }

    boolean stageCutoff(EpochKey at, long reach, long basin, Span former, Span current) {
        if (!room(EventKind.CUTOFF) || !key.equals(at)) return false;
        return stage(EventKind.CUTOFF, reach, basin, basin, basin, basin, former, current);
    }

    boolean stageCapture(CaptureTerrainTrial.Receipt trial) {
        if (!room(EventKind.CAPTURE)) return false;
        var routed = trial.drainage();
        var archive = CaptureTraceCompiler.archive(routed.former(), routed.current(), trial.corridorStations());
        if (!stage(EventKind.CAPTURE, trial.victim(), routed.oldOutlet(), routed.newOutlet(),
            routed.oldOutlet(), routed.newOutlet(), archive.former(), archive.current())) return false;
        pendingCaptureSite = archive.site();
        return true;
    }

    private boolean stage(EventKind kind, long reach, long oldBasin, long newBasin, long oldOutlet, long newOutlet,
                          Span former, Span current) {
        long first = putGeometry(former), second = putGeometry(current);
        if (commit(new EventReceipt(key, nextEventId(), kind, reach, oldBasin, newBasin, oldOutlet, newOutlet, first, second))) {
            return true;
        }
        pendingGeometry.remove(first);
        pendingGeometry.remove(second);
        return false;
    }

    long putGeometry(Span span) {
        if (key == null || span == null || span.size() < 2) throw new IllegalArgumentException("invalid proposed history span");
        long id = nextSpan++;
        pendingGeometry.put(id, span);
        return id;
    }

    @Override public boolean commit(EventReceipt event) {
        if (!room(event.kind()) || !key.equals(event.key()) || event.id() != nextEventId()
            || geometry(event.formerSpan()) == null || geometry(event.currentSpan()) == null) return false;
        if (event.kind() == EventKind.CAPTURE && !pending.isEmpty()) return false;
        pending.add(event);
        return true;
    }

    void publish() {
        for (var event : pending) {
            if (event.kind() == EventKind.CAPTURE) {
                committedCaptures++;
                if (pendingCaptureSite != null) captureSites.put(event.id(), pendingCaptureSite);
            }
            keep(event.formerSpan());
            keep(event.currentSpan());
            events.add(event);
        }
        rollback();
    }

    private void keep(long key) {
        var staged = pendingGeometry.get(key);
        if (staged != null) geometry.put(key, staged);
    }

    void rollback() {
        pending.clear();
        pendingGeometry.clear();
        pendingCaptureSite = null;
        key = null;
    }

    int publishedCount() { return events.size(); }

    CaptureTraceCompiler.Site captureSite(long event) { return captureSites.get(event); }

    EpochHistoryFacts stored() {
        return events.isEmpty() ? EpochHistoryFacts.EMPTY : new EpochHistoryFacts(events.stream()
            .map(event -> new EpochHistoryFacts.Event(event, geometry(event.formerSpan()), geometry(event.currentSpan()))).toList());
    }
}
