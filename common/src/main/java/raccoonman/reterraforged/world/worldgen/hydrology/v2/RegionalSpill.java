package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Exact spill levels of an earlier and a formed surface on overlapping block panels. Shared
 * columns are one graph vertex, so a level never depends on a panel edge. The panels read are
 * those the differing panels reach through shared dry columns: beyond a wet or missing border
 * column no level can depend on them.
 */
final class RegionalSpill {
    static final byte MISSING = 0, WET = 1, DRY = 2;
    private static final int BATCH = 32;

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

    /**
     * The caller's pool and block base. Only the coordinator loads frames; point samplers are worker-owned. With a timer,
     * the phases are booked under the stage's name and the stage resumes after each.
     */
    record Workers(RowParallel pool, TerraceDrainage.HeightSource base, SolveControl control,
                   StageTimer timer, String stage, SeamMetrics metrics, SeamProof proof) {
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
        private final float[] ownGround, ownWater;
        private final byte[] ownType;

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
    private record Plate(short[] offsets, short[] to, float[] weight, short[] sinkPort, float[] sinkLevel, float[] rim) {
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
        private final Pool pool = new Pool();

        void stale(Grid on, boolean[] panels) {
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
            if (plates == null || !on.equals(grid)) {
                grid = on;
                plates = new Plate[on.panels()];
            }
            return plates;
        }
    }

    private static final class Built {
        final Plate[] plate = new Plate[2];
        boolean differs;
        int connected;
    }

    /** One worker's arrays. Between two tasks it holds no surface, so any measure can take it. */
    private static final class Scratch {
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
    private final Workers workers;
    private final int edge, cells, ports, total, batch, base;
    private final int[] portX, portZ, portCell;
    private final boolean[] candidate, inSet, queued, differs;
    private final Plate[] kept;
    private final Plate[][] plate;
    private final float[][] level = new float[2][];
    private final float[][] raw;
    private final Pool pool;
    private final ConcurrentLinkedQueue<Sampler[]> samplers = new ConcurrentLinkedQueue<>();
    private int[] needed = new int[0];
    /** After a renewal: the panels that read and drain on the formed surface as at the measure before. */
    private boolean[] unchanged;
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
        pool = cache == null ? new Pool() : cache.pool;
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
        pool = from.pool;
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
        return spill;
    }

    /**
     * The same earlier surface against a formed surface that reads differently from the last one on
     * the stale panels only. Only panels whose formed read or formed border levels changed are
     * recovered. Null when the read set would grow, which needs a new measure.
     */
    RegionalSpill again(Surface formed, boolean[] stale) {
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
        solve(1);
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
        return Arrays.binarySearch(needed, tz * grid.tilesX() + tx) >= 0;
    }

    /**
     * True where this renewed measure found the formed surface as the measure before it did: the same read
     * and the same levels on the panel's border. What that measure found in the panel still stands.
     */
    boolean unchanged(int tx, int tz) {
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
        complete(initial, proof);
        var list = new IntList();
        for (int p = 0; p < inSet.length; p++) {
            if (inSet[p] && plate[1][p] != Plate.NONE && (differs[p] || portsDiffer(p))) list.add(p);
        }
        needed = list.toArray();
    }

    private void complete(IntList frontier, SeamProof proof) {
        while (frontier.size != 0) {
            for (int i = 0; i < frontier.size; i++) queued[frontier.values[i]] = true;
            build(frontier.toArray(), new IntList());
            workers.phase("solve");
            solve(0);
            solve(1);
            workers.phase("prove");
            certify(proof);
            workers.phase("solve");
            solve(0);
            solve(1);
            workers.phase(null);
            // Identical terrain beyond the cut sees identical boundary data
            // unless a port changed. Only then must its neighbours participate.
            frontier = new IntList();
            for (int p = 0; p < inSet.length; p++) {
                if (inSet[p] || !queued[p]) continue;
                if (proof.add[p] || portsDiffer(p)) {
                    if (!proof.add[p]) proof.stats.propagated++;
                    proof.stats.expanded++;
                    frontier.add(p);
                }
            }
        }
    }

    private void certify(SeamProof proof) {
        var stats = proof.stats;
        stats.rounds++;
        Arrays.fill(proof.add, false);
        int size = 0;
        for (int p = 0; p < inSet.length; p++) {
            if (inSet[p]) proof.panels[size++] = p;
        }
        // No solver reads a concurrently modified upper bound. Only the
        // coordinator lowers seeds, in canonical panel order between batches.
        for (int start = 0; start < size; start += batch) {
            int first = start, n = Math.min(batch, size - first);
            workers.control().check();
            workers.pool().forTasks(n, i -> probe(proof.panels[first + i], proof.slots[i]));
            for (int i = 0; i < n; i++) {
                int p = proof.panels[first + i];
                var slot = proof.slots[i];
                stats.probes += slot.probes;
                stats.memoHits += slot.memoHits;
                stats.popped += slot.popped;
                for (int s = 0; s < 2; s++) {
                    if (plate[s][p] == Plate.NONE) continue;
                    int ox = p % grid.tilesX() * grid.stride(), oz = p / grid.tilesX() * grid.stride();
                    for (int j = 0; j < ports; j++) {
                        float answer = slot.result[s * ports + j];
                        if (answer == Float.POSITIVE_INFINITY) continue;
                        if (answer == Float.NEGATIVE_INFINITY) {
                            stats.locked++;
                            continue;
                        }
                        stats.searched++;
                        int x = ox + portX[j], z = oz + portZ[j];
                        if (Float.isNaN(answer)) {
                            stats.exhausted++;
                            markNeighbours(x, z, proof.add);
                        } else {
                            lower(level[s], grid.id(x, z), answer);
                        }
                    }
                }
            }
        }
        if (stats.rounds == 1) {
            stats.initialLocked = stats.locked;
            stats.initialSearched = stats.searched;
            stats.initialExhausted = stats.exhausted;
        }
    }

    private void probe(int p, SeamProof.Slot slot) {
        slot.probes = slot.popped = slot.memoHits = 0;
        // Dry ground is finite. The two infinities distinguish a non-cut
        // entry from a cut already solved at ground. NaN requests expansion.
        Arrays.fill(slot.result, Float.POSITIVE_INFINITY);
        int ox = p % grid.tilesX() * grid.stride(), oz = p / grid.tilesX() * grid.stride();
        Scratch work = null;
        try {
            for (int s = 0; s < 2; s++) {
                Plate face = plate[s][p];
                if (face == Plate.NONE) continue;
                SeamSearch search = null;
                for (int j = 0; j < ports; j++) {
                    float g = face.rim[j];
                    if (Float.isNaN(g)) continue;
                    int x = ox + portX[j], z = oz + portZ[j];
                    if (!ownsCut(p, x, z)) continue;
                    int at = s * ports + j;
                    float upper = level[s][grid.id(x, z)];
                    if (Float.floatToRawIntBits(upper) == Float.floatToRawIntBits(g)) {
                        slot.result[at] = Float.NEGATIVE_INFINITY;
                        continue;
                    }
                    if (search == null) {
                        if (work == null) work = take();
                        var source = workers.base() == null ? null
                            : ((TerraceDrainage.ParallelHeightSource) workers.base()).pointSampler();
                        if (source != null && workers.demand() != null)
                            source = workers.demand().points(source, s == 0
                                ? SeamDemand.Reason.BEFORE_CUT : SeamDemand.Reason.AFTER_CUT);
                        search = work.compress.search(grid, work.sampler[s], source, workers.control(),
                            slot, level[s], work.parent, work.panel);
                    }
                    slot.result[at] = search.escape(x, z, g);
                }
            }
        } finally {
            if (work != null) give(work);
        }
    }

    /** Shared corners use the lowest included panel index exactly once. */
    private boolean ownsCut(int panel, int x, int z) {
        boolean open = false;
        int stride = grid.stride();
        for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
            for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                int p = b * grid.tilesX() + a;
                if (!inSet[p]) open = true;
                else if (p < panel) return false;
            }
        }
        return open;
    }

    private void markNeighbours(int x, int z, boolean[] add) {
        int stride = grid.stride();
        for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
            for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                add[b * grid.tilesX() + a] = true;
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
            if (candidate == null || candidate[p]) {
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
        solve(0);
        solve(1);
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
        var out = new Built[Math.min(batch, work.size)];
        for (int i = 0; i < out.length; i++) out[i] = new Built();
        for (int first = 0; first < work.size; first += batch) {
            workers.control().check();
            int from = first, n = Math.min(batch, work.size - first);
            workers.phase("load");
            load(work.values, from, n, null);
            workers.phase("build");
            workers.pool().forTasks(n, i -> buildPanel(work.values[from + i], raw == null ? null : raw[i], out[i]));
            for (int i = 0; i < n; i++) {
                merge(work.values[from + i], out[i].plate[0], out[i].plate[1], out[i].differs, out[i].connected, next);
            }
            if ("drainageJoins".equals(workers.stage()) && read <= selected) {
                PublicationProgress.report(workers.control(), PublicationProgress.Step.JOIN_BUILD, read, selected);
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

    private Scratch take() {
        Scratch s = pool.idle.poll();
        if (s == null || s.panel.edge != edge) s = new Scratch(edge, cells, ports);
        s.sampler = samplers.poll();
        if (s.sampler == null) s.sampler = new Sampler[]{earlier.sampler(), formed.sampler()};
        return s;
    }

    private void give(Scratch s) {
        samplers.add(s.sampler);
        s.sampler = null;
        pool.idle.add(s);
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
            out.differs = !compared || differ(p);
            if (out.differs) {
                out.plate[other] = connect(s, p.ownGround, p.ownWater, p.ownType);
                out.connected++;
            }
        } finally {
            give(s);
        }
    }

    private boolean differ(Panel p) {
        for (int q = 0; q < cells; q++) {
            byte t = p.oldType[q];
            if (t != p.ownType[q] || t == DRY && p.oldGround[q] != p.ownGround[q]
                    || t == WET && p.oldWater[q] != p.ownWater[q]) return true;
        }
        return false;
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
            if (x == 0 || x == grid.width() - 1 || z == 0 || z == grid.height() - 1) lower(seeds, grid.id(x, z), g);
            for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
                for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                    int other = b * grid.tilesX() + a;
                    if (!queued[other]) {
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
            if (Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b)) continue;
            int x = tx * stride + portX[j], z = tz * stride + portZ[j];
            for (int v = Math.max(0, (z - 1) / stride); v <= Math.min(grid.tilesZ() - 1, z / stride); v++) {
                for (int u = Math.max(0, (x - 1) / stride); u <= Math.min(grid.tilesX() - 1, x / stride); u++) {
                    if (!candidate[v * grid.tilesX() + u])
                        throw new IllegalStateException("A changed border column belongs to an unselected panel");
                }
            }
        }
    }

    private int x(int id) {
        if (id < grid.horizontalPorts()) return id % grid.width();
        return (id - grid.horizontalPorts()) % (grid.tilesX() + 1) * grid.stride();
    }

    private int z(int id) {
        if (id < grid.horizontalPorts()) return id / grid.width() * grid.stride();
        int line = (id - grid.horizontalPorts()) / (grid.tilesX() + 1);
        return line + 1 + line / (grid.stride() - 1);
    }

    private static long key(float level) {
        int bits = Float.floatToRawIntBits(level);
        if (bits == Integer.MIN_VALUE) bits = 0;
        return Integer.toUnsignedLong(bits ^ ((bits >> 31) | Integer.MIN_VALUE));
    }

    /**
     * Minimax levels from the outlets. Identifying shared border columns preserves every cross-panel
     * route, because each panel's forest preserves the threshold connectivity of its own border.
     */
    private void solve(int surface) {
        float[] levels = level[surface];
        var heap = new RadixHeap();
        for (int id = 0; id < total; id++) {
            if (levels[id] < Float.POSITIVE_INFINITY) heap.push(key(levels[id]), id);
        }
        int stride = grid.stride(), tilesX = grid.tilesX(), tilesZ = grid.tilesZ();
        Plate[] plates = plate[surface];
        int checked = 0;
        while (heap.count != 0) {
            if ((++checked & 65535) == 0) workers.control().check();
            long entry = heap.pop();
            int id = (int) (entry & Integer.MAX_VALUE);
            if (entry >>> RadixHeap.NODE_BITS != key(levels[id])) continue;
            int x = x(id), z = z(id);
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
                        if (reached < levels[to]) {
                            levels[to] = reached;
                            heap.push(key(reached), to);
                        }
                    }
                }
            }
        }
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
        // A margin or a hole can cross an unchanged cut. Recover the
        // adjacent panel only when the original plan actually asks for it.
        if (workers.proof() != null && panels != needed) requirePanels(panels);
        for (int index : panels) {
            if (!inSet[index]) throw new IllegalArgumentException("Panel outside the read set");
        }
        var results = new Object[Math.min(batch, panels.length)];
        for (int first = 0; first < panels.length; first += batch) {
            workers.control().check();
            int from = first, n = Math.min(batch, panels.length - first);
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
        Panel p = pool.panels.poll();
        return p != null && p.edge == edge ? p : new Panel(edge, cells);
    }

    /** Hands a panel of {@link #panel} on to the next measure. */
    void release(Panel p) {
        pool.panels.add(p);
    }

    /** False where the panel was never read: no dry route leads there, so it takes no part in any level here. */
    boolean covers(int tx, int tz) {
        int p = tz * grid.tilesX() + tx;
        return inSet[p] || workers.proof() != null && queued[p];
    }

    /** Reads one covered panel on the calling thread, while no pass of the workers runs. */
    void load(int tx, int tz, Panel into) {
        int index = tz * grid.tilesX() + tx;
        if (!inSet[index] && workers.proof() != null) requirePanels(new int[]{index});
        if (!inSet[index]) throw new IllegalArgumentException("Panel outside the read set");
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

    /** Monotone queue. A popped key is never above a later push. */
    private static final class RadixHeap {
        static final int NODE_BITS = 31;
        private final long[][] bucket = new long[34][];
        private final int[] size = new int[34];
        private long last;
        int count;

        void push(long key, int node) {
            add(key << NODE_BITS | node);
            count++;
        }

        private void add(long entry) {
            long key = entry >>> NODE_BITS;
            if (key < last) throw new IllegalStateException("Nonmonotone stitched spill");
            int b = key == last ? 0 : Long.SIZE - Long.numberOfLeadingZeros(key ^ last);
            long[] values = bucket[b];
            if (values == null) values = bucket[b] = new long[256];
            else if (size[b] == values.length) values = bucket[b] = Arrays.copyOf(values, 2 * values.length);
            values[size[b]++] = entry;
        }

        long pop() {
            if (size[0] == 0) {
                int b = 1;
                while (size[b] == 0) b++;
                long[] values = bucket[b];
                int n = size[b];
                long least = Long.MAX_VALUE;
                for (int i = 0; i < n; i++) least = Math.min(least, values[i] >>> NODE_BITS);
                last = least;
                size[b] = 0;
                for (int i = 0; i < n; i++) add(values[i]);
            }
            count--;
            return bucket[0][--size[0]];
        }
    }

    private static final class IntList {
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
