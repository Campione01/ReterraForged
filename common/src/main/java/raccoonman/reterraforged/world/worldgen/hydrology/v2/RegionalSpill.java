package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Function;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan.Retained;

/**
 * Exact spill levels of an earlier and a formed surface on overlapping block panels. Shared
 * columns are one graph vertex, so a level never depends on a panel edge. The panels read are
 * those the differing panels reach through shared dry columns: beyond a wet or missing border
 * column no level can depend on them.
 */
final class RegionalSpill {
    static final byte MISSING = 0, WET = 1, DRY = 2;
    /** The most workers that a workspace is planned for. */
    static final int BATCH = 32;

    @FunctionalInterface
    interface Source {
        void read(int x0, int z0, int edge, float[] ground, float[] water, byte[] type);
    }

    /** One surface shared by all workers. Each worker reads through its own sampler. */
    @FunctionalInterface
    interface Surface {
        Sampler sampler();

        /** For a source without scratch state. */
        static Surface of(Source source) {
            return () -> (x0, z0, edge, raw, ground, water, type) -> source.read(x0, z0, edge, ground, water, type);
        }
    }

    /** Writes every type. Dry ground and wet water are finite. The raw frame is null without a block base. */
    @FunctionalInterface
    interface Sampler {
        void read(int x0, int z0, int edge, float[] raw, float[] ground, float[] water, byte[] type);
    }

    /** A contracted exterior for a bounded domain. Each edge represents a proved
     * minimax path, not an assumption that the crop is open. Coordinates are grid relative.
     * A boundary is consumed only by the full scalar solve, never by a partial cut. */
    interface Boundary {
        default boolean includes(int panel) { return true; }
        boolean exteriorOutlet(int surface, int x, int z);
        void seed(int surface, float[] levels);
        void visit(int surface, int id, float level, IndexedSpillQueue queue);
        default void solved(RegionalSpill spill) {}
    }

    /**
     * The caller's pool and block base. Only the coordinator loads frames; point samplers are worker-owned. With a timer,
     * the phases are booked under the stage's name and the stage resumes after each.
     */
    record Workers(RowParallel pool, TerraceDrainage.HeightSource base, SolveControl control,
                   StageTimer timer, String stage, SeamMetrics metrics, SeamProof proof, Boundary boundary) {
        Workers(RowParallel pool, TerraceDrainage.HeightSource base, SolveControl control,
                StageTimer timer, String stage, SeamMetrics metrics, SeamProof proof) {
            this(pool, base, control, timer, stage, metrics, proof, null);
        }

        Workers withBoundary(Boundary exterior) {
            if (proof != null) throw new IllegalArgumentException("An exterior requires the complete port graph");
            return new Workers(pool, base, control, timer, stage, metrics, null, exterior);
        }

        boolean includes(int panel) {
            return boundary == null || boundary.includes(panel);
        }

        Workers(RowParallel pool, TerraceDrainage.HeightSource base, SolveControl control,
                StageTimer timer, String stage) {
            this(pool, base, control, timer, stage, null, null);
        }

        Workers(RowParallel pool, TerraceDrainage.HeightSource base, SolveControl control) {
            this(pool, base, control, null, null);
        }

        SeamDemand demand() { return metrics == null ? null : metrics.demand; }

        void phase(String name) {
            if (metrics != null) metrics.phase(name);
            if (timer != null) timer.start(name == null ? stage : stage + "." + name);
        }
    }

    /** Panels of the grid, panels that may differ, panels in the read set, built perimeter graphs, panels recovered. */
    record Counts(int panels, int selected, int read, int built, int recovered) {}

    record Grid(int x0, int z0, int stride, int tilesX, int tilesZ) {
        Grid {
            if (stride < 1 || 8L * stride > 65535 || tilesX < 1 || tilesZ < 1)
                throw new IllegalArgumentException("Invalid spill grid");
            Math.addExact(x0, Math.multiplyExact(stride, tilesX));
            Math.addExact(z0, Math.multiplyExact(stride, tilesZ));
            Math.multiplyExact(tilesX, tilesZ);
        }

        int edge() { return stride + 1; }
        int panels() { return tilesX * tilesZ; }
        int width() { return Math.addExact(Math.multiplyExact(stride, tilesX), 1); }
        int height() { return Math.addExact(Math.multiplyExact(stride, tilesZ), 1); }
        int horizontalPorts() { return Math.multiplyExact(Math.addExact(tilesZ, 1), width()); }
        int portCount() {
            return Math.addExact(horizontalPorts(), Math.multiplyExact(
                Math.multiplyExact(tilesZ, stride - 1), Math.addExact(tilesX, 1)));
        }

        int id(int x, int z) {
            if (z % stride == 0) return (z / stride) * width() + x;
            return horizontalPorts() + (z - z / stride - 1) * (tilesX + 1) + x / stride;
        }

        int id(int tx, int tz, int port) {
            int i = SpillPerimeter.column(edge(), port);
            return id(tx * stride + i % edge(), tz * stride + i / edge());
        }

        int portX(int id) {
            if (id < horizontalPorts()) return id % width();
            return (id - horizontalPorts()) % (tilesX + 1) * stride;
        }

        int portZ(int id) {
            if (id < horizontalPorts()) return id / width() * stride;
            int line = (id - horizontalPorts()) / (tilesX + 1);
            return line + 1 + line / (stride - 1);
        }

        int localPort(int x, int z) {
            if (z == 0) return x;
            if (x == stride) return stride + z;
            if (z == stride) return 3 * stride - x;
            return 4 * stride - z;
        }
    }

    /** Both surfaces of one panel with their levels. The formed arrays alias the earlier ones where the reads are equal. */
    static final class Panel {
        final int edge;
        int tx, tz, x0, z0;
        /** Columns this panel owns. A shared row or column belongs to the panel that starts on it. */
        int nx, nz;
        final float[] oldGround, oldWater, oldLevel, level;
        final byte[] oldType;
        float[] ground, water;
        byte[] type;
        final float[] ownGround, ownWater;
        final byte[] ownType;

        private Panel(int edge, int cells) {
            this.edge = edge;
            oldGround = new float[cells];
            oldWater = new float[cells];
            oldLevel = new float[cells];
            oldType = new byte[cells];
            ownGround = new float[cells];
            ownWater = new float[cells];
            ownType = new byte[cells];
            level = new float[cells];
        }
    }

    /**
     * The perimeter graph of one panel of one surface: a forest that preserves threshold connectivity
     * between its border columns, the border columns that reach wet or missing cells with the level at
     * which they do, and the ground of its dry border columns. Panel-local indices keep it bounded.
     */
    record Plate(short[] offsets, short[] to, float[] weight, short[] sinkPort, float[] sinkLevel, float[] rim) {
        /** A panel without a dry column takes no part in any level. */
        static final Plate NONE = new Plate(null, null, null, null, null, null);
    }

    /**
     * Plates of one base surface, kept from one stage to the next. Before a stage the caller drops the
     * panels on which the stage's base surface may read differently. The working arrays of the measures
     * go with it, so the rounds and stages of a solve allocate them once.
     */
    static final class Cache {
        private Grid grid;
        private Plate[] plates;
        private Pool pool = new Pool();

        private void requireOpen() {
            if (pool == null) throw new IllegalStateException("Spill workspace retired");
        }

        void stale(Grid on, boolean[] panels) {
            requireOpen();
            if (plates == null) return;
            if (!on.equals(grid)) {
                plates = null;
                return;
            }
            for (int p = 0; p < panels.length; p++) {
                if (panels[p]) plates[p] = null;
            }
        }

        private Plate[] plates(Grid on) {
            requireOpen();
            if (plates == null || !on.equals(grid)) {
                grid = on;
                plates = new Plate[on.panels()];
            }
            return plates;
        }

        /** Called only after the final fill, margins and enclosures have joined.
         * Earlier belt and terrace passes may still reuse or renew these plates. */
        void retire(DrainageJoins.ProofOwner owner) {
            requireOpen();
            Retained before = owner == null ? null : retained();
            pool = null;
            plates = null;
            grid = null;
            if (owner != null) owner.spillReleased(before, retained());
        }

        /** Coordinator only. The carry keeps one plate per panel even when the
         * two working sides were identical. NONE has no arrays to charge. */
        Retained retained() {
            int slots = 0, frames = 0, routes = 0, forests = 0;
            long work = 0, forest = 0, payload = 0;
            if (pool != null) {
                for (Scratch s : pool.idle) {
                    slots++;
                    work += SpillWorkspacePlan.slotBytes(s.parent.length, s.crest.length, true);
                    payload += SpillWorkspacePlan.slotBytes(s.parent.length, s.crest.length, false);
                }
                for (Panel panel : pool.panels) {
                    routes++;
                    work += SpillWorkspacePlan.panelBytes(panel.level.length, true);
                    payload += SpillWorkspacePlan.panelBytes(panel.level.length, false);
                }
            }
            if (pool != null && pool.raw != null) {
                work += Lease.array(8L * pool.raw.length);
                for (float[] frame : pool.raw) {
                    if (frame == null) continue;
                    frames++;
                    work += Lease.array(4L * frame.length);
                    payload += 4L * frame.length;
                }
            }
            if (plates != null) {
                forest += Lease.array(8L * plates.length);
                for (Plate p : plates) {
                    if (p == null || p == Plate.NONE) continue;
                    forests++;
                    forest += 64 + Lease.array(2L * p.offsets.length) + Lease.array(2L * p.to.length)
                        + Lease.array(4L * p.weight.length) + Lease.array(2L * p.sinkPort.length)
                        + Lease.array(4L * p.sinkLevel.length) + Lease.array(4L * p.rim.length);
                    payload += 2L * (p.offsets.length + p.to.length + p.sinkPort.length)
                        + 4L * (p.weight.length + p.sinkLevel.length + p.rim.length);
                }
            }
            return new Retained(slots, frames, routes, forests, work, forest, payload);
        }
    }

    private static final class Built {
        final Plate[] plate = new Plate[2];
        boolean differs;
        int connected;
    }

    /** One worker's arrays. Between two tasks it holds no surface, so any measure can take it. */
    static final class Scratch {
        final Panel panel;
        final SpillPerimeter compress;
        final int[] a, b, next;
        final float[] crest;
        final int[] parent;
        final SpillQueue queue;
        /** The samplers of the measure that holds it. */
        Sampler[] sampler;

        Scratch(int edge, int cells, int ports) {
            panel = new Panel(edge, cells);
            compress = new SpillPerimeter(edge);
            a = new int[ports];
            b = new int[ports];
            next = new int[ports + 1];
            crest = new float[ports];
            parent = new int[cells];
            queue = new SpillQueue(new int[cells]);
        }
    }

    /** Arrays in use only while a measure works. */
    private static final class Pool {
        final ConcurrentLinkedQueue<Scratch> idle = new ConcurrentLinkedQueue<>();
        /** Route panels and raw frames, touched by the calling thread only. */
        final ArrayDeque<Panel> panels = new ArrayDeque<>();
        float[][] raw;
    }

    private final Grid grid;
    private final Surface earlier, formed;
    final Workers workers;
    final int ports;
    private final int edge, cells, total, batch, base;
    final int[] portX, portZ;
    private final int[] portCell;
    /** The panels with a plate. */
    final boolean[] inSet;
    private final boolean[] queued, differs;
    /** The panels whose two reads can differ. Null means every panel. */
    private boolean[] candidate;
    private final Plate[] kept;
    /** By surface, earlier first. */
    final Plate[][] plate;
    final float[][] level = new float[2][];
    private final float[][] raw;
    private final Cache workspace;
    private final ConcurrentLinkedQueue<Sampler[]> samplers = new ConcurrentLinkedQueue<>();
    private int[] needed = new int[0];
    /** After a renewal: the panels that read and drain on the formed surface as at the measure before. */
    private boolean[] unchanged;
    /** Selected panels that need no read of a whole frame. */
    private int settled;
    private int selected, read, built;

    private RegionalSpill(Grid grid, Surface earlier, Surface formed, boolean[] changed, Workers workers,
                          Cache cache, boolean earlierIsBase) {
        if (changed != null && changed.length != grid.panels()) throw new IllegalArgumentException("Changed panel mask");
        this.grid = grid;
        this.earlier = earlier;
        this.formed = formed;
        this.workers = workers;
        candidate = changed;
        base = earlierIsBase ? 0 : 1;
        kept = cache == null ? null : cache.plates(grid);
        edge = grid.edge();
        cells = Math.multiplyExact(edge, edge);
        ports = SpillPerimeter.count(edge);
        total = grid.portCount();
        batch = Math.min(BATCH, Math.max(1, workers.pool().threads()));
        portX = new int[ports];
        portZ = new int[ports];
        portCell = new int[ports];
        for (int j = 0; j < ports; j++) {
            portCell[j] = SpillPerimeter.column(edge, j);
            portX[j] = portCell[j] % edge;
            portZ[j] = portCell[j] / edge;
        }
        int n = grid.panels();
        inSet = new boolean[n];
        queued = new boolean[n];
        differs = new boolean[n];
        plate = new Plate[2][n];
        for (int s = 0; s < 2; s++) {
            level[s] = new float[total];
            Arrays.fill(level[s], Float.POSITIVE_INFINITY);
        }
        workspace = cache == null ? new Cache() : cache;
        Pool pool = workspace.pool;
        if (workers.base() == null) {
            raw = null;
        } else {
            if (pool.raw == null || pool.raw.length != batch) pool.raw = new float[batch][];
            raw = pool.raw;
        }
    }

    /** Takes over the plates, the read set and the earlier levels of a finished measure. */
    private RegionalSpill(RegionalSpill from, Surface formed) {
        grid = from.grid;
        earlier = from.earlier;
        this.formed = formed;
        workers = from.workers;
        candidate = from.candidate;
        base = from.base;
        kept = from.kept;
        edge = from.edge;
        cells = from.cells;
        ports = from.ports;
        total = from.total;
        batch = from.batch;
        portX = from.portX;
        portZ = from.portZ;
        portCell = from.portCell;
        inSet = from.inSet.clone();
        queued = from.queued.clone();
        differs = from.differs.clone();
        plate = new Plate[][]{from.plate[0].clone(), from.plate[1].clone()};
        level[0] = from.level[0];
        level[1] = new float[total];
        Arrays.fill(level[1], Float.POSITIVE_INFINITY);
        raw = from.raw;
        workspace = from.workspace;
        selected = from.selected;
        read = from.read;
        built = from.built;
    }

    /** A null mask reads every panel. Otherwise the mask holds every panel whose two reads can differ. */
    static RegionalSpill measure(Grid grid, Surface earlier, Surface formed, boolean[] changed, Workers workers) {
        return measure(grid, earlier, formed, changed, workers, null, false);
    }

    /**
     * With a cache, its plates stand for the base surface of this stage, which is the earlier or the
     * formed one. Outside the mask the other surface reads the same as the base.
     */
    static RegionalSpill measure(Grid grid, Surface earlier, Surface formed, boolean[] changed, Workers workers,
                                 Cache cache, boolean earlierIsBase) {
        var spill = new RegionalSpill(grid, earlier, formed, changed, workers, cache, earlierIsBase);
        if (workers.proof() == null) spill.grow();
        else spill.growLocal(workers.proof());
        if (workers.boundary() != null) workers.boundary().solved(spill);
        return spill;
    }

    /** Available after the complete solve. An absent dry endpoint has no finite level. */
    float portLevel(int surface, int id) {
        workspace.requireOpen();
        return level[surface][id];
    }

    /**
     * The same earlier surface against a formed surface that reads differently from the last one on
     * the stale panels only. Only panels whose formed read or formed border levels changed are
     * recovered. Null when the read set would grow, which needs a new measure.
     */
    RegionalSpill again(Surface formed, boolean[] stale) {
        workspace.requireOpen();
        if (stale.length != inSet.length) throw new IllegalArgumentException("Stale panel mask");
        var next = new RegionalSpill(this, formed);
        return next.renew(stale, level[1]) ? next : null;
    }

    private boolean renew(boolean[] stale, float[] before) {
        var work = new IntList();
        for (int p = 0; p < stale.length; p++) {
            if (stale[p] && inSet[p]) work.add(p);
        }
        var out = new Built[Math.min(batch, work.size)];
        for (int i = 0; i < out.length; i++) out[i] = new Built();
        for (int first = 0; first < work.size; first += batch) {
            workers.control().check();
            int from = first, n = Math.min(batch, work.size - first);
            workers.phase("load");
            load(work.values, from, n, null);
            workers.phase("build");
            workers.pool().forTasks(n, i -> rebuildPanel(work.values[from + i], raw == null ? null : raw[i], out[i]));
            for (int i = 0; i < n; i++) {
                int p = work.values[from + i];
                plate[1][p] = out[i].plate[1];
                // The earlier read is not repeated, so the two count as different.
                differs[p] = true;
                built++;
                if (kept != null && base == 1) kept[p] = plate[1][p];
            }
        }
        var grown = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (inSet[p]) seed(1, p % grid.tilesX(), p / grid.tilesX(), plate[1][p], grown);
        }
        workers.phase(null);
        if (grown.size != 0) return false;
        workers.phase("solve");
        try (var heap = frontierQueue()) {
            solve(1, heap);
        }
        workers.phase(null);
        var list = new IntList();
        unchanged = new boolean[inSet.length];
        for (int p = 0; p < inSet.length; p++) {
            if (!inSet[p]) continue;
            unchanged[p] = !stale[p] && !portsChanged(p, before);
            if (!unchanged[p] && plate[1][p] != Plate.NONE && (differs[p] || portsDiffer(p))) list.add(p);
        }
        needed = list.toArray();
        return true;
    }

    private void rebuildPanel(int index, float[] frame, Built out) {
        Scratch s = take();
        try {
            Panel p = s.panel;
            s.sampler[1].read(grid.x0() + index % grid.tilesX() * grid.stride(),
                grid.z0() + index / grid.tilesX() * grid.stride(), edge, frame, p.ownGround, p.ownWater, p.ownType);
            out.plate[1] = connect(s, p.ownGround, p.ownWater, p.ownType);
        } finally {
            give(s);
        }
    }

    private boolean portsChanged(int index, float[] before) {
        int tx = index % grid.tilesX() * grid.stride(), tz = index / grid.tilesX() * grid.stride();
        for (int j = 0; j < ports; j++) {
            int id = grid.id(tx + portX[j], tz + portZ[j]);
            if (level[1][id] != before[id]) return true;
        }
        return false;
    }

    /** True where a recover visits the panel. */
    boolean recovers(int tx, int tz) {
        workspace.requireOpen();
        return Arrays.binarySearch(needed, tz * grid.tilesX() + tx) >= 0;
    }

    /**
     * True where this renewed measure found the formed surface as the measure before it did: the same read
     * and the same levels on the panel's border. What that measure found in the panel still stands.
     */
    boolean unchanged(int tx, int tz) {
        workspace.requireOpen();
        return unchanged != null && unchanged[tz * grid.tilesX() + tx];
    }

    Grid grid() {
        return grid;
    }

    Counts counts() {
        return new Counts(grid.panels(), selected, read, built, needed.length);
    }

    /** Only DrainageJoins opts in. The other spill clients retain their full
     * read set for route walks and later renewals. */
    private void growLocal(SeamProof proof) {
        var initial = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (candidate == null || candidate[p]) initial.add(p);
        }
        selected = initial.size;
        // A level can only differ where a path meets a changed column. Every column of that path before the first
        // changed one has levels that differ too, so the expansion below reaches each selected panel that needs a visit.
        var differing = differing(initial.toArray());
        proof.stats.differing += differing.size;
        settled = selected - differing.size;
        // The other selected panels are known to read the same, so one read serves both surfaces from here on.
        candidate = new boolean[inSet.length];
        for (int i = 0; i < differing.size; i++) candidate[differing.values[i]] = true;
        complete(differing, proof);
        var list = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (inSet[p] && plate[1][p] != Plate.NONE && (differs[p] || portsDiffer(p))) list.add(p);
        }
        needed = list.toArray();
    }

    /** The windows of the comparison live in idle slots of the carry, or in new arrays while no slot exists yet. */
    private IntList differing(int[] panels) {
        var lent = new ConcurrentLinkedQueue<Scratch>();
        int window = SeamCompare.window(grid);
        workers.phase("compare");
        try {
            int[] found = new SeamCompare(grid, earlier, formed, workers, () -> {
                Scratch s = workspace.pool.idle.poll();
                if (s == null) return new Panel(window, window * window);
                lent.add(s);
                return s.panel.level.length < window * window ? new Panel(window, window * window) : s.panel;
            }).differing(panels);
            var list = new IntList();
            for (int p : found) list.add(p);
            return list;
        } finally {
            workspace.pool.idle.addAll(lent);
            workers.phase(null);
        }
    }

    private void complete(IntList frontier, SeamProof proof) {
        if (frontier.size == 0) return;
        try (var heap = frontierQueue()) {
            complete(frontier, proof, heap);
        }
    }

    private void complete(IntList frontier, SeamProof proof, IndexedSpillQueue heap) {
        while (frontier.size != 0) {
            for (int i = 0; i < frontier.size; i++) queued[frontier.values[i]] = true;
            build(frontier.toArray(), new IntList());
            workers.phase("solve");
            solve(0, heap);
            solve(1, heap);
            workers.phase("prove");
            var cuts = new SeamCuts(this, proof);
            cuts.certify();
            workers.phase("solve");
            for (int s = 0; s < 2; s++) {
                heap.begin(level[s], cuts.lowered[s].values, cuts.lowered[s].size);
                settle(s, heap);
            }
            workers.phase(null);
            // Identical terrain beyond the cut sees identical boundary data
            // unless a port changed. Only then must its neighbours participate.
            frontier = new IntList();
            for (int p = 0; p < inSet.length; p++) {
                if (inSet[p] || !queued[p]) continue;
                if (proof.add[p] || portsDiffer(p)) {
                    if (!proof.add[p]) proof.stats.propagated++;
                    proof.stats.expanded++;
                    if (workers.demand() != null) workers.demand().panelPorts(p, proof.add[p]
                        ? SeamDemand.PortReason.UNCERTIFIED_BOUNDARY : SeamDemand.PortReason.CHANGED_EXTERNAL);
                    frontier.add(p);
                }
            }
        }
    }

    private void requirePanels(int[] panels) {
        var proof = workers.proof();
        var extra = new IntList();
        for (int p : panels) if (!inSet[p] && !proof.add[p]) {
            proof.add[p] = true;
            extra.add(p);
        }
        if (extra.size != 0) {
            proof.stats.recovery += extra.size;
            proof.stats.expanded += extra.size;
            recoveringExtra = true;
            try {
                complete(extra, proof);
            } finally {
                recoveringExtra = false;
            }
        }
    }

    private void grow() {
        var frontier = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (workers.includes(p) && (candidate == null || candidate[p])) {
                queued[p] = true;
                frontier.add(p);
            }
        }
        selected = frontier.size;
        while (frontier.size != 0) {
            var next = new IntList();
            build(frontier.toArray(), next);
            Arrays.sort(next.values, 0, next.size);
            frontier = next;
        }
        workers.phase("solve");
        try (var heap = frontierQueue()) {
            solve(0, heap);
            solve(1, heap);
        }
        workers.phase(null);
        var list = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (inSet[p] && plate[1][p] != Plate.NONE && (differs[p] || portsDiffer(p))) list.add(p);
        }
        needed = list.toArray();
    }

    private void build(int[] panels, IntList next) {
        // A panel with a kept plate and no possible difference needs no read at all.
        var work = new IntList();
        for (int p : panels) {
            if (kept == null || kept[p] == null || candidate == null || candidate[p]) work.add(p);
            else merge(p, kept[p], kept[p], false, 0, next);
        }
        int lanes = workers.proof() == null ? batch : workers.proof().reserve(Math.min(batch, work.size), read + work.size);
        var out = new Built[Math.min(lanes, work.size)];
        for (int i = 0; i < out.length; i++) out[i] = new Built();
        for (int first = 0; first < work.size; first += lanes) {
            workers.control().check();
            int from = first, n = Math.min(lanes, work.size - first);
            workers.phase("load");
            load(work.values, from, n, null);
            workers.phase("build");
            workers.pool().forTasks(n, i -> buildPanel(work.values[from + i], raw == null ? null : raw[i], out[i]));
            for (int i = 0; i < n; i++) {
                merge(work.values[from + i], out[i].plate[0], out[i].plate[1], out[i].differs, out[i].connected, next);
            }
            if ("drainageJoins".equals(workers.stage()) && settled + read <= selected) {
                PublicationProgress.report(workers.control(), PublicationProgress.Step.JOIN_BUILD, settled + read, selected);
            }
        }
        workers.phase(null);
    }

    private SeamDemand.Reason buildReason(int p) {
        if (candidate == null || candidate[p]) return SeamDemand.Reason.SELECTED;
        var proof = workers.proof();
        if (proof == null) return SeamDemand.Reason.DRY_RIM;
        if (recoveringExtra) return SeamDemand.Reason.RECOVERY_BUILD;
        return proof.add[p] ? SeamDemand.Reason.CAPACITY : SeamDemand.Reason.PROPAGATION;
    }

    private boolean recoveringExtra;

    private void load(int[] panels, int from, int n, SeamDemand.Reason reason) {
        if (raw == null) return;
        if (workers.metrics() != null) workers.metrics().frames += n;
        prefillFrames();
        for (int i = 0; i < n; i++) {
            if (raw[i] == null || raw[i].length != cells) raw[i] = new float[cells];
            int p = panels[from + i];
            if (workers.demand() != null) workers.demand().reason(reason == null ? buildReason(p) : reason);
            workers.base().loadFrame(grid.x0() + p % grid.tilesX() * grid.stride(),
                grid.z0() + p / grid.tilesX() * grid.stride(), edge, raw[i]);
        }
    }

    private void prefillFrames() {
        if (workers.proof() != null) return;
        workers.base().prefillFrames(grid.x0(), grid.z0(), grid.stride(), grid.tilesX(), grid.tilesZ());
    }

    /** The arrays of one worker, until {@link #give}. */
    Scratch take() {
        Scratch s = workspace.pool.idle.poll();
        if (s == null || s.panel.edge != edge) s = new Scratch(edge, cells, ports);
        s.sampler = samplers.poll();
        if (s.sampler == null) s.sampler = new Sampler[]{earlier.sampler(), formed.sampler()};
        return s;
    }

    void give(Scratch s) {
        samplers.add(s.sampler);
        s.sampler = null;
        workspace.pool.idle.add(s);
    }

    private void buildPanel(int index, float[] frame, Built out) {
        Scratch s = take();
        try {
            Panel p = s.panel;
            int x0 = grid.x0() + index % grid.tilesX() * grid.stride();
            int z0 = grid.z0() + index / grid.tilesX() * grid.stride();
            int other = 1 - base;
            Plate first = kept == null ? null : kept[index];
            boolean both = candidate == null || candidate[index], compared = first == null;
            out.connected = 0;
            if (first == null) {
                s.sampler[base].read(x0, z0, edge, frame, p.oldGround, p.oldWater, p.oldType);
                first = connect(s, p.oldGround, p.oldWater, p.oldType);
                out.connected++;
            }
            out.plate[base] = first;
            out.plate[other] = first;
            out.differs = false;
            if (!both) return;
            s.sampler[other].read(x0, z0, edge, frame, p.ownGround, p.ownWater, p.ownType);
            // Without a read of the kept base the two cannot be compared, so they count as different.
            out.differs = !compared || differ(p, cells);
            if (out.differs) {
                out.plate[other] = connect(s, p.ownGround, p.ownWater, p.ownType);
                out.connected++;
            }
        } finally {
            give(s);
        }
    }

    /** True where one of the first columns differs in its type, or in the height that counts for its type. */
    static boolean differ(Panel p, int columns) {
        for (int q = 0; q < columns; q++) {
            byte t = p.oldType[q];
            if (t != p.ownType[q] || t == DRY && differ(p.oldGround[q], p.ownGround[q])
                    || t == WET && differ(p.oldWater[q], p.ownWater[q])) return true;
        }
        return false;
    }

    /** NaN stands for a column that is not dry. The sign of zero is no difference. */
    private static boolean differ(float a, float b) {
        return a != b && !(Float.isNaN(a) && Float.isNaN(b));
    }

    private Plate connect(Scratch s, float[] ground, float[] water, byte[] type) {
        boolean dry = false;
        for (byte t : type) {
            if (t == DRY) {
                dry = true;
                break;
            }
        }
        if (!dry) return Plate.NONE;
        int n = s.compress.build(ground, water, type, s.a, s.b, s.crest);
        int[] next = s.next;
        Arrays.fill(next, 0);
        int sinks = 0;
        for (int i = 0; i < n; i++) {
            if (s.a[i] == ports || s.b[i] == ports) {
                sinks++;
            } else {
                next[s.a[i] + 1]++;
                next[s.b[i] + 1]++;
            }
        }
        var sinkPort = new short[sinks];
        var sinkLevel = new float[sinks];
        for (int p = 1; p <= ports; p++) next[p] += next[p - 1];
        var offsets = new short[ports + 1];
        for (int i = 0; i <= ports; i++) offsets[i] = (short) next[i];
        var to = new short[next[ports]];
        var weight = new float[to.length];
        sinks = 0;
        for (int i = 0; i < n; i++) {
            if (s.a[i] == ports || s.b[i] == ports) {
                sinkPort[sinks] = (short) (s.a[i] == ports ? s.b[i] : s.a[i]);
                sinkLevel[sinks++] = s.crest[i];
                continue;
            }
            int j = next[s.a[i]]++, h = next[s.b[i]]++;
            to[j] = (short) s.b[i];
            to[h] = (short) s.a[i];
            weight[j] = weight[h] = s.crest[i];
        }
        var rim = new float[ports];
        for (int j = 0; j < ports; j++) {
            int q = portCell[j];
            rim[j] = type[q] == DRY ? ground[q] : Float.NaN;
        }
        return new Plate(offsets, to, weight, sinkPort, sinkLevel, rim);
    }

    private void merge(int index, Plate first, Plate second, boolean differ, int connected, IntList next) {
        int tx = index % grid.tilesX(), tz = index / grid.tilesX();
        inSet[index] = true;
        read++;
        built += connected;
        differs[index] = differ;
        plate[0][index] = first;
        plate[1][index] = second;
        if (kept != null && kept[index] == null) kept[index] = base == 0 ? first : second;
        seed(0, tx, tz, first, next);
        seed(1, tx, tz, second, next);
        if (differ && candidate != null) requireSelected(tx, tz, first, second);
    }

    /** Outlets of one panel, and the unread panels that share a dry column with it. */
    private void seed(int surface, int tx, int tz, Plate p, IntList next) {
        if (p == Plate.NONE) return;
        float[] seeds = level[surface];
        int stride = grid.stride();
        for (int i = 0; i < p.sinkPort.length; i++) {
            int j = Short.toUnsignedInt(p.sinkPort[i]);
            lower(seeds, grid.id(tx * stride + portX[j], tz * stride + portZ[j]), p.sinkLevel[i]);
        }
        for (int j = 0; j < ports; j++) {
            float g = p.rim[j];
            if (Float.isNaN(g)) continue;
            int x = tx * stride + portX[j], z = tz * stride + portZ[j];
            // Only the exterior of the whole grid is an additional dry outlet.
            boolean outlet = workers.boundary() == null
                ? x == 0 || x == grid.width() - 1 || z == 0 || z == grid.height() - 1
                : workers.boundary().exteriorOutlet(surface, x, z);
            if (outlet) lower(seeds, grid.id(x, z), g);
            for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
                for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                    int other = b * grid.tilesX() + a;
                    if (!queued[other] && workers.includes(other)) {
                        queued[other] = true;
                        next.add(other);
                    }
                }
            }
        }
    }

    private static void lower(float[] seed, int index, float value) {
        if (value < seed[index]) seed[index] = value;
    }

    /** A border column that differs between the surfaces must lie in selected panels only. */
    private void requireSelected(int tx, int tz, Plate first, Plate second) {
        int stride = grid.stride();
        for (int j = 0; j < ports; j++) {
            float a = first == Plate.NONE ? Float.NaN : first.rim[j], b = second == Plate.NONE ? Float.NaN : second.rim[j];
            if (!differ(a, b)) continue;
            int x = tx * stride + portX[j], z = tz * stride + portZ[j];
            for (int v = Math.max(0, (z - 1) / stride); v <= Math.min(grid.tilesZ() - 1, z / stride); v++) {
                for (int u = Math.max(0, (x - 1) / stride); u <= Math.min(grid.tilesX() - 1, x / stride); u++) {
                    if (!candidate[v * grid.tilesX() + u])
                        throw new IllegalStateException("A changed border column belongs to an unselected panel");
                }
            }
        }
    }

    private IndexedSpillQueue frontierQueue() {
        var lease = workers.control() instanceof DrainageJoins.ProofOwner owner
            ? owner.proofLease() : BlockCompositionAssembly.Lease.none();
        return new IndexedSpillQueue(grid, lease);
    }

    /**
     * Minimax levels from the outlets. Identifying shared border columns preserves every cross-panel
     * route, because each panel's forest preserves the threshold connectivity of its own border.
     */
    private void solve(int surface, IndexedSpillQueue heap) {
        float[] levels = level[surface];
        var boundary = workers.boundary();
        if (boundary != null) boundary.seed(surface, levels);
        heap.begin(levels);
        settle(surface, heap);
    }

    private void settle(int surface, IndexedSpillQueue heap) {
        float[] levels = level[surface];
        var boundary = workers.boundary();
        int stride = grid.stride(), tilesX = grid.tilesX(), tilesZ = grid.tilesZ();
        Plate[] plates = plate[surface];
        int checked = 0;
        while (heap.size() != 0) {
            if ((++checked & 65535) == 0) workers.control().check();
            int id = heap.pop();
            if (boundary != null) boundary.visit(surface, id, levels[id], heap);
            int x = grid.portX(id), z = grid.portZ(id);
            for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(tilesZ - 1, z / stride); b++) {
                for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(tilesX - 1, x / stride); a++) {
                    Plate p = plates[b * tilesX + a];
                    if (p == null || p == Plate.NONE) continue;
                    int local = grid.localPort(x - a * stride, z - b * stride);
                    int end = Short.toUnsignedInt(p.offsets[local + 1]);
                    for (int k = Short.toUnsignedInt(p.offsets[local]); k < end; k++) {
                        int j = Short.toUnsignedInt(p.to[k]);
                        int to = grid.id(a * stride + portX[j], b * stride + portZ[j]);
                        float reached = Math.max(levels[id], p.weight[k]);
                        if (reached < levels[to]) heap.lower(to, reached);
                    }
                }
            }
        }
        if (workers.demand() != null) workers.demand().solved(surface, heap, checked);
    }

    private boolean portsDiffer(int index) {
        int tx = index % grid.tilesX() * grid.stride(), tz = index / grid.tilesX() * grid.stride();
        for (int j = 0; j < ports; j++) {
            int id = grid.id(tx + portX[j], tz + portZ[j]);
            if (level[0][id] != level[1][id]) return true;
        }
        return false;
    }

    /**
     * Visits every panel in which the two surfaces or their levels differ. Visits run on the
     * workers. Results reach the calling thread in panel order.
     */
    <R> void recover(Function<Panel, R> visitor, Consumer<R> merge) {
        recover(needed, SeamDemand.Reason.FILL, visitor, merge);
    }

    /** Visits the given panels of the read set in the given order, like {@link #recover(Function, Consumer)}. */
    <R> void recover(int[] panels, Function<Panel, R> visitor, Consumer<R> merge) {
        recover(panels, SeamDemand.Reason.ROUTE, visitor, merge);
    }

    <R> void recover(int[] panels, SeamDemand.Reason reason, Function<Panel, R> visitor, Consumer<R> merge) {
        workspace.requireOpen();
        // A margin or a hole can cross an unchanged cut. Recover the
        // adjacent panel only when the original plan actually asks for it.
        if (workers.proof() != null && panels != needed) requirePanels(panels);
        for (int index : panels) {
            if (!inSet[index]) throw new IllegalArgumentException("Panel outside the read set");
            if (workers.demand() != null) workers.demand().panelPorts(index, switch (reason) {
                case ENCLOSURE -> SeamDemand.PortReason.HOLE;
                case ROUTE -> SeamDemand.PortReason.RAISE_CAP;
                default -> SeamDemand.PortReason.RECOVERY;
            });
        }
        int lanes = workers.proof() == null ? batch : workers.proof().reserve(Math.min(batch, panels.length), read);
        var results = new Object[Math.min(lanes, panels.length)];
        for (int first = 0; first < panels.length; first += lanes) {
            workers.control().check();
            int from = first, n = Math.min(lanes, panels.length - first);
            workers.phase("load");
            load(panels, from, n, reason);
            workers.phase("recover");
            workers.pool().forTasks(n, i -> {
                Scratch s = take();
                try {
                    fill(s.panel, s, panels[from + i], raw == null ? null : raw[i]);
                    results[i] = visitor.apply(s.panel);
                } finally {
                    give(s);
                }
            });
            for (int i = 0; i < n; i++) {
                @SuppressWarnings("unchecked")
                R result = (R) results[i];
                results[i] = null;
                if (result != null) merge.accept(result);
            }
            if (panels == needed && "drainageJoins".equals(workers.stage())) {
                PublicationProgress.report(workers.control(), PublicationProgress.Step.JOIN_RECOVER, from + n, panels.length);
            }
        }
        workers.phase(null);
    }

    /** A panel for {@link #load}. */
    Panel panel() {
        workspace.requireOpen();
        Panel p = workspace.pool.panels.poll();
        return p != null && p.edge == edge ? p : new Panel(edge, cells);
    }

    /** Hands a panel of {@link #panel} on to the next measure. */
    void release(Panel p) {
        workspace.requireOpen();
        workspace.pool.panels.add(p);
    }

    /** False where the panel was never read: no dry route leads there, so it takes no part in any level here. */
    boolean covers(int tx, int tz) {
        workspace.requireOpen();
        int p = tz * grid.tilesX() + tx;
        return inSet[p] || workers.proof() != null && queued[p];
    }

    /** Reads one covered panel on the calling thread, while no pass of the workers runs. */
    void load(int tx, int tz, Panel into) {
        workspace.requireOpen();
        int index = tz * grid.tilesX() + tx;
        if (!inSet[index] && workers.proof() != null) requirePanels(new int[]{index});
        if (!inSet[index]) throw new IllegalArgumentException("Panel outside the read set");
        if (workers.demand() != null) workers.demand().panelPorts(index, SeamDemand.PortReason.RAISE_CAP);
        if (workers.proof() != null) workers.proof().reserve(1, read);
        float[] frame = null;
        if (raw != null) {
            if (workers.metrics() != null) workers.metrics().frames++;
            prefillFrames();
            if (raw[0] == null || raw[0].length != cells) raw[0] = new float[cells];
            frame = raw[0];
            if (workers.demand() != null) workers.demand().reason(SeamDemand.Reason.ROUTE);
            workers.base().loadFrame(grid.x0() + tx * grid.stride(), grid.z0() + tz * grid.stride(), edge, frame);
        }
        Scratch s = take();
        try {
            fill(into, s, index, frame);
        } finally {
            give(s);
        }
    }

    private void fill(Panel p, Scratch s, int index, float[] frame) {
        int tx = index % grid.tilesX(), tz = index / grid.tilesX();
        p.tx = tx;
        p.tz = tz;
        p.x0 = grid.x0() + tx * grid.stride();
        p.z0 = grid.z0() + tz * grid.stride();
        p.nx = tx + 1 == grid.tilesX() ? edge : grid.stride();
        p.nz = tz + 1 == grid.tilesZ() ? edge : grid.stride();
        s.sampler[0].read(p.x0, p.z0, edge, frame, p.oldGround, p.oldWater, p.oldType);
        if (differs[index]) {
            s.sampler[1].read(p.x0, p.z0, edge, frame, p.ownGround, p.ownWater, p.ownType);
            p.ground = p.ownGround;
            p.water = p.ownWater;
            p.type = p.ownType;
        } else {
            p.ground = p.oldGround;
            p.water = p.oldWater;
            p.type = p.oldType;
        }
        flood(level[0], tx, tz, p.oldGround, p.oldWater, p.oldType, p.oldLevel, s);
        flood(level[1], tx, tz, p.ground, p.water, p.type, p.level, s);
    }

    /** A panel's interior levels from its stitched dry border and its own wet and missing columns. */
    private void flood(float[] crest, int tx, int tz, float[] ground, float[] water, byte[] type,
                       float[] levels, Scratch s) {
        int[] parent = s.parent;
        // In the interior the cost is the destination height. First discovery
        // is final, so parent[] already prevents duplicate links or decreases.
        SpillQueue queue = s.queue;
        int stride = grid.stride();
        queue.reset(levels);
        Arrays.fill(parent, -2);
        for (int i = 0; i < cells; i++) {
            int x = i % edge, z = i / edge;
            boolean border = x == 0 || z == 0 || x == stride || z == stride;
            if (type[i] == DRY && !border) continue;
            levels[i] = switch (type[i]) {
                case MISSING -> Float.NEGATIVE_INFINITY;
                case WET -> water[i];
                case DRY -> crest[grid.id(tx * stride + x, tz * stride + z)];
                default -> throw new IllegalArgumentException("Unknown spill type " + type[i]);
            };
            if (type[i] == DRY && !(levels[i] >= ground[i]) || levels[i] == Float.POSITIVE_INFINITY)
                throw new IllegalStateException("Stitched crest does not cover the panel's sample");
            parent[i] = -1;
            queue.push(i);
        }
        while (!queue.isEmpty()) {
            int p = queue.pop(), x = p % edge, z = p / edge;
            if (x > 0) visit(p, p - 1, ground, levels, parent, queue);
            if (x + 1 < edge) visit(p, p + 1, ground, levels, parent, queue);
            if (z > 0) visit(p, p - edge, ground, levels, parent, queue);
            if (z + 1 < edge) visit(p, p + edge, ground, levels, parent, queue);
        }
    }

    private static void visit(int from, int to, float[] ground, float[] level, int[] parent, SpillQueue queue) {
        if (parent[to] != -2) return;
        level[to] = Math.max(level[from], ground[to]);
        parent[to] = from;
        queue.push(to);
    }

    static final class IntList {
        int[] values = new int[64];
        int size;

        void add(int value) {
            if (size == values.length) values = Arrays.copyOf(values, 2 * size);
            values[size++] = value;
        }

        int[] toArray() {
            return Arrays.copyOf(values, size);
        }
    }
}
