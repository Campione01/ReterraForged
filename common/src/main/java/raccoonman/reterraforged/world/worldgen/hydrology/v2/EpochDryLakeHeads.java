package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static java.lang.Math.addExact;
import static java.lang.Math.multiplyExact;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntConsumer;

/** Holds real upstream material and commits only lake-head trials certified at block placement. */
public final class EpochDryLakeHeads implements SedimentTransport.LakeHeadBudget {
    private static final int SHIFT = 8, PAGE = 1 << SHIFT, MASK = PAGE - 1;
    private static final int LAKES_PER_TASK = 16, NODES_PER_TASK = 128 * Long.SIZE;
    private final ErosionState state;
    private final EpochDrainage flow;
    private final EpochTransaction proposal;
    private final ErosionParameters parameters;
    private final EpochSlopeRelaxation valley;
    private final AtomicReferenceArray<Held> held;
    private final History history;
    private int firstPage = Integer.MAX_VALUE, endPage;
    private Lakes lakes;
    private Q4PlacementGate.Admission evidence;
    private final Pending pending = new Pending();
    private long committedBytes;
    private int committedRows, peakPending;
    private boolean staged;
    int checked;
    int rejected;

    EpochDryLakeHeads(ErosionState state, EpochDrainage flow, EpochTransaction proposal, ErosionParameters parameters,
                      EpochSlopeRelaxation valley) {
        this.state = state;
        this.flow = flow;
        this.proposal = proposal;
        this.parameters = parameters;
        this.valley = valley;
        this.held = new AtomicReferenceArray<>(Math.ceilDiv(state.lattice.size, PAGE));
        this.history = new History(state.lattice.size);
    }

    void begin() {
        abort();
        checked = rejected = 0;
    }

    /** Does not touch the receipt list owned by committed epochs. Also drops any evidence
     * between a successful placement check and the private material transfer. */
    void abort() {
        history.rollback();
        pending.clear();
        clearEpoch();
        if (staged) {
            staged = false;
            receipts(committedRows, peakPending, committedBytes);
        }
    }

    private void retain(long bytes) {
        int candidate = Math.incrementExact(pending.size);
        int peak = Math.max(peakPending, candidate);
        receipts(addExact(committedRows, candidate), peak, addExact(committedBytes, addExact(pending.held, bytes)));
        peakPending = peak;
        staged = true;
    }

    private void receipts(int count, int peak, long bytes) {
        if (state.q4Placement.gate() instanceof Q4LakePlacement.WorkspaceGrant grant) {
            grant.receipts(Q4LakePlacement.actualEpochReceiptsBytes(count, peak, bytes));
        }
    }

    private void clearEpoch() {
        evidence = null;
        lakes = null;
        clearHolds();
    }

    private void clearHolds() {
        for (int p = firstPage; p < endPage; p++) {
            if (held.get(p) != null) held.set(p, null);
        }
        firstPage = Integer.MAX_VALUE;
        endPage = 0;
    }

    long pendingBytes() { return pending.bytes(); }

    @Override public double hold(int inlet, int receiver, int lake, double available) {
        // Native placement is measured at the final datum. Leave early loads to ordinary lake settlement.
        if (state.q4Placement.filteredBase() != null && state.adaptiveDatumScale != 1.0) return 0.0;
        if (!valley.inValley(inlet) || !valley.inValley(receiver)) return 0.0;
        int p = inlet >>> SHIFT;
        var page = held.get(p);
        if (page == null) page = open(p);
        page.put(inlet, receiver, lake, available);
        return available;
    }

    // Create at most one page per range even when different drainage chunks arrive together.
    private synchronized Held open(int p) {
        Held page = held.get(p);
        if (page == null) {
            page = new Held();
            held.set(p, page);
            firstPage = Math.min(firstPage, p);
            endPage = Math.max(endPage, p + 1);
        }
        return page;
    }

    double settle(List<LateralPlanation.RingRefund> refunds) {
        if (endPage == 0) return 0;
        try {
            int count = 0;
            for (int p = firstPage; p < endPage; p++) {
                var page = held.get(p);
                if (page != null) count += page.pack();
            }
            double paid = settleHeld(refunds, count);
            // Refund settlement still books wet volume, but no later stage reads
            // inlet payloads, wet membership, anchors or the original depth.
            clearHolds();
            for (int p = 0; p < pages(lakes.size); p++) lakes.pages[p].finishTrials();
            return paid;
        } catch (RuntimeException | Error failure) {
            try {
                abort();
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private double settleHeld(List<LateralPlanation.RingRefund> refunds, int count) {
        var cells = collectLakes(count);
        double paid = 0;
        for (int p = firstPage; p < endPage; p++) {
            Held page = held.get(p);
            if (page == null) continue;
            int offset = 0;
            for (int at = page.present.nextSetBit(0); at >= 0; at = page.present.nextSetBit(at + 1)) {
                proposal.checkCancelled();
                long edge = page.rows[offset++];
                var load = new SedimentTransport.LakeInletLoad((p << SHIFT) + at,
                    (int) (edge >>> 32), (int) edge, Double.longBitsToDouble(page.rows[offset++]));
                var settled = settleLoad(cells, load);
                if (settled == null) {
                    refunds.add(new LateralPlanation.RingRefund(load.inlet(), load.wetReceiver(), load.cubicBlocks()));
                    continue;
                }
                paid += settled.patch().cubicBlocks();
                if (settled.refund() != null) refunds.add(settled.refund());
            }
        }
        return paid;
    }

    private SedimentTransport.DryLakeSettlement settleLoad(Cells cells, SedimentTransport.LakeInletLoad load) {
        int id = load.lake();
        int row = lakes.find(id);
        if (row < 0) return null;
        var lake = lakes.page(row);
        int i = row & MASK;
        if (lake.anchor[i] < 0 || !cells.wet.get(load.wetReceiver()) || state.lakeId.get(load.wetReceiver()) != id
            || !(lake.remaining[i] > 0)) return null;
        cells.select(lakes, row);
        int outlet = state.lakeOutlet[id];
        int prior = history.find(outlet);
        var gate = state.q4Placement.gate();
        float dryGround = gate.dryHeadGround(state.lakeLevel[id]);
        double mean = lake.depth[i] / lake.count[i];
        double retainedDepth = Math.max(parameters.lakeKeepDepth, parameters.lakeKeepDepthShare * mean);
        var head = new SedimentTransport.LakeHead(id, flow.nodeKey(outlet), flow.nodeKey(load.inlet()),
            lake.anchor[i], outlet, state.lakeLevel[id], dryGround, lake.count[i] * state.lattice.cellArea(),
            history.count(prior) * state.lattice.cellArea(), lake.remaining[i], retainedDepth, cells.selected, cells.protectedCells);
        return SedimentTransport.settleDryLakeHead(proposal, state.lattice, load, head, gate.quantizer(),
            (parcel, witness, patch) -> {
                checked++;
                evidence = Q4LakePlacement.check(state, proposal, parcel, witness, patch, history.paid(prior), this::retain);
                if (evidence == null) rejected++;
                return evidence != null;
            },
            (parcel, witness, patch) -> commit(parcel, witness, patch, lake, i, cells));
    }

    private Cells collectLakes(int count) {
        lakes = new Lakes(count);
        for (int p = firstPage; p < endPage; p++) {
            Held page = held.get(p);
            if (page == null) continue;
            for (int at = 0; at < page.rows.length; at += 2) {
                int id = (int) page.rows[at];
                if (id >= 0 && id < state.lakeCount && state.lakeOutlet[id] >= 0) lakes.register(id);
            }
        }
        int ranks = flow.orderedCount(), size = state.lattice.size;
        for (int rank = 0; rank < ranks; rank += 65536) proposal.checkCancelled();
        int[] next = flow.idleColumn() == null ? new int[ranks] : flow.idleColumn();
        linkRuns(ranks, next);
        forRows(row -> sum(row, ranks, next));
        // Counts and caps are independent between lakes. Capture them all before any history change.
        int total = 0;
        for (int row = 0; row < lakes.size; row++) {
            var lake = lakes.page(row);
            int i = row & MASK;
            int prior = history.find(state.lakeOutlet[lake.id[i]]);
            lake.live[i] = lake.count[i];
            total += lake.count[i];
            lake.tail[i] = total;
            lake.count[i] += history.count(prior);
            lake.depth[i] += history.removed(prior);
            lake.remaining[i] = Math.max(0, (SedimentTransport.lakeCap(parameters, lake.count[i], lake.depth[i])
                - lake.remaining[i] - history.charged(prior)) * state.lattice.cellArea());
        }
        int[] members = new int[total];
        forRows(row -> list(row, ranks, next, members));
        var wet = new BitSet(size);
        for (int node : members) wet.set(node);
        long[] protect = new long[Math.ceilDiv(size, Long.SIZE)];
        forTasks(Math.ceilDiv(size, NODES_PER_TASK), task -> {
            int from = task * NODES_PER_TASK, to = Math.min(size - from, NODES_PER_TASK) + from, known = -1, row = -1;
            for (int node = wet.nextSetBit(from); node >= 0 && node < to; node = wet.nextSetBit(node + 1)) {
                // Most nodes follow one of the same lake.
                if (state.lakeId.get(node) != known) row = lakes.find(known = state.lakeId.get(node));
                if (isProtected(wet, node, known, row)) protect[node >>> 6] |= 1L << node;
            }
        });
        return new Cells(state.lakeId, members, wet, BitSet.valueOf(protect));
    }

    private boolean isProtected(BitSet wet, int node, int id, int row) {
        return !valley.inValley(node) || node == lakes.page(row).anchor[row & MASK] || touchesOutlet(node, state.lakeOutlet[id])
            || (state.epochWriteMask != null && state.epochWriteMask.reservedInlet(node)) || narrow(wet, id, node);
    }

    private void forTasks(int count, IntConsumer task) {
        var workers = proposal.transactionWorkers();
        if (workers != null) workers.forTasks(count, task);
        else for (int i = 0; i < count; i++) task.accept(i);
    }

    private void forRows(IntConsumer lake) {
        forTasks(Math.ceilDiv(lakes.size, LAKES_PER_TASK), task -> {
            for (int row = task * LAKES_PER_TASK, end = Math.min(lakes.size, row + LAKES_PER_TASK); row < end; row++) lake.accept(row);
        });
    }

    // Until its cells are listed, a lake is a chain of runs of consecutive ranks. The end column holds one plus the first
    // rank of the first run, the entry at the first rank of each run one plus that of the next. So the sums keep their order.
    private void linkRuns(int ranks, int[] next) {
        int bands = LakeEvolution.bands(ranks);
        int[] ends = new int[bands];
        forTasks(bands, b -> {
            int from = LakeEvolution.edge(ranks, b, bands), to = LakeEvolution.edge(ranks, b + 1, bands);
            int count = from, before = from == 0 ? -1 : state.lakeId.get(flow.downstreamFirst(from - 1));
            for (int rank = from; rank < to; rank++) {
                int id = state.lakeId.get(flow.downstreamFirst(rank));
                if (id >= 0 && id != before && lakes.find(id) >= 0) next[count++] = rank;
                before = id;
            }
            ends[b] = count;
        });
        // No run begins before its place in the list, so the links may overwrite the list from its end.
        int known = -1, row = -1;
        for (int b = bands - 1; b >= 0; b--) {
            for (int from = LakeEvolution.edge(ranks, b, bands), at = ends[b] - 1; at >= from; at--) {
                int run = next[at], id = state.lakeId.get(flow.downstreamFirst(run));
                if (id != known) row = lakes.find(known = id);
                int[] first = lakes.page(row).end;
                next[run] = first[row & MASK];
                first[row & MASK] = run + 1;
            }
        }
    }

    private void sum(int row, int ranks, int[] next) {
        var lake = lakes.page(row);
        int i = row & MASK, id = lake.id[i], outlet = state.lakeOutlet[id], count = 0;
        double level = state.lakeLevel[id], depth = 0, filled = 0;
        for (int run = lake.end[i]; run != 0; run = next[run - 1]) {
            for (int rank = run - 1; rank < ranks; rank++) {
                int node = flow.downstreamFirst(rank);
                if (state.lakeId.get(node) != id) break;
                count++;
                depth += Math.max(0, level - state.bedAt(node));
                filled += state.lakeBedFill.get(node);
                if (flow.receiver(node) == outlet) lake.anchor[i] = node;
            }
        }
        lake.count[i] = count;
        lake.depth[i] = depth;
        lake.remaining[i] = filled;
    }

    private void list(int row, int ranks, int[] next, int[] members) {
        var lake = lakes.page(row);
        int i = row & MASK, id = lake.id[i], start = row == 0 ? 0 : lakes.page(row - 1).tail[row - 1 & MASK], at = start;
        for (int run = lake.end[i]; run != 0; run = next[run - 1]) {
            for (int rank = run - 1; rank < ranks && state.lakeId.get(flow.downstreamFirst(rank)) == id; rank++) {
                members[at++] = flow.downstreamFirst(rank);
            }
        }
        Arrays.sort(members, start, at);
        lake.end[i] = at;
    }

    private boolean touchesOutlet(int node, int outlet) {
        int w = state.lattice.width;
        return Math.abs(node % w - outlet % w) <= 1 && Math.abs(node / w - outlet / w) <= 1;
    }

    private boolean member(BitSet wet, int id, int node) {
        return wet.get(node) && state.lakeId.get(node) == id;
    }

    private boolean narrow(BitSet wet, int id, int node) {
        int w = state.lattice.width, col = node % w;
        boolean north = node >= w && member(wet, id, node - w), south = member(wet, id, node + w);
        boolean west = col > 0 && member(wet, id, node - 1), east = col + 1 < w && member(wet, id, node + 1);
        int sides = (north ? 1 : 0) + (south ? 1 : 0) + (west ? 1 : 0) + (east ? 1 : 0);
        return sides < 2 || (sides == 2 && ((north && south) || (east && west)));
    }

    private boolean commit(SedimentTransport.LakeInletLoad load, SedimentTransport.LakeHead head,
                           SedimentTransport.DryLakePatch patch, LakePage lake, int i, Cells cells) {
        double support = state.lattice.cellArea();
        var accepted = evidence;
        evidence = null;
        if (patch.cubicBlocks() > lake.remaining[i] || accepted == null) return false;
        for (var cell : patch.cells()) {
            int node = cell.node();
            if (!cells.selected.get(node) || state.lakeId.get(node) != head.lake()
                || state.groundAt(node) != cell.previousGround()) return false;
        }
        int prior = history.stage(head.outlet());
        var entry = history.pages[prior >>> SHIFT];
        int at = prior & MASK;
        for (var cell : patch.cells()) {
            int node = cell.node();
            float newFill = (float) ((double) cell.surface() - state.bedAt(node));
            proposal.ledger().transfer(Round6Contracts.MaterialTransfer.LAKE, flow.nodeKey(load.inlet()),
                flow.nodeKey(node), cell.chargedCubicBlocks());
            entry.removed[at] += (double) head.level() - state.bedAt(node);
            entry.charged[at] += state.lakeBedFill.get(node) + cell.chargedCubicBlocks() / support;
            entry.count[at]++;
            cells.wet.clear(node);
            lake.live[i]--;
            state.z[node] = cell.surface();
            state.alluvium[node] = newFill;
            state.deposited.set(node, newFill);
            state.lakeBedFill.set(node, 0);
            state.lakeId.set(node, -1);
            state.releaseSubmergedBed(node);
            state.flags[node] = (byte) ((state.flags[node] & ~(NodeFlags.LAKE | NodeFlags.FILLED)) | NodeFlags.FLOODPLAIN);
            if (state.minElevation != null) state.minElevation.set(node, cell.surface());
        }
        lake.remaining[i] -= patch.cubicBlocks();
        state.lakesChanged = true;
        entry.paid[at] += accepted.paidColumns();
        pending.add(accepted);
        return true;
    }

    double availableAfterDry(int lake) {
        int row = lakes == null ? -1 : lakes.find(lake);
        return row < 0 ? Double.POSITIVE_INFINITY : lakes.page(row).remaining[row & MASK];
    }

    void bookWet(int lake, double volume) {
        int row = lakes == null ? -1 : lakes.find(lake);
        if (row >= 0) {
            double[] remaining = lakes.page(row).remaining;
            int at = row & MASK;
            remaining[at] = Math.max(0, remaining[at] - volume);
        }
    }

    void afterCommit(List<Q4PlacementGate.Admission> receipts) {
        try {
            // Only here has the outer terrain transaction committed. The receipt
            // payload moves by reference and stays charged across epoch boundaries.
            history.commit();
            committedRows = addExact(committedRows, pending.size);
            committedBytes = addExact(committedBytes, pending.held);
            staged = false;
            pending.moveTo(receipts);
        } finally {
            clearEpoch();
        }
    }

    private static long checked(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative lake-head count");
        return Math.toIntExact(value);
    }

    private static long array(long width, long count) {
        return addExact(32, addExact(multiplyExact(width, count), 15) & ~15L);
    }

    private static long pages(long count) { return Math.ceilDiv(count, PAGE); }

    private static long bits(long nodes) {
        return addExact(48, array(8, Math.ceilDiv(nodes, Long.SIZE)));
    }

    private static long columns(long shell, long integers, long doubles) {
        return addExact(shell, addExact(multiplyExact(integers, array(4, PAGE)), multiplyExact(doubles, array(8, PAGE))));
    }

    private static long headStorage(long nodes, long loads, long outlets) {
        long slots = pages(nodes);
        // Owner, atomic directory wrapper and history, plus the three top-level directories.
        long bytes = addExact(160 + 32 + 48, multiplyExact(3, array(8, slots)));
        bytes = addExact(bytes, multiplyExact(Math.min(outlets, slots), array(4, PAGE)));
        bytes = addExact(bytes, multiplyExact(pages(outlets), columns(64, 2, 2)));
        // Each held page keeps its bit positions and one variable long[] (array header here).
        long shell = addExact(48, addExact(bits(PAGE), array(8, 0)));
        return addExact(bytes, multiplyExact(Math.min(loads, slots), shell));
    }

    private static long packing(long nodes, long loads) {
        // All full pages, plus one compact successor during the coordinator-only packing pass.
        long before = multiplyExact(Math.min(loads, pages(nodes)), 16L * PAGE);
        return addExact(before, array(16, Math.min(loads, PAGE - 1L)));
    }

    private static long trials(long nodes, long loads) {
        long bytes = addExact(48 + 96, array(8, pages(loads)));
        // Wet and protected unions, two borrowed views and retainsLake's mutable clone.
        // One serial dry trial: 13 visited ints, at most 12 cells, list growth, copy and callbacks.
        return addExact(bytes, addExact(multiplyExact(3, bits(nodes)), 4096 + 2 * 96));
    }

    /** If the active land census is still unknown, every coarse slot could be active. */
    public static long aprioriDryLakeHeadsBytes(long nodes, long payableEpochs) {
        return aprioriDryLakeHeadsBytes(nodes, nodes, payableEpochs);
    }

    /** One native solve. Active land bounds both dry inlets and wet supports. Each represented
     * lake needs both. A first charge to a new outlet needs 20 distinct equal wet supports
     * and a separate dry inlet. Include every payable attempt, even the last one on abort.
     * Only the lattice-wide directories, bitsets and page scatter depend on the full frame.
     *
     * This supplements Q4LakePlacement.aprioriQ4Bytes, which already owns Pending, receipts
     * and block verification. EpochTransaction owns terrain rollback. The caller owns its
     * combined ring/dry refunds (at most one more refund per hold) and refund transit. */
    public static long aprioriDryLakeHeadsBytes(long nodes, long active, long payableEpochs) {
        if (checked(active) > checked(nodes)) throw new IllegalArgumentException("Too many active lake-head nodes");
        long outlets = Math.min(nodes, multiplyExact(active / 21, checked(payableEpochs)));
        if (payableEpochs == 0 || active < 2) return headStorage(nodes, 0, 0);
        // D8 allows at most eight distinct dry inlets per wet receiver, even before valley filtering.
        long loads = multiplyExact(8, active) / 9;
        long bytes = headStorage(nodes, loads, outlets);
        // For H packed holds, W wet cells, L lakes the primitive payload before lake pages
        // is <= 16H + 4H + 4W + 4(W-L+1), plus headers and padding. The final term is
        // the longest possible connectivity FIFO. H+W <= active and W >= L give 20*active-16L+4.
        long page = columns(96, 8, 2);
        long lakePages = pages(active / 2);
        long tables = addExact(multiplyExact(20, active), 3 * 48 + 4);
        tables = addExact(tables, multiplyExact(lakePages, Math.subtractExact(page, 16L * PAGE)));
        tables = addExact(tables, 16L * (PAGE - 1));
        long settle = addExact(trials(nodes, loads), addExact(tables, undoBytes(active, loads)));
        return addExact(bytes, Math.max(packing(nodes, loads), settle));
    }

    /** Same epoch, before the first dry trial: use distinct represented IDs, their initial wet
     * union and largest initial wet set. Use all history outlets through this epoch (or their
     * upper bound). This covers every distribution over index pages, including partial tails.
     * For history alone after handoff pass zero for loads, lakeRows, wetNodes and largestWet. */
    public static long actualDryLakeHeadsBytes(long nodes, long loads, long lakeRows, long wetNodes,
                                               long largestWet, long historicalOutlets) {
        checked(nodes);
        if (addExact(checked(loads), checked(wetNodes)) > nodes || checked(lakeRows) > loads
            || lakeRows > wetNodes || checked(largestWet) > wetNodes || checked(historicalOutlets) > nodes
            || (lakeRows == 0 ? wetNodes != 0 : largestWet < Math.ceilDiv(wetNodes, lakeRows)
                || largestWet > wetNodes - lakeRows + 1)) {
            throw new IllegalArgumentException("Invalid lake-head census");
        }
        long bytes = headStorage(nodes, loads, historicalOutlets);
        if (loads == 0) return bytes;
        long tables = addExact(multiplyExact(16, loads), multiplyExact(pages(lakeRows), columns(96, 8, 2)));
        tables = addExact(tables, addExact(array(4, loads),
            addExact(array(4, wetNodes), array(4, largestWet))));
        long settle = addExact(trials(nodes, loads), addExact(tables, undoBytes(nodes, loads)));
        return addExact(bytes, Math.max(packing(nodes, loads), settle));
    }

    /** After dry settlement and through either graph call, only the original bucket
     * directory, wet balances, undo rows and the outlet history survive. No receipt is included. */
    public static long aprioriSettledLakeHeadsBytes(long nodes, long active, long payableEpochs) {
        if (checked(active) > checked(nodes)) throw new IllegalArgumentException("Too many active lake-head nodes");
        long outlets = Math.min(nodes, multiplyExact(active / 21, checked(payableEpochs)));
        if (payableEpochs == 0 || active < 2) return headStorage(nodes, 0, 0);
        return settledStorage(nodes, active, multiplyExact(8, active) / 9, active / 2, outlets);
    }

    /** Use the original load count for directory capacity. After handoff use two zero counts. */
    public static long actualSettledLakeHeadsBytes(long nodes, long loads, long lakeRows, long historicalOutlets) {
        if (addExact(checked(loads), checked(lakeRows)) > checked(nodes)
            || lakeRows > loads || checked(historicalOutlets) > nodes) {
            throw new IllegalArgumentException("Invalid settled lake-head census");
        }
        return settledStorage(nodes, nodes, loads, lakeRows, historicalOutlets);
    }

    // One undo record per paid patch, kept until the outer transaction commits.
    private static long undoBytes(long active, long loads) {
        return multiplyExact(64L, Math.min(active / 20, loads));
    }

    private static long settledStorage(long nodes, long active, long loads, long lakeRows, long outlets) {
        long bytes = headStorage(nodes, 0, outlets);
        if (loads == 0) return bytes;
        long index = addExact(48, addExact(array(8, pages(loads)), array(4, loads)));
        long balances = addExact(index, multiplyExact(pages(lakeRows), columns(96, 3, 1)));
        return addExact(bytes, addExact(balances, undoBytes(active, loads)));
    }

    /** Each inlet is visited once by one transport worker. All pages are read after the worker join. */
    private static final class Held {
        private final BitSet present = new BitSet(PAGE);
        private long[] rows = new long[2 * PAGE];

        void put(int inlet, int wetReceiver, int id, double available) {
            // A worker owns its inlet, not a shared bitmap word. The receiver
            // is a nonnegative node, leaving the sign bit as an occupied flag.
            int at = inlet & MASK;
            if (rows[2 * at] != 0) throw new IllegalStateException("duplicate lake-head hold at " + inlet);
            rows[2 * at] = Long.MIN_VALUE | ((long) wetReceiver << 32) | Integer.toUnsignedLong(id);
            rows[2 * at + 1] = Double.doubleToRawLongBits(available);
        }

        // After the transport join only the coordinator accesses rows. The bit positions remain
        // the sorted inlet keys. Release holes before allocating the first lake directory.
        int pack() {
            for (int at = 0; at < PAGE; at++) {
                if (rows[2 * at] != 0) {
                    present.set(at);
                    rows[2 * at] &= Long.MAX_VALUE;
                }
            }
            int count = present.cardinality();
            if (rows.length != 2 * count) {
                long[] compact = new long[2 * count];
                int offset = 0;
                for (int at = present.nextSetBit(0); at >= 0; at = present.nextSetBit(at + 1)) {
                    compact[offset++] = rows[2 * at];
                    compact[offset++] = rows[2 * at + 1];
                }
                rows = compact;
            }
            return count;
        }
    }

    // Sparse historical IDs. Each bucket is a digital search tree: consume one
    // bit of a bijective 32-bit permutation per collision. Even a single crowded
    // bucket needs at most 32 edges. Insertion order still defines the row numbers.
    static final class Lakes {
        final int[] buckets;
        final LakePage[] pages;
        int size;

        Lakes(int holds) {
            buckets = new int[holds];
            pages = new LakePage[Math.ceilDiv(holds, PAGE)];
        }

        LakePage page(int row) { return pages[row >>> SHIFT]; }

        int find(int id) { return locate(id, false); }
        void register(int id) { locate(id, true); }

        private int locate(int id, boolean insert) {
            int[] links = buckets;
            int index = Integer.remainderUnsigned(id ^ (id >>> 16), buckets.length);
            int bits = id * 0x9E3779B1;
            while (links[index] != 0) {
                int row = links[index] - 1;
                var page = page(row);
                index = row & MASK;
                if (page.id[index] == id) return row;
                links = bits < 0 ? page.right : page.left;
                bits <<= 1;
            }
            if (!insert) return -1;
            int row = size++;
            if ((row & MASK) == 0) pages[row >>> SHIFT] = new LakePage();
            var page = page(row);
            page.id[row & MASK] = id;
            page.anchor[row & MASK] = -1;
            links[index] = row + 1;
            return row;
        }
    }

    private static final class LakePage {
        final int[] id = new int[PAGE], left = new int[PAGE], right = new int[PAGE];
        final double[] remaining = new double[PAGE];
        int[] anchor = new int[PAGE], count = new int[PAGE], end = new int[PAGE], live = new int[PAGE];
        int[] tail = new int[PAGE];
        double[] depth = new double[PAGE];

        void finishTrials() {
            anchor = count = end = live = tail = null;
            depth = null;
        }
    }

    /** One ascending slice per lake. Switching lakes before the cheap shore checks
     * only changes a slice, even when the inlet order alternates between large lakes. */
    private static final class Cells {
        final SparseIds ids;
        final BitSet wet, protection;
        final Mask selected, protectedCells;
        final int[] members;
        LakePage lake;
        int at, start, end;

        Cells(SparseIds ids, int[] members, BitSet wet, BitSet protection) {
            this.ids = ids;
            this.members = members;
            this.wet = wet;
            this.protection = protection;
            selected = new Mask(this, wet);
            protectedCells = new Mask(this, protection);
        }

        void select(Lakes lakes, int row) {
            lake = lakes.page(row);
            at = row & MASK;
            start = row == 0 ? 0 : lakes.page(row - 1).end[(row - 1) & MASK];
            end = lake.end[at];
            selected.cursor = protectedCells.cursor = start;
        }
    }

    // Private read views for SedimentTransport.LakeHead. Both readers enumerate in
    // ascending order. Only retainsLake mutates a bitmap, and only after cloning it.
    private static final class Mask extends BitSet {
        private final Cells cells;
        private final BitSet union;
        private int cursor;

        Mask(Cells cells, BitSet union) {
            super(0);
            this.cells = cells;
            this.union = union;
        }

        @Override public boolean get(int node) {
            return union.get(node) && cells.ids.get(node) == cells.lake.id[cells.at];
        }

        @Override public int length() {
            if (union == cells.wet) {
                int tail = cells.lake.tail[cells.at];
                while (tail > cells.start && !union.get(cells.members[tail - 1])) tail--;
                cells.lake.tail[cells.at] = tail;
                return tail == cells.start ? 0 : cells.members[tail - 1] + 1;
            }
            for (int i = cells.end; i > cells.start;) {
                int node = cells.members[--i];
                if (union.get(node)) return node + 1;
            }
            return 0;
        }

        @Override public int cardinality() {
            if (union == cells.wet) return cells.lake.live[cells.at];
            int count = 0;
            for (int i = cells.start; i < cells.end; i++) if (union.get(cells.members[i])) count++;
            return count;
        }

        @Override public int nextSetBit(int from) {
            if (cursor > cells.start && from <= cells.members[cursor - 1]) cursor = cells.start;
            while (cursor < cells.end) {
                int node = cells.members[cursor++];
                if (node >= from && union.get(node)) return node;
            }
            return -1;
        }

        @Override public BitSet clone() {
            var copy = new BitSet(length());
            for (int i = cells.start; i < cells.end; i++) {
                int node = cells.members[i];
                if (union.get(node)) copy.set(node);
            }
            return copy;
        }
    }

    // Empty history is all positive zero. Allocate on the first charge, preserving both
    // the shared outlet identity across lake IDs and the original transfer/abort timing.
    private static final class History {
        final int[][] byOutlet;
        final HistoryPage[] pages;
        private Undo undo;
        int size;

        History(int nodes) {
            byOutlet = new int[Math.ceilDiv(nodes, PAGE)][];
            pages = new HistoryPage[byOutlet.length];
        }

        int find(int outlet) {
            if ((outlet >>> SHIFT) >= byOutlet.length) return -1;
            int[] slots = byOutlet[outlet >>> SHIFT];
            return slots == null ? -1 : slots[outlet & MASK] - 1;
        }

        // One undo row per paid patch. Restore raw accumulators in reverse
        // order, never by subtraction. A fresh slot also owns its new directories.
        private record Undo(Undo previous, int outlet, int slot, boolean added, boolean directory,
                            int count, int paid, double removed, double charged) {}

        int stage(int outlet) {
            int slot = find(outlet);
            boolean added = slot < 0;
            if (added) slot = size;
            int p = outlet >>> SHIFT, page = slot >>> SHIFT, i = slot & MASK;
            boolean directory = byOutlet[p] == null;
            int[] slots = directory ? new int[PAGE] : byOutlet[p];
            var values = pages[page] == null ? new HistoryPage() : pages[page];
            undo = new Undo(undo, outlet, slot, added, directory, values.count[i], values.paid[i],
                values.removed[i], values.charged[i]);
            if (added) {
                pages[page] = values;
                byOutlet[p] = slots;
                slots[outlet & MASK] = ++size;
            }
            return slot;
        }

        void commit() { undo = null; }

        void rollback() {
            while (undo != null) {
                var row = undo;
                int page = row.slot >>> SHIFT, i = row.slot & MASK;
                var values = pages[page];
                values.count[i] = row.count;
                values.paid[i] = row.paid;
                values.removed[i] = row.removed;
                values.charged[i] = row.charged;
                if (row.added) {
                    size--;
                    int p = row.outlet >>> SHIFT;
                    if (row.directory) byOutlet[p] = null;
                    else byOutlet[p][row.outlet & MASK] = 0;
                    if (i == 0) pages[page] = null;
                }
                undo = row.previous;
            }
        }

        int count(int at) { return at < 0 ? 0 : pages[at >>> SHIFT].count[at & MASK]; }
        int paid(int at) { return at < 0 ? 0 : pages[at >>> SHIFT].paid[at & MASK]; }
        double removed(int at) { return at < 0 ? 0 : pages[at >>> SHIFT].removed[at & MASK]; }
        double charged(int at) { return at < 0 ? 0 : pages[at >>> SHIFT].charged[at & MASK]; }
    }

    private static final class HistoryPage {
        final int[] count = new int[PAGE], paid = new int[PAGE];
        final double[] removed = new double[PAGE], charged = new double[PAGE];
    }

    /** Only the directory is reusable. Each admitted row owns its variable pages. */
    static final class Pending {
        private Q4PlacementGate.Admission[] rows = new Q4PlacementGate.Admission[0];
        private int size;
        private long held;

        void add(Q4PlacementGate.Admission row) {
            if (size == rows.length) rows = java.util.Arrays.copyOf(rows, Math.max(4, Math.multiplyExact(size, 2)));
            rows[size++] = row;
            held = Math.addExact(held, row.bytes());
        }

        long bytes() { return 48 + AdaptiveLeaves.arrayBytes(8L * rows.length) + held; }

        void moveTo(List<Q4PlacementGate.Admission> receipts) {
            int moved = 0;
            try {
                for (; moved < size; moved++) {
                    receipts.add(rows[moved]);
                    held -= rows[moved].bytes();
                    rows[moved] = null;
                }
            } finally {
                java.util.Arrays.fill(rows, moved, size, null);
                held = 0;
                size = 0;
            }
        }

        void clear() {
            java.util.Arrays.fill(rows, 0, size, null);
            held = 0;
            size = 0;
        }
    }
}
