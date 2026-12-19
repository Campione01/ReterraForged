package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Solve-local multiresolution routing over the admitted material lattice and native column census. */
final class RegularGrid {
    final ErosionState st;
    final EpochDrainage material;
    final AdaptiveEpochInput input;
    final SolveControl control;
    final Domain domain;
    final int s, width, height, ox, oz;
    final float[] base;
    final Coverage coverage;
    final long coastalColumns;
    private final boolean prescribedOutlets;
    final Census census;
    final int cells, capacity;
    final boolean[] pins;
    private int[] destinations;
    private long[] coastalArea;
    private double[] coastalWeight;
    private BitSet current, entry;
    private RowParallel parallel;
    private int workerCount = 1;
    final RegularPoll poll;
    long censusPeak;

    record Metadata(Bounds bounds, Profile profile) {}
    // A rollback needs the last split frontier, never the intermediate geometric arrays.
    void begin() { entry = current; }
    void abort() { current = entry; entry = null; if (work != null) work.mesh.step = 0; }
    void commit() { entry = null; }
    int workers() { return workerCount; }

    private static int boundary(int n, int part, int parts) { return (int) ((long) n * part / parts); }

    void forRange(int n, RowParallel.RowTask task) {
        if (n == 0) return;
        control.check();
        int bands = Math.min(workerCount, n);
        parallel.forTasks(bands, i -> task.run(boundary(n, i, bands), boundary(n, i + 1, bands)));
        control.check();
    }

    private static int spacing(ErosionState st) {
        int s = (int) st.lattice.spacing;
        if (s <= 0 || s != st.lattice.spacing || s > Integer.MAX_VALUE / 4) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "unrepresentable regular spacing " + st.lattice.spacing);
        }
        return s;
    }

    static int width(ErosionState st, AdaptiveEpochInput input) {
        var b = input.domain().bounds();
        return Math.toIntExact(Math.ceilDiv((long) b.x1() - b.x0(), spacing(st)));
    }

    static int height(ErosionState st, AdaptiveEpochInput input) {
        var b = input.domain().bounds();
        return Math.toIntExact(Math.ceilDiv((long) b.z1() - b.z0(), spacing(st)));
    }

    // One column census per control, never one object per covered column.
    static final class Census {
        private final int[] packed;
        private final long[] land, water, other;
        Census(int cells, int s) {
            packed = s <= 31 ? new int[cells] : null;
            land = packed == null ? new long[cells] : null;
            water = packed == null ? new long[cells] : null;
            other = packed == null ? new long[cells] : null;
        }
        void set(int p, Coverage c) {
            if (packed != null) packed[p] = (int) (c.owned() | c.sea() << 10 | c.foreign() << 20);
            else {
                land[p] = c.owned();
                water[p] = c.sea();
                other[p] = c.foreign();
            }
        }
        long land(int p) { return packed == null ? land[p] : packed[p] & 1023; }
        long water(int p) { return packed == null ? water[p] : packed[p] >>> 10 & 1023; }
        long other(int p) { return packed == null ? other[p] : packed[p] >>> 20; }
        static long payload(int cells, int s) { return (s <= 31 ? 4L : 24L) * cells; }
    }

    static long censusStart(ErosionState st, AdaptiveEpochInput input) {
        int c = Math.multiplyExact(width(st, input), height(st, input));
        return 4096L + Census.payload(c, spacing(st)) + c;
    }

    long payload() {
        return payload(cells, s, destinations == null ? 0 : destinations.length);
    }

    static long payload(int cells, int spacing, int destinations) {
        return Census.payload(cells, spacing) + cells + 20L * destinations;
    }

    long masks(int workers) {
        return masks(cells, workers);
    }

    static long masks(int cells, int workers) {
        return (workers + 6L) * (128L + arrayBytes(8L * Math.ceilDiv(cells, 64))) + 4096L + 4096L * workers
            + RegularAccumulation.scratchBytes(workers);
    }

    RegularGrid(ErosionState st, EpochDrainage material, AdaptiveEpochInput input, SolveControl control) {
        this(st, material, input, control, null, 0L);
    }

    RegularGrid(ErosionState st, EpochDrainage material, AdaptiveEpochInput input, SolveControl control, float[] rtf, long materialBytes) {
        this.st = st;
        this.material = material;
        this.input = input;
        this.control = control;
        poll = new RegularPoll(control);
        domain = input.domain();
        s = spacing(st);
        var frame = domain.bounds();
        ox = frame.x0();
        oz = frame.z0();
        width = width(st, input);
        height = height(st, input);
        if (ox != st.epochOriginX || oz != st.epochOriginZ || width > st.lattice.width || height > st.lattice.height) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "regular frame outside its material lattice " + frame);
        }
        // Uplift has already rescaled z0. Its borrowed RTF column still stores
        // each original land height and each fixed outlet's prescribed level.
        base = rtf != null ? rtf : st.initialSurface != null ? st.initialSurface : st.z0;
        prescribedOutlets = rtf != null;
        if (base.length != st.lattice.size) throw new IllegalArgumentException("regular base dimension");
        cells = Math.multiplyExact(width, height);
        census = new Census(cells, s);
        pins = new boolean[cells];
        long land = 0, water = 0, other = 0, guard = 0, coast = 0;
        int active = 0;
        // The native source may check the coordinator control or update coastal
        // page caches. Snapshot its immutable counts before entering any worker.
        for (int row = 0; row < height; row++) {
            control.check();
            for (int col = 0; col < width; col++) {
                int p = row * width + col, i = row * st.lattice.width + col;
                var b = bounds(col, row, col + 1, row + 1);
                var c = domain.source().coverage(b);
                if (c.area() != b.area() || st.active(i) && c.owned() == 0) {
                    throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "invalid regular support " + b);
                }
                census.set(p, c);
                land += c.owned();
                water += c.sea();
                other += c.foreign();
                guard += c.guard();
                if (st.active(i)) active++;
                else {
                    coast += c.owned();
                    pins[p] = st.terminal(i) != Terminal.NONE && touchesLand(col, row);
                }
            }
        }
        coverage = new Coverage(land, water, other, guard);
        if (active != st.activeCount || !coverage.equals(domain.source().coverage(frame))) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "regular census disagrees with the native frame " + frame);
        }
        coastalColumns = coast;
        censusPeak = payload() + 4096L;
        if (coast != 0) {
            var attached = RegularCoast.attach(this, materialBytes);
            destinations = attached.destinations();
            coastalArea = attached.area();
            coastalWeight = attached.weight();
        }
        int count = active;
        for (int p = 0; p < cells; p++) {
            if ((p & 16383) == 0) control.check();
            if (pins[p]) count++;
        }
        capacity = count;
    }

    int x(int col) { return Math.toIntExact(ox + (long) col * s); }
    int z(int row) { return Math.toIntExact(oz + (long) row * s); }
    private Bounds bounds(int x0, int z0, int x1, int z1) {
        var b = domain.bounds();
        return new Bounds(x(x0), z(z0), x1 == width ? b.x1() : x(x1), z1 == height ? b.z1() : z(z1));
    }

    float baseOutlet(int i) { return prescribedOutlets ? base[i] : st.z[i]; }
    int controlAt(int p) { return p / width * st.lattice.width + p % width; }

    private boolean touchesLand(int x, int z) {
        for (int d = 0; d < 8; d++) {
            int xx = x + Lattice.DX[d], zz = z + Lattice.DZ[d];
            if (xx >= 0 && zz >= 0 && xx < width && zz < height && st.active(zz * st.lattice.width + xx)) return true;
        }
        return false;
    }

    Bounds cell(int p) {
        int x = p % width, z = p / width;
        return bounds(x, z, x + 1, z + 1);
    }

    // Compact, reusable layout. Pin and root coordinates are material-grid cells,
    // not full-resolution column ordinals. No solver survives via a published leaf.
    static final class Layout {
        final Metadata domain;
        final Coverage coverage;
        final Census census;
        final int width, depth, ox, oz, s, pitch;
        final long stride;
        final int[] owners, origin, anchor;
        final byte[] kind;
        final float[] raw;
        final double[] rain;
        private final int[] counts, visits, pairRoots, quadRoots;
        private static final Terminal[] TYPES = Terminal.values();
        private static final int EMPTY = -1, SPLIT = -2;
        int step, samples, n;
        RegularGrid grid;

        Layout(RegularGrid g) {
            domain = new Metadata(g.domain.bounds(), g.domain.profile());
            coverage = g.coverage;
            census = g.census;
            ox = g.ox;
            oz = g.oz;
            s = g.s;
            pitch = g.st.lattice.width;
            width = g.width;
            depth = g.height;
            stride = Math.max(128L, 4L * s + 1);
            owners = new int[g.cells];
            Arrays.fill(owners, -1);
            origin = new int[g.capacity];
            anchor = new int[g.capacity];
            kind = new byte[g.capacity];
            raw = new float[g.capacity];
            rain = new double[g.capacity];
            counts = new int[depth];
            visits = new int[depth];
            pairRoots = new int[roots(width, depth, 2)];
            quadRoots = new int[roots(width, depth, 4)];
            grid = g;
            prepareRoots(pairRoots, 2);
            prepareRoots(quadRoots, 4);
            grid = null;
        }

        private static int roots(int w, int h, int d) {
            return Math.multiplyExact(Math.ceilDiv(w, d), Math.ceilDiv(h, d));
        }

        // Original minima, terminal contacts and immutable coverage survive all
        // epochs. Dynamic requests can only split one of these supports further.
        private void prepareRoots(int[] roots, int span) {
            int across = Math.ceilDiv(width, span);
            for (int k = 0; k < roots.length; k++) {
                if ((k & 16383) == 0) grid.control.check();
                int x0 = k % across * span, z0 = k / across * span;
                int x1 = Math.min(width, x0 + span), z1 = Math.min(depth, z0 + span);
                long land = 0;
                int pin = EMPTY, active = 0, best = -1;
                float low = Float.POSITIVE_INFINITY;
                for (int z = z0; z < z1; z++) {
                    for (int x = x0; x < x1; x++) {
                        int p = z * width + x, i = z * pitch + x;
                        land += census.land(p);
                        if (grid.st.active(i)) {
                            active++;
                            if (grid.base[i] < low) {
                                best = i;
                                low = grid.base[i];
                            }
                        }
                        if (grid.pins[p]) pin = pin == EMPTY ? i : SPLIT;
                    }
                }
                boolean mixed = land != 0 && (land != (long) span * s * span * s || active != span * span);
                roots[k] = mixed ? SPLIT : active == 0 ? pin : best;
            }
        }

        void rebuild(int scale, BitSet required) {
            step = scale;
            int span = scale / s, bands = Math.ceilDiv(depth, span);
            grid.forRange(bands, (lo, hi) -> {
                for (int band = lo; band < hi; band++) {
                    visits[band] = 0;
                    int count = 0;
                    for (int x = 0; x < width; x += span) {
                        if ((x & 1023) == 0) grid.poll.check();
                        count = place(band, x, band * span, span, required, count, false);
                    }
                    counts[band] = count;
                }
            });
            n = 0;
            long seen = 0;
            for (int b = 0; b < bands; b++) {
                if ((b & 16383) == 0) grid.control.check();
                int start = n;
                n += counts[b];
                counts[b] = start;
                seen += visits[b];
            }
            if (seen > grid.domain.nodeLimit()) throw new Refusal(Reason.NODE_LIMIT, "regular supports " + seen);
            samples = (int) seen;
            grid.forRange(bands, (lo, hi) -> {
                for (int b = lo; b < hi; b++) {
                    int at = counts[b];
                    for (int x = 0; x < width; x += span) {
                        if ((x & 1023) == 0) grid.poll.check();
                        at = place(b, x, b * span, span, required, at, true);
                    }
                }
            });
        }

        static boolean marked(BitSet required, int from, int end) {
            // A support row has at most four controls. Never search past that row.
            for (int i = from; i < end; i++) if (required.get(i)) return true;
            return false;
        }

        private int place(int band, int x, int z, int span, BitSet required, int at, boolean write) {
            if (x >= width || z >= depth) return at;
            if (!write) visits[band]++;
            int p = z * width + x, i = z * pitch + x;
            int x1 = Math.min(width, x + span), z1 = Math.min(depth, z + span);
            if (span == 1) {
                if (!grid.st.active(i) && !grid.pins[p]) {
                    if (write) owners[p] = -1;
                    return at;
                }
            } else {
                int[] roots = span == 2 ? pairRoots : quadRoots;
                i = roots[z / span * Math.ceilDiv(width, span) + x / span];
                boolean cut = i == SPLIT;
                for (int row = z; row < z1 && !cut; row++) {
                    cut = marked(required, row * width + x, row * width + x1);
                }
                if (cut) {
                    int h = span / 2;
                    at = place(band, x, z, h, required, at, write);
                    at = place(band, x + h, z, h, required, at, write);
                    at = place(band, x, z + h, h, required, at, write);
                    return place(band, x + h, z + h, h, required, at, write);
                }
                if (write) for (int row = z; row < z1; row++)
                    Arrays.fill(owners, row * width + x, row * width + x1, i == EMPTY ? -1 : at);
                if (i == EMPTY) return at;
            }
            if (!write) return at + 1;
            if (span == 1) owners[p] = at;
            origin[at] = p;
            anchor[at] = i;
            boolean land = grid.st.active(i);
            kind[at] = (byte) (span | (land ? 0 : grid.st.terminal(i).ordinal() << 3));
            raw[at] = land ? grid.base[i] : grid.baseOutlet(i);
            double runoff = 0;
            if (land) {
                if (span == 1) runoff = grid.st.runoff[i];
                else for (int row = z; row < z1; row++)
                    for (int col = x; col < x1; col++) runoff += grid.st.runoff[row * pitch + col];
            }
            rain[at] = runoff / (span * span);
            return at + 1;
        }

        int span(int i) { return kind[i] & 7; }
        boolean owned(int i) { return kind[i] <= 4; }
        Terminal terminal(int i) { return TYPES[kind[i] >>> 3]; }
        long land(int i) {
            if (!owned(i)) return 0;
            int span = span(i);
            return span == 1 ? census.land(origin[i]) : (long) span * s * span * s;
        }
        int x(int i) { return ox + anchor[i] % pitch * s; }
        int z(int i) { return oz + anchor[i] / pitch * s; }
        long key(int i) { return origin[i] * stride + (long) span(i) * s; }
        int slot(long k) {
            if (k < 0 || k / stride >= owners.length) return -1;
            int i = owners[(int) (k / stride)];
            return i >= 0 && key(i) == k ? i : -1;
        }

        boolean crosses(int a, int b) {
            if (span(a) != span(b)) return true;
            int step = span(a) * s;
            var profile = domain.profile();
            int side = step == 1 ? profile.thalweg() : step == profile.thalweg() ? profile.middle() : profile.coarse();
            return Math.floorDiv(ox + origin[a] % width * s, side) != Math.floorDiv(ox + origin[b] % width * s, side)
                || Math.floorDiv(oz + origin[a] / width * s, side) != Math.floorDiv(oz + origin[b] / width * s, side);
        }

        Bounds box(int i) {
            int step = span(i) * s;
            int x = ox + origin[i] % width * s, z = oz + origin[i] / width * s;
            var frame = domain.bounds();
            return new Bounds(x, z, (int) Math.min((long) x + step, frame.x1()),
                (int) Math.min((long) z + step, frame.z1()));
        }

        Leaf leaf(int i) {
            int span = span(i), step = span * s, x = origin[i] % width, z = origin[i] / width;
            var box = box(i);
            long own = 0, sea = 0, other = 0;
            for (int row = z; row < Math.min(depth, z + span); row++) {
                for (int col = x; col < Math.min(width, x + span); col++) {
                    int p = row * width + col;
                    own += census.land(p);
                    sea += census.water(p);
                    other += census.other(p);
                }
            }
            Terminal terminal = terminal(i);
            Kind siteKind = switch (terminal) {
                case NONE -> Kind.OWNED;
                case SEA -> Kind.SEA;
                case FOREIGN_FIXED, UNOWNED_FIXED -> Kind.FOREIGN;
                case AUTHORIZED_PARTITION -> Kind.GUARD;
            };
            var c = new Coverage(own, sea, other, box.area() - own - sea - other);
            if (!owned(i) && own != 0) {
                box = new Bounds(x(i), z(i), x(i) + 1, z(i) + 1);
                c = new Coverage(0, siteKind == Kind.SEA ? 1 : 0, siteKind == Kind.FOREIGN ? 1 : 0, siteKind == Kind.GUARD ? 1 : 0);
            }
            var site = new AdaptiveDrainage.Site(x(i), z(i), new AdaptiveDrainage.Sample(raw[i], rain[i]),
                siteKind, terminal, owned(i) ? Round6Contracts.NO_KEY : anchor[i]);
            return new Leaf(box, step, c, site);
        }

        static long bytes(int cells, int nodes, int width, int depth) {
            return 4L * cells + 21L * nodes + 8L * depth
                + 4L * (roots(width, depth, 2) + roots(width, depth, 4));
        }
        long retainedPayloadBytes() { return bytes(owners.length, origin.length, width, depth); }
    }

    private void mark(BitSet required, Layout mesh, int i) {
        int span = mesh.span(i), first = mesh.origin[i];
        if (span == 1) {
            required.set(first);
            return;
        }
        int w = Math.min(span, width - first % width), h = Math.min(span, height - first / width);
        for (int r = 0; r < h; r++) required.set(first + r * width, first + r * width + w);
    }

    private boolean protectedControl(int i) {
        return st.lakeId[i] >= 0 || st.corridor != null && st.corridor[i] != 0
            || st.floorRecord != null && st.floorRecord.step(i) != 0;
    }

    private void retainControls(BitSet required) {
        int w = st.lattice.width;
        long[] words = new long[Math.ceilDiv(cells, 64)];
        forRange(words.length, (lo, hi) -> {
            for (int k = lo; k < hi; k++) {
                if ((k & 255) == 0) poll.check();
                long bits = 0;
                int end = (int) Math.min(cells, (k + 1L) * 64);
                for (int p = k * 64; p < end; p++) {
                    int x = p % width, z = p / width, i = z * w + x;
                    boolean right = x + 1 < w, bottom = z + 1 < st.lattice.height;
                    if (protectedControl(i) || right && protectedControl(i + 1)
                            || bottom && (protectedControl(i + w) || right && protectedControl(i + w + 1))) {
                        bits |= 1L << (p & 63);
                    }
                }
                words[k] = bits;
            }
        });
        required.or(BitSet.valueOf(words));
        for (int lake = 0; lake < st.lakeCount; lake++) {
            if ((lake & 4095) == 0) control.check();
            int i = st.lakeOutlet[lake];
            if (i < 0) continue;
            int x = i % w, z = i / w;
            for (int row = Math.max(0, z - 1); row <= z && row < height; row++) {
                required.set(row * width + Math.max(0, x - 1), row * width + Math.min(width, x + 1));
            }
        }
    }

    boolean needsSplit(Layout mesh, BitSet required, boolean invalidate) {
        if (mesh.step == s) return false;
        boolean split = false;
        int visits = 0;
        for (int p = required.nextSetBit(0); p >= 0; p = required.nextSetBit(p + 1)) {
            if ((visits++ & 4095) == 0) control.check();
            int i = mesh.owners[p];
            if (i < 0 || mesh.span(i) == 1) continue;
            if (!invalidate) return true;
            work.faces.invalidate(i);
            split = true;
        }
        return split;
    }

    private BitSet[] requests;
    private void refine(RegularFlow f, BitSet required) {
        // A receiver can be marked by multiple sources. Only the coordinator
        // merges requests, after all workers have released their private mask.
        int parts = Math.min(f.n, workers());
        if (requests == null || requests.length < parts) {
            requests = new BitSet[parts];
            for (int p = 0; p < parts; p++) requests[p] = new BitSet(cells);
        }
        forRange(parts, (lo, hi) -> {
            for (int p = lo; p < hi; p++) {
                BitSet local = requests[p];
                local.clear();
                int end = boundary(f.n, p + 1, parts);
                for (int i = boundary(f.n, p, parts); i < end; i++) {
                    if ((i & 4095) == 0) poll.check();
                    int j = f.recv[i];
                    if (j < 0) continue;
                    if (f.weight[i] >= input.channelArea() || incompatibleTurn(f, i, j)) {
                        mark(local, f.mesh, i);
                        mark(local, f.mesh, j);
                    }
                }
            }
        });
        for (int p = 0; p < parts; p++) required.or(requests[p]);
    }

    // Resolve a coarse port with no forward component on an otherwise
    // admissible material descent before allowing it to affect the projection.
    private boolean incompatibleTurn(RegularFlow f, int i, int j) {
        if (!f.owned(j)) return false;
        if (f.mesh.span(i) == 1 && f.mesh.span(j) == 1 || !f.mesh.crosses(i, j)) return false;
        long pair = f.grid.pair(i, j);
        int u = (int) (pair >>> 32), v = (int) pair;
        int r = material.receiver(u);
        if (r < 0 || r == v || !(material.spill(r) < material.spill(u))
                || !(material.spill(v) < material.spill(u)) || !(st.z[v] < st.z[u])) return false;
        if (AdaptiveMaterialRouting.locked(st, u) || AdaptiveMaterialRouting.locked(st, r)
                || AdaptiveMaterialRouting.locked(st, v) || material.basinKey(v) != material.basinKey(r)) return false;
        int w = st.lattice.width;
        return (v % w - u % w) * (r % w - u % w) + (v / w - u / w) * (r / w - u / w) <= 0;
    }

    RegularFlow.Storage work;

    void addCoast(RegularFlow flow) {
        if (destinations == null) return;
        for (int k = 0; k < destinations.length; k++) {
            if ((k & 4095) == 0) control.check();
            int i = flow.mesh.owners[destinations[k]];
            if (i < 0) throw new Refusal(Reason.INVALID_ACCOUNTING, "missing coastal receiver " + destinations[k]);
            flow.area[i] += coastalArea[k];
            flow.weight[i] += coastalWeight[k];
        }
    }

    RegularFlow route(EpochKey key, boolean base, RowParallel workers) {
        if (parallel != null) throw new IllegalStateException("nested regular route");
        parallel = Objects.requireNonNull(workers);
        workerCount = Math.max(1, workers.threads());
        try {
            control.check();
            int e = key.epoch();
            int step = e <= 12 ? 4 * s : e <= 20 ? 2 * s : s;
            BitSet exact = new BitSet(cells);
            if (!base && current != null) exact.or(current);
            if (!base && step > s) retainControls(exact);
            Layout mesh = work.mesh;
            mesh.grid = this;
            work.faces.bind(this, base);
            boolean build = mesh.step != step || needsSplit(mesh, exact, false);
            int rounds = 0, builds = 0;
            long vertices = 0, reused = 0, pending = 0, global = 0;
            while (true) {
                EvolutionMetrics.mark(workers, "routing");
                if (build) {
                    mesh.rebuild(step, exact);
                    builds++;
                }
                var flow = new RegularFlow(key, work);
                flow.flood(workers);
                rounds++;
                vertices += flow.n;
                reused += flow.reused;
                pending += flow.unresolved;
                global += flow.global;
                if (step > s && !base) {
                    EvolutionMetrics.mark(workers, "refinement");
                    refine(flow, exact);
                    if (needsSplit(mesh, exact, true)) {
                        build = true;
                        continue;
                    }
                    if (e == 20) {
                        step = s;
                        build = true;
                        Arrays.fill(work.faces.hint, Integer.MIN_VALUE);
                        continue;
                    }
                }
                EvolutionMetrics.mark(workers, "enginePorts");
                flow.interfaces();
                control.check();
                current = exact;
                if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
                    System.err.println("RTF_REGULAR epoch=" + e + " rounds=" + rounds + " layouts=" + builds
                        + " vertices=" + vertices + " reused=" + reused + " pending=" + pending + " global=" + global
                        + " final=" + flow.n + " ports=" + flow.portCount + " arena=" + work.payload());
                }
                return flow;
            }
        } finally {
            work.mesh.grid = null;
            parallel = null;
        }
    }
}
