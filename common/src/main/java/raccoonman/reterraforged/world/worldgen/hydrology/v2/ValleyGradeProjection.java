package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.management.ManagementFactory;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.BitSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Limit dry incision coefficients on committed receiving edges before raster quantization.
 * Physical ground, the receiving forest, support and transported sediment stay immutable. */
final class ValleyGradeProjection {
    private static final double UNIT = StoredForm.DZ_QUANTUM;
    private static final int CONTACT = 3;

    private ValleyGradeProjection() {}

    static void project(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net,
                        float[] dz, float[] floor, byte[] flags, byte[] extra) {
        if (state.epochWriteMask == null || flow == null || extra == null) return;
        // HydrologySolver builds the stored header from a copy of in.read.
        // Use that same derived flag before either pack exists.
        var read = in.read.copy();
        read.c4Hydraulics = in.network.c4Hydraulics && in.adaptiveEpoch != null
            && in.erosion.epochFlow && in.erosion.uplift();
        read.confinedTerrainWrites = true;
        boolean profile = "1".equals(System.getenv("RTF_A9_CPU"));
        long wall = profile ? System.nanoTime() : -1;
        long start = profile ? cpu() : -1;
        BitSet blocked = state.epochWriteMask.transitionScratch();
        if (!blocked.isEmpty()) throw new IllegalStateException("Pending valley support at packing");
        var stats = new Counts();
        stats.log = profile;
        var pending = Pending.take(state);
        var lease = in.control instanceof DrainageJoins.ProofOwner owner
            ? owner.proofLease() : BlockCompositionAssembly.Lease.none();
        stats.workspace = new Workspace(lease);
        boolean held = pending != null && pending.owner().refersTo(lease) && pending.input().refersTo(in);
        long guard = -1;
        try {
            stats.workspace.claim(32768);
            new RillProjectionGuard(blocked, state, flow, in.originX, in.originZ).collect(net, in.control);
            if (profile) guard = cpu();
            if (in.network.c4Hydraulics && in.adaptiveEpoch != null && in.adaptiveEpoch.exactFinish() != null
                    && in.blockBase != null && !state.epochWriteMask.hasEntryDrainage()) {
                // Exercise the ordinary eviction path under the offline timing probe.
                if (held && profile && "1".equals(System.getenv("RTF_A9_EVICT"))) pending.cache().clear();
                Memo memo = held ? pending.cache().get() : null;
                if (memo != null && memo.matches(in, state, flow, read)) stats.previous = memo;
                else if (!held) {
                    lease.reserveRequired("valley-memo", Memo.MAX_BYTES);
                    held = true;
                    stats.capture = new Memo(in, state, flow, read);
                }
            }
            var source = in.blockBase == null ? null : in.blockBase.source();
            int tasks = Math.min(16, in.erosion.threads);
            try (RowParallel rows = tasks > 1 && source instanceof TerraceDrainage.ParallelHeightSource
                    ? new RowParallel(tasks, in.threadFactory, in.control) : null) {
                stats.pool = rows;
                apply(state, flow, read, dz, floor, flags, extra, in.control, blocked,
                    source, in.originX, in.originZ, stats);
                if (stats.sections && stats.inputs != null && source != null) {
                    stats.network = net;
                    ValleyRelief.settle(stats.inputs, read, source, (int) in.originX, (int) in.originZ, stats);
                }
            }
            if (stats.capture != null) {
                Pending.publish(state, lease, in, stats.capture);
                held = false;
            }
        } finally {
            int protectedNodes = profile ? blocked.cardinality() : 0;
            blocked.clear();
            try {
                stats.workspace.close();
            } finally {
                if (held) lease.releaseReserved("valley-memo", Memo.MAX_BYTES);
            }
            if (profile) {
                long end = cpu();
                System.err.println("RTF_PITS origin=" + in.originX + "," + in.originZ
                    + " cpuNs=" + (start < 0 || end < start ? -1 : end - start + stats.workerNs)
                    + " rawReplays=" + stats.rawReplays + " workerNs=" + stats.workerNs + " prefetched=" + stats.prefilled
                    + " wallNs=" + (System.nanoTime() - wall) + " profilesNs=" + stats.profilesNs
                    + " iterateNs=" + stats.iterateNs + " compact=" + stats.compact
                    + " visits=" + stats.visits + " fullVisits=" + stats.fullVisits
                    + " guardNs=" + (start < 0 || guard < start ? -1 : guard - start)
                    + " protected=" + protectedNodes + " profiles=" + stats.profiles
                    + " hits=" + stats.hits + " recalculated=" + (stats.actual - stats.hits)
                    + " replay=" + stats.replayed + " memoBytes=" + stats.memoBytes()
                    + " guardedMoves=" + stats.guardedMoves + " covered=" + stats.covered + " tighter=" + stats.tighter
                    + " wide=" + stats.wideCount
                    + " width=" + state.lattice.width + " spacing=" + state.lattice.spacing
                    + " workspaceBytes=" + stats.workspace.peak
                    + " groupHits=" + stats.groupHits + " groupMiss=" + stats.groupMiss
                    + " panelHits=" + stats.panelHits + " pageCount=" + stats.pageCount()
                    + " terrainHits=" + stats.terrainHits + " terrainMiss=" + stats.terrainMiss
                    + " proven=" + stats.proven + " rebuilds=" + stats.rebuilds
                    + " trialFloods=" + stats.trialFloods + " residentPeak=" + stats.residentPeak
                    + " actual=" + stats.actual + " moves=" + stats.moves + " nativeKept=" + stats.nativeKept
                    + " expansions=" + stats.expansions + " unresolved=" + stats.unresolved
                    + " windows=" + stats.windows + " rows=" + stats.rows + " rounds=" + stats.rounds
                    + " breachMoves=" + stats.breachMoves + " returnedUnits=" + stats.returned + " area=" + state.lattice.cellArea()
                    + " reliefReplay=" + stats.reliefReplayed + " reliefKeyNs=" + stats.keyNs);
            }
        }
    }

    static long cpu() {
        var bean = ManagementFactory.getThreadMXBean();
        return bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled()
            ? bean.getCurrentThreadCpuTime() : -1;
    }

    static final class Counts {
        boolean log;
        RowParallel pool;
        ChannelNetwork network;
        long workerNs, prefilled, rawReplays;
        boolean sections = DryBankCut.MODE == DryBankCut.SECTION;
        int wideCount;
        final TreeSet<Integer> wide = new TreeSet<>();
        final TreeMap<Integer, Long> lows = new TreeMap<>();
        long profilesNs, iterateNs, compact, visits, fullVisits;
        long guardedMoves, covered, tighter;
        long groupHits, groupMiss, panelHits, terrainHits, terrainMiss, proven, rebuilds, trialFloods, residentPeak;
        long residentLimit = 40L << 20;
        Workspace workspace = new Workspace(BlockCompositionAssembly.Lease.none());
        long expansions, unresolved, hits;
        Memo previous, capture;
        Inputs inputs;
        boolean replayed, reliefReplayed, reliefCaptured;
        long keyNs, journalPeak;
        long profiles, actual, moves, nativeKept, returned, breachMoves, windows, rows, rounds;

        long memoBytes() {
            return previous != null ? previous.book.bytes() : capture == null ? 0 : capture.book.bytes();
        }

        int pageCount() {
            return previous != null ? previous.book.pageCount() : capture == null ? 0 : capture.book.pageCount();
        }

        void moved(ErosionState state, String origin, int node, int ticks) {
            moves++;
            returned += 2L * ticks;
            if ((state.flags[node] & NodeFlags.BREACHED) != 0) breachMoves++;
            if (log) System.err.println("RTF_PITS_MOVE origin=" + origin + " node=" + node + " ticks=" + ticks);
        }
    }

    static void apply(ErosionState state, FlowRouting flow, ReadParameters read, float[] dz, float[] floor,
                      byte[] flags, byte[] extra, SolveControl control, BitSet blocked,
                      TerraceDrainage.HeightSource base, double ox, double oz, Counts stats) {
        double spacing = state.lattice.spacing;
        if (spacing != (int) spacing || ox != (int) ox || oz != (int) oz) return;
        if (spacing < 1) throw new IllegalArgumentException("Non-positive valley spacing");
        long mark = stats.workspace.used();
        stats.inputs = new Inputs(state, flow, dz, floor, flags, extra, control, blocked);
        try {
            joint(read, base, (int) ox, (int) oz, stats);
        } finally {
            // Only the caller's inputs and the separately reserved memo survive into relief.
            stats.wideCount = stats.wide.size();
            stats.wide.clear();
            stats.lows.clear();
            stats.workspace.restore(mark);
        }
    }

    private static void joint(ReadParameters read, TerraceDrainage.HeightSource base, int ox, int oz, Counts stats) {
        long start = stats.log ? cpu() : 0;
        Inputs in = stats.inputs;
        ErosionState state = in.state;
        FlowRouting flow = in.flow;
        float[] dz = in.dz, floor = in.floor;
        byte[] flags = in.flags, extra = in.extra;
        BitSet blocked = in.blocked;
        SolveControl control = in.control;
        long spacing = (long) state.lattice.spacing;
        long side = Math.max(16L * spacing, Math.min(48L * spacing, 768L)) + 1;
        long sectionBytes = Math.addExact(1024, Math.multiplyExact(16 * side, side));
        stats.workspace.claim(sectionBytes);
        if (stats.previous != null || stats.capture != null) stats.workspace.claim(1L << 20);
        var section = new ValleySection(state, ox, oz, dz, floor, flags, extra, read);
        section.begin(stats);
        var seeds = new TreeSet<Integer>();
        // Freeze the entire input during discovery. No upstream decision observes
        // another seed's trial solution, even when the receiver stack is reversed.
        for (int k = 0; k < flow.stackSize; k++) {
            if ((k & 4095) == 0) control.check();
            int i = flow.stack[k];
            boolean breach = (state.flags[i] & NodeFlags.BREACHED) != 0;
            if (dz[i] > (breach || stats.sections ? -4 : -6)
                    || !eligible(state, flags, extra, blocked, i, stats.sections)) continue;
            int receiver = flow.receiver[i];
            if (receiver < 0 || (!stats.sections && blocked.get(receiver)) || !state.sameEpochBasin(i, receiver)) continue;
            stats.profiles++;
            boolean floorSite = stats.sections && (flags[i] & StoredForm.FLOODPLAIN) != 0;
            if (!(breach || stats.sections) || fullySupported(state, extra, i)) {
                double coarse = section.measure(i, false, null);
                if (floorSite && coarse < 4 && section.shelf()) coarse = section.measure(i, false, null, true);
                if (coarse < (breach ? 1 : stats.sections ? 2 : 3)) continue;
            }
            if (!hasOutlet(in, i)) continue;
            stats.actual++;
            var saved = stats.previous == null ? null : stats.previous.book.profile(stats.inputs, i);
            if (saved != null) {
                stats.hits++;
                if (saved.seed()) {
                    stats.workspace.claim(512);
                    seeds.add(i);
                    stats.lows.put(i, saved.low());
                    if (saved.wide()) stats.wide.add(i);
                }
            } else {
                double rise = section.measure(i, true, base);
                int reach = section.reach();
                boolean wide = floorSite && rise < 5 && section.shelf();
                if (wide) rise = section.measure(i, true, base, true);
                boolean seed = rise >= (stats.sections ? 4 : 5);
                long low = seed ? section.lowKey() : 0;
                reach = Math.max(reach, section.reach());
                if (stats.capture != null) stats.capture.book.deferProfile(i, reach, low, seed, wide);
                if (seed) {
                    stats.workspace.claim(512);
                    seeds.add(i);
                    stats.lows.put(i, low);
                    if (wide) stats.wide.add(i);
                }
            }
        }
        if (stats.log) stats.profilesNs = cpu() - start;
        if (!seeds.isEmpty()) {
            var joint = new ValleyComponent(state, section, base, dz, floor, flags, extra, blocked, control, stats);
            joint.solve(seeds);
            stats.replayed = stats.previous != null && stats.groupMiss == 0;
        } else saveProfiles(stats);
    }

    static void saveProfiles(Counts stats) {
        if (stats.capture != null) stats.capture.book.saveDeferred(stats.inputs);
    }

    private static boolean fullySupported(ErosionState state, byte[] extra, int i) {
        for (int offset : state.lattice.offset) {
            if ((extra[i + offset] & StoredForm.WRITE_SUPPORT) == 0) return false;
        }
        return true;
    }

    // Restored layers borrow their non-restored values from the physical surface.
    // Never leave projected coefficients in that reusable array, including on cancellation.
    static void release(ErosionState state, float[] floor, byte[] flags) {
        for (int i = 0; i < floor.length; i++) {
            if (dryCut(flags[i]) && state.active(i)) floor[i] = state.z[i];
        }
    }

    // The packed input has a certified acyclic receiver forest. Also bound malformed fixture walks.
    private static boolean hasOutlet(Inputs in, int node) {
        ErosionState state = in.state;
        for (int steps = 0; steps < state.lattice.size; steps++) {
            if ((steps & 4095) == 0) in.control.check();
            if ((in.flags[node] & StoredForm.OCEAN) != 0) return true;
            if (!state.active(node)) return state.terminal(node) != Round6Contracts.Terminal.NONE;
            int r = in.flow.receiver[node];
            if (r < 0 || r == node) return false;
            if (state.lakeId[r] >= 0) return state.lakeLevel[state.lakeId[r]] <= state.z[node];
            if (state.z[r] > state.z[node]) return false;
            node = r;
        }
        return false;
    }

    private static boolean dryCut(byte f) {
        return f == (StoredForm.OWNED | StoredForm.WALL) || f == (StoredForm.OWNED | StoredForm.FLOODPLAIN);
    }

    static boolean eligible(ErosionState s, byte[] flags, byte[] extra, BitSet blocked, int i, boolean sections) {
        int mask = sections ? ~StoredForm.RAISED : -1;
        return dryCut(flags[i]) && (sections || !blocked.get(i)) && (extra[i] & mask) == StoredForm.WRITE_SUPPORT
            && s.epochWriteMask.containsCommittedLand(i) && s.active(i) && s.lakeId[i] < 0
            && (s.flags[i] & (NodeFlags.LAKE_OUTLET | NodeFlags.FIXED)) == 0
            && interior(s, i) && clear(flags, extra, i, s.lattice.width);
    }

    static boolean dryBasis(Inputs in, int i) {
        ErosionState s = in.state();
        int mask = ~StoredForm.RAISED;
        // Repayment cannot introduce an optional cut. Conditioning and
        // collapse can also leave paid dry coefficients in the final mask.
        if (!dryCut(in.flags[i]) || (in.extra[i] & mask) != StoredForm.WRITE_SUPPORT
                || !s.epochWriteMask.containsCommitted(i) || !s.active(i) || s.lakeId[i] >= 0
                || (s.flags[i] & (NodeFlags.LAKE_OUTLET | NodeFlags.FIXED)) != 0 || !interior(s, i)) return false;
        int w = s.lattice.width;
        for (int z = -CONTACT; z <= CONTACT; z++) {
            for (int x = -CONTACT; x <= CONTACT; x++) {
                int j = i + z * w + x;
                int guarded = StoredForm.OWNED | StoredForm.OUTSIDE | StoredForm.OCEAN;
                // One radial knot around the square support. Also cover the
                // half-cell of a lake plus the maximum legal eight-block strip.
                int dx = Math.max(0, Math.abs(x) - 2), dz = Math.max(0, Math.abs(z) - 2);
                double spacing = s.lattice.spacing;
                double gx = Math.max(0, dx * spacing - Math.ceil(spacing / 2) + 1);
                double gz = Math.max(0, dz * spacing - Math.ceil(spacing / 2) + 1);
                if (dx * dx + dz * dz <= 1 || gx * gx + gz * gz <= 64) guarded |= StoredForm.LAKE;
                if (Math.abs(x) < 2 && Math.abs(z) < 2) guarded |= StoredForm.CHANNEL;
                if ((in.flags[j] & guarded) != StoredForm.OWNED
                        || (in.extra[j] & (StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED)) != 0) return false;
            }
        }
        return true;
    }

    private static boolean interior(ErosionState s, int i) {
        int w = s.lattice.width, x = i % w, z = i / w;
        return x >= CONTACT && z >= CONTACT && x < w - CONTACT && z < s.lattice.height - CONTACT;
    }

    private static boolean clear(byte[] flags, byte[] extra, int i, int w) {
        for (int z = -CONTACT; z <= CONTACT; z++) {
            for (int x = -CONTACT; x <= CONTACT; x++) {
                int j = i + z * w + x;
                int protectedBits = StoredForm.OUTSIDE | StoredForm.LAKE | StoredForm.OCEAN | StoredForm.CHANNEL;
                if ((flags[j] & (protectedBits | StoredForm.OWNED)) != StoredForm.OWNED
                        || (extra[j] & (StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED)) != 0) return false;
            }
        }
        return true;
    }

    // One handoff between the two C4 views of a solve. No stored reference owns
    // the solver, the terrain source or a trial surface. Eviction is always safe.
    record Pending(WeakReference<BlockCompositionAssembly.Lease> owner, WeakReference<HydrologyInput> input,
                   SoftReference<Memo> cache) {
        static Pending take(ErosionState state) {
            synchronized (state) {
                Pending pending = state.pendingValley;
                state.pendingValley = null;
                return pending;
            }
        }

        static void publish(ErosionState state, BlockCompositionAssembly.Lease lease, HydrologyInput in, Memo memo) {
            synchronized (state) {
                state.pendingValley = new Pending(new WeakReference<>(lease), new WeakReference<>(in),
                    new SoftReference<>(memo));
            }
        }
    }

    // Charge conservative capacity, never claim heap credit for estimated live bytes.
    static final class Workspace {
        private static final long PAGE = 1L << 20;
        private static final long LIMIT = 384 * PAGE;
        private final BlockCompositionAssembly.Lease lease;
        private long used, peak;

        Workspace(BlockCompositionAssembly.Lease lease) { this.lease = lease; }

        void claim(long bytes) {
            long total = Math.addExact(used, bytes);
            if (total > LIMIT) throw new IllegalStateException("Valley workspace exceeds admission limit: " + total);
            if (total > peak) {
                long next = Math.ceilDiv(total, PAGE) * PAGE;
                lease.reserveRequired("valley-work", next - peak);
                peak = next;
            }
            used = total;
        }

        void release(long bytes) { used -= bytes; }

        long used() { return used; }

        void restore(long mark) {
            if (used < mark) throw new IllegalStateException("Valley workspace below caller's charge");
            used = mark;
        }

        void close() {
            if (peak > 0) lease.releaseReserved("valley-work", peak);
        }
    }

    static final class Memo {
        private static final int MAX_BYTES = 32 << 20;
        private final WeakReference<HydrologyInput> input;
        private final WeakReference<ErosionState> state;
        private final WeakReference<FlowRouting> routing;
        private final double keep, hollow;
        private final boolean c4;
        final ValleyReceipts book = new ValleyReceipts(MAX_BYTES);

        Memo(HydrologyInput in, ErosionState s, FlowRouting flow, ReadParameters read) {
            input = new WeakReference<>(in);
            state = new WeakReference<>(s);
            routing = new WeakReference<>(flow);
            c4 = read.c4Hydraulics;
            keep = read.floorDetailKeep;
            hollow = read.floorHollowDepth;
        }

        // Guard membership is compared on each exact input page. A changed
        // tributary cannot evict unrelated groups in this solve.
        boolean matches(HydrologyInput in, ErosionState s, FlowRouting flow, ReadParameters read) {
            return input.refersTo(in) && state.refersTo(s) && routing.refersTo(flow)
                && c4 == read.c4Hydraulics && keep == read.floorDetailKeep && hollow == read.floorHollowDepth;
        }
    }

    record Inputs(ErosionState state, FlowRouting flow, float[] dz, float[] floor,
                  byte[] flags, byte[] extra, SolveControl control, BitSet blocked) {}
}
